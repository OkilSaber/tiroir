package app.tiroir.ui

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import app.tiroir.R
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.pow
import kotlin.math.roundToInt

val Mono = FontFamily(
    Font(R.font.jetbrainsmono_regular, FontWeight.Normal),
    Font(R.font.jetbrainsmono_semibold, FontWeight.SemiBold),
    Font(R.font.jetbrainsmono_extrabold, FontWeight.ExtraBold),
)

/** Palette active de l'app (valeurs hex alignées sur la maquette Apparence). */
@Immutable
data class TiroirColors(
    val id: String,
    val name: String,
    val bg: Color,
    val surface: Color,
    val line: Color,
    val text: Color,
    val muted: Color,
    val accent: Color,
    val onAccent: Color,
) {
    val isDark: Boolean get() = bg.lum() < 0.4
    val danger: Color get() = if (isDark) Color(0xFFFF6B5A) else Color(0xFFB3261E)
}

val LocalTiroirColors = staticCompositionLocalOf { Presets[0] }

object T {
    val colors: TiroirColors
        @Composable get() = LocalTiroirColors.current
}

private fun c(h: String) = Color(("FF" + h.removePrefix("#")).toLong(16))

private fun preset(id: String, name: String, bg: String, surface: String, line: String, text: String, muted: String, accent: String, onAccent: String) =
    TiroirColors(id, name, c(bg), c(surface), c(line), c(text), c(muted), c(accent), c(onAccent))

val Presets: List<TiroirColors> = listOf(
    preset("ambre", "Ambre", "#050505", "#0E0D0A", "#3A362B", "#E8E2D0", "#8F887A", "#FFB000", "#050505"),
    preset("bloodmoon", "Bloodmoon", "#000000", "#0D0203", "#3D0A10", "#F2D6D6", "#B06A6E", "#FF1E2D", "#000000"),
    preset("phosphore", "Phosphore", "#020A04", "#06140A", "#14361C", "#C8F5D0", "#5E9A6A", "#33FF66", "#020A04"),
    preset("glacier", "Glacier", "#06101A", "#0B1A28", "#1E3A52", "#DCEBF7", "#7896B0", "#6FD3FF", "#06101A"),
    preset("synthwave", "Synthwave", "#0D0221", "#170536", "#3A1466", "#F5E1FF", "#9C7BC0", "#FF3FD8", "#0D0221"),
    preset("papier", "Papier", "#F3EFE6", "#FFFFFF", "#CFC8B8", "#1A1814", "#6E6758", "#B83A0A", "#FFFFFF"),
)

// ---- Couleurs : port de la maquette (rgb / hex / mix / lum / contrast / derive) ----

private fun Color.r255() = (red * 255f).roundToInt()
private fun Color.g255() = (green * 255f).roundToInt()
private fun Color.b255() = (blue * 255f).roundToInt()

fun Color.toHex(): String = "#%02X%02X%02X".format(r255(), g255(), b255())

