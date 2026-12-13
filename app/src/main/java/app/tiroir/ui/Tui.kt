package app.tiroir.ui

import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/** Texte mono thémé. */
@Composable
fun Mono(
    text: String,
    modifier: Modifier = Modifier,
    size: TextUnit = 13.sp,
    color: Color = T.colors.text,
    weight: FontWeight = FontWeight.Normal,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
    letterSpacing: TextUnit = TextUnit.Unspecified,
    lineHeight: TextUnit = TextUnit.Unspecified,
    align: TextAlign? = null,
) {
    Text(
        text, modifier, color = color, fontSize = size, fontWeight = weight, fontFamily = Mono,
        maxLines = maxLines, overflow = overflow, letterSpacing = letterSpacing, lineHeight = lineHeight, textAlign = align,
        style = androidx.compose.ui.text.TextStyle(fontFeatureSettings = "liga 0, calt 0"),
    )
}

enum class BtnKind { Outline, Accent, Danger, AccentOutline }

/** Bouton ASCII : coins carrés, bordure 1px, cible >= 48dp. */
@Composable
fun TuiButton(
    label: String,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    kind: BtnKind = BtnKind.Outline,
    enabled: Boolean = true,
    size: TextUnit = 13.sp,
    minWidth: Dp = 48.dp,
) {
    val t = T.colors
    val (bg, fg, border) = when (kind) {
        BtnKind.Outline -> Triple(Color.Transparent, t.text, t.line)
        BtnKind.Accent -> Triple(t.accent, t.onAccent, t.accent)
        BtnKind.Danger -> Triple(Color.Transparent, t.danger, t.line)
        BtnKind.AccentOutline -> Triple(Color.Transparent, t.accent, t.accent)
    }
    Box(
        modifier
            .defaultMinSize(minWidth = minWidth, minHeight = 48.dp)
            .background(bg)
            .border(1.dp, border, RectangleShape)
            .semantics { contentDescription = description; role = Role.Button }
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Mono(label, size = size, color = if (enabled) fg else t.muted, weight = if (kind == BtnKind.Accent || kind == BtnKind.AccentOutline) FontWeight.ExtraBold else FontWeight.Normal, align = TextAlign.Center)
    }
}

/** Puce de filtre / segment : zone tactile 48dp, visuel 36dp. */
@Composable
fun TuiChip(label: String, selected: Boolean, description: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val t = T.colors
    Box(
        modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .semantics { contentDescription = description; role = Role.RadioButton; this.selected = selected }
            .clickable(role = Role.RadioButton, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.height(36.dp).then(if (selected) Modifier.background(t.text) else Modifier.border(1.dp, t.line, RectangleShape)).padding(horizontal = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Mono(label, size = 12.sp, color = if (selected) t.bg else t.text, weight = if (selected) FontWeight.ExtraBold else FontWeight.Normal)
        }
    }
}

/** Boîte TUI : libellé posé sur la bordure haute (« ┤ titre ├ »). */
@Composable
fun TuiBox(
    label: String,
    modifier: Modifier = Modifier,
    borderColor: Color = T.colors.accent,
    labelColor: Color = borderColor,
    content: @Composable () -> Unit,
) {
    val t = T.colors
    Box(modifier) {
        Column(
            Modifier.fillMaxWidth().padding(top = 8.dp).border(1.dp, borderColor, RectangleShape).padding(start = 14.dp, end = 14.dp, top = 18.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) { content() }
        Box(Modifier.padding(start = 10.dp).background(t.bg).padding(horizontal = 6.dp)) {
            Mono("┤ $label ├", size = 12.sp, color = labelColor, weight = FontWeight.ExtraBold)
        }
    }
}

/** Séparateur de section « ── titre ─────── ». */
@Composable
fun SectionRule(title: String, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val charW = with(LocalDensity.current) { 12.sp.toPx() * 0.6f }
        val n = (constraints.maxWidth / charW).toInt() - title.length - 4
        Mono("── $title " + "─".repeat(n.coerceAtLeast(2)), size = 12.sp, color = T.colors.muted, maxLines = 1)
    }
}

private val BRAILLE = "⠋⠙⠹⠸⠼⠴⠦⠧⠇⠏"

@Composable
fun rememberAnimationsEnabled(): Boolean {
    val ctx = LocalContext.current
    return remember { Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) != 0f }
}

/** Spinner braille ; figé si les animations système sont désactivées. */
@Composable
fun spinnerFrame(): String {
    val anim = rememberAnimationsEnabled()
    var i by remember { mutableIntStateOf(2) }
    if (anim) LaunchedEffect(Unit) {
        while (true) { delay(90); i = (i + 1) % BRAILLE.length }
    }
    return BRAILLE[i].toString()
}

