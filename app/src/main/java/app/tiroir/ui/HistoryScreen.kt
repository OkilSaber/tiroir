package app.tiroir.ui

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.ui.platform.LocalConfiguration
import app.tiroir.download.TaskStatus
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tiroir.data.DownloadedMedia
import app.tiroir.download.ActiveDownload
import app.tiroir.download.DownloadUiState
import app.tiroir.extract.MediaType
import coil3.compose.AsyncImage
import java.util.Locale

fun MediaType.label(): String = when (this) {
    MediaType.VIDEO -> "Vidéo"
    MediaType.PHOTO -> "Photo"
    MediaType.GIF -> "GIF"
    MediaType.AUDIO_SPACE -> "Space"
}

/** Étiquette courte des filtres (maquette : *tout / vid / img / space / gif). */
private fun MediaFilter.short() = when (this) {
    MediaFilter.ALL -> "tout"
    MediaFilter.VIDEOS -> "vid"
    MediaFilter.PHOTOS -> "img"
    MediaFilter.SPACES -> "space"
    MediaFilter.GIFS -> "gif"
}

/** Taille compacte « 24.8M », « 3.2G ». */
fun compactSize(bytes: Long): String = when {
    bytes >= 1L shl 30 -> String.format(Locale.US, "%.1fG", bytes / 1073741824.0)
    bytes >= 1L shl 20 -> String.format(Locale.US, "%.1fM", bytes / 1048576.0)
    bytes >= 1024 -> String.format(Locale.US, "%.0fK", bytes / 1024.0)
    else -> "${bytes}o"
}

/** Taille en français : « 23,4 Mo ». */
fun sizeFr(bytes: Long): String = when {
    bytes >= 1L shl 30 -> String.format(Locale.FRANCE, "%.1f Go", bytes / 1073741824.0)
    bytes >= 1L shl 20 -> String.format(Locale.FRANCE, "%.1f Mo", bytes / 1048576.0)
    bytes >= 1024 -> String.format(Locale.FRANCE, "%.0f Ko", bytes / 1024.0)
    else -> "$bytes o"
}

fun clock(ms: Long): String {
    val s = ms / 1000
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, sec) else String.format(Locale.US, "%d:%02d", m, sec)
}

/** Étiquette de tuile : badge de plateforme discret + format (ex. « IG MP4 », « X JPG ×3 »). */
fun tileTag(m: DownloadedMedia, count: Int = 1): String = "${m.platform.badge} ${formatTag(m, count)}"

fun formatTag(m: DownloadedMedia, count: Int = 1): String = when (m.type) {
    MediaType.AUDIO_SPACE -> "SPACE"
    MediaType.GIF -> "GIF"
    MediaType.PHOTO -> {
        val ext = m.fileName.substringAfterLast('.', "jpg").uppercase().let { if (it == "JPEG") "JPG" else it }
        if (count > 1) "$ext ×$count" else ext
    }
    MediaType.VIDEO -> m.fileName.substringAfterLast('.', "mp4").uppercase()
}

/** Vignette de la grille : photos d'un même tweet regroupées. */
private class Cell(val media: DownloadedMedia, val count: Int, val members: List<DownloadedMedia>)

private fun buildCells(items: List<DownloadedMedia>): List<Cell> {
    val seen = HashSet<String>()
    val out = ArrayList<Cell>()
    for (m in items) {
        if (m.type == MediaType.PHOTO) {
            if (!seen.add(m.tweetId)) continue
            val group = items.filter { it.type == MediaType.PHOTO && it.tweetId == m.tweetId }
            out += Cell(group.last(), group.size, group)
        } else out += Cell(m, 1, listOf(m))
    }
    return out
}

