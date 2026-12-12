package com.recordcollection.app.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.recordcollection.app.service.AudioPathMonitor
import com.recordcollection.app.ui.theme.AppColor
import com.recordcollection.app.usb.UsbDacProbe
import kotlinx.coroutines.delay

/**
 * Everything about USB DAC output in one card: the connected DAC, the exclusive switch and the
 * volume behaviour. Diagnostics live one tap away under Advanced.
 */
@Composable
fun AudioOutputSection(
    exclusiveEnabled: Boolean,
    fixedVolume: Boolean,
    onExclusiveChange: (Boolean) -> Unit,
    onFixedVolumeChange: (Boolean) -> Unit,
    androidBitPerfect: Boolean,
    onAndroidBitPerfectChange: (Boolean) -> Unit,
    onOpenDiagnostics: () -> Unit,
) {
    val context = LocalContext.current
    val info by AudioPathMonitor.info.collectAsStateWithLifecycle()
    val dac = info.usbDac
    val access by produceState(initialValue = UsbDacProbe.dacAccess(context), dac) {
        while (true) { value = UsbDacProbe.dacAccess(context); delay(1500) }
    }
    // What the DAC itself says it can take (from its USB descriptors), once access is granted.
    val caps by produceState<com.recordcollection.app.usb.DacCaps?>(initialValue = null, dac, access) {
        value = if (access == UsbDacProbe.DacAccess.GRANTED)
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                com.recordcollection.app.usb.UsbAudioOutput.capabilities(context)
            }
        else null
    }
    var confirmFixed by remember { mutableStateOf(false) }

    Text(
        text = "AUDIO OUTPUT",
        style = MaterialTheme.typography.labelSmall,
        color = AppColor.TextTertiary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp),
    )

    Surface(
        color = AppColor.ElevatedSurface,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.06f)),
        modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {

            // ── DAC ─────────────────────────────────────────────────────────
            Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = dac?.name ?: "No USB DAC connected",
                        fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Color.White,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = when {
                            dac == null -> "Plug one in to play without Android's mixer."
                            caps != null -> dacLine(caps!!)
                            access == UsbDacProbe.DacAccess.NEEDS_ACCESS -> "Allow access to read what this DAC supports."
                            else -> "Reading what this DAC supports…"
                        },
                        fontSize = 12.sp, color = AppColor.TextSecondary, lineHeight = 17.sp,
                    )
                }
                when (access) {
                    UsbDacProbe.DacAccess.GRANTED -> StatusChip("Connected", AppColor.Success)
                    UsbDacProbe.DacAccess.NEEDS_ACCESS ->
                        TextButton(onClick = { UsbDacProbe.requestPermissionOnly(context) }) {
                            Text("Allow access", color = Color.White, fontWeight = FontWeight.SemiBold)
                        }
                    UsbDacProbe.DacAccess.NO_DEVICE -> {}
                }
            }

            Divider()

            // ── Exclusive switch ────────────────────────────────────────────
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.weight(1f).padding(end = 16.dp)) {
                    Text("Exclusive USB mode", fontSize = 14.sp, color = Color.White)
                    Text(
                        "Send audio straight to the DAC, bypassing Android's mixer, so the file reaches it " +
                            "unchanged. Works with USB Audio Class 1 DACs; others play through Android.",
                        fontSize = 12.sp, color = AppColor.TextSecondary, lineHeight = 17.sp,
                    )
                }
                Switch(
                    checked = exclusiveEnabled,
                    onCheckedChange = { on ->
                        if (on) UsbDacProbe.requestPermissionOnly(context)
                        onExclusiveChange(on)
                    },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.Black, checkedTrackColor = Color.White,
                        uncheckedThumbColor = AppColor.TextSecondary, uncheckedTrackColor = AppColor.Surface,
                        uncheckedBorderColor = AppColor.TextTertiary,
                    ),
                )
            }

            // ── Android's own bit-perfect route (Android 14+) ─────────────────
            val needsAndroidRoute = caps?.let { !it.usable } == true
            if (android.os.Build.VERSION.SDK_INT >= 34 && (needsAndroidRoute || androidBitPerfect)) {
                Divider()
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.weight(1f).padding(end = 16.dp)) {
                        Text("Bit-perfect via Android (experimental)", fontSize = 14.sp, color = Color.White)
                        Text(
                            "Exclusive mode can't drive this DAC. Asks Android to pass audio " +
                                "to the DAC without mixing or resampling. It only applies when Android and the DAC agree on the format.",
                            fontSize = 12.sp, color = AppColor.TextSecondary, lineHeight = 17.sp,
                        )
                    }
                    Switch(
                        checked = androidBitPerfect,
                        onCheckedChange = onAndroidBitPerfectChange,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.Black, checkedTrackColor = Color.White,
                            uncheckedThumbColor = AppColor.TextSecondary, uncheckedTrackColor = AppColor.Surface,
                            uncheckedBorderColor = AppColor.TextTertiary,
                        ),
                    )
                }
            }

            // ── Volume ──────────────────────────────────────────────────────
            if (exclusiveEnabled) {
                Divider()
                Text("Volume", fontSize = 14.sp, color = Color.White)
                Spacer(Modifier.height(10.dp))
                Segmented(
                    options = listOf("Follow phone", "Fixed at 100%"),
                    selected = if (fixedVolume) 1 else 0,
                    onSelect = { i -> if (i == 1) confirmFixed = true else onFixedVolumeChange(false) },
                )
                Spacer(Modifier.height(10.dp))
                Note(
                    if (fixedVolume)
                        "The phone's volume keys no longer change the level. Control it on your DAC or amplifier."
                    else
                        "At full phone volume the audio is bit-exact. Below it, volume is applied in software.",
                )
            }
        }
    }

    // ── Advanced ────────────────────────────────────────────────────────────
    Text(
        text = "ADVANCED",
        style = MaterialTheme.typography.labelSmall,
        color = AppColor.TextTertiary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 8.dp),
    )
    Surface(
        color = AppColor.ElevatedSurface,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.06f)),
        modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)),
        onClick = onOpenDiagnostics,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("Diagnostics and test tone", fontSize = 14.sp, color = Color.White)
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = AppColor.TextSecondary)
        }
    }

    if (confirmFixed) {
        AlertDialog(
            onDismissRequest = { confirmFixed = false },
            containerColor = AppColor.ElevatedSurface,
            title = { Text("Send audio at full level?", color = Color.White) },
            text = {
                Text(
                    "The phone's volume keys will stop changing the level. Turn your DAC or " +
                        "amplifier volume down before you start playing.",
                    color = AppColor.TextSecondary,
                )
            },
            confirmButton = {
                TextButton(onClick = { confirmFixed = false; onFixedVolumeChange(true) }) {
                    Text("Use fixed volume", color = Color.White)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmFixed = false }) { Text("Cancel", color = AppColor.TextSecondary) }
            },
        )
    }
}

