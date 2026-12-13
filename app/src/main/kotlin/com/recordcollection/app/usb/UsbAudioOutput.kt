package com.recordcollection.app.usb

import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import timber.log.Timber

/** What a USB DAC can take over the exclusive path: stereo PCM rates by wire depth. */
data class DacCaps(val uacVersion: Int, val rates16: Set<Int>, val rates24: Set<Int>) {
    val usable: Boolean get() = rates16.isNotEmpty() || rates24.isNotEmpty()
    val allRates: Set<Int> get() = rates16 + rates24
}

/** Native helpers that don't depend on an open stream. */
object UsbNative {
    init { System.loadLibrary("usbaudio") }
    external fun nativeReattach(fd: Int, ifno: Int): Int
    external fun nativeRelease(fd: Int, ifno: Int): Int
    /** USB bus speed: 1 low, 2 full, 3 high, 5 super, 0 unknown. */
    external fun nativeSpeed(fd: Int): Int

    /**
     * Hands the interface back to Android's kernel audio driver after [UsbDeviceConnection.releaseInterface].
     * Falls back to a device reset if the reconnect ioctl fails.
     */
    fun giveBackToAndroid(conn: UsbDeviceConnection, ifno: Int) {
        val rc = nativeReattach(conn.fileDescriptor, ifno)
        // 16 = EBUSY: a driver is already attached to that interface — fine.
        UsbLog.log("kernel driver reattach (if $ifno) rc=$rc" + if (rc == 16) " (already attached)" else "")
    }

    /**
     * Releases every interface we claimed, then reattaches snd-usb-audio. Order matters (this is
     * what working open-source USB-audio players do): release all first, then reconnect the
     * control interface (lowest number — snd-usb-audio probes the sound card from it) before the
     * streaming interface, with short pauses so the kernel can finish each step.
     */
    fun releaseAndRestore(conn: UsbDeviceConnection, claimed: List<UsbInterface>) {
        for (i in claimed) {
            UsbLog.log("usbfs release (if ${i.id}) rc=${nativeRelease(conn.fileDescriptor, i.id)}")
            Thread.sleep(15)
        }
        for (id in claimed.map { it.id }.distinct().sorted()) {
            giveBackToAndroid(conn, id)
            Thread.sleep(15)
        }
    }
}

/**
 * Exclusive isochronous PCM output to a USB Audio Class 1 DAC. Bypasses Android's mixer.
 * Call [open], then [write] PCM in the wire format (little-endian, interleaved, [bitDepth]/8
 * bytes per sample), then [close]. Stage 2: UAC1 only.
 */
class UsbAudioOutput {
    private var conn: UsbDeviceConnection? = null
    private var iface: UsbInterface? = null
    private var ctrl: UsbInterface? = null
    var openDeviceName: String? = null; private set
    var openDeviceId = -1; private set
    private var altZero: UsbInterface? = null
    private var isOpen = false

    /** Returns null on success, or an error message. */
    fun open(context: Context, rate: Int, bitDepth: Int, channels: Int = 2, startPaused: Boolean = false): String? {
        val r = openInternal(context, rate, bitDepth, channels, startPaused)
        UsbLog.log(if (r == null) "open OK: $rate Hz ${bitDepth}-bit ${channels}ch" else "open FAILED: $r")
        return r
    }