@Composable
fun HistoryScreen(
    items: List<DownloadedMedia>,
    totalCount: Int,
    totalBytes: Long,
    folderLabel: String,
    filter: MediaFilter,
    download: DownloadUiState,
    speedLimitKBps: Int,
    onFilter: (MediaFilter) -> Unit,
    onOpen: (DownloadedMedia) -> Unit,
    onDeleteMany: (List<DownloadedMedia>, () -> Unit) -> Unit,
    onSubmitLink: (String) -> Unit,
    onCancel: (String) -> Unit,
    onPause: (String) -> Unit,
    onResume: (String) -> Unit,
    onOpenSettings: () -> Unit,
) {
    val t = T.colors
    var showPaste by rememberSaveable { mutableStateOf(false) }
    val cells = remember(items) { buildCells(items) }
    val haptic = LocalHapticFeedback.current
    var selectedIds by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var confirmDelete by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val selectedSet = remember(selectedIds) { selectedIds.toSet() }
    var selectMode by rememberSaveable { mutableStateOf(false) }
    // Le mode sélection est un état à part : tout décocher ne le quitte pas.
    val selecting = selectMode
    // Compteurs et actions : uniquement ce qui est visible dans le filtre courant.
    val visibleSelected = remember(cells, selectedSet) { cells.filter { it.media.id in selectedSet } }
    val selMedias = remember(visibleSelected) { visibleSelected.flatMap { it.members } }
    val selBytes = selMedias.sumOf { it.sizeBytes }
    val allSelected = cells.isNotEmpty() && visibleSelected.size == cells.size
    val gridState = rememberLazyStaggeredGridState()
    val cellsNow by rememberUpdatedState(cells)
    // Seules les tuiles médias sont sélectionnables (pas l'en-tête téléchargements/filtres ni l'état vide).
    val cellIds = remember(cells) { cells.mapTo(HashSet()) { it.media.id } }
    val cellIdsNow by rememberUpdatedState(cellIds)
    val selectingNow by rememberUpdatedState(selecting)
    val selectedNow by rememberUpdatedState(selectedSet)
    var dragging by remember { mutableStateOf(false) }

    fun addSel(id: String) { selectMode = true; if (id !in selectedNow) selectedIds = selectedIds + id }
    fun toggleSel(id: String) { selectedIds = if (id in selectedNow) selectedIds - id else selectedIds + id }
    fun keyAt(p: Offset): String? = gridState.layoutInfo.visibleItemsInfo.firstOrNull {
        p.x >= it.offset.x && p.x < it.offset.x + it.size.width && p.y >= it.offset.y && p.y < it.offset.y + it.size.height
    }?.key?.let { it as? String }?.takeIf { it in cellIdsNow }

    fun exitSel() { selectMode = false; selectedIds = emptyList() }
    BackHandler(enabled = selecting) { exitSel() }

    Box(Modifier.fillMaxSize().background(t.bg)) {
        Column(Modifier.fillMaxSize().statusBarsPadding(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (selecting) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TuiButton("< annuler", "Quitter la sélection", { exitSel() })
                    Column(Modifier.weight(1f)) {
                        Mono("${selMedias.size} sélectionné" + if (selMedias.size > 1) "s" else "", size = 13.sp, weight = FontWeight.ExtraBold, maxLines = 1)
                        Mono(sizeFr(selBytes), size = 11.sp, color = t.muted, maxLines = 1)
                    }
                    TuiButton(
                        "[tout]",
                        if (allSelected) "Tout désélectionner" else "Tout sélectionner",
                        { selectedIds = if (allSelected) selectedIds - cells.map { it.media.id }.toSet() else (selectedIds + cells.map { it.media.id }).distinct() },
                        kind = if (allSelected) BtnKind.AccentOutline else BtnKind.Outline,
                    )
                }
            } else {
            Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, top = 12.dp), verticalAlignment = Alignment.Bottom) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Mono("tiroir:~$ ls -t", size = 12.sp, color = t.accent)
                    Mono("Téléchargés_", size = 28.sp, weight = FontWeight.ExtraBold, letterSpacing = (-0.8).sp, maxLines = 1)
                }
                TuiButton("[cfg]", "Réglages", onOpenSettings)
            }
            }

            run {
                // Une seule grille, toujours : l'en-tête (téléchargements + filtres) défile avec les médias.
                LazyVerticalStaggeredGrid(
                    columns = StaggeredGridCells.Fixed(2),
                    state = gridState,
                    userScrollEnabled = !dragging,
                    modifier = Modifier.fillMaxSize()
                        .pointerInput(Unit) {
                            detectTapGestures { p ->
                                val id = keyAt(p) ?: return@detectTapGestures
                                if (selectingNow) toggleSel(id)
                                else cellsNow.firstOrNull { it.media.id == id }?.let { onOpen(it.media) }
                            }
                        }
                        .pointerInput(Unit) {
                            detectDragGesturesAfterLongPress(
                                onDragStart = { p ->
                                    keyAt(p)?.let { haptic.performHapticFeedback(HapticFeedbackType.LongPress); addSel(it); dragging = true }
                                },
                                onDrag = { change, _ ->
                                    change.consume()
                                    keyAt(change.position)?.let(::addSel)
                                },
                                onDragEnd = { dragging = false },
                                onDragCancel = { dragging = false },
                            )
                        },
                    contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 120.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalItemSpacing = 8.dp,
                ) {
                    // En-tête pleine largeur dans le flux scrollable : téléchargements (repliables) + filtres.
                    item(key = KEY_HEADER, span = StaggeredGridItemSpan.FullLine) {
                        Column(Modifier.padding(bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Downloads(download, speedLimitKBps, onCancel, onPause, onResume)
                            Row(Modifier.horizontalScroll(rememberScrollState())) {
                                MediaFilter.entries.forEach { f ->
                                    TuiChip(
                                        (if (f == filter) "*" else "") + f.short(), f == filter,
                                        "Filtrer : ${f.label}", { onFilter(f) },
                                    )
                                }
                            }
                        }
                    }
                    if (cells.isEmpty()) {
                        item(key = KEY_EMPTY, span = StaggeredGridItemSpan.FullLine) {
                            val h = LocalConfiguration.current.screenHeightDp.dp * 0.62f
                            Box(Modifier.fillMaxWidth().height(h)) {
                                EmptyState(filtered = totalCount > 0, filter = filter, onReset = { onFilter(MediaFilter.ALL) })
                            }
                        }
                    }
                    items(cells, key = { it.media.id }) { c ->
                        val id = c.media.id
                        Tile(
                            c, selecting = selecting, selected = id in selectedSet,
                            onTap = { if (selecting) toggleSel(id) else onOpen(c.media) },
                            onHold = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                if (selecting) toggleSel(id) else addSel(id)
                            },
                        )
                    }
                }
            }
        }

        // Barre flottante
        Row(
            Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(start = 18.dp, end = 18.dp, bottom = 18.dp)
                .fillMaxWidth().background(t.surface).border(1.dp, t.line, RectangleShape)
                .padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (selecting) {
                Column(Modifier.weight(1f)) {
                    Mono("${selMedias.size} sél. · ${sizeFr(selBytes)}", size = 11.sp, color = t.muted, maxLines = 1, lineHeight = 15.sp)
                }
                TuiButton(
                    "[ rm ${selMedias.size} ]", "Supprimer les ${selMedias.size} médias sélectionnés",
                    { confirmDelete = true }, enabled = selMedias.isNotEmpty(), kind = BtnKind.Danger,
                )
            } else {
            Column(Modifier.weight(1f)) {
                Mono("out → $folderLabel", size = 11.sp, color = t.muted, maxLines = 1, overflow = TextOverflow.Ellipsis, lineHeight = 15.sp)
                Mono("$totalCount obj · ${compactSize(totalBytes)}", size = 11.sp, color = t.muted, lineHeight = 15.sp)
            }
            TuiButton("[ coller un lien ]", "Coller un lien à télécharger", { showPaste = true }, kind = BtnKind.Accent)
            }
        }
    }

    if (confirmDelete && selMedias.isNotEmpty()) {
        val n = selMedias.size
        TuiDialog(title = "supprimer", onDismiss = { if (!deleting) confirmDelete = false }) {
            Mono(
                "Supprimer $n média" + (if (n > 1) "s" else "") + " (${sizeFr(selBytes)}) ? Les fichiers seront effacés du téléphone.",
                size = 13.sp, lineHeight = 19.sp,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                TuiButton("[ annuler ]", "Annuler la suppression", { confirmDelete = false }, Modifier.weight(1f), enabled = !deleting)
                TuiButton(
                    "[ supprimer $n ]", "Supprimer définitivement $n média" + if (n > 1) "s" else "",
                    {
                        deleting = true
                        onDeleteMany(selMedias) { deleting = false; confirmDelete = false; exitSel() }
                    },
                    Modifier.weight(1.4f), kind = BtnKind.Danger, enabled = !deleting,
                )
            }
        }
    }

    if (showPaste) {
        PasteDialog(onDismiss = { showPaste = false }, onSubmit = { onSubmitLink(it); showPaste = false })
    }
}