fun parseHex(s: String): Color? {
    val h = s.trim().removePrefix("#")
    if (h.length != 6 || !h.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
    return Color(("FF$h").toLong(16))
}

fun mix(a: Color, b: Color, t: Float): Color = Color(
    (a.r255() + (b.r255() - a.r255()) * t).roundToInt().coerceIn(0, 255),
    (a.g255() + (b.g255() - a.g255()) * t).roundToInt().coerceIn(0, 255),
    (a.b255() + (b.b255() - a.b255()) * t).roundToInt().coerceIn(0, 255),
)

fun Color.lum(): Float {
    fun ch(v: Int): Float {
        val x = v / 255f
        return if (x <= 0.03928f) x / 12.92f else ((x + 0.055f) / 1.055f).toDouble().pow(2.4).toFloat()
    }
    return ch(r255()) * 0.2126f + ch(g255()) * 0.7152f + ch(b255()) * 0.0722f
}

fun contrast(a: Color, b: Color): Float {
    val x = a.lum()
    val y = b.lum()
    return (maxOf(x, y) + 0.05f) / (minOf(x, y) + 0.05f)
}

fun derive(bg: Color, accent: Color): TiroirColors {
    val dark = bg.lum() < 0.4f
    val text = if (dark) mix(bg, Color.White, 0.9f) else mix(bg, Color.Black, 0.88f)
    return TiroirColors(
        id = "perso", name = "Perso", bg = bg, accent = accent, text = text,
        surface = mix(bg, text, 0.05f), line = mix(bg, text, 0.22f), muted = mix(bg, text, 0.6f),
        onAccent = if (accent.lum() > 0.35f) Color.Black else Color.White,
    )
}

// ---- Persistance (SharedPreferences, JSON) ----

class ThemeStore(context: Context) {
    private val sp = context.getSharedPreferences("theme", Context.MODE_PRIVATE)

    fun loadActive(): TiroirColors =
        sp.getString("active", null)?.let { runCatching { fromJson(JSONObject(it)) }.getOrNull() } ?: Presets[0]

    fun saveActive(t: TiroirColors) = sp.edit().putString("active", toJson(t).toString()).apply()

    fun loadSaved(): List<TiroirColors> = runCatching {
        val arr = JSONArray(sp.getString("saved", "[]"))
        (0 until arr.length()).map { fromJson(arr.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    fun saveSaved(list: List<TiroirColors>) {
        val arr = JSONArray()
        list.forEach { arr.put(toJson(it)) }
        sp.edit().putString("saved", arr.toString()).apply()
    }

    private fun toJson(t: TiroirColors) = JSONObject().apply {
        put("id", t.id); put("name", t.name)
        put("bg", t.bg.toHex()); put("surface", t.surface.toHex()); put("line", t.line.toHex())
        put("text", t.text.toHex()); put("muted", t.muted.toHex())
        put("accent", t.accent.toHex()); put("onAccent", t.onAccent.toHex())
    }

    private fun fromJson(o: JSONObject) = TiroirColors(
        id = o.getString("id"), name = o.getString("name"),
        bg = parseHex(o.getString("bg"))!!, surface = parseHex(o.getString("surface"))!!,
        line = parseHex(o.getString("line"))!!, text = parseHex(o.getString("text"))!!,
        muted = parseHex(o.getString("muted"))!!, accent = parseHex(o.getString("accent"))!!,
        onAccent = parseHex(o.getString("onAccent"))!!,
    )
}

/** Point d'entrée du style : fournit TiroirColors + un MaterialTheme mono aligné dessus. */
@Composable
fun TiroirTheme(colors: TiroirColors, content: @Composable () -> Unit) {
    val scheme = if (colors.isDark) {
        darkColorScheme(
            primary = colors.accent, onPrimary = colors.onAccent, background = colors.bg, onBackground = colors.text,
            surface = colors.bg, onSurface = colors.text, surfaceVariant = colors.surface, onSurfaceVariant = colors.muted,
            outline = colors.line, error = colors.danger,
        )
    } else {
        lightColorScheme(
            primary = colors.accent, onPrimary = colors.onAccent, background = colors.bg, onBackground = colors.text,
            surface = colors.bg, onSurface = colors.text, surfaceVariant = colors.surface, onSurfaceVariant = colors.muted,
            outline = colors.line, error = colors.danger,
        )
    }
    val base = Typography()
    fun TextStyle.m() = copy(fontFamily = Mono)
    val typo = base.copy(
        displayLarge = base.displayLarge.m(), displayMedium = base.displayMedium.m(), displaySmall = base.displaySmall.m(),
        headlineLarge = base.headlineLarge.m(), headlineMedium = base.headlineMedium.m(), headlineSmall = base.headlineSmall.m(),
        titleLarge = base.titleLarge.m(), titleMedium = base.titleMedium.m(), titleSmall = base.titleSmall.m(),
        bodyLarge = base.bodyLarge.m(), bodyMedium = base.bodyMedium.m(), bodySmall = base.bodySmall.m(),
        labelLarge = base.labelLarge.m(), labelMedium = base.labelMedium.m(), labelSmall = base.labelSmall.m(),
    )
    CompositionLocalProvider(LocalTiroirColors provides colors) {
        MaterialTheme(colorScheme = scheme, typography = typo, content = content)
    }
}
