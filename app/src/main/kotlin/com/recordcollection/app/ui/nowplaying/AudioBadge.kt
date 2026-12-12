package com.recordcollection.app.ui.nowplaying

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.recordcollection.app.service.AudioPathInfo
import com.recordcollection.app.ui.theme.AppColor

// ─── Model ────────────────────────────────────────────────────────────────────

enum class BadgeState { BIT_PERFECT, EXCLUSIVE, ANDROID_AUDIO, FALLBACK, RECONNECTING }

enum class StepTone { OK, WARN, NEUTRAL }

data class SignalStep(val title: String, val detail: String, val tone: StepTone)

data class AudioBadgeModel(
    /** False when there is no USB DAC and exclusive mode is off: the player keeps its plain quality pill. */
    val show: Boolean,
    val state: BadgeState,
    val label: String,
    val verdict: String,
    val explanation: String,
    val steps: List<SignalStep>,
    /** One line under the artwork, only when something needs explaining. */
    val hint: String?,
    /** "FLAC 44.1 kHz → KT USB Audio" */
    val signalLine: String,
)

private val LOSSLESS_MIMES = setOf(
    "audio/flac", "audio/alac", "audio/raw", "audio/wav", "audio/x-wav",
    "audio/vnd.wave", "audio/aiff", "audio/x-aiff",
)

/** A glitch within this window keeps the badge from claiming bit-perfect. */
private const val GLITCH_WINDOW_MS = 10_000L

private fun khz(hz: Int) =
    if (hz % 1000 == 0) "${hz / 1000} kHz" else "${"%.1f".format(hz / 1000.0)} kHz"

private fun codecName(mime: String?): String =
    mime?.substringAfter('/')?.removePrefix("x-")?.uppercase() ?: "Audio"

/**
 * Decides what the player may claim. "Bit-perfect" needs exclusive output, untouched samples
 * (gain exactly 1.0), a lossless source that fits the 24-bit wire format and a clean stream.
 */