    private fun openInternal(context: Context, rate: Int, bitDepth: Int, channels: Int, startPaused: Boolean): String? {
        if (isOpen) return "already open"
        if (streamInUse) return "another exclusive stream is already open (the player holds it — turn off the setting or fully stop playback first)"
        val usb = context.getSystemService(Context.USB_SERVICE) as UsbManager
        val device = usb.deviceList.values.firstOrNull { d ->
            (0 until d.interfaceCount).any { d.getInterface(it).interfaceClass == UsbConstants.USB_CLASS_AUDIO }
        } ?: return "no USB audio device"
        if (!usb.hasPermission(device)) return "no USB permission (run the probe first)"
        val c = usb.openDevice(device) ?: return "openDevice failed"
        val parsed = UsbAudioDescriptors.parse(c.rawDescriptors)
        if (parsed == null) { c.close(); return "no usable audio streaming mode on this DAC" }
        val bytes = bitDepth / 8
        val alt = if (parsed.uacVersion == 1) {
            parsed.alts.firstOrNull {
                it.channels == channels && it.subslotBytes == bytes && it.bitResolution == bitDepth &&
                    (it.rates.isEmpty() || rate in it.rates)
            }
        } else {
            // UAC2: the rate belongs to the clock, not the format. Take the narrowest slot that holds the
            // sample (24-bit audio in a 32-bit slot is carried exactly, in the top bytes).
            parsed.alts.filter { it.channels == channels && it.bitResolution >= bitDepth && it.subslotBytes >= bytes }
                .minWithOrNull(compareBy({ it.subslotBytes }, { it.bitResolution }))
        } ?: run { c.close(); return "DAC has no ${bitDepth}-bit/${rate} Hz/${channels}ch format" }
        val wireSample = alt.subslotBytes

        val intf = findInterface(device, alt.interfaceNumber, alt.altSetting)
        val zero = findInterface(device, alt.interfaceNumber, 0)
        if (intf == null) { c.close(); return "interface not found" }
        val ctrlIf = findInterface(device, parsed.controlInterface, 0)
        var claimedCtrl = false
        if (parsed.uacVersion == 2) {
            // The clock is set through the control interface, so take it first.
            claimedCtrl = ctrlIf != null && c.claimInterface(ctrlIf, true)
            UsbLog.log("claim control interface ${parsed.controlInterface}: $claimedCtrl")
            if (!claimedCtrl) { c.close(); return "could not take the DAC's control interface" }
        }
        if (!c.claimInterface(intf, true)) {
            UsbNative.releaseAndRestore(c, listOfNotNull(if (claimedCtrl) ctrlIf else null)); c.close(); return "claimInterface failed"
        }
        val claimedEarly = listOfNotNull(intf, if (claimedCtrl) ctrlIf else null)
        if (!c.setInterface(intf)) { UsbNative.releaseAndRestore(c, claimedEarly); c.close(); return "setInterface failed" }
        if (parsed.uacVersion == 2) {
            val clock = parsed.clockSourceId
            if (clock == null) { UsbNative.releaseAndRestore(c, claimedEarly); c.close(); return "DAC reports no clock source" }
            val got = setSampleRateUac2(c, parsed.controlInterface, clock, rate)
            if (got != rate) {
                c.setInterface(zero ?: intf); UsbNative.releaseAndRestore(c, claimedEarly); c.close()
                return "DAC would not switch its clock to $rate Hz (reports $got Hz)"
            }
            Thread.sleep(30)   // let the DAC lock its clock before data flows
        } else {
            setSampleRate(c, alt.endpointAddress, rate)
            // Also take the control interface so snd-usb-audio is fully detached (and can be cleanly
            // re-probed from interface 0 when we hand the DAC back).
            claimedCtrl = ctrlIf != null && c.claimInterface(ctrlIf, true)
            UsbLog.log("claim control interface ${parsed.controlInterface}: $claimedCtrl")
        }
        val claimed = listOfNotNull(intf, if (claimedCtrl) ctrlIf else null)

        // Packet timing: UAC1 is full speed (1 packet per ms). UAC2 DACs run high speed, where one
        // data packet covers 2^(bInterval-1) microframes of 125 �s.
        val speed = UsbNative.nativeSpeed(c.fileDescriptor)
        val highSpeed = speed >= 3
        val unitsPerSec = if (highSpeed) 8000 else 1000
        val packetsPerSec = unitsPerSec shr (alt.interval - 1).coerceIn(0, 7)
        val fbEp = alt.feedbackEndpoint ?: 0
        UsbLog.log("stream: uac${parsed.uacVersion} speed=$speed ${packetsPerSec} pkt/s alt=${alt.altSetting} " +
            "${alt.bitResolution}-bit in ${alt.subslotBytes}B slots ${alt.syncType} maxPkt=${alt.maxPacketBytes} " +
            (if (fbEp != 0) "feedback ep 0x${"%02x".format(fbEp)} max ${alt.feedbackMaxPacket} interval ${alt.feedbackInterval}" else "no feedback ep"))
        if (!nativeOpen(c.fileDescriptor, alt.endpointAddress, rate, channels, bytes, wireSample, startPaused,
                packetsPerSec, alt.maxPacketBytes, fbEp, alt.feedbackMaxPacket, unitsPerSec)) {
            c.setInterface(zero ?: intf); UsbNative.releaseAndRestore(c, claimed); c.close()
            return "native open failed"
        }
        ctrl = if (claimedCtrl) ctrlIf else null
        openDeviceName = device.deviceName; openDeviceId = device.deviceId
        conn = c; iface = intf; altZero = zero; isOpen = true; streamInUse = true; openRate = rate; openBitDepth = bitDepth
        Timber.tag("[UsbDac]").i("Exclusive output open: %d Hz %d-bit %dch ep 0x%02x", rate, bitDepth, channels, alt.endpointAddress)
        return null
    }

