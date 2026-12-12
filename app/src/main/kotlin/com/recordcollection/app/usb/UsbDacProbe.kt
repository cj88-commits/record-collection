package com.recordcollection.app.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import timber.log.Timber

/**
 * Stage-1 spike for the exclusive USB audio driver: finds the DAC, asks for USB permission,
 * parses its audio descriptors, queries UAC2 sample rates, and tests whether the app can
 * claim the streaming interface and switch alt settings. Produces a text report.
 */
object UsbDacProbe {
    private const val ACTION = "com.recordcollection.app.USB_PERMISSION"

    private val _report = MutableStateFlow<String?>(null)
    val report: StateFlow<String?> = _report.asStateFlow()

    enum class DacAccess { NO_DEVICE, NEEDS_ACCESS, GRANTED }

    /** Cheap check (no device I/O): is a USB audio device attached, and may we use it? */
    fun dacAccess(context: Context): DacAccess {
        val usb = context.applicationContext.getSystemService(Context.USB_SERVICE) as UsbManager
        val device = usb.deviceList.values.firstOrNull { d ->
            (0 until d.interfaceCount).any { d.getInterface(it).interfaceClass == UsbConstants.USB_CLASS_AUDIO }
        } ?: return DacAccess.NO_DEVICE
        return if (usb.hasPermission(device)) DacAccess.GRANTED else DacAccess.NEEDS_ACCESS
    }

    /** Asks for USB permission to the DAC if it doesn't have it yet (no probing). */
    fun requestPermissionOnly(context: Context) {
        val app = context.applicationContext
        val usb = app.getSystemService(Context.USB_SERVICE) as UsbManager
        val device = usb.deviceList.values.firstOrNull { d ->
            (0 until d.interfaceCount).any { d.getInterface(it).interfaceClass == UsbConstants.USB_CLASS_AUDIO }
        } ?: return
        if (usb.hasPermission(device)) return
        val pi = PendingIntent.getBroadcast(
            app, 0, Intent(ACTION).setPackage(app.packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )
        usb.requestPermission(device, pi)
    }

    private const val BUSY = "Exclusive playback is using the DAC. Stop playback (or turn the exclusive setting off) before probing — probing would cut the player's stream."

    fun run(context: Context) {
        if (UsbAudioOutput.inUse) { _report.value = BUSY; UsbLog.log("probe refused: stream active"); return }
        val app = context.applicationContext
        val usb = app.getSystemService(Context.USB_SERVICE) as UsbManager
        val device = usb.deviceList.values.firstOrNull { d ->
            (0 until d.interfaceCount).any { d.getInterface(it).interfaceClass == UsbConstants.USB_CLASS_AUDIO }
        }
        if (device == null) {
            _report.value = "No USB audio device found on the USB host bus."
            return
        }
        if (usb.hasPermission(device)) {
            _report.value = probe(usb, device)
            return
        }
        _report.value = "Requesting USB permission for ${device.productName ?: device.deviceName}…"
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                app.unregisterReceiver(this)
                _report.value = if (usb.hasPermission(device)) probe(usb, device)
                else "USB permission denied."
            }
        }
        val filter = IntentFilter(ACTION)
        if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else app.registerReceiver(receiver, filter)
        // Must be mutable: the system adds EXTRA_PERMISSION_GRANTED to the intent.
        val pi = PendingIntent.getBroadcast(
            app, 0, Intent(ACTION).setPackage(app.packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )
        usb.requestPermission(device, pi)
    }

    /**
     * Stage 2 test: plays a quiet 440 Hz sine for 3 s straight to the DAC (24-bit, 44.1 kHz)
     * through the exclusive isochronous path. Run on a background thread.
     */
    fun playTestTone(context: Context) {
        if (UsbAudioOutput.inUse) { _report.value = BUSY; UsbLog.log("test tone refused: stream active"); return }
        UsbLog.log("test tone requested")
        _report.value = "Starting test tone…"
        Thread {
            val out = UsbAudioOutput()
            val sb = StringBuilder()
            try {
                val rate = 44100
                val err = out.open(context.applicationContext, rate, 24)
                if (err != null) { _report.value = "Test tone failed: $err"; return@Thread }
                sb.appendLine("Exclusive stream open: $rate Hz, 24-bit, 2ch. Playing 440 Hz at -20 dBFS for 3 s…")
                _report.value = sb.toString()
                val seconds = 3
                val amp = 0.1 * 8388607.0                    // -20 dBFS
                val chunkFrames = 4410
                val buf = ByteArray(chunkFrames * 6)
                var n = 0L
                while (n < rate.toLong() * seconds) {
                    var o = 0
                    for (i in 0 until chunkFrames) {
                        val v = (Math.sin(2.0 * Math.PI * 440.0 * (n + i) / rate) * amp).toInt()
                        repeat(2) {                           // L and R, 24-bit LE
                            buf[o++] = v.toByte(); buf[o++] = (v shr 8).toByte(); buf[o++] = (v shr 16).toByte()
                        }
                    }
                    if (out.write(buf) < 0) break
                    n += chunkFrames
                }
                out.drain()
                val st = out.stats()
                UsbLog.log("test tone finished underruns=${st[0]} errno=${st[2]}")
                sb.appendLine("Finished. underruns=${st[0]} packets=${st[1]} lastErrno=${st[2]}")
                _report.value = sb.toString()
            } catch (e: Throwable) {
                _report.value = "Test tone crashed: ${e.javaClass.simpleName}: ${e.message}"
            } finally {
                out.close()
            }
        }.start()
    }

