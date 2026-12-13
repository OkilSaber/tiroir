package app.tiroir.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import app.tiroir.download.DownloadService

/**
 * Reçoit le partage depuis X ou Instagram : lance le service puis se ferme aussitôt.
 * Aucune UI, aucune animation, l'app d'origine reste au premier plan.
 */
class ShareReceiverActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 34) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION") overridePendingTransition(0, 0)
        }
        val text = intent?.getStringExtra(Intent.EXTRA_TEXT)
        val message = if (text.isNullOrBlank()) {
            "Aucun lien reçu"
        } else {
            DownloadService.enqueue(applicationContext, text)
            val notifOk = Build.VERSION.SDK_INT < 33 ||
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            if (notifOk) "Téléchargement lancé" else "Téléchargement lancé (notifications désactivées)"
        }
        Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show()
        finish()
    }
}
