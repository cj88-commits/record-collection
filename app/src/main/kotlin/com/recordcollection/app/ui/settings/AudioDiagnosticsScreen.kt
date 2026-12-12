package com.recordcollection.app.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.recordcollection.app.service.AudioPathInfo
import com.recordcollection.app.service.AudioPathMonitor
import com.recordcollection.app.ui.theme.AppColor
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

/**
 * Raw audio-path details, the USB event log and the DAC probe / test tone. Reached from
 * Settings → Audio output → Advanced; the player screen only shows the friendly badge.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AudioDiagnosticsScreen(onNavigateUp: () -> Unit) {
    val info by AudioPathMonitor.info.collectAsStateWithLifecycle()
    val report by UsbDacProbe.report.collectAsState()
    val log by UsbLog.lines.collectAsState()
    val ctx = LocalContext.current
    val mono = FontFamily.Monospace

    Scaffold(
        containerColor = AppColor.Background,
        topBar = {
            TopAppBar(
                title = { Text("Diagnostics", color = Color.White) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = AppColor.Background),
                navigationIcon = {
                    IconButton(onClick = onNavigateUp) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = if (info.hasData) summary(info) else "Nothing is playing.",
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White,
            )

            if (info.usbDac != null) {
                Text(
                    "Both tools take over the DAC. Stop playback first.",
                    style = MaterialTheme.typography.labelSmall,
                    color = AppColor.TextSecondary,
                )
                OutlinedButton(onClick = { UsbDacProbe.run(ctx) }, modifier = Modifier.fillMaxWidth()) {
                    Text("Probe USB DAC")
                }
                OutlinedButton(onClick = { UsbDacProbe.playTestTone(ctx) }, modifier = Modifier.fillMaxWidth()) {
                    Text("Play quiet test tone")
                }
                report?.let {
                    Text(it, style = MaterialTheme.typography.labelSmall, fontFamily = mono, color = Color.White.copy(alpha = 0.9f))
                }
            }

            Text("Exclusive USB log", style = MaterialTheme.typography.labelMedium, color = AppColor.TextSecondary,
                modifier = Modifier.padding(top = 12.dp))
            if (log.isEmpty()) {
                Text("No events yet. Start a track with exclusive mode on.",
                    style = MaterialTheme.typography.labelSmall, color = AppColor.TextTertiary)
            }
            log.takeLast(40).forEach {
                Text(it, style = MaterialTheme.typography.labelSmall, fontFamily = mono, color = Color.White.copy(alpha = 0.85f))
            }

            Text("Signal details", style = MaterialTheme.typography.labelMedium, color = AppColor.TextSecondary,
                modifier = Modifier.padding(top = 12.dp))
            if (info.hasData) {
                details(info).forEach {
                    Text(it, style = MaterialTheme.typography.labelSmall, fontFamily = mono, color = Color.White.copy(alpha = 0.7f))
                }
            }
        }
    }
}
