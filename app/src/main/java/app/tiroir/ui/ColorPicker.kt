package app.tiroir.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Sélecteur teinte / saturation / luminosité en Compose pur + saisie hex. */
@Composable
fun ColorPickerDialog(title: String, initial: Color, onDismiss: () -> Unit, onConfirm: (Color) -> Unit) {
    val t = T.colors
    val hsv0 = remember(initial) { FloatArray(3).also { android.graphics.Color.colorToHSV(initial.toArgb(), it) } }
    var h by remember { mutableFloatStateOf(hsv0[0]) }
    var s by remember { mutableFloatStateOf(hsv0[1]) }
    var v by remember { mutableFloatStateOf(hsv0[2]) }
    val color = Color(android.graphics.Color.HSVToColor(floatArrayOf(h, s, v)))
    var hexText by remember { mutableStateOf(initial.toHex()) }
    var hexFromPicker by remember { mutableStateOf(true) }
    fun syncHex() { hexText = color.toHex() }

    TuiDialog(title, onDismiss) {
        // carré S/V
        Box(
            Modifier.fillMaxWidth().height(180.dp).border(1.dp, t.line, RectangleShape)
                .semantics { contentDescription = "Saturation et luminosité" }
                .pointerInput(Unit) {
                    detectTapGestures { o -> s = (o.x / size.width).coerceIn(0f, 1f); v = 1f - (o.y / size.height).coerceIn(0f, 1f); hexText = Color(android.graphics.Color.HSVToColor(floatArrayOf(h, s, v))).toHex() }
                }
                .pointerInput(Unit) {
                    detectDragGestures { ch, _ ->
                        s = (ch.position.x / size.width).coerceIn(0f, 1f); v = 1f - (ch.position.y / size.height).coerceIn(0f, 1f)
                        hexText = Color(android.graphics.Color.HSVToColor(floatArrayOf(h, s, v))).toHex()
                    }
                },
        ) {
            Canvas(Modifier.fillMaxWidth().height(180.dp)) {
                val pure = Color(android.graphics.Color.HSVToColor(floatArrayOf(h, 1f, 1f)))
                drawRect(Brush.horizontalGradient(listOf(Color.White, pure)))
                drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black)))
                val c = Offset(s * size.width, (1f - v) * size.height)
                drawCircle(Color.Black, 9.dp.toPx(), c, style = Stroke(3.dp.toPx()))
                drawCircle(Color.White, 8.dp.toPx(), c, style = Stroke(1.5.dp.toPx()))
            }
        }
        // barre de teinte
        Box(
            Modifier.fillMaxWidth().height(48.dp)
                .semantics {
                    contentDescription = "Teinte"
                    progressBarRangeInfo = ProgressBarRangeInfo(h / 360f, 0f..1f)
                    setProgress { x -> h = (x * 360f).coerceIn(0f, 359.9f); hexText = color.toHex(); true }
                }
                .pointerInput(Unit) {
                    detectTapGestures { o -> h = (o.x / size.width * 360f).coerceIn(0f, 359.9f); hexText = Color(android.graphics.Color.HSVToColor(floatArrayOf(h, s, v))).toHex() }
                }
                .pointerInput(Unit) {
                    detectDragGestures { ch, _ ->
                        h = (ch.position.x / size.width * 360f).coerceIn(0f, 359.9f)
                        hexText = Color(android.graphics.Color.HSVToColor(floatArrayOf(h, s, v))).toHex()
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.fillMaxWidth().height(24.dp).border(1.dp, t.line, RectangleShape)) {
                drawRect(Brush.horizontalGradient((0..6).map { Color(android.graphics.Color.HSVToColor(floatArrayOf(it * 60f, 1f, 1f))) }))
                val x = h / 360f * size.width
                drawRect(Color.Black, Offset(x - 3.dp.toPx(), 0f), Size(6.dp.toPx(), size.height))
                drawRect(Color.White, Offset(x - 1.5.dp.toPx(), 0f), Size(3.dp.toPx(), size.height))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(48.dp).background(color).border(1.dp, t.line, RectangleShape).semantics { contentDescription = "Aperçu ${color.toHex()}" })
            BasicTextField(
                value = hexText,
                onValueChange = { x ->
                    hexText = x.take(7)
                    parseHex(hexText)?.let { c ->
                        val a = FloatArray(3); android.graphics.Color.colorToHSV(c.toArgb(), a)
                        h = a[0]; s = a[1]; v = a[2]
                    }
                },
                singleLine = true,
                textStyle = TextStyle(color = t.text, fontSize = 14.sp, fontFamily = Mono),
                cursorBrush = SolidColor(t.accent),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                modifier = Modifier.weight(1f).height(48.dp).background(t.surface).border(1.dp, t.line, RectangleShape).padding(horizontal = 10.dp, vertical = 14.dp)
                    .semantics { contentDescription = "Code hexadécimal de la couleur" },
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TuiButton("[ annuler ]", "Annuler", onDismiss, Modifier.weight(1f))
            TuiButton("[ ok ]", "Valider la couleur", { onConfirm(color) }, Modifier.weight(1f), kind = BtnKind.Accent)
        }
    }
}

private fun Color.toArgb(): Int = android.graphics.Color.rgb((red * 255).toInt().coerceIn(0, 255), (green * 255).toInt().coerceIn(0, 255), (blue * 255).toInt().coerceIn(0, 255))