fun asciiBar(fraction: Float, width: Int = 24): String {
    val f = (fraction * width).toInt().coerceIn(0, width)
    return "█".repeat(f) + "░".repeat(width - f)
}

/** Lignes de balayage subtiles par-dessus un contenu. */
fun Modifier.scanlines(alpha: Float = 0.28f, step: Dp = 3.dp): Modifier = this.drawWithContent {
    drawContent()
    val s = step.toPx()
    val h = 1.dp.toPx()
    var y = 0f
    while (y < size.height) {
        drawRect(Color.Black.copy(alpha = alpha), Offset(0f, y), androidx.compose.ui.geometry.Size(size.width, h))
        y += s
    }
}

/** Forme d'onde ASCII déterministe à partir d'une graine. */
fun asciiWave(seed: String, n: Int = 14): String {
    val bars = "▁▂▃▄▅▆▇█"
    var h = seed.hashCode()
    return buildString {
        repeat(n) {
            h = h * 1103515245 + 12345
            append(bars[((h ushr 16) and 0x7fff) % bars.length])
        }
    }
}

/** Seekbar « ━━━●──── » : vraie barre (tap + glisser), accessible. */
@Composable
fun TuiSeekbar(
    fraction: Float,
    onSeek: (Float) -> Unit,
    onSeekFinished: () -> Unit,
    description: String,
    modifier: Modifier = Modifier,
) {
    val t = T.colors
    BoxWithConstraints(
        modifier.fillMaxWidth().heightIn(min = 48.dp)
            .semantics {
                contentDescription = description
                progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
                setProgress { v -> onSeek(v.coerceIn(0f, 1f)); onSeekFinished(); true }
            }
            .pointerInput(Unit) {
                detectTapGestures { o -> onSeek((o.x / size.width).coerceIn(0f, 1f)); onSeekFinished() }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { o -> onSeek((o.x / size.width).coerceIn(0f, 1f)) },
                    onDragEnd = onSeekFinished,
                    onDragCancel = onSeekFinished,
                ) { change, _ -> onSeek((change.position.x / size.width).coerceIn(0f, 1f)) }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        val charW = with(LocalDensity.current) { 16.sp.toPx() * 0.6f }
        val n = ((constraints.maxWidth / charW).toInt() - 1).coerceAtLeast(4)
        val pos = (fraction.coerceIn(0f, 1f) * n).toInt().coerceIn(0, n)
        Row {
            Mono("━".repeat(pos) + "●", size = 16.sp, color = t.accent, maxLines = 1)
            Mono("─".repeat(n - pos), size = 16.sp, color = t.line, maxLines = 1)
        }
    }
}

/** Dialogue TUI (bordure accent, titre sur la bordure). */
@Composable
fun TuiDialog(title: String, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(Modifier.padding(horizontal = 18.dp).background(T.colors.bg)) {
            TuiBox(title) { content() }
        }
    }
}

/** Bouton icône carré au style TUI : l'icône plein écran classique (4 coins), ou sa sortie (coins rentrants). */
@Composable
fun FullscreenButton(exit: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, tint: Color = T.colors.text, border: Color = T.colors.line) {
    Box(
        modifier
            .size(48.dp)
            .border(1.dp, border, RectangleShape)
            .semantics { contentDescription = if (exit) "Quitter le plein écran" else "Plein écran"; role = Role.Button }
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.foundation.Canvas(Modifier.size(20.dp)) {
            val s = size.width
            val k = s * 0.36f
            val w = 2.dp.toPx()
            fun corner(x: Float, y: Float, dx: Float, dy: Float) {
                // coin en L : point (x,y), branches vers dx (horizontal) et dy (vertical)
                drawLine(tint, androidx.compose.ui.geometry.Offset(x, y), androidx.compose.ui.geometry.Offset(x + dx, y), w, androidx.compose.ui.graphics.StrokeCap.Square)
                drawLine(tint, androidx.compose.ui.geometry.Offset(x, y), androidx.compose.ui.geometry.Offset(x, y + dy), w, androidx.compose.ui.graphics.StrokeCap.Square)
            }
            if (!exit) {
                corner(0f, 0f, k, k); corner(s, 0f, -k, k); corner(0f, s, k, -k); corner(s, s, -k, -k)
            } else {
                corner(k, k, -k, -k); corner(s - k, k, k, -k); corner(k, s - k, -k, k); corner(s - k, s - k, k, k)
            }
        }
    }
}
