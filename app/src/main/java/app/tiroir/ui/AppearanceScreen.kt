package app.tiroir.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun AppearanceScreen(
    theme: TiroirColors,
    saved: List<TiroirColors>,
    onSetTheme: (TiroirColors) -> Unit,
    onSave: (String) -> Unit,
    onDelete: (String) -> Unit,
    onReset: () -> Unit,
    onBack: () -> Unit,
) {
    val t = T.colors
    var name by rememberSaveable { mutableStateOf("") }
    var picking by rememberSaveable { mutableStateOf<String?>(null) } // "bg" | "accent"
    val cText = contrast(theme.text, theme.bg)
    val cAccent = contrast(theme.accent, theme.bg)

    Column(
        Modifier.fillMaxSize().background(t.bg).statusBarsPadding().navigationBarsPadding()
            .verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TuiButton("< ret", "Retour", onBack)
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Mono("tiroir:~$ cfg --theme", size = 11.sp, color = t.accent)
                Mono("Apparence_", size = 22.sp, weight = FontWeight.ExtraBold)
            }
        }

        SectionRule("thèmes")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), maxItemsInEachRow = 2) {
            Presets.forEach { p ->
                val sel = theme.id == p.id
                Column(
                    Modifier.weight(1f).height(74.dp).background(p.bg)
                        .border(if (sel) 2.dp else 1.dp, if (sel) p.accent else p.line, RectangleShape)
                        .semantics { contentDescription = "Thème ${p.name}"; role = Role.RadioButton; selected = sel }
                        .clickable(role = Role.RadioButton) { onSetTheme(p) }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Mono(p.name, size = 12.sp, color = p.text, weight = FontWeight.ExtraBold)
                        Mono(if (sel) "[●]" else "[ ]", size = 12.sp, color = p.accent)
                    }
                    Mono("██████░░░░", size = 13.sp, color = p.accent, letterSpacing = (-0.5).sp, maxLines = 1)
                }
            }
        }

        SectionRule("perso")
        ColorRow("fond", theme.bg, "Choisir la couleur de fond") { picking = "bg" }
        ColorRow("accent", theme.accent, "Choisir la couleur d'accent") { picking = "accent" }
        Mono(
            "texte/fond ${String.format(Locale.US, "%.1f", cText)}:1 ${if (cText >= 4.5f) "✓" else "⚠"} · accent/fond ${String.format(Locale.US, "%.1f", cAccent)}:1 ${if (cAccent >= 3f) "✓" else "⚠ peu lisible"}",
            size = 11.sp, color = t.muted, lineHeight = 17.sp,
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            BasicTextField(
                value = name, onValueChange = { name = it.take(24) }, singleLine = true,
                textStyle = TextStyle(color = t.text, fontSize = 13.sp, fontFamily = Mono),
                cursorBrush = SolidColor(t.accent),
                modifier = Modifier.weight(1f).height(48.dp).background(t.surface).border(1.dp, t.line, RectangleShape)
                    .semantics { contentDescription = "Nom du thème" },
                decorationBox = { inner ->
                    Box(Modifier.padding(horizontal = 10.dp), contentAlignment = Alignment.CenterStart) {
                        if (name.isEmpty()) Mono("nom du thème", size = 13.sp, color = t.muted)
                        inner()
                    }
                },
            )
            TuiButton("[ + sauver ]", "Sauver le thème actuel", { onSave(name); name = "" }, kind = BtnKind.AccentOutline)
        }

        SectionRule("mes thèmes (${saved.size})")
        if (saved.isEmpty()) {
            Mono("Aucun thème sauvé. Règle le fond et l'accent, nomme-le, puis sauve-le.", size = 12.sp, color = t.muted, lineHeight = 18.sp)
        } else {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                saved.forEach { s ->
                    val sel = theme.id == s.id
                    Row(Modifier.background(s.bg).border(if (sel) 2.dp else 1.dp, if (sel) s.accent else s.line, RectangleShape)) {
                        Row(
                            Modifier.height(48.dp).semantics { contentDescription = "Appliquer le thème ${s.name}"; role = Role.Button }
                                .clickable(role = Role.Button) { onSetTheme(s) }.padding(horizontal = 10.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box(Modifier.size(10.dp).background(s.accent))
                            Mono(s.name, size = 12.sp, color = s.text, weight = FontWeight.ExtraBold)
                        }
                        Box(
                            Modifier.width(48.dp).height(48.dp).border(1.dp, s.line, RectangleShape)
                                .semantics { contentDescription = "Supprimer le thème ${s.name}"; role = Role.Button }
                                .clickable(role = Role.Button) { onDelete(s.id) },
                            contentAlignment = Alignment.Center,
                        ) { Mono("x", size = 12.sp, color = s.muted) }
                    }
                }
            }
        }

        // aperçu
        SectionRule("aperçu")
        TuiBox("dl 1/1") {
            Mono("⠹ les_devs_du_dimanche_42.aac", size = 13.sp, weight = FontWeight.SemiBold, maxLines = 1)
            Mono("████████████████░░░░░░░░ 64%", size = 14.sp, color = t.accent, maxLines = 1)
            Mono("38.2/59.6M · 2.1M/s · eta 00:10", size = 11.sp, color = t.muted)
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TuiButton("[ défaut ]", "Revenir au thème Ambre par défaut", onReset, Modifier.weight(1f))
            TuiButton("[ appliquer ]", "Appliquer et fermer", onBack, Modifier.weight(1.6f), kind = BtnKind.Accent)
        }
    }

    picking?.let { which ->
        val initial = if (which == "bg") theme.bg else theme.accent
        ColorPickerDialog(
            title = if (which == "bg") "fond" else "accent",
            initial = initial,
            onDismiss = { picking = null },
            onConfirm = { c ->
                onSetTheme(if (which == "bg") derive(c, theme.accent) else derive(theme.bg, c))
                picking = null
            },
        )
    }
}

@Composable
private fun ColorRow(label: String, color: Color, desc: String, onClick: () -> Unit) {
    val t = T.colors
    Row(
        Modifier.fillMaxWidth().height(52.dp).background(t.surface).border(1.dp, t.line, RectangleShape)
            .semantics { contentDescription = "$desc, actuellement ${color.toHex()}"; role = Role.Button }
            .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(32.dp).background(color).border(1.dp, t.line, RectangleShape))
        Mono(label, Modifier.weight(1f), size = 13.sp)
        Mono(color.toHex(), size = 13.sp, color = t.muted)
    }
}