private const val KEY_HEADER = "__downloads_header"
private const val KEY_EMPTY = "__empty_state"
private const val UI_PREFS = "tiroir_ui"
private const val K_DL_COLLAPSED = "downloads_collapsed"

/** Résumé d'une ligne (zone repliée) : « ▶ 2 en cours · ❚❚ 1 en pause · … 1 en file · 37% ». */
private fun downloadsSummary(list: List<ActiveDownload>): String {
    val parts = ArrayList<String>()
    val run = list.count { it.status == TaskStatus.RUNNING }
    val paused = list.count { it.status == TaskStatus.PAUSED }
    val queued = list.count { it.status == TaskStatus.QUEUED }
    if (run > 0) parts += "▶ $run en cours"
    if (paused > 0) parts += "❚❚ $paused en pause"
    if (queued > 0) parts += "… $queued en file"
    val known = list.filter { it.totalBytes > 0 }
    val total = known.sumOf { it.totalBytes }
    if (total > 0) parts += "${(known.sumOf { it.doneBytes.coerceAtMost(it.totalBytes) } * 100 / total)}%"
    return parts.joinToString(" · ")
}

@Composable
private fun Downloads(
    state: DownloadUiState,
    limitKBps: Int,
    onCancel: (String) -> Unit,
    onPause: (String) -> Unit,
    onResume: (String) -> Unit,
) {
    val t = T.colors
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE) }
    var collapsed by rememberSaveable { mutableStateOf(prefs.getBoolean(K_DL_COLLAPSED, false)) }
    val actives = state.actives
    var dismissed by rememberSaveable { mutableStateOf<String?>(null) }
    if (actives.isNotEmpty()) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionRule("dl (${actives.size})", Modifier.weight(1f))
                TuiButton(
                    if (collapsed) "[+]" else "[−]",
                    if (collapsed) "Déplier les téléchargements" else "Replier les téléchargements",
                    {
                        collapsed = !collapsed
                        prefs.edit().putBoolean(K_DL_COLLAPSED, collapsed).apply()
                    },
                    size = 12.sp,
                )
            }
            if (collapsed) {
                Mono(downloadsSummary(actives), size = 12.sp, color = t.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            } else {
                actives.forEachIndexed { i, a ->
                    TuiBox(
                        "dl ${i + 1}/${actives.size}",
                        borderColor = if (a.status == TaskStatus.RUNNING) t.accent else t.line,
                        labelColor = if (a.status == TaskStatus.RUNNING) t.accent else t.muted,
                    ) { ActiveRow(a, limitKBps, onCancel, onPause, onResume) }
                }
            }
        }
    }
    val err = state.lastError
    if (actives.none { it.status == TaskStatus.RUNNING } && err != null && err != dismissed) {
        TuiBox("erreur", borderColor = t.danger) {
            Mono(err, size = 12.sp, color = t.danger)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TuiButton("[ ok ]", "Fermer le message d'erreur", { dismissed = err })
            }
        }
    }
}

