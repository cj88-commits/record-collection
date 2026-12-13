package com.recordcollection.app.usb

/** One USB Audio Streaming alternate setting that can carry PCM out to the DAC. */
data class AudioStreamAlt(
    val interfaceNumber: Int,
    val altSetting: Int,
    val channels: Int,
    val subslotBytes: Int,       // bytes per sample on the wire (2, 3 or 4)
    val bitResolution: Int,      // significant bits
    val endpointAddress: Int,
    val maxPacketSize: Int,
    val syncType: String,        // async / adaptive / sync
    val interval: Int,
    val feedbackEndpoint: Int?,  // explicit feedback EP (async mode), if any
    val rates: List<Int>,        // UAC1: from descriptor; UAC2: filled via clock query, may be empty
    val feedbackMaxPacket: Int = 0,
    val feedbackInterval: Int = 0,
) {
    /** wMaxPacketSize without the "extra transactions" bits turned into bytes. */
    val maxPacketBytes: Int get() = (maxPacketSize and 0x7FF) * (1 + ((maxPacketSize shr 11) and 3))
}

data class UsbAudioDevice(
    val uacVersion: Int,             // 1 or 2
    val controlInterface: Int,
    val clockSourceId: Int?,         // UAC2 only
    val alts: List<AudioStreamAlt>,
)

/** Parses the raw configuration descriptors of a USB Audio Class device (UAC1 and UAC2). */
object UsbAudioDescriptors {

    private const val DT_INTERFACE = 4
    private const val DT_ENDPOINT = 5
    private const val DT_CS_INTERFACE = 0x24
    private const val CLASS_AUDIO = 1
    private const val SUBCLASS_CONTROL = 1
    private const val SUBCLASS_STREAMING = 2

    private fun ByteArray.u8(i: Int) = this[i].toInt() and 0xFF
    private fun ByteArray.u16(i: Int) = u8(i) or (u8(i + 1) shl 8)
    private fun ByteArray.u24(i: Int) = u8(i) or (u8(i + 1) shl 8) or (u8(i + 2) shl 16)

    fun parse(raw: ByteArray): UsbAudioDevice? {
        var uac = 0
        var controlIf = -1
        var clockId: Int? = null
        val alts = mutableListOf<AudioStreamAlt>()

        // State for the interface alt currently being parsed.
        var curIf = -1; var curAlt = 0
        var curClass = 0; var curSub = 0
        var channels = 0; var subslot = 0; var bits = 0
        var rates = emptyList<Int>()
        var outEp = -1; var outMax = 0; var sync = "?"; var interval = 0
        var fbEp: Int? = null; var fbMax = 0; var fbInt = 0

        fun flush() {
            if (curClass == CLASS_AUDIO && curSub == SUBCLASS_STREAMING && outEp >= 0 && channels > 0) {
                alts += AudioStreamAlt(curIf, curAlt, channels, subslot, bits, outEp, outMax, sync, interval, fbEp, rates, fbMax, fbInt)
            }
            channels = 0; subslot = 0; bits = 0; rates = emptyList()
            outEp = -1; outMax = 0; sync = "?"; interval = 0; fbEp = null; fbMax = 0; fbInt = 0
        }

        var p = 0
        while (p + 2 <= raw.size) {
            val len = raw.u8(p)
            if (len < 2 || p + len > raw.size) break
            val type = raw.u8(p + 1)
            when (type) {
                DT_INTERFACE -> {
                    flush()
                    curIf = raw.u8(p + 2); curAlt = raw.u8(p + 3)
                    curClass = raw.u8(p + 5); curSub = raw.u8(p + 6)
                    if (curClass == CLASS_AUDIO && curSub == SUBCLASS_CONTROL) controlIf = curIf
                }
                DT_CS_INTERFACE -> if (curClass == CLASS_AUDIO && len >= 3) {
                    val sub = raw.u8(p + 2)
                    when {
                        curSub == SUBCLASS_CONTROL && sub == 0x01 && len >= 5 ->
                            uac = if (raw.u16(p + 3) >= 0x0200) 2 else 1
                        curSub == SUBCLASS_CONTROL && sub == 0x0A && len >= 4 ->
                            clockId = raw.u8(p + 3)   // UAC2 CLOCK_SOURCE
                        curSub == SUBCLASS_STREAMING && sub == 0x01 && len >= 11 && uac == 2 ->
                            channels = raw.u8(p + 10)  // UAC2 AS_GENERAL.bNrChannels
                        curSub == SUBCLASS_STREAMING && sub == 0x02 -> {
                            if (uac == 2 && len >= 6) {
                                subslot = raw.u8(p + 4); bits = raw.u8(p + 5)
                            } else if (uac == 1 && len >= 8) {
                                channels = raw.u8(p + 4); subslot = raw.u8(p + 5); bits = raw.u8(p + 6)
                                val n = raw.u8(p + 7)
                                rates = if (n == 0) {
                                    if (len >= 14) listOf(raw.u24(p + 8), raw.u24(p + 11)) else emptyList()
                                } else (0 until n).mapNotNull { i ->
                                    if (p + 8 + i * 3 + 3 <= p + len) raw.u24(p + 8 + i * 3) else null
                                }
                            }
                        }
                    }
                }
                DT_ENDPOINT -> if (curClass == CLASS_AUDIO && curSub == SUBCLASS_STREAMING && len >= 7) {
                    val addr = raw.u8(p + 2); val attr = raw.u8(p + 3)
                    val isIso = (attr and 3) == 1
                    val isOut = (addr and 0x80) == 0
                    if (isIso && isOut && (attr shr 4 and 3) == 0) {   // data endpoint (usage = data)
                        outEp = addr; outMax = raw.u16(p + 4); interval = raw.u8(p + 6)
                        sync = when ((attr shr 2) and 3) { 1 -> "async"; 2 -> "adaptive"; 3 -> "sync"; else -> "none" }
                    } else if (isIso && !isOut) {
                        fbEp = addr; fbMax = raw.u16(p + 4); fbInt = raw.u8(p + 6)   // iso IN on a streaming alt = feedback endpoint
                    }
                }
            }
            p += len
        }
        flush()
        if (alts.isEmpty()) return null
        return UsbAudioDevice(if (uac == 0) 1 else uac, controlIf, clockId, alts)
    }
}
