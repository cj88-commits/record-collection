package com.recordcollection.app.usb

import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import timber.log.Timber

/** What a USB DAC can take over the exclusive path: stereo PCM rates by wire depth (UAC1 only). */
data class DacCaps(val uacVersion: Int, val rates16: Set<Int>, val rates24: Set<Int>) {
    val usable: Boolean get() = rates16.isNotEmpty() || rates24.isNotEmpty()
    val allRates: Set<Int> get() = rates16 + rates24
}

/** Native helpers that don't depend on an open stream. */
object UsbNative {
    init { System.loadLibrary("usbaudio") }
    external fun nativeReattach(fd: Int, ifno: Int): Int
    external fun nativeRelease(fd: Int, ifno: Int): Int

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
        if (parsed == null || parsed.uacVersion != 1) { c.close(); return "only UAC1 DACs supported so far" }
        val bytes = bitDepth / 8
        val alt = parsed.alts.firstOrNull {
            it.channels == channels && it.subslotBytes == bytes && it.bitResolution == bitDepth &&
                (it.rates.isEmpty() || rate in it.rates)
        } ?: run { c.close(); return "DAC has no ${bitDepth}-bit/${rate} Hz/${channels}ch format" }

        val intf = findInterface(device, alt.interfaceNumber, alt.altSetting)
        val zero = findInterface(device, alt.interfaceNumber, 0)
        if (intf == null) { c.close(); return "interface not found" }
        if (!c.claimInterface(intf, true)) { c.close(); return "claimInterface failed" }
        if (!c.setInterface(intf)) { UsbNative.releaseAndRestore(c, listOf(intf)); c.close(); return "setInterface failed" }
        setSampleRate(c, alt.endpointAddress, rate)
        // Also take the control interface so snd-usb-audio is fully detached (and can be cleanly
        // re-probed from interface 0 when we hand the DAC back).
        val ctrlIf = findInterface(device, parsed.controlInterface, 0)
        val claimedCtrl = ctrlIf != null && c.claimInterface(ctrlIf, true)
        UsbLog.log("claim control interface ${parsed.controlInterface}: $claimedCtrl")
        val claimed = listOfNotNull(intf, if (claimedCtrl) ctrlIf else null)
        if (!nativeOpen(c.fileDescriptor, alt.endpointAddress, rate, channels * bytes, startPaused)) {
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

    private fun findInterface(d: UsbDevice, id: Int, alt: Int): UsbInterface? =
        (0 until d.interfaceCount).map { d.getInterface(it) }.firstOrNull { it.id == id && it.alternateSetting == alt }

    private external fun nativeOpen(fd: Int, ep: Int, rate: Int, frameBytes: Int, paused: Boolean): Boolean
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
                    DacCaps(
                        uacVersion = d.uacVersion,
                        rates16 = if (d.uacVersion == 1) rates(16) else emptySet(),
                        rates24 = if (d.uacVersion == 1) rates(24) else emptySet(),
                    )
                }
            } finally { c.close() }
            cachedFor = key; cachedCaps = caps
            return caps
        }

        /** Sample rates the DAC accepts as 24-bit stereo, or empty. */
        fun supportedRates24(context: Context): Set<Int> = capabilities(context)?.rates24 ?: emptySet()
    }
}