    /** Blocking write; returns bytes written or -1. */
    fun write(data: ByteArray, offset: Int = 0, length: Int = data.size): Int =
        if (isOpen) nativeWrite(data, offset, length, true) else -1

    /** Non-blocking write; returns how many bytes fit in the ring (possibly 0). */
    fun writeNonBlocking(data: ByteArray, offset: Int, length: Int): Int =
        if (isOpen) nativeWrite(data, offset, length, false) else 0

    fun setPaused(paused: Boolean) { if (isOpen) nativeSetPaused(paused) }

    /** Marks end of stream (trailing silence no longer counts as underrun). */
    fun setDraining() { if (isOpen) nativeSetDraining() }

    /** Discards buffered audio. Returns total frames consumed so far (new played baseline). */
    fun flush(): Long = if (isOpen) nativeFlush() else 0L

    /** Plays out everything written so far. */
    fun drain() { if (isOpen) nativeDrain() }

    /** underruns, packetsSent, lastErrno, framesConsumed, framesPlayed, ringFillFrames, workerExited */
    fun stats(): LongArray = if (isOpen) nativeStats() else LongArray(7)

    val isStreaming get() = isOpen
    var openRate = 0; private set
    var openBitDepth = 0; private set

    fun close() {
        if (!isOpen) return
        isOpen = false
        streamInUse = false
        nativeClose()
        val c = conn
        if (c != null) {
            altZero?.let { c.setInterface(it) }      // back to alt 0 (no streaming)
            UsbNative.releaseAndRestore(c, listOfNotNull(iface, ctrl))
            c.close()
        }
        conn = null; iface = null; ctrl = null; altZero = null
    }

    /** UAC1 SET_CUR(SAMPLING_FREQ_CONTROL) on the streaming endpoint. */
    private fun setSampleRate(c: UsbDeviceConnection, endpoint: Int, rate: Int) {
        val buf = byteArrayOf(rate.toByte(), (rate shr 8).toByte(), (rate shr 16).toByte())
        val r = c.controlTransfer(0x22, 0x01, 0x0100, endpoint, buf, 3, 1000)
        Timber.tag("[UsbDac]").d("SET_CUR sample rate %d -> %d", rate, r)
    }

    /** UAC2 SET_CUR(CS_SAM_FREQ_CONTROL) on the clock source, then GET_CUR to confirm. Returns the rate the clock reports. */
    private fun setSampleRateUac2(c: UsbDeviceConnection, acIface: Int, clockId: Int, rate: Int): Int {
        val index = (clockId shl 8) or acIface
        val buf = byteArrayOf(rate.toByte(), (rate shr 8).toByte(), (rate shr 16).toByte(), (rate shr 24).toByte())
        val r = c.controlTransfer(0x21, 0x01, 0x0100, index, buf, 4, 1000)
        val back = ByteArray(4)
        val g = c.controlTransfer(0xA1, 0x01, 0x0100, index, back, 4, 1000)
        val now = if (g >= 4) (back[0].toInt() and 0xFF) or ((back[1].toInt() and 0xFF) shl 8) or
            ((back[2].toInt() and 0xFF) shl 16) or ((back[3].toInt() and 0xFF) shl 24) else -1
        UsbLog.log("UAC2 clock $clockId: SET_CUR $rate -> $r, GET_CUR -> $g ($now Hz)")
        return now
    }

