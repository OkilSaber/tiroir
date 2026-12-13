package app.tiroir.download

import app.tiroir.settings.DownloadSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import java.io.OutputStream

/**
 * Limiteur de débit global, partagé par toutes les tâches.
 * Ordonnancement par réservation (FIFO) : chaque bloc réserve un créneau de n/débit secondes,
 * donc les tâches concurrentes se partagent le débit à peu près équitablement, sans famine
 * et sans rafale. Le débit est relu à chaud depuis [DownloadSettings.prefs] (0 = illimité).
 */
object SpeedLimiter {
    private val lock = Any()
    private var nextFreeNs = 0L

    private fun bytesPerSec(): Long = DownloadSettings.prefs.value.maxSpeedKBps.toLong() * 1024L

    /** Bloque jusqu'à ce que [n] octets puissent être écrits ; lève [CancellationException] si [job] est annulé. */
    fun acquire(n: Int, job: Job?) {
        var rate = bytesPerSec()
        if (rate <= 0) {
            synchronized(lock) { nextFreeNs = 0L }
            return
        }
        val startNs: Long
        synchronized(lock) {
            val now = System.nanoTime()
            val s = if (nextFreeNs - now > 0) nextFreeNs else now
            startNs = s
            nextFreeNs = s + (n * 1_000_000_000L / rate)
        }
        while (true) {
            if (job != null && !job.isActive) throw CancellationException("Annulé")
            val wait = startNs - System.nanoTime()
            if (wait <= 0) return
            // Si la limite est levée entre-temps, on n'attend plus.
            rate = bytesPerSec()
            if (rate <= 0) return
            Thread.sleep(minOf(wait / 1_000_000L + 1, 50L))
        }
    }
}

/** Écrit par blocs ≤ 64 Ko, chacun précédé d'une acquisition auprès du [SpeedLimiter] global. */
class ThrottledOutputStream(private val d: OutputStream, private val job: Job?) : OutputStream() {
    override fun write(b: Int) {
        SpeedLimiter.acquire(1, job)
        d.write(b)
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        var o = off
        var left = len
        while (left > 0) {
            val n = minOf(left, CHUNK)
            SpeedLimiter.acquire(n, job)
            d.write(b, o, n)
            o += n
            left -= n
        }
    }

    override fun flush() = d.flush()
    override fun close() { /* fermé par StorageTarget */ }

    private companion object {
        const val CHUNK = 64 * 1024
    }
}