    private fun probe(usb: UsbManager, device: UsbDevice): String {
        val sb = StringBuilder()
        fun line(s: String) { sb.appendLine(s); Timber.tag("[UsbDac]").d(s) }
        line("Device: ${device.productName} (VID ${"%04x".format(device.vendorId)} PID ${"%04x".format(device.productId)})")
        val conn = usb.openDevice(device) ?: return "$sb\nopenDevice() failed."
        try {
            val raw = conn.rawDescriptors
            val dev = UsbAudioDescriptors.parse(raw)
            if (dev == null) { line("No usable audio streaming alt settings found (${raw.size} descriptor bytes)."); return sb.toString() }
            line("USB Audio Class ${dev.uacVersion}, control interface ${dev.controlInterface}" +
                (dev.clockSourceId?.let { ", clock source $it" } ?: ""))

            val uac2Rates = if (dev.uacVersion == 2 && dev.clockSourceId != null)
                queryUac2Rates(conn, dev.controlInterface, dev.clockSourceId) else null
            if (dev.uacVersion == 2) line("UAC2 sample rates: ${uac2Rates?.joinToString() ?: "query failed"}")

            dev.alts.forEach { a ->
                val rates = a.rates.ifEmpty { uac2Rates ?: emptyList() }
                line("If ${a.interfaceNumber} alt ${a.altSetting}: ${a.channels}ch ${a.bitResolution}-bit in ${a.subslotBytes}B slots, " +
                    "iso OUT ep 0x${"%02x".format(a.endpointAddress)} maxPkt ${a.maxPacketSize} ${a.syncType} " +
                    "interval ${a.interval}" + (a.feedbackEndpoint?.let { " fb ep 0x${"%02x".format(it)}" } ?: "") +
                    " rates ${rates.joinToString("/")}")
            }

            // Claim test: pick the best alt (most bits, stereo) and try to claim + switch to it.
            val best = dev.alts.filter { it.channels == 2 }.maxByOrNull { it.bitResolution * 10 + it.subslotBytes }
                ?: dev.alts.first()
            val iface = findInterface(device, best.interfaceNumber, best.altSetting)
            if (iface == null) { line("Could not locate interface ${best.interfaceNumber} alt ${best.altSetting} in UsbDevice."); return sb.toString() }
            val claimed = conn.claimInterface(iface, true)
            line("claimInterface(${best.interfaceNumber}, force) = $claimed")
            if (claimed) {
                line("setInterface(alt ${best.altSetting}) = ${conn.setInterface(iface)}")
                val zero = findInterface(device, best.interfaceNumber, 0)
                if (zero != null) line("setInterface(alt 0) = ${conn.setInterface(zero)}")
                val ctrlIf = findInterface(device, dev.controlInterface, 0)
                val claimedCtrl = ctrlIf != null && conn.claimInterface(ctrlIf, true)
                line("claimInterface(control ${dev.controlInterface}, force) = $claimedCtrl")
                UsbNative.releaseAndRestore(conn, listOfNotNull(iface, if (claimedCtrl) ctrlIf else null))
                line("released and handed back to Android (see log for reattach results)")
            }
            line("Done.")
        } catch (e: Throwable) {
            line("Probe failed: ${e.javaClass.simpleName}: ${e.message}")
        } finally {
            conn.close()
        }
        return sb.toString()
    }

    private fun findInterface(d: UsbDevice, id: Int, alt: Int): UsbInterface? =
        (0 until d.interfaceCount).map { d.getInterface(it) }
            .firstOrNull { it.id == id && it.alternateSetting == alt }

    /** UAC2 CUR/RANGE request on the clock source's sampling-frequency control. */
    private fun queryUac2Rates(conn: UsbDeviceConnection, acIface: Int, clockId: Int): List<Int>? {
        val buf = ByteArray(2 + 12 * 16)
        val n = conn.controlTransfer(
            0xA1, /* GET class interface */ 0x02, /* RANGE */
            0x0100, /* CS_SAM_FREQ_CONTROL */ (clockId shl 8) or acIface,
            buf, buf.size, 1000,
        )
        if (n < 2) return null
        fun u32(i: Int) = (buf[i].toInt() and 0xFF) or ((buf[i + 1].toInt() and 0xFF) shl 8) or
            ((buf[i + 2].toInt() and 0xFF) shl 16) or ((buf[i + 3].toInt() and 0xFF) shl 24)
        val count = (buf[0].toInt() and 0xFF) or ((buf[1].toInt() and 0xFF) shl 8)
        val out = mutableListOf<Int>()
        for (i in 0 until count) {
            val o = 2 + i * 12
            if (o + 12 > n) break
            val min = u32(o); val max = u32(o + 4); val res = u32(o + 8)
            if (res == 0 || min == max) out += min else { var r = min; while (r <= max) { out += r; r += res } }
        }
        return out
    }
}
