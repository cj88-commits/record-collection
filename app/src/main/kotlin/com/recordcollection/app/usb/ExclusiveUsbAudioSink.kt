package com.recordcollection.app.usb

import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import com.recordcollection.app.service.AudioPathMonitor
import timber.log.Timber
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * An [AudioSink] that sends PCM straight to a USB DAC (bypassing Android's mixer) when exclusive
 * mode is enabled and the DAC supports the stream; otherwise it behaves exactly like [fallback].
 *
 * Wire format is 24-bit stereo where the DAC offers it (float / 24-bit / 16-bit input is value-preserving,
 * so lossless for 16- and 24-bit sources); a 16-bit source goes untouched to a DAC that only has 16-bit modes.
 */
@OptIn(UnstableApi::class)
class ExclusiveUsbAudioSink(
    private val context: Context,
    fallback: AudioSink,
    private val isEnabled: () -> Boolean,
) : ForwardingAudioSink(fallback) {

    /** Set by the service: true = ignore the phone volume and send at 100%. */
    var fixedVolumeProvider: () -> Boolean = { false }

    /** Set by the service: the experimental Android bit-perfect route is switched on. */
    var androidBitPerfectProvider: () -> Boolean = { false }

    private val out = UsbAudioOutput()
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    // Software volume: follows the phone's media volume (so the volume keys work) times the
    // player volume. Exactly 1.0 at max volume, where samples pass through bit-exact.
    private var playerVolume = 1f
    private var gain = 1.0
    private var gainCheckedAt = 0L

    private fun updateGain() {
        val now = SystemClock.elapsedRealtime()
        if (now - gainCheckedAt < 150) return
        gainCheckedAt = now
        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val idx = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        val sys = if (fixedVolumeProvider()) 1.0
            else if (idx <= 0) 0.0 else Math.pow(10.0, (idx.toDouble() / max - 1.0) * 50.0 / 20.0)
        gain = sys * playerVolume
        val pct = Math.round(idx * 100f / max)
        val g = gain.toFloat()
        val cur = AudioPathMonitor.info.value
        if (cur.gain != g || cur.phoneVolumePct != pct) {
            AudioPathMonitor.update { it.copy(gain = g, phoneVolumePct = pct) }
        }
    }
    private var usbActive = false

    /** Bits per sample on the USB wire: 24 where the DAC allows it, 16 for a 16-bit source on a 16-bit-only mode. */
    private var wireBits = 24
    private var pendingWireBits = 24
    private val wireBytes get() = wireBits / 8
    private val frameBytes get() = 2 * wireBytes

    // Input description for the current stream.
    private var inEncoding = C.ENCODING_INVALID
    private var rate = 0

    // Converted wire bytes waiting to be pushed into the native ring.
    private val queue = ArrayDeque<ByteArray>()
    private var headOffset = 0
    private var queuedBytes = 0L

    // Position tracking (frames).
    private var queuedFramesTotal = 0L      // accepted into the sink since open (minus flushed)
    private var playedBase = 0L
    private var startMediaTimeUs = C.TIME_UNSET
    private var needsTimeline = true
    private var inputEnded = false
    private var playing = false

    private var lastReason: String? = null
    private var lastPermissionRequest = -60_000L
    /** Plain-language reason shown in the UI when exclusive mode is on but this track can't use it. */
    private var lastHuman: String? = null

    private fun why(reason: String, human: String? = null): Boolean {
        if (human != null) lastHuman = human
        if (reason != lastReason) { lastReason = reason; UsbLog.log("sink: not exclusive — $reason") }
        return false
    }

    // ── Android's bit-perfect mixer route (API 34+) ──────────────────────────────

    private val mediaAttributes = android.media.AudioAttributes.Builder()
        .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()
    private var bitPerfectDevice: android.media.AudioDeviceInfo? = null

    private fun usbOutputDevice() = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull {
        it.type == android.media.AudioDeviceInfo.TYPE_USB_DEVICE ||
            it.type == android.media.AudioDeviceInfo.TYPE_USB_HEADSET ||
            it.type == android.media.AudioDeviceInfo.TYPE_USB_ACCESSORY
    }

    private fun clearAndroidBitPerfect() {
        val dev = bitPerfectDevice ?: return
        bitPerfectDevice = null
        if (android.os.Build.VERSION.SDK_INT >= 34) runCatching { audioManager.clearPreferredMixerAttributes(mediaAttributes, dev) }
    }

    /**
     * Asks Android to carry this track to the DAC without mixing or resampling. True only when the
     * platform accepted a bit-perfect mixer configuration that matches the track exactly.
     */
    private fun requestAndroidBitPerfect(format: Format): Boolean {
        if (android.os.Build.VERSION.SDK_INT < 34 || !androidBitPerfectProvider() || !isUsbPresentForBitPerfect()) {
            clearAndroidBitPerfect(); return false
        }
        if (format.sampleMimeType != MimeTypes.AUDIO_RAW || format.channelCount != 2) { clearAndroidBitPerfect(); return false }
        val wanted = when (format.pcmEncoding) {
            C.ENCODING_PCM_16BIT -> android.media.AudioFormat.ENCODING_PCM_16BIT
            C.ENCODING_PCM_24BIT -> android.media.AudioFormat.ENCODING_PCM_24BIT_PACKED
            C.ENCODING_PCM_32BIT -> android.media.AudioFormat.ENCODING_PCM_32BIT
            C.ENCODING_PCM_FLOAT -> android.media.AudioFormat.ENCODING_PCM_FLOAT
            else -> { clearAndroidBitPerfect(); return false }
        }
        return try {
            val dev = usbOutputDevice() ?: return false
            val match = audioManager.getSupportedMixerAttributes(dev).firstOrNull {
                it.mixerBehavior == android.media.AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT &&
                    it.format.sampleRate == format.sampleRate && it.format.encoding == wanted
            }
            if (match == null) {
                val all = audioManager.getSupportedMixerAttributes(dev)
                UsbLog.log("android bit-perfect: supported mixer attrs (${all.size}): " +
                    all.joinToString { "b=${it.mixerBehavior} ${it.format.sampleRate}/${it.format.encoding}" })
                UsbLog.log("android bit-perfect: no mixer config for ${format.sampleRate} Hz enc=$wanted")
                clearAndroidBitPerfect()
                lastHuman = "Android offers no bit-perfect mode for ${khz(format.sampleRate)} on ${dacName()}."
                false
            } else {
                val ok = audioManager.setPreferredMixerAttributes(mediaAttributes, dev, match)
                val now = audioManager.getPreferredMixerAttributes(mediaAttributes, dev)
                val on = ok && now?.mixerBehavior == android.media.AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT
                UsbLog.log("android bit-perfect: set=$ok active=$on for ${format.sampleRate} Hz enc=$wanted")
                if (on) bitPerfectDevice = dev
                on
            }
        } catch (e: Throwable) {
            UsbLog.log("android bit-perfect failed: ${e.javaClass.simpleName}: ${e.message}")
            false
        }
    }

    private fun isUsbPresentForBitPerfect() = usbOutputDevice() != null

    private fun khz(hz: Int) = if (hz % 1000 == 0) "${hz / 1000} kHz" else "${"%.1f".format(hz / 1000.0)} kHz"
    private fun dacName() = AudioPathMonitor.info.value.usbDac?.name ?: "your DAC"

    private fun usbCandidate(format: Format): Boolean {
        if (!isEnabled()) return why("setting is off")
        if (format.sampleMimeType != MimeTypes.AUDIO_RAW) return why("format not PCM (${format.sampleMimeType})")
        if (format.channelCount != 2) return why("${format.channelCount} channels",
            "Exclusive mode needs stereo audio (this track has ${format.channelCount} channels). Playing through Android.")
        when (format.pcmEncoding) {
            C.ENCODING_PCM_16BIT, C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> {}
            else -> return why("unsupported PCM encoding ${format.pcmEncoding}",
                "This audio format can't be sent in exclusive mode. Playing through Android.")
        }
        val caps = UsbAudioOutput.capabilities(context)
        if (caps != null && !caps.usable) {
            val msg = if (caps.uacVersion == 2)
                "${dacName()} uses USB Audio Class 2, which exclusive mode doesn't support yet. Playing through Android."
            else "${dacName()} has no stereo 16- or 24-bit mode that exclusive mode can use. Playing through Android."
            return why("DAC not usable: UAC${caps.uacVersion}, no stereo 16/24-bit alt", msg)
        }
        if (caps == null) {
            val now = android.os.SystemClock.elapsedRealtime()
            // Only ask when a DAC is actually attached; a request with no device does nothing but use up the wait.
            val dacAttached = UsbDacProbe.dacAccess(context) != UsbDacProbe.DacAccess.NO_DEVICE
            if (dacAttached && now - lastPermissionRequest > 30_000) {
                lastPermissionRequest = now
                UsbLog.log("requesting USB permission for the DAC")
                UsbDacProbe.requestPermissionOnly(context)
            }
            return why("no DAC / no USB permission / not UAC1 — accept the USB prompt, then start the next track",
                "Allow USB access so the app can send audio straight to the DAC.")
        }
        val rate24 = format.sampleRate in caps.rates24
        val rate16 = format.sampleRate in caps.rates16
        if (!rate24 && !rate16) return why("rate ${format.sampleRate} not in ${caps.allRates}",
            "${khz(format.sampleRate)} isn't supported by ${dacName()} (it supports ${caps.allRates.sorted().joinToString(", ") { khz(it) }}). Playing through Android, which may resample it.")
        if (!rate24 && format.pcmEncoding != C.ENCODING_PCM_16BIT) return why("DAC takes ${khz(format.sampleRate)} only as 16-bit, source is deeper",
            "${dacName()} accepts ${khz(format.sampleRate)} only as 16-bit, and this record is higher resolution. Playing through Android.")
        pendingWireBits = if (rate24) 24 else 16
        lastReason = null
        lastHuman = null
        return true
    }

    override fun supportsFormat(format: Format) =
        if (usbCandidate(format)) true else super.supportsFormat(format)

    override fun getFormatSupport(format: Format): Int =
        if (usbCandidate(format)) AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY else super.getFormatSupport(format)

    @Throws(AudioSink.ConfigurationException::class)
    override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
        UsbLog.log("sink.configure: rate=${inputFormat.sampleRate} enc=${AudioPathMonitor.encodingName(inputFormat.pcmEncoding)} ch=${inputFormat.channelCount}")
        if (usbCandidate(inputFormat)) {
            val same = out.isStreaming && out.openRate == inputFormat.sampleRate && out.openBitDepth == pendingWireBits
            wireBits = pendingWireBits
            if (!same) {
                closeUsb()
                super.reset()   // release the normal AudioTrack so it doesn't hold the device
                val err = out.open(context, inputFormat.sampleRate, wireBits, 2, startPaused = !playing)
                if (err != null) {
                    Timber.tag("[UsbDac]").w("Exclusive open failed (%s) — falling back to normal output", err)
                    lastHuman = "Couldn't start exclusive output on ${dacName()} ($err). Playing through Android."
                    publish(null, err)
                    AudioPathMonitor.update { it.copy(fallbackReason = lastHuman) }
                    usbActive = false
                    super.configure(inputFormat, specifiedBufferSize, outputChannels)
                    syncNormalPlayState()
                    return
                }
            }
            val continuing = same && usbActive && out.isStreaming
            usbActive = true
            clearAndroidBitPerfect()
            UsbLog.log(if (continuing) "sink: EXCLUSIVE continues (gapless, same format)" else "sink: EXCLUSIVE active")
            inEncoding = inputFormat.pcmEncoding
            rate = inputFormat.sampleRate
            if (continuing) {
                // Next track in the same format: keep what is already queued so the end of the previous
                // track plays out, and just restart the position timeline at the next buffer.
                needsTimeline = true
                inputEnded = false
            } else resetStreamState()
            publish(inputFormat, null)
            AudioPathMonitor.update { it.copy(fallbackReason = null) }
        } else {
            UsbLog.log("sink: using normal Android output")
            val wasUsb = usbActive || out.isStreaming
            if (wasUsb) { closeUsb(); publish(null, null) }
            usbActive = false
            val bitPerfect = requestAndroidBitPerfect(inputFormat)
            AudioPathMonitor.update { it.copy(androidBitPerfect = bitPerfect) }
            super.configure(inputFormat, specifiedBufferSize, outputChannels)
            if (wasUsb) syncNormalPlayState()
            val reason = if (isEnabled()) lastHuman else null
            AudioPathMonitor.update { it.copy(fallbackReason = reason) }
        }
    }

    /**
     * While exclusive mode is active, play()/pause() only reach the USB stream. When we switch to
     * the normal output it must be told the current state, or its AudioTrack is never started
     * and playback sits at 0:00 until the player happens to call play() again.
     */
    private fun syncNormalPlayState() {
        if (playing) super.play() else super.pause()
        UsbLog.log("normal output: playing=$playing")
    }

    private fun publish(format: Format?, error: String?) {
        AudioPathMonitor.update {
            it.copy(
                exclusiveUsb = format != null,
                wireBits = wireBits,
                exclusiveInfo = when {
                    format != null -> "${format.sampleRate / 1000.0} kHz, $wireBits-bit wire, input ${AudioPathMonitor.encodingName(format.pcmEncoding)}"
                    error != null -> "fallback: $error"
                    else -> null
                },
                trackSampleRate = if (format != null) 0 else it.trackSampleRate,
            )
        }
    }

    private fun resetStreamState() {
        exitLogged = false; lastErrno = 0; lastUnderruns = 0
        streamStartedAt = SystemClock.elapsedRealtime()
        queue.clear(); headOffset = 0; queuedBytes = 0
        queuedFramesTotal = out.flush(); playedBase = queuedFramesTotal
        startMediaTimeUs = C.TIME_UNSET; needsTimeline = true; inputEnded = false
    }

    private fun closeUsb() {
        if (out.isStreaming) out.close()
        usbActive = false
        queue.clear(); headOffset = 0; queuedBytes = 0
    }

    override fun play() { playing = true; if (usbActive) out.setPaused(false) else super.play() }
    override fun pause() { playing = false; if (usbActive) out.setPaused(true) else super.pause() }

    override fun handleDiscontinuity() { if (usbActive) needsTimeline = true else super.handleDiscontinuity() }

    @Throws(AudioSink.InitializationException::class, AudioSink.WriteException::class)
    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        if (!usbActive) return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        pump()
        // Back-pressure: keep at most ~250 ms of converted audio waiting.
        if (queuedBytes > rate * frameBytes.toLong() / 4) return false
        if (needsTimeline) {
            startMediaTimeUs = presentationTimeUs
            playedBase = queuedFramesTotal
            needsTimeline = false
        }
        updateGain()
        val wire = convert(buffer)
        if (wire.isNotEmpty()) {
            queue.addLast(wire); queuedBytes += wire.size
            queuedFramesTotal += wire.size / frameBytes
        }
        pump()
        return true
    }

    /** Push queued wire bytes into the native ring without blocking. */
    private var lastHealthCheck = 0L
    private var lastErrno = 0L
    private var lastUnderruns = 0L
    private var exitLogged = false
    private var streamStartedAt = 0L

    private fun checkHealth() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastHealthCheck < 500) return
        lastHealthCheck = now
        val st = out.stats()
        if (st[2] != lastErrno) { lastErrno = st[2]; UsbLog.log("native errno=${st[2]}") }
        if (st[0] != lastUnderruns) {
            UsbLog.log("underruns now ${st[0]}")
            lastUnderruns = st[0]
            // Refill gaps right after a start or seek are expected; later ones are real glitches.
            if (now - streamStartedAt > 2000) AudioPathMonitor.update { it.copy(lastGlitchAtMs = now) }
        }
        if (st[6] == 1L && !exitLogged) {
            exitLogged = true
            UsbLog.log("native worker STOPPED (errno ${st[2]})")
            logDeviceState()
            if (usbActive) recoverStream()
        }
    }

    private var lastRecovery = 0L

    /** The native streamer died while we were active: reopen it (rate-limited) instead of staying silent. */
    private fun recoverStream() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastRecovery < 2000) return
        lastRecovery = now
        UsbLog.log("recovering stream…")
        AudioPathMonitor.update { it.copy(reconnecting = true) }
        val r = rate
        closeUsb()
        val err = out.open(context, r, wireBits, 2, startPaused = !playing)
        if (err == null) {
            usbActive = true
            resetStreamState()
            UsbLog.log("recovered")
            AudioPathMonitor.update { it.copy(reconnecting = false) }
        } else {
            UsbLog.log("recovery failed: $err")
            publish(null, "stream lost: $err")
            AudioPathMonitor.update {
                it.copy(reconnecting = false, fallbackReason = "The USB stream to ${dacName()} was lost ($err).")
            }
        }
    }

    /** After a stream failure: is the DAC still there, same device node, still permitted? */
    private fun logDeviceState() {
        val usb = context.getSystemService(Context.USB_SERVICE) as android.hardware.usb.UsbManager
        val devs = usb.deviceList.values.toList()
        UsbLog.log("opened as ${out.openDeviceName} (id ${out.openDeviceId}); now present: " +
            if (devs.isEmpty()) "NO USB devices" else devs.joinToString { "${it.deviceName} (id ${it.deviceId}, perm=${usb.hasPermission(it)})" })
    }

    private fun pump() {
        checkHealth()
        while (queue.isNotEmpty()) {
            val head = queue.first()
            val n = out.writeNonBlocking(head, headOffset, head.size - headOffset)
            if (n <= 0) return
            headOffset += n; queuedBytes -= n
            if (headOffset >= head.size) { queue.removeFirst(); headOffset = 0 }
            else return
        }
    }

    /** Converts one decoder buffer to packed little-endian 24-bit stereo. Consumes the buffer. */
    private fun convert(src: ByteBuffer): ByteArray {
        val b = src.order(ByteOrder.LITTLE_ENDIAN)
        val bytesPerSample = when (inEncoding) {
            C.ENCODING_PCM_16BIT -> 2
            C.ENCODING_PCM_24BIT -> 3
            else -> 4
        }
        val samples = b.remaining() / bytesPerSample
        if (wireBits == 16) {
            // A 16-bit source on a 16-bit wire: the samples go through untouched (bit-perfect).
            val out16 = ByteArray(samples * 2)
            b.get(out16, 0, samples * 2)
            b.position(b.limit())
            if (gain != 1.0) applyGain16(out16)
            return out16
        }
        val dst = ByteArray(samples * 3)
        var o = 0
        when (inEncoding) {
            C.ENCODING_PCM_24BIT -> { b.get(dst, 0, samples * 3); o = samples * 3 }
            C.ENCODING_PCM_16BIT -> repeat(samples) {
                val v = b.short.toInt() shl 8
                dst[o++] = v.toByte(); dst[o++] = (v shr 8).toByte(); dst[o++] = (v shr 16).toByte()
            }
            C.ENCODING_PCM_32BIT -> repeat(samples) {
                val v = b.int shr 8
                dst[o++] = v.toByte(); dst[o++] = (v shr 8).toByte(); dst[o++] = (v shr 16).toByte()
            }
            else -> repeat(samples) {   // float, nominal range [-1, 1)
                val f = b.float
                var v = Math.round(f * 8388608.0f)
                if (v > 8388607) v = 8388607 else if (v < -8388608) v = -8388608
                dst[o++] = v.toByte(); dst[o++] = (v shr 8).toByte(); dst[o++] = (v shr 16).toByte()
            }
        }
        b.position(b.limit())
        if (gain != 1.0) applyGain(dst)
        return dst
    }

    /** Scales packed 16-bit LE samples in place. */
    private fun applyGain16(buf: ByteArray) {
        val g = gain
        var i = 0
        while (i + 1 < buf.size) {
            val v = (buf[i].toInt() and 0xFF) or (buf[i + 1].toInt() shl 8)
            val r = Math.round(v * g).toInt().coerceIn(-32768, 32767)
            buf[i] = r.toByte(); buf[i + 1] = (r shr 8).toByte()
            i += 2
        }
    }

    /** Scales packed 24-bit LE samples in place. */
    private fun applyGain(buf: ByteArray) {
        val g = gain
        var i = 0
        while (i + 2 < buf.size) {
            val v = (buf[i].toInt() and 0xFF) or ((buf[i + 1].toInt() and 0xFF) shl 8) or (buf[i + 2].toInt() shl 16)
            val r = Math.round(v * g).toInt()
            buf[i] = r.toByte(); buf[i + 1] = (r shr 8).toByte(); buf[i + 2] = (r shr 16).toByte()
            i += 3
        }
    }

    @Throws(AudioSink.WriteException::class)
    override fun playToEndOfStream() {
        if (!usbActive) { super.playToEndOfStream(); return }
        pump()
        if (queue.isEmpty() && !inputEnded) { inputEnded = true; out.setDraining() }
    }

    override fun isEnded(): Boolean {
        if (!usbActive) return super.isEnded()
        pump()
        val st = out.stats()
        return inputEnded && queue.isEmpty() && st[5] == 0L && st[4] >= st[3]
    }

    override fun hasPendingData(): Boolean {
        if (!usbActive) return super.hasPendingData()
        pump()
        val st = out.stats()
        return queue.isNotEmpty() || st[5] > 0 || st[4] < st[3]
    }

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        if (!usbActive) return super.getCurrentPositionUs(sourceEnded)
        pump()
        if (startMediaTimeUs == C.TIME_UNSET) return AudioSink.CURRENT_POSITION_NOT_SET
        val played = out.stats()[4] - playedBase
        return startMediaTimeUs + (played.coerceAtLeast(0) * 1_000_000L / rate)
    }

    override fun flush() {
        UsbLog.log("sink.flush (usbActive=$usbActive)")
        if (usbActive) resetStreamState() else super.flush()
    }

    override fun reset() {
        UsbLog.log("sink.reset (usbActive=$usbActive streaming=${out.isStreaming})")
        if (usbActive || out.isStreaming) { closeUsb(); publish(null, null) }
        super.reset()
    }

    override fun release() {
        UsbLog.log("sink.release")
        clearAndroidBitPerfect()
        closeUsb()
        super.release()
    }

    // Exclusive mode ignores software volume and playback speed: the stream is bit-exact.
    override fun setVolume(volume: Float) { playerVolume = volume; gainCheckedAt = 0; super.setVolume(volume) }
    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) { super.setPlaybackParameters(playbackParameters) }
}