    private fun findInterface(d: UsbDevice, id: Int, alt: Int): UsbInterface? =
        (0 until d.interfaceCount).map { d.getInterface(it) }.firstOrNull { it.id == id && it.alternateSetting == alt }

    private external fun nativeOpen(fd: Int, ep: Int, rate: Int, channels: Int, inSample: Int, outSample: Int, paused: Boolean,
        packetsPerSec: Int, maxPacket: Int, fbEp: Int, fbPktBytes: Int, unitsPerSec: Int): Boolean
    private external fun nativeWrite(data: ByteArray, off: Int, len: Int, block: Boolean): Int
    private external fun nativeSetPaused(paused: Boolean)
    private external fun nativeSetDraining()
    private external fun nativeFlush(): Long
    private external fun nativeDrain()
    private external fun nativeStats(): LongArray
    private external fun nativeClose()

    companion object {
        init { System.loadLibrary("usbaudio") }

        @Volatile private var streamInUse = false
        /** True while any exclusive stream (the player's or a test) holds the DAC. */
        val inUse: Boolean get() = streamInUse
        private var cachedFor: String? = null
        private var cachedCaps: DacCaps? = null

        /**
         * What the connected USB DAC offers, read from its descriptors, or null if there is no audio
         * device or no USB permission yet. Cached per device (opening it to read descriptors is not free).
         */
        @Synchronized
        fun capabilities(context: Context): DacCaps? {
            val usb = context.getSystemService(Context.USB_SERVICE) as UsbManager
            val device = usb.deviceList.values.firstOrNull { d ->
                (0 until d.interfaceCount).any { d.getInterface(it).interfaceClass == UsbConstants.USB_CLASS_AUDIO }
            } ?: run { cachedFor = null; cachedCaps = null; return null }
            if (!usb.hasPermission(device)) return null
            // Never open a second connection to the DAC while a stream is running.
            if (streamInUse && cachedFor != null) return cachedCaps
            val key = "${device.deviceName}:${device.vendorId}:${device.productId}"
            if (key == cachedFor) return cachedCaps
            val c = usb.openDevice(device) ?: return null
            val caps = try {
                UsbAudioDescriptors.parse(c.rawDescriptors)?.let { d ->
                    fun rates(bits: Int) = d.alts.filter { it.channels == 2 && it.bitResolution == bits && it.subslotBytes == bits / 8 }
                        .flatMap { it.rates }.toSet()
                    if (d.uacVersion == 1) {
                        DacCaps(1, rates(16), rates(24))
                    } else {
                        // UAC2 rates are a property of the clock. Android has already read them from it.
                        val rates = uac2Rates(context)
                        val stereo = d.alts.filter { it.channels == 2 }
                        UsbLog.log("UAC2 DAC: " + stereo.joinToString { "alt${it.altSetting} ${it.bitResolution}b/${it.subslotBytes}B ${it.syncType} fb=${it.feedbackEndpoint}" } +
                            " rates=$rates clock=${d.clockSourceId}")
                        DacCaps(
                            2,
                            if (stereo.any { it.bitResolution >= 16 }) rates else emptySet(),
                            if (stereo.any { it.bitResolution >= 24 }) rates else emptySet(),
                        )
                    }
                }
            } finally { c.close() }
            cachedFor = key; cachedCaps = caps
            return caps
        }

        /** Sample rates Android reports for the connected USB DAC. */
        private fun uac2Rates(context: Context): Set<Int> {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
            val dev = am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS).firstOrNull {
                it.type == android.media.AudioDeviceInfo.TYPE_USB_DEVICE || it.type == android.media.AudioDeviceInfo.TYPE_USB_HEADSET
            }
            val r = dev?.sampleRates?.toSet().orEmpty()
            return if (r.isNotEmpty()) r else setOf(44100, 48000, 88200, 96000, 176400, 192000)
        }

        /** Sample rates the DAC accepts as 24-bit stereo, or empty. */
        fun supportedRates24(context: Context): Set<Int> = capabilities(context)?.rates24 ?: emptySet()
    }
}
