package app.tiroir.ui

import android.app.Activity
import android.app.PendingIntent
import android.app.StatusBarManager
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import app.tiroir.R
import app.tiroir.download.DownloadService
import app.tiroir.extract.Extractors

/**
 * Tuile des réglages rapides : télécharge le lien X / Instagram présent dans le presse-papiers.
 * Android (10+) n'autorise la lecture du presse-papiers qu'à l'app qui a le focus : la tuile ouvre
 * donc une activité invisible qui lit le lien dès qu'elle a le focus, lance le service et se ferme.
 */
class ClipboardTileService : TileService() {
    override fun onStartListening() {
        qsTile?.apply {
            state = Tile.STATE_INACTIVE
            label = getString(R.string.tile_label)
            if (Build.VERSION.SDK_INT >= 29) subtitle = getString(R.string.tile_subtitle)
            updateTile()
        }
    }

    override fun onClick() {
        val i = Intent(this, ClipboardGrabActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE))
        } else {
            @Suppress("DEPRECATION") startActivityAndCollapse(i)
        }
    }

    companion object {
        /** Propose d'ajouter la tuile en un tap (Android 13+). Renvoie false si l'API n'existe pas. */
        fun requestAdd(context: Context, onResult: (String) -> Unit): Boolean {
            if (Build.VERSION.SDK_INT < 33) return false
            val sbm = context.getSystemService(StatusBarManager::class.java) ?: return false
            sbm.requestAddTileService(
                ComponentName(context, ClipboardTileService::class.java),
                context.getString(R.string.tile_label),
                Icon.createWithResource(context, R.drawable.ic_tile),
                context.mainExecutor,
            ) { code ->
                onResult(
                    when (code) {
                        StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> "Tuile ajoutée"
                        StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> "La tuile est déjà dans tes réglages rapides"
                        StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> "Tuile non ajoutée"
                        else -> "Ajoute-la à la main : volet → crayon → Tiroir"
                    },
                )
            }
            return true
        }
    }
}

/** Activité transparente : lit le presse-papiers une fois le focus obtenu, puis se ferme. */
class ClipboardGrabActivity : Activity() {
    private var done = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 34) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION") overridePendingTransition(0, 0)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || done) return
        done = true
        val cm = getSystemService(ClipboardManager::class.java)
        val text = cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
        val message = when {
            text.isBlank() -> "Presse-papiers vide : copie d'abord le lien du post"
            Extractors.findUrl(text) == null -> "Pas de lien X ou Instagram dans le presse-papiers"
            else -> { DownloadService.enqueue(applicationContext, text); "Téléchargement lancé" }
        }
        Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show()
        finish()
    }
}
