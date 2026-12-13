package app.tiroir.settings

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Réglages de téléchargement, persistés en SharedPreferences.
 * Contrat partagé entre le service (download/) et l'UI (ui/).
 */
data class DownloadPrefs(
    /** Nombre de tweets téléchargés en même temps (1..MAX_CONCURRENT). */
    val maxConcurrent: Int = 2,
    /** Débit max global en Ko/s, toutes tâches confondues. 0 = illimité. */
    val maxSpeedKBps: Int = 0,
) {
    companion object {
        const val MAX_CONCURRENT = 5
        /** Paliers proposés dans l'UI (Ko/s), 0 = illimité. */
        val SPEED_STEPS = listOf(0, 256, 512, 1024, 2048, 5120, 10240)
    }
}

object DownloadSettings {
    private const val FILE = "download_settings"
    private const val K_CONC = "max_concurrent"
    private const val K_SPEED = "max_speed_kbps"

    private val _prefs = MutableStateFlow(DownloadPrefs())
    val prefs: StateFlow<DownloadPrefs> = _prefs.asStateFlow()

    fun init(context: Context) {
        val sp = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        _prefs.value = DownloadPrefs(
            maxConcurrent = sp.getInt(K_CONC, 2).coerceIn(1, DownloadPrefs.MAX_CONCURRENT),
            maxSpeedKBps = sp.getInt(K_SPEED, 0).coerceAtLeast(0),
        )
    }

    fun setMaxConcurrent(context: Context, n: Int) = save(context, _prefs.value.copy(maxConcurrent = n.coerceIn(1, DownloadPrefs.MAX_CONCURRENT)))

    fun setMaxSpeedKBps(context: Context, kbps: Int) = save(context, _prefs.value.copy(maxSpeedKBps = kbps.coerceAtLeast(0)))

    private fun save(context: Context, p: DownloadPrefs) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putInt(K_CONC, p.maxConcurrent).putInt(K_SPEED, p.maxSpeedKBps).apply()
        _prefs.value = p
    }
}