@Composable
private fun ActiveRow(
    a: ActiveDownload,
    limitKBps: Int,
    onCancel: (String) -> Unit,
    onPause: (String) -> Unit,
    onResume: (String) -> Unit,
) {
    val t = T.colors
    val frac = a.fraction
    val running = a.status == TaskStatus.RUNNING
    val prefix = if (running) spinnerFrame() + " " else ""
    Mono(
        prefix + a.title + if (a.itemCount > 1) " (${a.itemIndex}/${a.itemCount})" else "",
        size = 14.sp, weight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
        color = if (running) t.text else t.muted,
    )
    Mono(
        if (frac != null) asciiBar(frac) + " " + (frac * 100).toInt() + "%" else "░░░░░░░░░░░░░░░░░░░░░░░░ …",
        size = 15.sp, color = if (running) t.accent else t.muted, letterSpacing = (-0.4).sp, maxLines = 1,
    )
    if (a.doneBytes > 0 || running) {
        val done = compactSize(a.doneBytes).dropLast(1)
        val sizes = if (a.totalBytes > 0) "$done/${compactSize(a.totalBytes)}" else compactSize(a.doneBytes)
        val cap = if (limitKBps > 0) " ≤ ${compactSize(limitKBps * 1024L)}" else ""
        val speed = if (running && a.speedBytesPerSec > 0) " · ${compactSize(a.speedBytesPerSec)}/s$cap" else ""
        val eta = if (running && a.totalBytes > 0 && a.speedBytesPerSec > 0) {
            val sec = (a.totalBytes - a.doneBytes) / a.speedBytesPerSec
            String.format(Locale.US, " · eta %02d:%02d", sec / 60, sec % 60)
        } else ""
        val kind = if (a.title.contains(" · ")) " · " + a.title.substringAfterLast(" · ").lowercase() else ""
        Mono(sizes + speed + eta + kind, size = 12.sp, color = t.muted)
    }
    a.error?.let { Mono("! $it", size = 12.sp, color = t.danger, maxLines = 2, overflow = TextOverflow.Ellipsis) }
    val pct = frac?.let { " ${(it * 100).toInt()}%" } ?: ""
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Mono(
            when (a.status) {
                TaskStatus.RUNNING -> "▶ en cours$pct"
                TaskStatus.PAUSED -> "❚❚ en pause$pct"
                TaskStatus.QUEUED -> "… en file"
            },
            Modifier.weight(1f), size = 12.sp, weight = FontWeight.ExtraBold, maxLines = 1,
            color = when (a.status) {
                TaskStatus.RUNNING -> t.accent
                TaskStatus.PAUSED -> t.text
                TaskStatus.QUEUED -> t.muted
            },
        )
        if (a.status == TaskStatus.PAUSED) {
            TuiButton("[ reprendre ]", "Reprendre le téléchargement ${a.title}", { onResume(a.taskId) }, kind = BtnKind.AccentOutline, size = 12.sp)
        } else {
            TuiButton("[ pause ]", "Mettre en pause le téléchargement ${a.title}", { onPause(a.taskId) }, size = 12.sp)
        }
        TuiButton("[x]", "Annuler le téléchargement ${a.title}", { onCancel(a.taskId) }, kind = BtnKind.Danger, size = 12.sp)
    }
}

