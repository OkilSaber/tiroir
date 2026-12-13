package app.tiroir

import android.app.Application
import app.tiroir.data.HistoryRepository
import app.tiroir.storage.StorageManager
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** Singletons de l'app (pas de DI pour rester simple). */
class TiroirApp : Application() {
    lateinit var storage: StorageManager
        private set
    lateinit var history: HistoryRepository
        private set
    /** Tâches de téléchargement persistées (file, en cours, en pause). */
    lateinit var jobs: app.tiroir.download.JobStore
        private set
    val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        app.tiroir.settings.DownloadSettings.init(this)
        storage = StorageManager(this)
        history = HistoryRepository(this, storage)
        // Chargé ici pour que l'UI affiche les tâches en pause/en file ; la relance (FGS) se fait
        // depuis une activité au premier plan (MainActivity / ShareReceiverActivity).
        jobs = app.tiroir.download.JobStore(this)
    }

    companion object {
        lateinit var instance: TiroirApp
            private set
    }
}
