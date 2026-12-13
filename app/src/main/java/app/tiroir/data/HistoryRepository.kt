package app.tiroir.data

import android.content.Context
import app.tiroir.storage.StorageManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File

/** Historique persisté dans filesDir/history.json (le plus récent en premier). */
class HistoryRepository(context: Context, private val storage: StorageManager) {
    private val file = File(context.filesDir, "history.json")
    private val thumbsDir = File(context.filesDir, app.tiroir.download.DownloadService.THUMBS_DIR)
    private val mutex = Mutex()
    private val state = MutableStateFlow(load())

    val items: Flow<List<DownloadedMedia>> = state.asStateFlow()

    fun find(id: String): DownloadedMedia? = state.value.firstOrNull { it.id == id }

    /** Médias déjà enregistrés pour ce post (même plateforme, même identifiant). */
    fun forPost(platform: app.tiroir.extract.Platform, postId: String): List<DownloadedMedia> =
        state.value.filter { it.platform == platform && it.tweetId == postId && it.status == DownloadStatus.COMPLETED }

    suspend fun add(media: DownloadedMedia) = mutate { listOf(media) + it.filterNot { m -> m.id == media.id } }

    /** Supprime le fichier puis l'entrée. */
    suspend fun delete(media: DownloadedMedia) {
        withContext(Dispatchers.IO) { storage.delete(media.contentUri); deleteLocalThumb(media) }
        mutate { list -> list.filterNot { it.id == media.id } }
    }

    /** Suppression groupée : fichiers (un fichier absent n'empêche rien), puis une seule écriture de l'historique. */
    suspend fun deleteAll(medias: List<DownloadedMedia>) {
        if (medias.isEmpty()) return
        withContext(Dispatchers.IO) { medias.forEach { storage.delete(it.contentUri); deleteLocalThumb(it) } }
        val ids = medias.mapTo(HashSet()) { it.id }
        mutate { list -> list.filterNot { it.id in ids } }
    }

    /** Vignette copiée localement (vidéos Instagram) : supprimée avec le média. */
    private fun deleteLocalThumb(media: DownloadedMedia) {
        val uri = media.thumbnailUrl ?: return
        if (!uri.startsWith("file:")) return
        val f = runCatching { File(java.net.URI(uri)) }.getOrNull() ?: return
        if (f.parentFile?.canonicalPath == thumbsDir.canonicalPath) f.delete()
    }

    private suspend fun mutate(block: (List<DownloadedMedia>) -> List<DownloadedMedia>) {
        mutex.withLock {
            val next = block(state.value)
            withContext(Dispatchers.IO) {
                val arr = JSONArray()
                next.forEach { arr.put(it.toJson()) }
                val tmp = File(file.parentFile, "history.json.tmp")
                tmp.writeText(arr.toString())
                tmp.renameTo(file)
            }
            state.value = next
        }
    }

    private fun load(): List<DownloadedMedia> = runCatching {
        if (!file.exists()) return emptyList()
        val arr = JSONArray(file.readText())
        (0 until arr.length()).map { DownloadedMedia.fromJson(arr.getJSONObject(it)) }
    }.getOrDefault(emptyList())
}
