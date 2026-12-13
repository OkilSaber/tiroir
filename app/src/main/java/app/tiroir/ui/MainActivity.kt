package app.tiroir.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.graphics.Color as AColor
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import app.tiroir.settings.DownloadSettings
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIntent(intent)
        setContent {
            val colors by vm.theme.collectAsStateWithLifecycle()
            // Barres système et fond de fenêtre suivent le thème actif.
            DisposableEffect(colors) {
                val style = if (colors.isDark) SystemBarStyle.dark(AColor.TRANSPARENT)
                else SystemBarStyle.light(AColor.TRANSPARENT, AColor.TRANSPARENT)
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
                window.setBackgroundDrawable(ColorDrawable(colors.bg.toArgb()))
                onDispose { }
            }
            TiroirTheme(colors) {
                Surface(Modifier.fillMaxSize(), color = colors.bg, contentColor = colors.text) { TiroirRoot(vm) }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // Relance les téléchargements interrompus par un kill (légal : activité au premier plan).
        app.tiroir.download.DownloadService.restorePending(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        intent?.getStringExtra(EXTRA_MEDIA_ID)?.let {
            vm.openById(it)
            intent.removeExtra(EXTRA_MEDIA_ID)
        }
    }

    companion object {
        const val EXTRA_MEDIA_ID = "app.tiroir.extra.MEDIA_ID"
    }
}

/** Branche le ViewModel aux écrans (aucun style ici). */
@Composable
private fun TiroirRoot(vm: MainViewModel) {
    val ctx = LocalContext.current
    val items by vm.items.collectAsStateWithLifecycle()
    val filter by vm.filter.collectAsStateWithLifecycle()
    val download by vm.download.collectAsStateWithLifecycle()
    val viewer by vm.viewer.collectAsStateWithLifecycle()
    val folder by vm.folderLabel.collectAsStateWithLifecycle()
    val custom by vm.customFolder.collectAsStateWithLifecycle()
    val totalCount by vm.totalCount.collectAsStateWithLifecycle()
    val totalBytes by vm.totalBytes.collectAsStateWithLifecycle()
    val theme by vm.theme.collectAsStateWithLifecycle()
    val savedThemes by vm.savedThemes.collectAsStateWithLifecycle()
    val prefs by DownloadSettings.prefs.collectAsStateWithLifecycle()
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var showAppearance by rememberSaveable { mutableStateOf(false) }

    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) vm.setFolder(uri)
    }

    HistoryScreen(
        items = items,
        totalCount = totalCount,
        totalBytes = totalBytes,
        folderLabel = folder,
        filter = filter,
        download = download,
        speedLimitKBps = prefs.maxSpeedKBps,
        onFilter = { vm.filter.value = it },
        onOpen = vm::open,
        onDeleteMany = vm::deleteMany,
        onSubmitLink = vm::submitLink,
        onCancel = vm::cancelDownload,
        onPause = vm::pauseDownload,
        onResume = vm::resumeDownload,
        onOpenSettings = { showSettings = true },
    )

    if (showSettings) {
        BackHandler { if (showAppearance) showAppearance = false else showSettings = false }
        SettingsScreen(
            folderLabel = folder,
            customFolder = custom,
            themeName = theme.name,
            prefs = prefs,
            onPickFolder = { folderPicker.launch(null) },
            onResetFolder = vm::resetFolder,
            onOpenAppearance = { showAppearance = true },
            onMaxConcurrent = { DownloadSettings.setMaxConcurrent(ctx, it) },
            onMaxSpeed = { DownloadSettings.setMaxSpeedKBps(ctx, it) },
            onBack = { showSettings = false },
        )
    }

    if (showSettings && showAppearance) {
        AppearanceScreen(
            theme = theme,
            saved = savedThemes,
            onSetTheme = vm::setTheme,
            onSave = vm::saveTheme,
            onDelete = vm::deleteTheme,
            onReset = vm::resetTheme,
            onBack = { showAppearance = false },
        )
    }

    viewer?.let { v ->
        PlayerScreen(request = v, folderLabel = folder, onClose = vm::closeViewer, onDelete = vm::delete)
    }
}
