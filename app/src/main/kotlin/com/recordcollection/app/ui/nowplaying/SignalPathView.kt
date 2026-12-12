package com.recordcollection.app.ui.nowplaying

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.material3.TextButton
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.platform.LocalContext
import com.recordcollection.app.service.AudioPathInfo
import com.recordcollection.app.usb.UsbDacProbe
import com.recordcollection.app.usb.UsbLog

private fun khz(hz: Int) = if (hz % 1000 == 0) "${hz / 1000} kHz" else "${"%.1f".format(hz / 1000.0)} kHz"

private fun codec(mime: String?): String = when {
    mime == null -> "?"
    else -> mime.substringAfter('/').removePrefix("x-").uppercase()
}

private fun summary(i: AudioPathInfo): String {
    val src = if (i.sourceMime != null) "${codec(i.sourceMime)} ${khz(i.sourceSampleRate)}" else null
    val out = when {
        i.routedToUsb && i.usbDac != null -> "USB · ${i.usbDac.name}"
        i.usbDac != null -> "USB DAC not routed"
        else -> "Phone output"
    }
    val mode = when {
        i.exclusiveUsb -> " · exclusive"
        i.usbDac?.bitPerfectActive == true -> " · bit-perfect"
        else -> ""
    }
    return listOfNotNull(src, out).joinToString(" → ") + mode
}

private fun details(i: AudioPathInfo): List<String> = buildList {
    add("Source: ${codec(i.sourceMime)}, ${khz(i.sourceSampleRate)}" +
        (if (i.sourceBitrateKbps > 0) ", ${i.sourceBitrateKbps} kbps" else ""))
    add("Decoder output: ${i.decodedEncoding ?: "unknown"}")
    add(
        if (i.trackSampleRate > 0)
            "AudioTrack: ${khz(i.trackSampleRate)}, ${i.trackEncoding ?: "?"}, ${i.trackChannels} ch" +
                (if (i.trackOffload) ", offload" else "")
        else "AudioTrack: not open",
    )
    if (i.sourceSampleRate > 0 && i.trackSampleRate > 0 && i.sourceSampleRate != i.trackSampleRate) {
        add("⚠ Sample-rate mismatch (source ${khz(i.sourceSampleRate)} vs track ${khz(i.trackSampleRate)})")
    }
    add("Exclusive USB: ${if (i.exclusiveUsb) "ACTIVE — ${i.exclusiveInfo}" else (i.exclusiveInfo ?: "off")}")
    add("ReplayGain effect: ${if (i.replayGainActive) "ON (prevents bit-perfect)" else "off"}")
    val dac = i.usbDac
    if (dac == null) {
        add("USB DAC: none detected")
    } else {
        add("USB DAC: ${dac.name} (${if (i.routedToUsb) "routed" else "not routed"})")
        add("  Rates: ${if (dac.sampleRates.isEmpty()) "not reported" else dac.sampleRates.joinToString { khz(it) }}")
        add("  Formats: ${dac.encodings.ifEmpty { listOf("not reported") }.joinToString()}")
        add("  Bit-perfect modes: ${dac.bitPerfectModes.ifEmpty { listOf("none / unsupported") }.joinToString()}")
        add("  Bit-perfect active: ${if (dac.bitPerfectActive) "yes" else "no"}")
        add("  All mixer modes: ${dac.allMixerModes.ifEmpty { listOf("none") }.joinToString("; ")}")
        add("  Profiles: ${dac.profiles.ifEmpty { listOf("none") }.joinToString("; ")}")
        dac.notes.forEach { add("  · $it") }
    }
}

/** Compact one-line signal path; tap to expand full diagnostics. */
@Composable
fun SignalPathView(info: AudioPathInfo, modifier: Modifier = Modifier) {
    if (!info.hasData) return
    var expanded by remember { mutableStateOf(false) }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clickable { expanded = !expanded }
            .padding(horizontal = 24.dp, vertical = 4.dp),
    ) {
        Text(
            text = summary(info),
            style = MaterialTheme.typography.labelSmall,
            color = Color.White.copy(alpha = 0.55f),
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
        if (expanded) Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
            if (info.usbDac != null) {
                val ctx = LocalContext.current
                val report by UsbDacProbe.report.collectAsState()
                TextButton(onClick = { UsbDacProbe.run(ctx) }) {
                    Text("Probe USB DAC (pause playback first)", style = MaterialTheme.typography.labelSmall)
                }
                TextButton(onClick = { UsbDacProbe.playTestTone(ctx) }) {
                    Text("Play test tone via exclusive USB (quiet, pause first)", style = MaterialTheme.typography.labelSmall)
                }
                report?.let {
                    Text(it, style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.9f))
                }
            }
            val log by UsbLog.lines.collectAsState()
            Text("Exclusive USB log:", style = MaterialTheme.typography.labelSmall, color = Color.White)
            if (log.isEmpty()) {
                Text("(empty — no exclusive events yet; start a track after enabling the setting)",
                    style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.7f))
            }
            log.takeLast(30).forEach {
                Text(it, style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.9f))
            }
            details(info).forEach {
                Text(
                    text = it,
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.7f),
                )
            }
        }
    }
}
