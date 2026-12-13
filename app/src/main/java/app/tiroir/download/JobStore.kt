package app.tiroir.download

import android.content.Context
import android.util.Log
import app.tiroir.extract.MediaItem
import app.tiroir.extract.MediaType
import app.tiroir.extract.Platform
import app.tiroir.extract.TweetInfo
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors

/**
 * Tâche persistée (un partage). Immuable : chaque modification passe par [JobStore.update].
 *
 * Reprise :
 * - [itemIndex] = média en cours (0-based) ; les précédents sont déjà publiés ([savedIds]).
 * - Le média en cours s'écrit dans `filesDir/partial/<taskId>_<itemIndex>.part`.
 * - HTTP simple : la reprise part de la taille du fichier partiel ; [etag]/[lastModified]/[itemTotal]
 *   valident que le fichier distant n'a pas changé.
 * - HLS : ([hlsSegments], [hlsBytes]) = nombre de segments entièrement écrits et taille du partiel à
 *   ce moment-là (toujours écrits ensemble) ; à la reprise on tronque à [hlsBytes].
 * - [partDone] : le partiel est complet, il ne reste qu'à le publier.
 * - [finalizingId]/[finalizingUri] : publication vers le dossier final en cours (pour ne pas
 *   dupliquer ni laisser d'orphelin si l'app est tuée pendant la copie).
 */
data class DownloadJob(
    val taskId: String,
    val text: String,
    val createdAt: Long,
    val status: TaskStatus = TaskStatus.QUEUED,
    val title: String = "",
    val info: TweetInfo? = null,
    val itemIndex: Int = 0,
    val savedIds: List<String> = emptyList(),
    val hlsSegments: Int = 0,
    val hlsBytes: Long = 0,
    val etag: String? = null,
    val lastModified: String? = null,
    val itemTotal: Long = -1,
    val partDone: Boolean = false,
    val finalizingId: String? = null,
    val finalizingUri: String? = null,
    val doneBytes: Long = 0,
    val totalBytes: Long = -1,
    val error: String? = null,
    /** Non persisté. */
    val speed: Long = 0,
) {
    fun toActive() = ActiveDownload(
        taskId = taskId,
        title = title,
        doneBytes = doneBytes,
        totalBytes = totalBytes,
        speedBytesPerSec = if (status == TaskStatus.RUNNING) speed else 0,
        itemIndex = (itemIndex + 1).coerceAtMost(info?.media?.size ?: 1),
        itemCount = info?.media?.size ?: 1,
        status = status,
        error = error,
    )

    /** Remet à zéro l'état de reprise du média courant. */
    fun resetPart() = copy(hlsSegments = 0, hlsBytes = 0, etag = null, lastModified = null, itemTotal = -1, partDone = false)

    fun toJson(): JSONObject = JSONObject().apply {
        put("taskId", taskId)
        put("text", text)
        put("createdAt", createdAt)
        put("status", status.name)
        put("title", title)
        info?.let { put("info", it.toJson()) }
        put("itemIndex", itemIndex)
        put("savedIds", JSONArray(savedIds))
        put("hlsSegments", hlsSegments)
        put("hlsBytes", hlsBytes)
        etag?.let { put("etag", it) }
        lastModified?.let { put("lastModified", it) }
        put("itemTotal", itemTotal)
        put("partDone", partDone)
        finalizingId?.let { put("finalizingId", it) }
        finalizingUri?.let { put("finalizingUri", it) }
        put("doneBytes", doneBytes)
        put("totalBytes", totalBytes)
        error?.let { put("error", it) }
    }

    companion object {
        fun fromJson(o: JSONObject) = DownloadJob(
            taskId = o.getString("taskId"),
            text = o.optString("text"),
            createdAt = o.optLong("createdAt"),
            status = runCatching { TaskStatus.valueOf(o.getString("status")) }.getOrDefault(TaskStatus.QUEUED),
            title = o.optString("title"),
            info = o.optJSONObject("info")?.let { tweetFromJson(it) },
            itemIndex = o.optInt("itemIndex"),
            savedIds = o.optJSONArray("savedIds")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList(),
            hlsSegments = o.optInt("hlsSegments"),
            hlsBytes = o.optLong("hlsBytes"),
            etag = o.optStringOrNull("etag"),
            lastModified = o.optStringOrNull("lastModified"),
            itemTotal = o.optLong("itemTotal", -1),
            partDone = o.optBoolean("partDone"),
            finalizingId = o.optStringOrNull("finalizingId"),
            finalizingUri = o.optStringOrNull("finalizingUri"),
            doneBytes = o.optLong("doneBytes"),
            totalBytes = o.optLong("totalBytes", -1),
            error = o.optStringOrNull("error"),
        )
    }
}

private fun JSONObject.optStringOrNull(k: String): String? = if (has(k) && !isNull(k)) getString(k) else null

internal fun TweetInfo.toJson(): JSONObject = JSONObject().apply {
    put("id", id)
    put("authorHandle", authorHandle)
    put("authorName", authorName)
    put("text", text)
    put("sourceUrl", sourceUrl)
    put("media", JSONArray().also { a -> media.forEach { a.put(it.toJson()) } })
    put("platform", platform.name)
}

internal fun MediaItem.toJson(): JSONObject = JSONObject().apply {
    put("url", url)
    put("type", type.name)
    put("fileName", fileName)
    put("mimeType", mimeType)
    put("isHls", isHls)
    durationMs?.let { put("durationMs", it) }
    width?.let { put("width", it) }
    height?.let { put("height", it) }
    thumbnailUrl?.let { put("thumbnailUrl", it) }
}