@Composable
private fun Tile(c: Cell, selecting: Boolean, selected: Boolean, onTap: () -> Unit, onHold: () -> Unit) {
    val t = T.colors
    val m = c.media
    val ratio = when {
        m.type == MediaType.AUDIO_SPACE -> 1.35f
        m.width != null && m.height != null && m.height > 0 -> (m.width.toFloat() / m.height).coerceIn(0.66f, 1.6f)
        else -> 1f
    }
    val who = "@" + m.authorHandle.removePrefix("@").ifBlank { m.authorName }
    val desc = "${m.type.label()} de $who" + (if (c.count > 1) ", ${c.count} photos" else "") + (if (selecting) "" else ", ouvrir")
    Box(
        Modifier.fillMaxWidth().aspectRatioCompat(ratio).background(t.surface)
            .border(if (selected) 2.dp else 1.dp, if (selected) t.accent else t.line, RectangleShape)
            .semantics(mergeDescendants = true) {
                contentDescription = desc
                if (selecting) {
                    stateDescription = if (selected) "sélectionné" else "non sélectionné"
                    this.selected = selected
                }
                onClick(label = if (selecting) (if (selected) "Désélectionner" else "Sélectionner") else "Ouvrir") { onTap(); true }
                onLongClick(label = "Sélectionner") { onHold(); true }
            },
    ) {
        if (m.type == MediaType.AUDIO_SPACE && m.thumbnailUrl == null) {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                Mono(asciiWave(m.id), size = 18.sp, color = t.accent, letterSpacing = (-1).sp, maxLines = 1)
            }
        } else {
            Box(Modifier.fillMaxSize()) {
                val model = m.thumbnailUrl ?: m.contentUri.takeIf { m.type == MediaType.PHOTO || m.type == MediaType.GIF }
                AsyncImage(model, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
        }
        Mono(
            tileTag(m, c.count), Modifier.align(Alignment.TopStart).background(t.bg).padding(horizontal = 6.dp, vertical = 3.dp),
            size = 10.sp, color = t.accent, weight = FontWeight.ExtraBold,
        )
        Row(
            Modifier.align(Alignment.BottomStart).fillMaxWidth().background(t.bg.copy(alpha = 0.82f)).padding(horizontal = 8.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Mono(who, Modifier.weight(1f, fill = false), size = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val d = m.durationMs
            if (d != null && d > 0 && m.type != MediaType.PHOTO) Mono(clock(d), size = 11.sp)
        }
        if (selected) Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.35f)))
        if (selecting) {
            Mono(
                if (selected) "[x]" else "[ ]",
                Modifier.align(Alignment.TopEnd).padding(4.dp).background(t.bg).padding(horizontal = 6.dp, vertical = 3.dp),
                size = 13.sp, weight = FontWeight.ExtraBold, color = if (selected) t.accent else t.muted,
            )
        }
    }
}