/** "UAC1 · 44.1 · 48 · 96 kHz · 16 · 24-bit · stereo", from what the DAC reports. */
private fun dacLine(caps: com.recordcollection.app.usb.DacCaps): String {
    if (caps.uacVersion == 2) return "USB Audio Class 2. Exclusive mode can't drive this DAC yet; it plays through Android."
    if (!caps.usable) return "USB Audio Class 1, but no stereo 16- or 24-bit mode. It plays through Android."
    val rates = caps.allRates.sorted().joinToString(" · ") { if (it % 1000 == 0) "${it / 1000}" else "%.1f".format(it / 1000.0) }
    val depths = listOfNotNull(16.takeIf { caps.rates16.isNotEmpty() }, 24.takeIf { caps.rates24.isNotEmpty() }).joinToString(" · ")
    return "UAC1 · $rates kHz · $depths-bit · stereo"
}

@Composable
private fun StatusChip(text: String, dot: Color) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .border(1.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(4.dp))
            .padding(horizontal = 7.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.size(6.dp).background(dot, CircleShape))
        Text(text.uppercase(), fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.6.sp, color = Color.White)
    }
}

@Composable
private fun Divider() {
    Spacer(Modifier.height(14.dp))
    HorizontalDivider(color = Color.White.copy(alpha = 0.08f))
    Spacer(Modifier.height(14.dp))
}

@Composable
private fun Segmented(options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(AppColor.Background)
            .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(10.dp))
            .padding(2.dp),
    ) {
        options.forEachIndexed { i, label ->
            val on = i == selected
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (on) Color.White else Color.Transparent)
                    .clickable { onSelect(i) }
                    .padding(vertical = 9.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label, fontSize = 13.sp,
                    fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (on) Color.Black else AppColor.TextSecondary,
                )
            }
        }
    }
}

@Composable
private fun Note(text: String) {
    Text(text, fontSize = 12.sp, color = AppColor.TextSecondary, lineHeight = 17.sp)
}
