package app.tiroir.download

import android.net.Uri
import app.tiroir.extract.ExtractionException
import app.tiroir.extract.HlsDownloader
import app.tiroir.extract.MediaItem
import app.tiroir.storage.StorageManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile

class DownloadResult(val uri: Uri, val displayName: String, val sizeBytes: Long)

/** Point de reprise du média courant (voir [DownloadJob]). */
data class ResumeState(
    val hlsSegments: Int = 0,
    val hlsBytes: Long = 0,
    val etag: String? = null,
    val lastModified: String? = null,
    val total: Long = -1,
)

/** L'URL du média n'est plus valable (401/403/404/410) : il faut ré-extraire le post. */
class UrlExpiredException(val code: Int) : IOException("Téléchargement refusé (HTTP $code)")

/** Agrège la progression et la publie au plus ~2 fois par seconde. */
class ProgressTracker(
    private val taskId: String,
    private val title: String,
    private val index: Int,
    private val count: Int,
    private val sink: (ActiveDownload) -> Unit,
) {
    private var lastEmitNs = 0L
    private var lastBytes = 0L
    private var speed = 0L

    fun report(done: Long, total: Long) {
        val now = System.nanoTime()
        if (lastEmitNs != 0L && now - lastEmitNs < MIN_INTERVAL_NS) return
        if (lastEmitNs != 0L) {
            val dt = (now - lastEmitNs) / 1e9
            val inst = ((done - lastBytes) / dt).toLong().coerceAtLeast(0)
            speed = if (speed == 0L) inst else (speed * 0.5 + inst * 0.5).toLong()
        }
        lastEmitNs = now
        lastBytes = done
        sink(ActiveDownload(taskId, title, done, total, speed, index, count))
    }

    private companion object {
        const val MIN_INTERVAL_NS = 500_000_000L
    }
}

/**
 * Télécharge un média dans un fichier partiel stable (reprenable), puis le publie vers la
 * destination finale (SAF / MediaStore / dossier app) une fois complet.
 */
class MediaDownloader(private val http: OkHttpClient, private val storage: StorageManager) {

    /**
     * Complète [part] à partir de [resume]. [onCheckpoint] reçoit le nouveau point de reprise
     * (validateurs HTTP dès la réponse, ou fin de chaque segment HLS).
     * Lève [UrlExpiredException] si l'URL a expiré.
     */
    suspend fun downloadToPart(
        item: MediaItem,
        part: File,
        resume: ResumeState,
        tracker: ProgressTracker,
        onCheckpoint: (ResumeState) -> Unit,
    ) = withContext(Dispatchers.IO) {
        part.parentFile?.mkdirs()
        try {
            if (item.isHls) hlsToPart(item.url, part, resume, tracker, onCheckpoint)
            else directToPart(item.url, part, resume, tracker, onCheckpoint)
        } catch (e: IOException) {
            throw if (e.message.isNullOrBlank()) IOException("Erreur réseau", e) else e
        }
    }

    private suspend fun hlsToPart(url: String, part: File, resume: ResumeState, tracker: ProgressTracker, onCheckpoint: (ResumeState) -> Unit) {
        var segs = resume.hlsSegments
        var bytes = if (segs > 0) resume.hlsBytes else 0L
        if (segs > 0 && (!part.exists() || part.length() < bytes)) { segs = 0; bytes = 0 } // partiel perdu
        for (attempt in 0..1) {
            // Tronque au dernier segment complet : ce qui suit a pu être écrit à moitié.
            truncate(part, bytes)
            try {
                FileOutputStream(part, true).use { fos ->
                    val out = ThrottledOutputStream(fos, currentCoroutineContext()[Job])
                    HlsDownloader.download(
                        url, out, { d, t -> tracker.report(d, t) },
                        startSegment = segs, startBytes = bytes,
                        onSegmentDone = { n, b -> onCheckpoint(ResumeState(hlsSegments = n, hlsBytes = b)) },
                    )
                }
                return
            } catch (e: HlsDownloader.ResumeMismatchException) {
                if (attempt == 1) throw e
                segs = 0; bytes = 0
                onCheckpoint(ResumeState())
            } catch (e: ExtractionException) {
                val code = (e.cause as? HlsDownloader.HttpStatusException)?.code
                if (code != null && code in EXPIRED_CODES) throw UrlExpiredException(code)
                throw e
            }
        }
    }