private fun Modifier.aspectRatioCompat(r: Float) = this.then(Modifier.aspectRatio(r))

@Composable
private fun EmptyState(filtered: Boolean, filter: MediaFilter, onReset: () -> Unit) {
    val t = T.colors
    Column(
        // Dans la grille (contentPadding 18dp) : 10dp de plus = 28dp du bord, comme avant.
        Modifier.fillMaxSize().padding(horizontal = 10.dp).padding(bottom = 110.dp),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.Start,
    ) {
        if (filtered) {
            Mono("aucun résultat pour « ${filter.short()} »", size = 14.sp, weight = FontWeight.SemiBold)
            Box(Modifier.height(12.dp))
            TuiButton("[ *tout ]", "Afficher tous les médias", onReset, kind = BtnKind.AccentOutline)
        } else {
            Mono("┌────────────────┐\n│  (tiroir vide) │\n└────────────────┘", size = 13.sp, color = t.accent, lineHeight = 18.sp)
            Box(Modifier.height(14.dp))
            Mono("aucun téléchargement", size = 15.sp, weight = FontWeight.SemiBold)
            Box(Modifier.height(10.dp))
            Mono(
                "1. ouvre un post dans X ou Instagram\n2. partager → Tiroir\n3. le média arrive ici\n\nou colle un lien avec le bouton en bas.",
                size = 12.sp, color = t.muted, lineHeight = 18.sp,
            )
        }
    }
}

@Composable
private fun PasteDialog(onDismiss: () -> Unit, onSubmit: (String) -> Unit) {
    val ctx = LocalContext.current
    val t = T.colors
    var link by remember {
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = runCatching { cm.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString() }.getOrNull().orEmpty()
        mutableStateOf(if (app.tiroir.extract.Extractors.findUrl(clip) != null) clip.trim() else "")
    }
    TuiDialog(title = "coller un lien", onDismiss = onDismiss) {
        Mono("lien d'un post X (ou Space) ou d'un post Instagram", size = 12.sp, color = t.muted)
        BasicTextField(
            value = link, onValueChange = { link = it },
            textStyle = androidx.compose.ui.text.TextStyle(color = t.text, fontSize = 13.sp, fontFamily = Mono),
            cursorBrush = SolidColor(t.accent),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go, keyboardType = KeyboardType.Uri),
            keyboardActions = KeyboardActions(onGo = { if (link.isNotBlank()) onSubmit(link) }),
            modifier = Modifier.fillMaxWidth().height(96.dp).background(t.surface).border(1.dp, t.line, RectangleShape).padding(10.dp)
                .semantics { contentDescription = "Lien à télécharger" },
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            TuiButton("[ annuler ]", "Annuler", onDismiss, Modifier.weight(1f))
            TuiButton("[ télécharger ]", "Télécharger ce lien", { onSubmit(link) }, Modifier.weight(1.4f), kind = BtnKind.Accent, enabled = link.isNotBlank())
        }
    }
}
