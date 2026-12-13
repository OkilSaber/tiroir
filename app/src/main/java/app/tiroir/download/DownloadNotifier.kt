package app.tiroir.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import app.tiroir.ui.MainActivity
import java.util.concurrent.atomic.AtomicInteger

class DownloadNotifier(private val context: Context) {
    private val nm = context.getSystemService(NotificationManager::class.java)
    private val nextId = AtomicInteger(1000)

    init {
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Téléchargements", NotificationManager.IMPORTANCE_LOW),
        )
    }

    /** Notification de premier plan = résumé du groupe. */
    fun summary(active: Int, queued: Int, paused: Int = 0): Notification {
        val text = if (active == 0 && queued == 0) "Préparation…"
        else "$active en cours · $queued en attente" + if (paused > 0) " · $paused en pause" else ""
        return base()
            .setContentTitle("Tiroir")
            .setContentText(text)
            .setGroup(GROUP)
            .setGroupSummary(true)
            .setProgress(0, 0, active == 0)
            .setContentIntent(openApp(FOREGROUND_ID))
            .addAction(0, "Tout annuler", actionIntent(DownloadService.ACTION_CANCEL, null, FOREGROUND_ID))
            .build()
    }

    fun updateSummary(active: Int, queued: Int, paused: Int = 0) = nm.notify(FOREGROUND_ID, summary(active, queued, paused))

    /** Identifiant stable dérivé du taskId (même valeur après un redémarrage du processus). */
    private fun notifId(taskId: String): Int = (taskId.hashCode() and 0x3fff_ffff) or 0x4000_0000

    fun progress(a: ActiveDownload): Notification {
        val id = notifId(a.taskId)
        val b = base()
            .setContentTitle(a.title)
            .setContentText(progressText(a))
            .setGroup(GROUP)
            .setContentIntent(openApp(id))
            .addAction(0, "Pause", actionIntent(DownloadService.ACTION_PAUSE, a.taskId, id))
            .addAction(0, "Annuler", actionIntent(DownloadService.ACTION_CANCEL, a.taskId, id))
        val f = a.fraction
        if (f != null) b.setProgress(100, (f * 100).toInt(), false) else b.setProgress(0, 0, true)
        return b.build()
    }

    fun update(taskId: String, notification: Notification) = nm.notify(notifId(taskId), notification)

    /**
     * Tâche en pause : notification simple, non « ongoing », hors du groupe du service (le retrait
     * du résumé de premier plan à l'arrêt du service ne l'emporte pas), avec Reprendre / Annuler.
     */
    fun paused(a: ActiveDownload) {
        val id = notifId(a.taskId)
        val pct = a.fraction?.let { " · ${(it * 100).toInt()}%" } ?: ""
        val text = a.error?.let { "Interrompu : $it" } ?: ("En pause$pct · " + progressText(a.copy(speedBytesPerSec = 0)))
        val n = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_pause)
            .setContentTitle(a.title.ifBlank { "Téléchargement en pause" })
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOngoing(false)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentIntent(openApp(id))
            .addAction(0, "Reprendre", actionIntent(DownloadService.ACTION_RESUME, a.taskId, id))
            .addAction(0, "Annuler", actionIntent(DownloadService.ACTION_CANCEL, a.taskId, id))
        a.fraction?.let { n.setProgress(100, (it * 100).toInt(), false) }
        nm.notify(id, n.build())
    }

    /** Retire la notification (progression ou pause) de la tâche. */
    fun clear(taskId: String) = nm.cancel(notifId(taskId))

    private fun actionIntent(action: String, taskId: String?, requestCode: Int): PendingIntent {
        val i = Intent(context, DownloadService::class.java).setAction(action)
        if (taskId != null) i.putExtra(DownloadService.EXTRA_TASK_ID, taskId)
        // Data unique par (action, tâche) : sinon les PendingIntent se confondent.
        i.data = android.net.Uri.parse("tiroir://$action/${taskId ?: "all"}")
        // getForegroundService : l'action « reprendre » peut devoir redémarrer le service arrêté.
        return PendingIntent.getForegroundService(context, requestCode, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun openApp(requestCode: Int): PendingIntent {
        val open = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(context, requestCode, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    fun done(title: String, text: String, openMediaId: String?) {
        val open = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(MainActivity.EXTRA_MEDIA_ID, openMediaId)
        val id = nextId.getAndIncrement()
        val n = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(context, id, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .build()
        nm.notify(id, n)
    }

    fun error(message: String) {
        val n = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle("Échec du téléchargement")
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setAutoCancel(true)
            .build()
        nm.notify(nextId.getAndIncrement(), n)
    }

    private fun base() = NotificationCompat.Builder(context, CHANNEL_ID)
        .setSmallIcon(android.R.drawable.stat_sys_download)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setCategory(NotificationCompat.CATEGORY_PROGRESS)

    companion object {
        const val CHANNEL_ID = "downloads"
        const val FOREGROUND_ID = 1
        const val GROUP = "tiroir_downloads"
    }
}
