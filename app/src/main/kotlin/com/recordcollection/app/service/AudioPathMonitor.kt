package com.recordcollection.app.service

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import timber.log.Timber

/** Description of a connected USB audio output and what Android says it can do. */
data class UsbDacInfo(
    val name: String,
    val sampleRates: List<Int>,      // empty = device reports "any"/unknown
    val encodings: List<String>,
    val channelCounts: List<Int>,
    /** API 34+: formats the platform can pass through without mixing/resampling. */
    val bitPerfectModes: List<String>,
    /** API 34+: true if a bit-perfect preferred mixer config is currently set. */
    val bitPerfectActive: Boolean,
    /** Every mixer config Android reports for the device, with its behavior (diagnostics). */
    val allMixerModes: List<String> = emptyList(),
    /** Raw platform audio profiles (API 31+): "enc @ rates [flags]". */
    val profiles: List<String> = emptyList(),
    /** Errors/notes from the capability queries. */
    val notes: List<String> = emptyList(),
)

/** Snapshot of the whole signal path: file → decoder → AudioTrack → output device. */
data class AudioPathInfo(
    val sourceMime: String? = null,
    val sourceSampleRate: Int = 0,
    val sourceBitrateKbps: Int = 0,
    val decodedEncoding: String? = null,   // PCM encoding the decoder hands to the sink
    val trackSampleRate: Int = 0,          // what the AudioTrack was actually opened with
    val trackEncoding: String? = null,
    val trackChannels: Int = 0,
    val trackOffload: Boolean = false,
    val usbDac: UsbDacInfo? = null,
    /** True when Android's routing for media currently points at a USB device. */
    val routedToUsb: Boolean = false,
    /** True while PCM goes straight to the USB DAC through the exclusive driver. */
    val exclusiveUsb: Boolean = false,
    val exclusiveInfo: String? = null,
    /** The user has switched exclusive mode on in Settings (whether or not this track can use it). */
    val exclusiveRequested: Boolean = false,
    /** Volume is fixed at 100% regardless of the phone's media volume. */
    val fixedVolume: Boolean = false,
    /** Software gain applied in exclusive mode (1.0 = samples untouched). */
    val gain: Float = 1f,
    /** Phone media volume, 0-100, for display. */
    val phoneVolumePct: Int = 100,
    /** The USB stream died and is being restarted. */
    val reconnecting: Boolean = false,
    /** elapsedRealtime of the last audible glitch (underrun mid-playback); 0 = none. */
    val lastGlitchAtMs: Long = 0L,
    /** Plain-language reason the current track isn't using exclusive mode, if exclusive is requested. */
    val fallbackReason: String? = null,
    /** Android's own bit-perfect mixer route to the DAC is set up for the current track. */
    val androidBitPerfect: Boolean = false,
    /** Bits per sample on the USB wire while exclusive output is active. */
    val wireBits: Int = 24,
) {
    val hasData get() = sourceMime != null || trackSampleRate > 0 || usbDac != null
}

/**
 * Process-wide holder for the current audio signal-path diagnostics.
 * Written by [PlaybackService] (via [analyticsListener] and [UsbDacManager]); read by the UI.
 */
object AudioPathMonitor {
    private val _info = MutableStateFlow(AudioPathInfo())
    val info: StateFlow<AudioPathInfo> = _info.asStateFlow()

    internal fun update(block: (AudioPathInfo) -> AudioPathInfo) {
        _info.update(block)
    }

    internal fun reset() {
        _info.value = AudioPathInfo()
    }

    fun encodingName(encoding: Int): String? = when (encoding) {
        C.ENCODING_PCM_8BIT -> "8-bit"
        C.ENCODING_PCM_16BIT -> "16-bit"
        C.ENCODING_PCM_24BIT -> "24-bit"
        C.ENCODING_PCM_32BIT -> "32-bit"
        C.ENCODING_PCM_FLOAT -> "32-bit float"
        C.ENCODING_INVALID, Format.NO_VALUE -> null
        else -> "encoding $encoding"
    }

    /** Listener to attach to ExoPlayer. */
    @OptIn(UnstableApi::class)
    val analyticsListener = object : AnalyticsListener {
        override fun onAudioInputFormatChanged(
            eventTime: AnalyticsListener.EventTime,
            format: Format,
            decoderReuseEvaluation: DecoderReuseEvaluation?,
        ) {
            update {
                it.copy(
                    sourceMime = format.sampleMimeType,
                    sourceSampleRate = format.sampleRate.coerceAtLeast(0),
                    sourceBitrateKbps = if (format.bitrate > 0) format.bitrate / 1000 else 0,
                    decodedEncoding = encodingName(format.pcmEncoding),
                )
            }
            Timber.tag("[Audio]").d(
                "Input format: mime=%s rate=%d pcmEncoding=%s bitrate=%d",
                format.sampleMimeType, format.sampleRate, encodingName(format.pcmEncoding), format.bitrate,
            )
        }

        override fun onAudioTrackInitialized(
            eventTime: AnalyticsListener.EventTime,
            audioTrackConfig: AudioSink.AudioTrackConfig,
        ) {
            val channels = Integer.bitCount(audioTrackConfig.channelConfig)
            update {
                it.copy(
                    trackSampleRate = audioTrackConfig.sampleRate,
                    trackEncoding = encodingName(audioTrackConfig.encoding),
                    trackChannels = channels,
                    trackOffload = audioTrackConfig.offload,
                )
            }
            Timber.tag("[Audio]").d(
                "AudioTrack opened: rate=%d encoding=%s channels=%d offload=%b",
                audioTrackConfig.sampleRate, encodingName(audioTrackConfig.encoding),
                channels, audioTrackConfig.offload,
            )
        }
    }
}

