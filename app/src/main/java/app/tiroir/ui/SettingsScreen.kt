package app.tiroir.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tiroir.settings.DownloadPrefs

fun speedLabel(kbps: Int): String = when {
    kbps <= 0 -> "∞"
    kbps >= 1024 && kbps % 1024 == 0 -> "${kbps / 1024} Mo/s"
    else -> "$kbps Ko/s"
}

@Composable
fun SettingsScreen(
    folderLabel: String,
    customFolder: Boolean,
    themeName: String,
    prefs: DownloadPrefs,
    onPickFolder: () -> Unit,
    onResetFolder: () -> Unit,
    onOpenAppearance: () -> Unit,
    onMaxConcurrent: (Int) -> Unit,
    onMaxSpeed: (Int) -> Unit,
    onBack: () -> Unit,
) {
    val t = T.colors
    Column(
        Modifier.fillMaxSize().background(t.bg).statusBarsPadding().navigationBarsPadding()
            .verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TuiButton("< ret", "Retour", onBack)
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Mono("tiroir:~$ cfg", size = 11.sp, color = t.accent)
                Mono("Réglages_", size = 22.sp, weight = FontWeight.ExtraBold)
            }
        }

        SectionRule("destination")
        Mono("out → $folderLabel", size = 12.sp, color = t.muted, lineHeight = 18.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TuiButton("[ choisir un dossier ]", "Choisir le dossier de téléchargement", onPickFolder, kind = BtnKind.AccentOutline)
            if (customFolder) TuiButton("[ défaut ]", "Revenir au dossier par défaut", onResetFolder)
        }

        SectionRule("raccourci")
        Mono(
            "Instagram n'affiche pas Tiroir dans son menu Partager. Copie le lien du post, tire le volet des réglages rapides et touche la tuile Tiroir : le téléchargement part sans quitter l'app.",
            size = 12.sp, color = t.muted, lineHeight = 18.sp,
        )
        run {
            val ctx = androidx.compose.ui.platform.LocalContext.current
            TuiButton("[ ajouter la tuile ]", "Ajouter la tuile Tiroir aux réglages rapides", {
                val asked = ClipboardTileService.requestAdd(ctx) { msg ->
                    android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_SHORT).show()
                }
                if (!asked) android.widget.Toast.makeText(ctx, "Volet des réglages rapides → crayon → fais glisser Tiroir", android.widget.Toast.LENGTH_LONG).show()
            }, kind = BtnKind.AccentOutline)
        }

        SectionRule("apparence")
        Row(
            Modifier.fillMaxWidth().height(52.dp).background(t.surface).border(1.dp, t.line, RectangleShape)
                .semantics { contentDescription = "Apparence, thème actuel $themeName"; role = Role.Button }
                .clickable(role = Role.Button, onClick = onOpenAppearance).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Mono("thème", Modifier.weight(1f), size = 13.sp)
            Mono("$themeName ▸", size = 13.sp, color = t.accent)
        }

        SectionRule("téléchargements")
        Mono("dl simultanés", size = 13.sp)
        Row {
            (1..DownloadPrefs.MAX_CONCURRENT).forEach { n ->
                TuiChip("$n", prefs.maxConcurrent == n, "$n téléchargement${if (n > 1) "s" else ""} simultané${if (n > 1) "s" else ""}", { onMaxConcurrent(n) })
            }
        }
        Mono("vitesse max", size = 13.sp)
        val steps = DownloadPrefs.SPEED_STEPS
        Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
            steps.chunked(4).forEach { row ->
                Row {
                    row.forEach { k -> TuiChip(speedLabel(k), prefs.maxSpeedKBps == k, "Vitesse maximale ${if (k == 0) "illimitée" else speedLabel(k)}", { onMaxSpeed(k) }) }
                }
            }
        }
        Mono(
            "actuel : ${prefs.maxConcurrent} en parallèle · ${if (prefs.maxSpeedKBps == 0) "débit illimité" else "≤ " + speedLabel(prefs.maxSpeedKBps) + " au total"}",
            size = 11.sp, color = t.muted, lineHeight = 17.sp,
        )
    }
}
