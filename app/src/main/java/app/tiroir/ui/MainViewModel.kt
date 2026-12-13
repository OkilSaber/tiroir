package app.tiroir.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.tiroir.TiroirApp
import app.tiroir.data.DownloadedMedia
import app.tiroir.download.DownloadService
import app.tiroir.download.DownloadState
import app.tiroir.extract.MediaType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class MediaFilter(val label: String, val types: Set<MediaType>?) {
    ALL("Tout", null),
    VIDEOS("Vidéos", setOf(MediaType.VIDEO)),
    PHOTOS("Photos", setOf(MediaType.PHOTO)),
    SPACES("Spaces", setOf(MediaType.AUDIO_SPACE)),
    GIFS("GIF", setOf(MediaType.GIF)),
}

/** Liste aplatie affichée dans le lecteur (pager) ; [index] = page initiale. */
data class ViewerRequest(val items: List<DownloadedMedia>, val index: Int)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val tiroir = app as TiroirApp
    private val repo = tiroir.history
    private val storage = tiroir.storage

    val filter = MutableStateFlow(MediaFilter.ALL)
    val viewer = MutableStateFlow<ViewerRequest?>(null)
    val folderLabel = MutableStateFlow(storage.destinationLabel())
    val customFolder = MutableStateFlow(storage.treeUri() != null)
    val download = DownloadState.state

    // --- Thème ---
    private val themeStore = ThemeStore(app)
    val theme = MutableStateFlow(themeStore.loadActive())
    val savedThemes = MutableStateFlow(themeStore.loadSaved())

    fun setTheme(t: TiroirColors) {
        theme.value = t
        themeStore.saveActive(t)
    }

    fun resetTheme() = setTheme(Presets[0])

    fun saveTheme(name: String) {
        val n = name.trim().ifBlank { "Perso " + (savedThemes.value.size + 1) }
        val s = theme.value.copy(id = "u" + System.currentTimeMillis(), name = n)
        savedThemes.value = savedThemes.value + s
        themeStore.saveSaved(savedThemes.value)
        setTheme(s)
    }

    fun deleteTheme(id: String) {
        savedThemes.value = savedThemes.value.filterNot { it.id == id }
        themeStore.saveSaved(savedThemes.value)
        if (theme.value.id == id) resetTheme()
    }

    fun cancelDownload(taskId: String) = DownloadService.cancel(getApplication(), taskId)
    fun pauseDownload(taskId: String) = DownloadService.pause(getApplication(), taskId)
    fun resumeDownload(taskId: String) = DownloadService.resume(getApplication(), taskId)

    private val all: StateFlow<List<DownloadedMedia>> =
        repo.items.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val totalCount: StateFlow<Int> = all.map { it.size }.stateIn(viewModelScope, SharingStarted.Eagerly, 0)
    val totalBytes: StateFlow<Long> = all.map { l -> l.sumOf { it.sizeBytes } }.stateIn(viewModelScope, SharingStarted.Eagerly, 0L)

    val items: StateFlow<List<DownloadedMedia>> = combine(all, filter) { list, f ->
        f.types?.let { t -> list.filter { it.type in t } } ?: list
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    fun submitLink(text: String) {
        if (text.isNotBlank()) DownloadService.enqueue(getApplication(), text.trim())
    }

    /**
     * Liste aplatie, dans l'ordre et avec le filtre de la bibliothèque : les photos d'un même
     * tweet sont regroupées à la position de leur vignette, dans l'ordre du tweet.
     */
    private fun flatten(list: List<DownloadedMedia>): List<DownloadedMedia> {
        val seen = HashSet<String>()
        val out = ArrayList<DownloadedMedia>()
        for (m in list) {
            if (m.type == MediaType.PHOTO) {
                if (!seen.add(m.tweetId)) continue
                out += list.filter { it.type == MediaType.PHOTO && it.tweetId == m.tweetId }.reversed()
            } else out += m
        }
        return out
    }

    fun open(media: DownloadedMedia) {
        val base = if (items.value.any { it.id == media.id }) items.value else all.value
        val flat = flatten(base)
        viewer.value = ViewerRequest(flat, flat.indexOfFirst { it.id == media.id }.coerceAtLeast(0))
    }

    fun openById(id: String) {
        repo.find(id)?.let(::open)
    }

    fun closeViewer() {
        viewer.value = null
    }

    fun delete(media: DownloadedMedia) {
        viewModelScope.launch {
            repo.delete(media)
            viewer.value?.let { v ->
                val rest = v.items.filterNot { it.id == media.id }
                viewer.value = if (rest.isEmpty()) null else ViewerRequest(rest, v.items.indexOfFirst { it.id == media.id }.coerceIn(0, rest.lastIndex))
            }
        }
    }

    fun deleteMany(medias: List<DownloadedMedia>, onDone: () -> Unit = {}) {
        viewModelScope.launch {
            repo.deleteAll(medias)
            onDone()
        }
    }

    fun setFolder(uri: Uri) {
        storage.setTree(uri)
        refreshFolder()
    }

    fun resetFolder() {
        storage.clearTree()
        refreshFolder()
    }

    private fun refreshFolder() {
        folderLabel.value = storage.destinationLabel()
        customFolder.value = storage.treeUri() != null
    }
}