fun audioBadgeModel(info: AudioPathInfo, nowMs: Long): AudioBadgeModel {
    val show = info.usbDac != null || info.exclusiveRequested
    val dacName = info.usbDac?.name ?: "your DAC"
    val bits = info.decodedEncoding
    val lossless = info.sourceMime in LOSSLESS_MIMES && bits != "32-bit" && bits != "32-bit float"
    val gainOne = info.gain >= 0.9999f
    val glitch = info.lastGlitchAtMs > 0 && nowMs - info.lastGlitchAtMs < GLITCH_WINDOW_MS
    val pct = info.phoneVolumePct

    val state = when {
        info.reconnecting -> BadgeState.RECONNECTING
        info.exclusiveUsb && lossless && gainOne && !glitch -> BadgeState.BIT_PERFECT
        info.androidBitPerfect && !info.exclusiveUsb && lossless -> BadgeState.BIT_PERFECT
        info.exclusiveUsb -> BadgeState.EXCLUSIVE
        info.exclusiveRequested && info.usbDac != null && info.fallbackReason != null -> BadgeState.FALLBACK
        else -> BadgeState.ANDROID_AUDIO
    }

    val label = when (state) {
        BadgeState.BIT_PERFECT -> if (info.androidBitPerfect && !info.exclusiveUsb) "Bit-perfect · Android" else "Bit-perfect"
        BadgeState.EXCLUSIVE -> "Exclusive"
        BadgeState.ANDROID_AUDIO -> "Android audio"
        BadgeState.FALLBACK -> "Fallback"
        BadgeState.RECONNECTING -> "Reconnecting"
    }

    val exclusiveWhy = when {
        !lossless -> "This isn't a lossless file, so the DAC gets the decoded audio rather than an original."
        !gainOne -> "Volume is applied in software ($pct% phone volume). Set it to maximum for bit-perfect."
        glitch -> "The stream glitched a moment ago. It returns to bit-perfect once it stays clean."
        else -> ""
    }

    // Switched off in Settings while a track is playing: the stream carries on until the next track.
    val exclusiveOffNote = if (info.exclusiveUsb && !info.exclusiveRequested) " Exclusive mode is switched off; it ends with this track." else ""

    val verdict = when (state) {
        BadgeState.BIT_PERFECT -> if (info.androidBitPerfect && !info.exclusiveUsb) "Bit-perfect via Android" else "Bit-perfect"
        BadgeState.EXCLUSIVE -> "Exclusive, not bit-perfect"
        BadgeState.ANDROID_AUDIO -> "Android audio"
        BadgeState.FALLBACK -> "Using Android audio"
        BadgeState.RECONNECTING -> "Reconnecting"
    }

    val explanation = when (state) {
        BadgeState.BIT_PERFECT -> (
            if (info.androidBitPerfect && !info.exclusiveUsb)
                "Android's bit-perfect route is active: the mixer does not resample or change the audio on its way to your DAC. Set the volume on the DAC."
            else "Audio reaches your DAC exactly as stored. Android's mixer is bypassed."
            ) + exclusiveOffNote
        BadgeState.EXCLUSIVE -> (exclusiveWhy + exclusiveOffNote).trim()
        BadgeState.ANDROID_AUDIO ->
            if (info.usbDac == null) "No USB DAC is connected. Android's mixer handles the audio."
            else if (info.exclusiveRequested) "Exclusive mode starts with the next track."
            else "Exclusive mode is off. Android's mixer may resample the audio or change its bit depth."
        BadgeState.FALLBACK -> info.fallbackReason.orEmpty()
        BadgeState.RECONNECTING -> "The USB stream stopped. Restarting it now."
    }

    // ── Signal path steps ────────────────────────────────────────────────────
    val srcDetail = buildString {
        append(codecName(info.sourceMime))
        if (info.sourceSampleRate > 0) append(" · ").append(khz(info.sourceSampleRate))
        if (bits != null) append(" · ").append(bits)
    }
    val steps = buildList {
        add(SignalStep("Source", srcDetail, if (lossless) StepTone.OK else StepTone.NEUTRAL))
        if (info.exclusiveUsb) {
            add(SignalStep("Decoder", if (lossless) "32-bit float · lossless" else "32-bit float", if (lossless) StepTone.OK else StepTone.NEUTRAL))
            add(
                when {
                    info.fixedVolume -> SignalStep("Volume", "Fixed at 100% · no gain applied", StepTone.OK)
                    gainOne -> SignalStep("Volume", "Phone volume $pct% · no gain applied", StepTone.OK)
                    else -> SignalStep("Volume", "Phone volume $pct% · applied in software", StepTone.WARN)
                },
            )
            add(SignalStep("Output", "Exclusive USB · $dacName\n${khz(info.sourceSampleRate)} · ${info.wireBits}-bit", StepTone.OK))
        } else {
            add(SignalStep("Decoder", info.trackEncoding ?: bits ?: "—", StepTone.NEUTRAL))
            add(SignalStep("Volume", "Android system volume", StepTone.NEUTRAL))
            val rate = if (info.trackSampleRate > 0) khz(info.trackSampleRate) else khz(info.sourceSampleRate)
            add(SignalStep("Output", "Android mixer\n$rate · ${info.trackEncoding ?: "?"} · may be resampled", StepTone.WARN))
        }
    }

    val hint = when {
        state == BadgeState.EXCLUSIVE && lossless && !gainOne && !info.fixedVolume ->
            "Volume $pct% is applied in software. Set phone volume to max for bit-perfect."
        state == BadgeState.FALLBACK -> info.fallbackReason
        else -> null
    }

    val outName = when {
        info.exclusiveUsb -> dacName
        info.usbDac != null && info.routedToUsb -> dacName
        else -> "Phone"
    }
    val signalLine = if (info.sourceMime != null)
        "${codecName(info.sourceMime)} ${khz(info.sourceSampleRate)} → $outName" else ""

    return AudioBadgeModel(show, state, label, verdict, explanation, steps, hint, signalLine)
}

// ─── Components ───────────────────────────────────────────────────────────────