/**
 * Watches for USB audio output devices (DACs) and publishes their capabilities to
 * [AudioPathMonitor]. On Android 14+ it also queries which bit-perfect mixer configurations
 * the platform offers for the device. It is read-only for now: it never changes routing.
 */
class UsbDacManager(context: Context) {

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val handler = Handler(Looper.getMainLooper())
    private val mediaAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()

    private val callback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
            addedDevices.filter { it.isUsb() }.forEach { com.recordcollection.app.usb.UsbLog.log("audio device ADDED: ${it.productName}") }
            refresh()
        }
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            removedDevices.filter { it.isUsb() }.forEach { com.recordcollection.app.usb.UsbLog.log("audio device REMOVED: ${it.productName}") }
            refresh()
        }
    }

    fun start() {
        audioManager.registerAudioDeviceCallback(callback, handler)
        refresh()
    }

    fun stop() {
        audioManager.unregisterAudioDeviceCallback(callback)
    }

    fun refresh() {
        val usb = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.isUsb() }
        val dacInfo = usb?.let { describe(it) }
        val routedToUsb = isMediaRoutedToUsb()
        AudioPathMonitor.update { it.copy(usbDac = dacInfo, routedToUsb = routedToUsb) }
        Timber.tag("[Audio]").i(
            "USB DAC: %s routedToUsb=%b", dacInfo?.let { d ->
                "${d.name} rates=${d.sampleRates} enc=${d.encodings} ch=${d.channelCounts} " +
                    "bitPerfect=${d.bitPerfectModes} active=${d.bitPerfectActive}"
            } ?: "none", routedToUsb,
        )
    }

    private fun AudioDeviceInfo.isUsb() =
        type == AudioDeviceInfo.TYPE_USB_DEVICE ||
            type == AudioDeviceInfo.TYPE_USB_HEADSET ||
            type == AudioDeviceInfo.TYPE_USB_ACCESSORY

    private fun isMediaRoutedToUsb(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.isUsb() }
        }
        return try {
            audioManager.getAudioDevicesForAttributes(mediaAttributes).any { it.isUsb() }
        } catch (e: Exception) {
            Timber.tag("[Audio]").w(e, "getAudioDevicesForAttributes failed")
            false
        }
    }

    private fun describe(device: AudioDeviceInfo): UsbDacInfo {
        var modes = emptyList<String>()
        var allModes = emptyList<String>()
        var active = false
        val notes = mutableListOf<String>("SDK ${Build.VERSION.SDK_INT}, device type ${device.type}")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            try {
                val all = audioManager.getSupportedMixerAttributes(device)
                notes += "getSupportedMixerAttributes returned ${all.size} entries"
                allModes = all.map {
                    "${it.format.describe()} behavior=${it.mixerBehavior}"
                }
                modes = all
                    .filter { it.mixerBehavior == android.media.AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT }
                    .map { it.format.describe() }
                active = audioManager.getPreferredMixerAttributes(mediaAttributes, device)
                    ?.mixerBehavior == android.media.AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT
            } catch (e: Throwable) {
                Timber.tag("[Audio]").w(e, "Mixer attribute query failed")
                notes += "Mixer query failed: ${e.javaClass.simpleName}: ${e.message}"
            }
        } else {
            notes += "Mixer attributes need API 34"
        }
        val profiles = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                device.audioProfiles.map { p ->
                    "${AudioPathMonitor.encodingName(p.format) ?: "enc ${p.format}"} @ " +
                        p.sampleRates.joinToString("/") + " Hz"
                }.also { if (it.isEmpty()) notes += "audioProfiles empty" }
            } catch (e: Throwable) {
                notes += "audioProfiles failed: ${e.javaClass.simpleName}"
                emptyList()
            }
        } else emptyList()
        return UsbDacInfo(
            name = device.productName?.toString().orEmpty().ifBlank { "USB audio device" },
            sampleRates = device.sampleRates.sorted(),
            encodings = device.encodings.toList().mapNotNull { AudioPathMonitor.encodingName(it) }.distinct(),
            channelCounts = device.channelCounts.sorted(),
            bitPerfectModes = modes,
            bitPerfectActive = active,
            allMixerModes = allModes,
            profiles = profiles,
            notes = notes,
        )
    }

    private fun AudioFormat.describe(): String {
        val enc = AudioPathMonitor.encodingName(encoding) ?: "enc $encoding"
        return "${sampleRate / 1000.0} kHz $enc"
    }
}