internal fun tweetFromJson(o: JSONObject): TweetInfo = TweetInfo(
    id = o.optString("id"),
    authorHandle = o.optString("authorHandle"),
    authorName = o.optString("authorName"),
    text = o.optString("text"),
    sourceUrl = o.optString("sourceUrl"),
    media = o.optJSONArray("media")?.let { a ->
        (0 until a.length()).map { i ->
            val m = a.getJSONObject(i)
            MediaItem(
                url = m.getString("url"),
                type = runCatching { MediaType.valueOf(m.getString("type")) }.getOrDefault(MediaType.VIDEO),
                fileName = m.optString("fileName"),
                mimeType = m.optString("mimeType"),
                isHls = m.optBoolean("isHls"),
                durationMs = if (m.has("durationMs")) m.getLong("durationMs") else null,
                width = if (m.has("width")) m.getInt("width") else null,
                height = if (m.has("height")) m.getInt("height") else null,
                thumbnailUrl = m.optStringOrNull("thumbnailUrl"),
            )
        }
    } ?: emptyList(),
    // Absent des jobs.json antérieurs : X.
    platform = Platform.parse(if (o.has("platform")) o.optString("platform") else null),
)

/**
 * File d'attente persistée dans filesDir/jobs.json (en file + en cours + en pause).
 * Écriture atomique (fichier temporaire + rename) sur un thread dédié, immédiate aux transitions
 * et au plus toutes les [PROGRESS_WRITE_MS] pour la progression. Chaque modification est aussi
 * publiée dans [DownloadState] pour l'UI.
 */
class JobStore(context: Context) {
    private val file = File(context.filesDir, "jobs.json")
    val partialDir = File(context.filesDir, "partial")
    private val lock = Any()
    private val jobs = LinkedHashMap<String, DownloadJob>()
    private val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "tiroir-jobs").apply { isDaemon = true } }
    @Volatile private var lastWriteMs = 0L
    @Volatile private var dirty = false

    /** Vrai tant que les notifications « en pause » n'ont pas été reposées depuis le démarrage du processus. */
    @Volatile var pausedNotifsPending = true

    init {
        load()
        publish()
    }

    fun all(): List<DownloadJob> = synchronized(lock) { jobs.values.toList() }

    fun get(taskId: String): DownloadJob? = synchronized(lock) { jobs[taskId] }

    fun add(job: DownloadJob) {
        synchronized(lock) { jobs[job.taskId] = job }
        changed(force = true)
    }

    /** Modifie la tâche si elle existe encore ; renvoie la nouvelle valeur (null si supprimée). */
    fun update(taskId: String, force: Boolean = true, f: (DownloadJob) -> DownloadJob): DownloadJob? {
        val next = synchronized(lock) {
            val cur = jobs[taskId] ?: return null
            f(cur).also { jobs[taskId] = it }
        }
        changed(force)
        return next
    }

    fun remove(taskId: String) {
        val had = synchronized(lock) { jobs.remove(taskId) != null }
        if (had) changed(force = true)
    }

    fun partFile(taskId: String, itemIndex: Int) = File(partialDir, "${taskId}_$itemIndex.part")

    /** Supprime les fichiers partiels de la tâche (sauf celui de l'index [keep]). */
    fun deleteParts(taskId: String, keep: Int? = null) {
        partialDir.listFiles()?.forEach { f ->
            if (f.name.startsWith(taskId + "_") && (keep == null || f.name != "${taskId}_$keep.part")) f.delete()
        }
    }

    private fun changed(force: Boolean) {
        publish()
        dirty = true
        val now = System.currentTimeMillis()
        if (force || now - lastWriteMs >= PROGRESS_WRITE_MS) flush()
    }

    /** Écrit l'état courant (instantané pris sous verrou, écrit sur le thread dédié). */
    fun flush() {
        if (!dirty) return
        dirty = false
        lastWriteMs = System.currentTimeMillis()
        val snapshot = synchronized(lock) {
            JSONArray().also { a -> jobs.values.forEach { a.put(it.toJson()) } }.toString()
        }
        writer.execute { writeAtomic(snapshot) }
    }

    private fun writeAtomic(content: String) {
        try {
            val tmp = File(file.parentFile, "jobs.json.tmp")
            FileOutputStream(tmp).use { out ->
                out.write(content.toByteArray(Charsets.UTF_8))
                out.flush()
                out.fd.sync()
            }
            if (!tmp.renameTo(file)) Log.w("Tiroir", "jobs.json : rename échoué")
        } catch (e: Exception) {
            Log.w("Tiroir", "jobs.json : écriture impossible", e)
        }
    }

    private fun publish() {
        DownloadState.setTasks(all().map { it.toActive() })
    }

    private fun load() {
        val list = runCatching {
            if (!file.exists()) return@runCatching emptyList()
            val arr = JSONArray(file.readText())
            (0 until arr.length()).mapNotNull { runCatching { DownloadJob.fromJson(arr.getJSONObject(it)) }.getOrNull() }
        }.onFailure { Log.w("Tiroir", "jobs.json illisible", it) }.getOrDefault(emptyList())
        synchronized(lock) {
            list.sortedBy { it.createdAt }.forEach { j ->
                // Une tâche « en cours » au moment du kill redevient « en file » : elle sera relancée.
                jobs[j.taskId] = if (j.status == TaskStatus.RUNNING) j.copy(status = TaskStatus.QUEUED) else j
            }
        }
        // Fichiers partiels orphelins (tâche annulée/terminée dont le nettoyage n'a pas eu lieu).
        val ids = synchronized(lock) { jobs.keys.toSet() }
        partialDir.listFiles()?.forEach { f -> if (f.name.substringBefore('_') !in ids) f.delete() }
    }

    private companion object {
        const val PROGRESS_WRITE_MS = 2_000L
    }
}