@Composable
fun AudioBadgePill(model: AudioBadgeModel, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val dot: Color
    val hollow: Boolean
    val text: Color
    when (model.state) {
        BadgeState.BIT_PERFECT -> { dot = AppColor.Success; hollow = false; text = Color.White }
        BadgeState.EXCLUSIVE -> { dot = Color.White; hollow = true; text = Color.White }
        BadgeState.ANDROID_AUDIO -> { dot = AppColor.TextTertiary; hollow = false; text = AppColor.TextSecondary }
        BadgeState.FALLBACK -> { dot = AppColor.Warning; hollow = false; text = Color.White }
        BadgeState.RECONNECTING -> { dot = AppColor.Error; hollow = false; text = Color.White }
    }
    val shape = RoundedCornerShape(4.dp)
    Row(
        modifier = modifier
            .padding(end = 12.dp)
            .clip(shape)
            .border(1.dp, Color.White.copy(alpha = 0.22f), shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 7.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            Modifier
                .size(6.dp)
                .then(
                    if (hollow) Modifier.border(1.5.dp, dot, CircleShape)
                    else Modifier.background(dot, CircleShape),
                ),
        )
        Text(
            text = model.label.uppercase(),
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.6.sp,
            color = text,
        )
    }
}

/** Small tappable line under the artwork: format → output. */
@Composable
fun SignalLine(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    if (text.isEmpty()) return
    Text(
        text = text,
        fontSize = 12.sp,
        color = AppColor.TextSecondary,
        textAlign = TextAlign.Center,
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 24.dp, vertical = 6.dp),
    )
}

/** One-line explanation shown only when the badge isn't the whole story. */
@Composable
fun AudioHint(text: String, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(AppColor.ElevatedSurface)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.padding(top = 5.dp).size(6.dp).background(AppColor.Warning, CircleShape))
        Text(text = text, fontSize = 12.sp, color = AppColor.TextSecondary, lineHeight = 17.sp)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SignalPathSheet(
    model: AudioBadgeModel,
    onDismiss: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = AppColor.ElevatedSurface,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    ) {
        Column(
            modifier = Modifier
                .padding(horizontal = 24.dp)
                .padding(bottom = 28.dp),
        ) {
            Text("Signal path", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = AppColor.TextSecondary)
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val dotColor = when (model.state) {
                    BadgeState.BIT_PERFECT -> AppColor.Success
                    BadgeState.EXCLUSIVE -> Color.White
                    BadgeState.ANDROID_AUDIO -> AppColor.TextTertiary
                    BadgeState.FALLBACK -> AppColor.Warning
                    BadgeState.RECONNECTING -> AppColor.Error
                }
                Box(Modifier.size(10.dp).background(dotColor, CircleShape))
                Text(model.verdict, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
            }
            if (model.explanation.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(model.explanation, fontSize = 14.sp, color = AppColor.TextSecondary, lineHeight = 20.sp)
            }
            Spacer(Modifier.height(20.dp))
            model.steps.forEach { step ->
                Row(Modifier.padding(bottom = 14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    StepDot(step.tone)
                    Column {
                        Text(step.title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                        Text(
                            step.detail,
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                            color = AppColor.TextSecondary,
                            lineHeight = 17.sp,
                        )
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            OutlinedButton(
                onClick = { onDismiss(); onOpenSettings() },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(50),
            ) {
                Text("Audio output settings", color = Color.White)
            }
        }
    }
}

@Composable
private fun StepDot(tone: StepTone) {
    Box(
        modifier = Modifier
            .padding(top = 1.dp)
            .size(18.dp)
            .border(1.dp, Color.White.copy(alpha = 0.2f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        when (tone) {
            StepTone.OK -> Icon(Icons.Filled.Check, contentDescription = null, tint = AppColor.Success, modifier = Modifier.size(11.dp))
            StepTone.WARN -> Box(Modifier.size(6.dp).background(AppColor.Warning, CircleShape))
            StepTone.NEUTRAL -> Spacer(Modifier.width(0.dp))
        }
    }
}
