package app.tiroir.download

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.tiroir.TiroirApp
import app.tiroir.data.DownloadedMedia
import app.tiroir.extract.ExtractionException
import app.tiroir.extract.MediaItem
import app.tiroir.extract.TweetInfo
import app.tiroir.extract.Extractors
import app.tiroir.extract.MediaType
import app.tiroir.extract.Platform
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import app.tiroir.settings.DownloadPrefs
import app.tiroir.settings.DownloadSettings
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.UUID

/**
 * Foreground service (dataSync) : pool de tâches (un partage = une tâche), au plus
 * `maxConcurrent` simultanées (relu à chaud), file d'attente FIFO.
 * La notification de premier plan est le résumé du groupe de notifications.
 *
 * Les tâches sont persistées dans [JobStore] (filesDir/jobs.json) : une tâche en pause libère son
 * slot et garde son fichier partiel ; une tâche interrompue par un kill est reprise au prochain
 * démarrage du service (ouverture de l'app, nouveau partage, ou redémarrage START_STICKY).
 */
class DownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Any()
    /** taskIds en attente d'un slot (l'état de chaque tâche est dans [store]). */
    private val queue = ArrayDeque<String>()
    private val running = HashMap<String, Job>()
    @Volatile private var lastStartId = 0
    @Volatile private var destroyed = false
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    private lateinit var notifier: DownloadNotifier
    private lateinit var downloader: MediaDownloader
    private lateinit var store: JobStore

    override fun onCreate() {
        super.onCreate()
        val app = application as TiroirApp
        store = app.jobs
        notifier = DownloadNotifier(this)
        downloader = MediaDownloader(app.http, app.storage)
        // Changement de maxConcurrent à chaud : si on augmente, de nouvelles tâches démarrent aussitôt.
        scope.launch { DownloadSettings.prefs.map { it.maxConcurrent }.distinctUntilChanged().drop(1).collect { mainHandler.post { dispatch() } } }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        val foreground = startForegroundCompat()
        val id = intent?.getStringExtra(EXTRA_TASK_ID)
        when (intent?.action) {
            ACTION_CANCEL -> cancel(id)
            ACTION_PAUSE -> if (id != null) pause(id)
            ACTION_RESUME -> if (id != null) resume(id)
            else -> {
                // Nouveau partage, ACTION_RESTORE, ou redémarrage système (intent null).
                val text = intent?.getStringExtra(EXTRA_TEXT)
                if (!text.isNullOrBlank()) {
                    // Même lien déjà en file, en cours ou en pause : on ne le relance pas.
                    val url = Extractors.findUrl(text)
                    val dup = url != null && store.all().any { Extractors.findUrl(it.text) == url }
                    if (dup) toast("Déjà en cours de téléchargement")
                    else store.add(DownloadJob(UUID.randomUUID().toString(), text, System.currentTimeMillis(), title = initialTitle(text)))
                }
            }
        }
        if (!foreground) {
            // Premier plan refusé (démarrage en arrière-plan interdit) : rien ne tourne maintenant,
            // les tâches restent en file dans jobs.json et repartiront à la prochaine ouverture.
            if (synchronized(lock) { running.isEmpty() }) {
                stopSelf(startId)
                return START_NOT_STICKY
            }
        }
        requeueFromStore()
        dispatch()
        // Avec la persistance, un redémarrage par le système (intent null) suffit à tout reprendre.
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun toast(msg: String) = mainHandler.post {
        android.widget.Toast.makeText(applicationContext, msg, android.widget.Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        destroyed = true
        // Les tâches encore en cours redeviennent « en file » (et non terminées) : reprises plus tard.
        val ids = synchronized(lock) { running.keys.toList() }
        ids.forEach { id -> store.update(id) { if (it.status == TaskStatus.RUNNING) it.copy(status = TaskStatus.QUEUED, speed = 0) else it } }
        store.flush()
        scope.cancel()
        super.onDestroy()
    }

    private fun startForegroundCompat(): Boolean {
        val type = if (android.os.Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        val (a, q) = synchronized(lock) { running.size to queue.size }
        return try {
            ServiceCompat.startForeground(this, DownloadNotifier.FOREGROUND_ID, notifier.summary(a, q, pausedCount()), type)
            true
        } catch (e: Exception) {
            // ForegroundServiceStartNotAllowedException (Android 12+), ex. redémarrage START_STICKY en arrière-plan.
            android.util.Log.w("Tiroir", "startForeground refusé", e)
            false
        }
    }

    private fun pausedCount() = store.all().count { it.status == TaskStatus.PAUSED }

    /** Met en file les tâches « en file » du store pas encore connues du service (thread principal). */
    private fun requeueFromStore() {
        synchronized(lock) {
            store.all().sortedBy { it.createdAt }.forEach { j ->
                if (j.status != TaskStatus.PAUSED && j.taskId !in running && j.taskId !in queue) queue.addLast(j.taskId)
            }
        }
    }

    /** Met en pause : libère le slot, garde le fichier partiel et l'état. */
    private fun pause(taskId: String) {
        val job = synchronized(lock) { queue.remove(taskId); running[taskId] }
        val j = store.update(taskId) { it.copy(status = TaskStatus.PAUSED, speed = 0) } ?: return
        if (job != null) {
            // La notification « en pause » est posée par runTask une fois le job réellement arrêté
            // (sinon une dernière mise à jour de progression pourrait l'écraser).
            job.cancel(CancellationException("pause"))
        } else {
            notifier.paused(j.toActive())
        }
    }

    private fun resume(taskId: String) {
        val j = store.get(taskId) ?: run { notifier.clear(taskId); return }
        if (j.status != TaskStatus.PAUSED) return
        store.update(taskId) { it.copy(status = TaskStatus.QUEUED, error = null) }
        notifier.clear(taskId)
        // Reprise explicite : passe devant la file.
        synchronized(lock) { queue.remove(taskId); queue.addFirst(taskId) }
    }

    /** Annule une tâche (en cours, en file ou en pause), ou tout si [taskId] est null. */
    private fun cancel(taskId: String?) {
        val ids = if (taskId == null) store.all().map { it.taskId } else listOf(taskId)
        val jobs = ArrayList<Job>()
        synchronized(lock) {
            ids.forEach { id ->
                queue.remove(id)
                running[id]?.let { jobs += it }
            }
        }
        ids.forEach { id ->
            val isRunning = synchronized(lock) { id in running }
            store.remove(id)
            // Tâche en cours : runTask nettoie le partiel une fois le job arrêté.
            if (!isRunning) {
                store.deleteParts(id)
                notifier.clear(id)
            }
        }
        jobs.forEach { it.cancel() }
    }

    /** Démarre des tâches tant qu'il reste de la place ; arrête le service si plus rien ne tourne. */
    private fun dispatch() {
        if (destroyed) return
        val max = DownloadSettings.prefs.value.maxConcurrent.coerceIn(1, DownloadPrefs.MAX_CONCURRENT)
        val idle: Boolean
        synchronized(lock) {
            while (running.size < max && queue.isNotEmpty()) {
                val id = queue.removeFirst()
                val j = store.get(id) ?: continue
                if (j.status == TaskStatus.PAUSED) continue
                store.update(id) { it.copy(status = TaskStatus.RUNNING, error = null) }
                // LAZY : le job est enregistré avant de démarrer, pour que sa fin le retire toujours.
                val job = scope.launch(start = CoroutineStart.LAZY) { runTask(id) }
                running[id] = job
                job.start()
            }
            idle = running.isEmpty() && queue.isEmpty()
        }
        if (idle) {
            // Plus rien ne tourne (au plus des tâches en pause, chacune avec sa notification) : on s'arrête.
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf(lastStartId)
        } else {
            val (a, q) = synchronized(lock) { running.size to queue.size }
            notifier.updateSummary(a, q, pausedCount())
        }
    }

    private suspend fun runTask(taskId: String) {
        var finished = false
        try {
            finished = process(taskId)
        } finally {
            synchronized(lock) { running.remove(taskId) }
            val j = store.get(taskId)
            when {
                j == null -> { notifier.clear(taskId); store.deleteParts(taskId) } // annulée
                finished -> { notifier.clear(taskId); store.remove(taskId); store.deleteParts(taskId) }
                j.status == TaskStatus.PAUSED -> notifier.paused(j.toActive())
                destroyed -> store.update(taskId) { it.copy(status = TaskStatus.QUEUED, speed = 0) }
                else -> store.update(taskId) { it.copy(status = TaskStatus.PAUSED, speed = 0) }?.let { notifier.paused(it.toActive()) }
            }
            // dispatch() ne tourne que sur le thread principal, comme onStartCommand : pas de course
            // entre « file vide → stopSelf » et l'arrivée d'un nouveau partage.
            if (!destroyed) mainHandler.post { dispatch() }
        }
    }

    /** true = tâche terminée (succès ou échec définitif) ; false = en pause (garde son état). */
    private suspend fun process(taskId: String): Boolean {
        try {
            DownloadState.setError(null)
            var job = store.get(taskId) ?: return true
            var info = job.info
            if (info == null) {
                val url = Extractors.findUrl(job.text)
                    ?: throw ExtractionException("Aucun lien de post X (ou Space) ni de post Instagram trouvé dans le texte partagé")
                publish(ActiveDownload(taskId = taskId, title = "Analyse du lien…"))
                info = Extractors.extract(url)
                if (info.media.isEmpty()) throw ExtractionException("Aucun média dans ce post")
                val who = info.authorName.ifBlank { "@" + info.authorHandle }
                // Doublons : post déjà dans la bibliothèque, ou même post déjà pris par une autre tâche
                // (lien sous une autre forme : t.co, /share/, paramètres…).
                val have = (application as TiroirApp).history.forPost(info.platform, info.id)
                val other = store.all().any { it.taskId != taskId && it.info?.let { o -> o.platform == info.platform && o.id == info.id } == true }
                if (have.size >= info.media.size || other) {
                    val msg = if (other) "Déjà en cours de téléchargement" else "Déjà dans ton tiroir"
                    toast(msg)
                    if (!other) notifier.done(title = "$msg · $who", text = describe(info.media), openMediaId = have.firstOrNull()?.id)
                    return true
                }
                job = store.update(taskId) { it.copy(info = info, title = who, itemIndex = 0, savedIds = emptyList()).resetPart() } ?: return true
            }
            downloadAll(taskId, info)
            val repo = (application as TiroirApp).history
            val saved = (store.get(taskId)?.savedIds ?: emptyList()).mapNotNull { repo.find(it) }
            val first = saved.firstOrNull()
            notifier.done(
                title = "Terminé · ${info.authorName.ifBlank { "@" + info.authorHandle }}",
                text = describe(info.media) + (if (saved.size > 1) "" else first?.let { " · " + formatSize(it.sizeBytes) } ?: ""),
                openMediaId = first?.id,
            )
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Une annulation (pause, annuler, arrêt du service) peut remonter en IOException (« Canceled »).
            if (!currentCoroutineContext().isActive) throw CancellationException("annulé").apply { initCause(e) }
            val msg = e.message?.takeIf { it.isNotBlank() } ?: "Erreur inconnue"
            android.util.Log.w("Tiroir", "tâche $taskId en erreur", e)
            val resumable = (e is IOException || e.cause is IOException) && store.get(taskId)?.info != null
            if (resumable) {
                // Erreur réseau en cours de téléchargement : la tâche passe en pause, reprenable.
                store.update(taskId) { it.copy(status = TaskStatus.PAUSED, error = msg, speed = 0) }
                return false
            }
            DownloadState.setError(msg)
            notifier.error(msg)
            return true
        }
    }

    private suspend fun downloadAll(taskId: String, initial: TweetInfo) {
        val tiroir = application as TiroirApp
        val repo = tiroir.history
        var info = initial
        val who = info.authorName.ifBlank { "@" + info.authorHandle }
        while (true) {
            val job = store.get(taskId) ?: throw CancellationException("annulé")
            val idx = job.itemIndex
            if (idx >= info.media.size) return
            store.deleteParts(taskId, keep = idx)
            val part = store.partFile(taskId, idx)

            // Publication interrompue par un kill : déjà enregistrée ? sinon on retire l'orphelin.
            if (job.finalizingId != null) {
                if (repo.find(job.finalizingId) != null) {
                    store.update(taskId) { it.copy(itemIndex = idx + 1, savedIds = it.savedIds + job.finalizingId, finalizingId = null, finalizingUri = null).resetPart() }
                    part.delete()
                    continue
                }
                job.finalizingUri?.let { tiroir.storage.delete(it) }
                store.update(taskId) { it.copy(finalizingId = null, finalizingUri = null) }
            }

            var item = info.media[idx]
            val title = "$who · ${typeLabel(item)}"
            val tracker = ProgressTracker(taskId, title, idx + 1, info.media.size) { publish(it) }
            if (!job.partDone || !part.exists()) {
                var refreshed = false
                while (true) {
                    val cur = store.get(taskId) ?: throw CancellationException("annulé")
                    val resume = ResumeState(cur.hlsSegments, cur.hlsBytes, cur.etag, cur.lastModified, cur.itemTotal)
                    try {
                        downloader.downloadToPart(item, part, resume, tracker) { cp ->
                            store.update(taskId, force = false) {
                                it.copy(hlsSegments = cp.hlsSegments, hlsBytes = cp.hlsBytes, etag = cp.etag, lastModified = cp.lastModified, itemTotal = cp.total)
                            }
                        }
                        break
                    } catch (e: UrlExpiredException) {
                        // URL expirée (playlist de Space, lien signé…) : on ré-extrait le post et on
                        // reprend au même point (même index de média ; HLS recalé par index de segment).
                        if (refreshed) throw ExtractionException(e.message ?: "Lien expiré")
                        refreshed = true
                        // (URLs CDN Instagram signées, paramètre oe= : 403 une fois expirées.)
                        val fresh = Extractors.extract(info.sourceUrl)
                        val newItem = fresh.media.getOrNull(idx)?.takeIf { it.type == item.type && it.isHls == item.isHls }
                            ?: throw ExtractionException("Ce média n'est plus disponible sur ${info.platform.label}")
                        item = newItem
                        info = info.copy(media = info.media.toMutableList().also { it[idx] = newItem })
                        val updated = info
                        store.update(taskId) { it.copy(info = updated) }
                    }
                }
                store.update(taskId) { it.copy(partDone = true) }
            }

            // Dimensions/durée inconnues (versions vidéo Instagram sans métadonnées) : lues dans le fichier.
            val probed = if (item.type == MediaType.VIDEO && (item.width == null || item.durationMs == null)) probeVideo(part) else null

            // Publication vers la destination finale (SAF / MediaStore).
            val mediaId = UUID.randomUUID().toString()
            val result = downloader.publish(item, part) { uri ->
                store.update(taskId) { it.copy(finalizingId = mediaId, finalizingUri = uri.toString()) }
            }
            val media = DownloadedMedia(
                id = mediaId,
                tweetId = info.id,
                sourceUrl = info.sourceUrl,
                authorHandle = info.authorHandle,
                authorName = info.authorName,
                text = info.text,
                type = item.type,
                fileName = result.displayName,
                contentUri = result.uri.toString(),
                mimeType = item.mimeType,
                sizeBytes = result.sizeBytes,
                durationMs = item.durationMs ?: probed?.durationMs,
                width = item.width ?: probed?.width,
                height = item.height ?: probed?.height,
                thumbnailUrl = thumbnailFor(info.platform, item, mediaId),
                createdAt = System.currentTimeMillis(),
                platform = info.platform,
            )
            repo.add(media)
            store.update(taskId) { it.copy(itemIndex = idx + 1, savedIds = it.savedIds + mediaId, finalizingId = null, finalizingUri = null).resetPart() }
            part.delete()
        }
    }

    private fun publish(a: ActiveDownload) {
        val j = store.update(a.taskId, force = false) {
            it.copy(title = a.title, doneBytes = a.doneBytes, totalBytes = a.totalBytes, speed = a.speedBytesPerSec)
        } ?: return
        if (j.status == TaskStatus.RUNNING) notifier.update(a.taskId, notifier.progress(j.toActive()))
    }

    /**
     * Vignette de la tuile. X : URL distante stable (pbs.twimg.com). Instagram : les URLs CDN
     * expirent (oe=…) → photo = fichier local (null), vidéo = vignette copiée dans filesDir/thumbs.
     */
    private suspend fun thumbnailFor(platform: Platform, item: MediaItem, mediaId: String): String? {
        if (platform != Platform.INSTAGRAM) {
            return item.thumbnailUrl ?: if (item.type == MediaType.PHOTO) item.url else null
        }
        if (item.type == MediaType.PHOTO) return null
        val url = item.thumbnailUrl ?: return null
        return kotlinx.coroutines.withContext(Dispatchers.IO) {
            runCatching {
                val dir = java.io.File(filesDir, THUMBS_DIR).apply { mkdirs() }
                val f = java.io.File(dir, "$mediaId.jpg")
                val req = okhttp3.Request.Builder().url(url).build()
                (application as TiroirApp).http.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) return@runCatching null
                    r.body?.byteStream()?.use { input -> f.outputStream().use { input.copyTo(it) } } ?: return@runCatching null
                }
                android.net.Uri.fromFile(f).toString()
            }.getOrNull()
        }
    }

    private class Probe(val width: Int?, val height: Int?, val durationMs: Long?)

    private fun probeVideo(f: java.io.File): Probe? = runCatching {
        val r = android.media.MediaMetadataRetriever()
        try {
            r.setDataSource(f.absolutePath)
            val rot = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            var w = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
            var h = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
            if (rot == 90 || rot == 270) { val t = w; w = h; h = t }
            val d = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
            Probe(w, h, d)
        } finally {
            r.release()
        }
    }.getOrNull()

    private fun initialTitle(text: String) = Extractors.findUrl(text)
        ?.substringAfter("://")?.removePrefix("www.")?.take(60) ?: "Lien partagé"

    private fun typeLabel(item: MediaItem) = when (item.type) {
        app.tiroir.extract.MediaType.VIDEO -> "Vidéo"
        app.tiroir.extract.MediaType.PHOTO -> "Photo"
        app.tiroir.extract.MediaType.GIF -> "GIF"
        app.tiroir.extract.MediaType.AUDIO_SPACE -> "Space"
    }

    private fun describe(items: List<MediaItem>): String {
        val first = typeLabel(items.first())
        return if (items.size > 1) "${items.size} médias enregistrés" else "$first enregistré" + (if (first == "Vidéo" || first == "Photo") "e" else "")
    }

    companion object {
        const val ACTION_CANCEL = "app.tiroir.action.CANCEL"
        const val ACTION_PAUSE = "app.tiroir.action.PAUSE"
        const val ACTION_RESUME = "app.tiroir.action.RESUME"
        const val ACTION_RESTORE = "app.tiroir.action.RESTORE"
        const val EXTRA_TASK_ID = "taskId"
        /** Vignettes locales (vidéos Instagram), filesDir/thumbs/<mediaId>.jpg. */
        const val THUMBS_DIR = "thumbs"
        private const val EXTRA_TEXT = "text"

        private fun send(context: Context, action: String, taskId: String?) {
            val i = Intent(context, DownloadService::class.java).setAction(action)
            if (taskId != null) i.putExtra(EXTRA_TASK_ID, taskId)
            ContextCompat.startForegroundService(context, i)
        }

        /** Annule la tâche [taskId], ou toutes si null. */
        fun cancel(context: Context, taskId: String? = null) = send(context, ACTION_CANCEL, taskId)

        fun pause(context: Context, taskId: String) = send(context, ACTION_PAUSE, taskId)

        fun resume(context: Context, taskId: String) = send(context, ACTION_RESUME, taskId)

        /** Ajoute un partage (texte contenant une URL) à la file et démarre le service. */
        fun enqueue(context: Context, sharedText: String) {
            val i = Intent(context, DownloadService::class.java).putExtra(EXTRA_TEXT, sharedText)
            ContextCompat.startForegroundService(context, i)
        }

        /**
         * À appeler depuis une activité au premier plan : relance les tâches restées « en file »
         * (interrompues par un kill) et repose les notifications des tâches en pause.
         * Jamais depuis Application.onCreate (démarrage de FGS en arrière-plan interdit en 12+).
         */
        fun restorePending(context: Context) {
            val store = (context.applicationContext as TiroirApp).jobs
            val jobs = store.all()
            if (store.pausedNotifsPending) {
                store.pausedNotifsPending = false
                val paused = jobs.filter { it.status == TaskStatus.PAUSED }
                if (paused.isNotEmpty()) {
                    val n = DownloadNotifier(context.applicationContext)
                    paused.forEach { n.paused(it.toActive()) }
                }
            }
            if (jobs.any { it.status != TaskStatus.PAUSED }) {
                runCatching { send(context, ACTION_RESTORE, null) }
                    .onFailure { android.util.Log.w("Tiroir", "reprise des téléchargements impossible", it) }
            }
        }
    }
}