    private suspend fun directToPart(url: String, part: File, resume: ResumeState, tracker: ProgressTracker, onCheckpoint: (ResumeState) -> Unit) {
        var start = if (part.exists()) part.length() else 0L
        val known = resume.total
        if (known > 0 && start > known) { truncate(part, 0); start = 0 }
        if (known > 0 && start == known) { tracker.report(start, known); return } // déjà complet
        if (start > 0 && known <= 0 && resume.etag == null && resume.lastModified == null) { truncate(part, 0); start = 0 }

        for (attempt in 0..2) {
            val rb = Request.Builder().url(url).header("User-Agent", UA)
            if (start > 0) {
                rb.header("Range", "bytes=$start-")
                // If-Range : si le fichier distant a changé, le serveur renvoie 200 (fichier entier).
                val validator = resume.etag?.takeUnless { it.startsWith("W/") } ?: resume.lastModified
                validator?.let { rb.header("If-Range", it) }
            }
            tracker.report(start, if (known > 0) known else -1)
            val call = http.newCall(rb.build())
            val handle = currentCoroutineContext()[Job]!!.invokeOnCompletion { if (it != null) call.cancel() }
            try {
                call.execute().use { resp ->
                    val code = resp.code
                    if (code in EXPIRED_CODES) throw UrlExpiredException(code)
                    if (code == 416) {
                        if (known > 0 && start >= known) return
                        truncate(part, 0); start = 0
                        return@use
                    }
                    if (!resp.isSuccessful) throw IOException("Téléchargement refusé (HTTP $code)")
                    val body = resp.body ?: throw IOException("Réponse vide")
                    val append: Boolean
                    val total: Long
                    if (code == 206 && start > 0) {
                        val m = CONTENT_RANGE.find(resp.header("Content-Range").orEmpty())
                        val from = m?.groupValues?.get(1)?.toLongOrNull()
                        val size = m?.groupValues?.get(3)?.toLongOrNull()
                            ?: if (body.contentLength() >= 0) start + body.contentLength() else -1
                        if (from != start || (known > 0 && size > 0 && size != known)) {
                            // Réponse incohérente avec le partiel : on repart de zéro.
                            truncate(part, 0); start = 0
                            return@use
                        }
                        append = true
                        total = size
                    } else {
                        if (start > 0) truncate(part, 0)
                        start = 0
                        append = false
                        total = body.contentLength()
                    }
                    onCheckpoint(
                        ResumeState(
                            etag = resp.header("ETag") ?: resume.etag.takeIf { append },
                            lastModified = resp.header("Last-Modified") ?: resume.lastModified.takeIf { append },
                            total = total,
                        ),
                    )
                    var done = start
                    FileOutputStream(part, append).use { fos ->
                        val out = ThrottledOutputStream(fos, currentCoroutineContext()[Job])
                        val buf = ByteArray(64 * 1024)
                        body.byteStream().use { input ->
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                done += n
                                tracker.report(done, total)
                            }
                        }
                    }
                    if (total > 0 && done < total) throw IOException("Connexion interrompue (${done}/${total} octets)")
                    tracker.report(done, if (total > 0) total else done)
                    return
                }
            } finally {
                handle.dispose()
            }
        }
        throw IOException("Reprise impossible : réponses incohérentes du serveur")
    }

    /** Publie le fichier partiel complet vers la destination finale. [onCreated] reçoit l'URI avant la copie. */
    suspend fun publish(item: MediaItem, part: File, onCreated: (Uri) -> Unit): DownloadResult = withContext(Dispatchers.IO) {
        val target = storage.create(item.fileName, item.mimeType)
        onCreated(target.uri)
        try {
            val buf = ByteArray(256 * 1024)
            var size = 0L
            part.inputStream().use { input ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = input.read(buf)
                    if (n < 0) break
                    target.stream.write(buf, 0, n)
                    size += n
                }
            }
            target.stream.flush()
            target.finish()
            DownloadResult(target.uri, target.displayName, size)
        } catch (e: Throwable) {
            target.abort()
            throw if (e is IOException && e.message.isNullOrBlank()) IOException("Erreur d'écriture", e) else e
        }
    }

    private fun truncate(f: File, size: Long) {
        if (!f.exists()) { if (size == 0L) f.createNewFile(); return }
        RandomAccessFile(f, "rw").use { it.setLength(size) }
    }

    private companion object {
        const val UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"
        val EXPIRED_CODES = setOf(401, 403, 404, 410)
        val CONTENT_RANGE = Regex("""bytes\s+(\d+)-(\d+)/(\d+|\*)""")
    }
}
