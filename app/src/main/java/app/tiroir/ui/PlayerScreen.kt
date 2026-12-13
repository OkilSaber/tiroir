package app.tiroir.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ActivityInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import android.os.SystemClock
import android.text.format.DateUtils
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.ui.PlayerView
import app.tiroir.data.DownloadedMedia
import app.tiroir.extract.MediaType
import app.tiroir.extract.Platform
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

// ---------------------------------------------------------------------------------------------
// Lecture : un seul ExoPlayer pour tout l'écran, rechargé quand la page visible change.
// ---------------------------------------------------------------------------------------------

private const val STEP_MS = 10_000L
private const val SCRUB_SYNC_OK_MS = 1_000L   // écart moyen entre keyframes toléré pour CLOSEST_SYNC
private const val SHORT_VIDEO_MS = 60_000L

@Stable
private class Playback(val player: ExoPlayer, val spectrum: SpectrumTap) {
    var position by mutableLongStateOf(0L)
    var duration by mutableLongStateOf(0L)
    var playing by mutableStateOf(false)
    var loadedId by mutableStateOf<String?>(null)
    var speed by mutableFloatStateOf(1f)

    // scrub
    var seeking by mutableStateOf(false)
    var seekMs by mutableLongStateOf(0L)
    private var wasPlaying = false
    @Volatile var inFlight = false

    /** Écart moyen entre keyframes de la vidéo chargée (ms), -1 si inconnu. */
    var syncGapMs = -1L

    fun load(m: DownloadedMedia) {
        inFlight = false
        seeking = false
        loadedId = m.id
        position = 0L
        duration = m.durationMs ?: 0L
        syncGapMs = -1L
        speed = 1f
        player.playbackParameters = PlaybackParameters(1f)
        player.setSeekParameters(SeekParameters.EXACT)
        if (m.type == MediaType.PHOTO) {
            player.stop()
            player.clearMediaItems()
        } else {
            player.setMediaItem(MediaItem.fromUri(m.contentUri.toUri()))
            player.repeatMode = if (m.type == MediaType.GIF) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            player.prepare()
            player.playWhenReady = true
        }
    }

    fun toggle() {
        if (player.playbackState == Player.STATE_ENDED) {
            player.seekTo(0); player.play()
        } else if (player.playWhenReady) player.pause() else player.play()
    }

    fun skip(deltaMs: Long) {
        val limit = if (player.duration > 0) player.duration else Long.MAX_VALUE
        val target = (player.currentPosition + deltaMs).coerceIn(0L, limit)
        player.setSeekParameters(SeekParameters.EXACT)
        player.seekTo(target)
        position = target
    }

    fun beginScrub(fraction: Float) {
        if (duration <= 0L) return
        wasPlaying = player.playWhenReady
        player.playWhenReady = false
        seeking = true
        scrub(fraction)
    }

    fun scrub(fraction: Float) {
        if (seeking) seekMs = (fraction.coerceIn(0f, 1f) * duration).toLong()
    }

    fun endScrub() {
        if (!seeking) return
        seeking = false
        player.setSeekParameters(SeekParameters.EXACT)
        player.seekTo(seekMs)
        position = seekMs
        if (wasPlaying) {
            if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
            player.play()
        }
    }

    /**
     * Seek continu pendant le glissé : au plus un seek en vol, toujours vers la dernière
     * position demandée, cadencé sur les frames (~16 ms).
     * Choix des SeekParameters selon la densité de keyframes (voir [syncGapMs]).
     */
    suspend fun scrubLoop() {
        var last = -1L
        var sentAt = 0L
        var exactDone = true
        var lastMoveAt = SystemClock.uptimeMillis()
        while (seeking) {
            androidx.compose.runtime.withFrameNanos { }
            val target = seekMs
            val now = SystemClock.uptimeMillis()
            if (target != last) {
                // Doigt en mouvement : seek rapide sur image clé, un seul en vol (garde-fou 400 ms).
                if (!inFlight || now - sentAt > 400) {
                    val dir = if (last < 0 || target >= last) 1 else -1
                    player.setSeekParameters(scrubParams(dir))
                    inFlight = true
                    player.seekTo(target)
                    last = target
                    sentAt = now
                    exactDone = false
                }
                lastMoveAt = now
            } else if (!exactDone && !inFlight && now - lastMoveAt > 140) {
                // Doigt immobile : on affine sur l'image exacte.
                player.setSeekParameters(SeekParameters.EXACT)
                inFlight = true
                player.seekTo(target)
                sentAt = now
                exactDone = true
            }
        }
    }

    /** Pendant le glissé, toujours un seek sur image clé (rapide) ; l'image exacte vient à l'arrêt du doigt. */
    private fun scrubParams(dir: Int): SeekParameters {
        val gap = syncGapMs
        return when {
            gap in 0..SCRUB_SYNC_OK_MS || gap < 0 -> SeekParameters.CLOSEST_SYNC
            dir >= 0 -> SeekParameters.NEXT_SYNC
            else -> SeekParameters.PREVIOUS_SYNC
        }
    }
}

/** Écart moyen entre images clés de la piste vidéo (lit seulement l'index du conteneur). */
private fun syncGapMs(ctx: Context, uri: String): Long {
    val ex = MediaExtractor()
    return try {
        ex.setDataSource(ctx, uri.toUri(), null)
        val track = (0 until ex.trackCount).firstOrNull {
            ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
        } ?: return -1L
        ex.selectTrack(track)
        var syncs = 0
        var first = -1L
        var last = -1L
        var n = 0
        while (n < 100_000) {
            if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) {
                val ts = ex.sampleTime
                if (first < 0) first = ts
                last = ts
                syncs++
            }
            if (!ex.advance()) break
            n++
        }
        if (syncs < 2) 600_000L else (last - first) / (syncs - 1) / 1000
    } catch (_: Throwable) {
        -1L
    } finally {
        runCatching { ex.release() }
    }
}

@Composable
private fun rememberPlayback(): Playback {
    val ctx = LocalContext.current
    val pb = remember {
        // Les Spaces sont de l'AAC brut (ADTS) : sans ce réglage, ExoPlayer les juge non navigables
        // et tout seek revient à 0. Même chose pour les flux sans index (MP3, AMR…).
        val extractors = androidx.media3.extractor.DefaultExtractorsFactory()
            .setConstantBitrateSeekingEnabled(true)
            .setConstantBitrateSeekingAlwaysEnabled(true)
        val sources = androidx.media3.exoplayer.source.DefaultMediaSourceFactory(ctx, extractors)
        val tap = SpectrumTap()
        Playback(ExoPlayer.Builder(ctx).setRenderersFactory(SpectrumRenderersFactory(ctx, tap)).setMediaSourceFactory(sources).build(), tap)
    }
    DisposableEffect(pb) {
        val l = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { pb.playing = isPlaying }
            override fun onPlaybackStateChanged(state: Int) {
                if (pb.player.duration > 0) pb.duration = pb.player.duration
                if (state == Player.STATE_READY || state == Player.STATE_ENDED) pb.inFlight = false
            }
            override fun onRenderedFirstFrame() { pb.inFlight = false }
            override fun onPositionDiscontinuity(o: Player.PositionInfo, n: Player.PositionInfo, reason: Int) {
                if (!pb.seeking) pb.position = pb.player.currentPosition
            }
        }
        pb.player.addListener(l)
        onDispose { pb.player.removeListener(l); pb.player.release() }
    }
    // Position à chaque frame pendant la lecture (pas de polling lent).
    LaunchedEffect(pb, pb.playing) {
        if (pb.playing) {
            while (true) {
                androidx.compose.runtime.withFrameNanos { }
                if (!pb.seeking) pb.position = pb.player.currentPosition
                if (pb.player.duration > 0) pb.duration = pb.player.duration
            }
        } else if (!pb.seeking) pb.position = pb.player.currentPosition
    }
    LaunchedEffect(pb, pb.seeking) { if (pb.seeking) pb.scrubLoop() }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { pb.player.pause() }
    return pb
}

private val SPEEDS = floatArrayOf(0.75f, 1f, 1.25f, 1.5f, 2f)

// ---------------------------------------------------------------------------------------------
// Double tap par zones (retour visuel + cumul des sauts)
// ---------------------------------------------------------------------------------------------

private class Feedback(val zone: Int, val text: String, val stamp: Long)

@Stable
private class ZoneActions(private val pb: Playback) {
    var fb by mutableStateOf<Feedback?>(null)
    private var chainZone = 0
    private var chainAcc = 0
    private var chainAt = 0L

    fun inChain(z: Int) = z != 0 && z == chainZone && SystemClock.uptimeMillis() - chainAt < 700

    fun trigger(z: Int) {
        val now = SystemClock.uptimeMillis()
        if (z == 0) {
            pb.toggle()
            chainZone = 0
            fb = Feedback(0, if (pb.player.playWhenReady) "▶" else "||", now)
            return
        }
        chainAcc = if (inChain(z)) chainAcc + 10 else 10
        chainZone = z
        chainAt = now
        pb.skip(z * STEP_MS)
        fb = Feedback(z, if (z < 0) "<< ${chainAcc}s" else "${chainAcc}s >>", now)
    }
}

private fun zoneOf(x: Float, width: Int): Int = when {
    x < width / 3f -> -1
    x > width * 2f / 3f -> 1
    else -> 0
}

@Composable
private fun ZoneFeedback(zones: ZoneActions) {
    val t = T.colors
    val fb = zones.fb ?: return
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(fb) { shown = true; delay(650); shown = false }
    Box(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        val align = when (fb.zone) { -1 -> Alignment.CenterStart; 1 -> Alignment.CenterEnd; else -> Alignment.Center }
        Box(Modifier.align(align)) {
            Fade(shown, inMs = 60, outMs = 260) {
                Mono(
                    fb.text, Modifier.background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 14.dp, vertical = 8.dp),
                    size = 22.sp, color = t.accent, weight = FontWeight.ExtraBold, maxLines = 1,
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Barre de progression
// ---------------------------------------------------------------------------------------------

@Composable
private fun TimeRow(pb: Playback) {
    val t = T.colors
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Mono(clock(if (pb.seeking) pb.seekMs else pb.position), size = 13.sp, color = t.accent)
        Mono(clock(pb.duration), size = 13.sp, color = t.muted)
    }
}

/** Seekbar « ━━━●──── » : zone tactile 56dp, seek continu pendant le glissé. */
@Composable
private fun Scrub(pb: Playback, modifier: Modifier = Modifier) {
    val t = T.colors
    val frac = if (pb.duration > 0) ((if (pb.seeking) pb.seekMs else pb.position).toFloat() / pb.duration).coerceIn(0f, 1f) else 0f
    BoxWithConstraints(
        modifier.fillMaxWidth().height(56.dp)
            .semantics {
                contentDescription = "Progression de lecture"
                progressBarRangeInfo = ProgressBarRangeInfo(frac, 0f..1f)
                setProgress { v -> pb.beginScrub(v.coerceIn(0f, 1f)); pb.endScrub(); true }
            }
            .pointerInput(pb) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val w = size.width.toFloat().coerceAtLeast(1f)
                    try {
                        pb.beginScrub(down.position.x / w)
                        down.consume()
                        while (true) {
                            val ev = awaitPointerEvent()
                            val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                            c.consume()
                            if (!c.pressed) break
                            pb.scrub(c.position.x / w)
                        }
                    } finally {
                        pb.endScrub()
                    }
                }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        val charW = with(LocalDensity.current) { 16.sp.toPx() * 0.6f }
        val n = ((constraints.maxWidth / charW).toInt() - 1).coerceAtLeast(4)
        val pos = (frac * n).toInt().coerceIn(0, n)
        Row {
            Mono("━".repeat(pos) + "●", size = 16.sp, color = t.accent, maxLines = 1)
            Mono("─".repeat(n - pos), size = 16.sp, color = t.line, maxLines = 1)
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Pages
// ---------------------------------------------------------------------------------------------

private fun lerp(a: Float, b: Float, f: Float) = a + (b - a) * f

/** Photo : pinch-zoom, double tap zoom, pan quand zoomé ; ne consomme rien à l'échelle 1 (le pager garde le swipe). */
@Composable
private fun ZoomablePhoto(m: DownloadedMedia, active: Boolean, onZoomed: (Boolean) -> Unit, onTap: () -> Unit) {
    var scale by remember { mutableFloatStateOf(1f) }
    var ox by remember { mutableFloatStateOf(0f) }
    var oy by remember { mutableFloatStateOf(0f) }
    var boxW by remember { mutableFloatStateOf(1f) }
    var boxH by remember { mutableFloatStateOf(1f) }
    val scope = rememberCoroutineScope()
    val zoomed = scale > 1.01f
    LaunchedEffect(active) { if (!active) { scale = 1f; ox = 0f; oy = 0f } }
    LaunchedEffect(zoomed, active) { if (active) onZoomed(zoomed) }

    Box(
        Modifier.fillMaxSize()
            .androidx_onSize { w, h -> boxW = w.toFloat(); boxH = h.toFloat() }
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { onTap() },
                    onDoubleTap = { tap ->
                        val s0 = scale; val x0 = ox; val y0 = oy
                        val target = if (s0 > 1.05f) 1f else 2.5f
                        val tx = if (target == 1f) 0f else ((boxW / 2f - tap.x) * (target - 1f)).coerceIn(-boxW * (target - 1f) / 2f, boxW * (target - 1f) / 2f)
                        val ty = if (target == 1f) 0f else ((boxH / 2f - tap.y) * (target - 1f)).coerceIn(-boxH * (target - 1f) / 2f, boxH * (target - 1f) / 2f)
                        scope.launch {
                            animate(0f, 1f, animationSpec = tween(220)) { f, _ ->
                                scale = lerp(s0, target, f); ox = lerp(x0, tx, f); oy = lerp(y0, ty, f)
                            }
                        }
                    },
                )
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val ev = awaitPointerEvent()
                        val multi = ev.changes.count { it.pressed } > 1
                        if (multi || scale > 1.01f) {
                            val zoom = ev.calculateZoom()
                            val pan = ev.calculatePan()
                            val cen = ev.calculateCentroid(useCurrent = true)
                            val ns = (scale * zoom).coerceIn(1f, 6f)
                            if (cen.isSpecified) {
                                val cx = boxW / 2f; val cy = boxH / 2f
                                val k = ns / scale
                                val mx = boxW * (ns - 1f) / 2f
                                val my = boxH * (ns - 1f) / 2f
                                ox = ((cen.x - cx) * (1f - k) + ox * k + pan.x).coerceIn(-mx, mx)
                                oy = ((cen.y - cy) * (1f - k) + oy * k + pan.y).coerceIn(-my, my)
                                scale = ns
                                if (ns <= 1.001f) { scale = 1f; ox = 0f; oy = 0f }
                            }
                            ev.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    } while (ev.changes.any { it.pressed })
                }
            },
    ) {
        AsyncImage(
            m.contentUri, m.fileName, contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = scale; scaleY = scale; translationX = ox; translationY = oy },
        )
    }
}

private val Offset.isSpecified get() = this != Offset.Unspecified && !x.isNaN() && !y.isNaN()

private fun Modifier.androidx_onSize(f: (Int, Int) -> Unit): Modifier =
    this.then(Modifier.onSizeChanged { f(it.width, it.height) })

@OptIn(UnstableApi::class)
@Composable
private fun PlayablePage(
    m: DownloadedMedia,
    active: Boolean,
    pb: Playback,
    zones: ZoneActions,
    onToggleControls: () -> Unit,
) {
    val t = T.colors
    val isAudio = m.type == MediaType.AUDIO_SPACE
    val isGif = m.type == MediaType.GIF
    val gestures = Modifier.fillMaxSize().pointerInput(m.id, active) {
        var chain = false
        detectTapGestures(
            onPress = { o ->
                val z = zoneOf(o.x, size.width)
                chain = active && !isGif && zones.inChain(z)
                if (chain) zones.trigger(z)
            },
            onDoubleTap = { o ->
                if (active && !isGif && !chain) zones.trigger(zoneOf(o.x, size.width))
                chain = false
            },
            onTap = {
                if (!chain) onToggleControls()
                chain = false
            },
        )
    }
    Box(Modifier.fillMaxSize()) {
        if (isAudio) {
            SpectrumView(pb.spectrum, active, Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 28.dp))
            Box(gestures)
        } else {
            if (active) {
                AndroidView(
                    factory = { c ->
                        PlayerView(c).apply {
                            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                            useController = false
                            setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
                            player = pb.player
                        }
                    },
                    onRelease = { it.player = null },
                    modifier = Modifier.fillMaxSize(),
                )
            } else if (m.thumbnailUrl != null) {
                AsyncImage(m.thumbnailUrl, null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
            }
            Box(gestures)
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Plein écran immersif
// ---------------------------------------------------------------------------------------------

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
private fun ImmersiveEffect(immersive: Boolean) {
    val activity = LocalContext.current.findActivity()
    DisposableEffect(immersive, activity) {
        if (!immersive || activity == null) return@DisposableEffect onDispose { }
        val window = activity.window
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
        val originalCutout = if (Build.VERSION.SDK_INT >= 28) window.attributes.layoutInDisplayCutoutMode else 0
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes = window.attributes.also { it.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES }
        }
        onDispose {
            controller.show(WindowInsetsCompat.Type.systemBars())
            if (Build.VERSION.SDK_INT >= 28) {
                window.attributes = window.attributes.also { it.layoutInDisplayCutoutMode = originalCutout }
            }
        }
    }
}

/** En plein écran, oriente selon le média : vidéo horizontale → paysage forcé (même rotation auto coupée). */
@Composable
private fun FullscreenOrientation(fullscreen: Boolean, media: DownloadedMedia) {
    val activity = LocalContext.current.findActivity()
    val wide = (media.width ?: 0) > (media.height ?: 0)
    val tall = (media.height ?: 0) > (media.width ?: 0)
    DisposableEffect(fullscreen, wide, tall, activity) {
        if (!fullscreen || activity == null) return@DisposableEffect onDispose { }
        val original = activity.requestedOrientation
        activity.requestedOrientation = when {
            wide -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            tall -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            else -> ActivityInfo.SCREEN_ORIENTATION_FULL_USER
        }
        onDispose { activity.requestedOrientation = original }
    }
}

// ---------------------------------------------------------------------------------------------
// Écran
// ---------------------------------------------------------------------------------------------

@Composable
fun PlayerScreen(
    request: ViewerRequest,
    folderLabel: String,
    onClose: () -> Unit,
    onDelete: (DownloadedMedia) -> Unit,
) {
    val t = T.colors
    val ctx = LocalContext.current
    val items = request.items
    if (items.isEmpty()) return
    val itemsState by rememberUpdatedState(items)
    val pager = rememberPagerState(initialPage = request.index.coerceIn(0, items.lastIndex)) { itemsState.size }
    val cur = items[pager.currentPage.coerceIn(0, items.lastIndex)]
    val active = items.getOrNull(pager.settledPage)

    val pb = rememberPlayback()
    val zones = remember(pb) { ZoneActions(pb) }
    var fullscreen by rememberSaveable { mutableStateOf(false) }
    var controlsVisible by remember { mutableStateOf(true) }
    var interaction by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    var zoomed by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }

    val landscape = androidx.compose.ui.platform.LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    // En paysage, le lecteur est toujours immersif : la zone média prend tout l'écran.
    val immersive = fullscreen || landscape
    ImmersiveEffect(immersive)
    BackHandler { if (fullscreen) fullscreen = false else onClose() }

    LaunchedEffect(active?.id) {
        zoomed = false
        val m = active ?: return@LaunchedEffect
        pb.load(m)
        if (m.type == MediaType.VIDEO) {
            val gap = withContext(Dispatchers.IO) { syncGapMs(ctx, m.contentUri) }
            if (pb.loadedId == m.id) pb.syncGapMs = gap
        }
    }
    LaunchedEffect(pager.settledPage) { controlsVisible = true; interaction++ }
    LaunchedEffect(immersive) { controlsVisible = true; interaction++ }
    // masquage auto des contrôles ~3 s après la dernière interaction, pendant la lecture
    LaunchedEffect(immersive, controlsVisible, interaction, pb.playing, pb.seeking, cur.type) {
        val idle = cur.type == MediaType.PHOTO || pb.playing
        if (immersive && controlsVisible && !pb.seeking && idle) { delay(3000); controlsVisible = false }
    }

    val toggleControls: () -> Unit = { controlsVisible = !controlsVisible; interaction++ }
    val back: () -> Unit = { if (fullscreen) fullscreen = false else onClose() }
    val mediaBg = if (immersive) Color.Black else t.surface
    val showSeek = (cur.type == MediaType.VIDEO || cur.type == MediaType.AUDIO_SPACE) && pb.loadedId == cur.id

    Box(Modifier.fillMaxSize().background(if (immersive) Color.Black else t.bg)) {
        Column(Modifier.fillMaxSize().then(if (immersive) Modifier else Modifier.statusBarsPadding().navigationBarsPadding())) {
            if (!immersive) {
                Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    TuiButton("< ret", "Retour à la bibliothèque", onClose)
                    Mono(headerInfo(cur), Modifier.weight(1f).padding(horizontal = 8.dp), size = 12.sp, color = t.muted, maxLines = 1, align = TextAlign.Center)
                    Box {
                        TuiButton("[…]", "Plus d'options", { menu = true })
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, containerColor = t.surface, shape = RectangleShape, border = androidx.compose.foundation.BorderStroke(1.dp, t.line)) {
                            DropdownMenuItem(
                                text = { Mono(if (cur.platform == Platform.X) "copier le lien du tweet" else "copier le lien du post", size = 13.sp) },
                                onClick = { copy(ctx, "lien", cur.sourceUrl); menu = false },
                            )
                            if (cur.text.isNotBlank()) DropdownMenuItem(
                                text = { Mono("copier le texte", size = 13.sp) },
                                onClick = { copy(ctx, "texte", cur.text); menu = false },
                            )
                        }
                    }
                }
            }

            // zone média (même composition en normal et en plein écran)
            Box(
                Modifier.then(if (immersive) Modifier else Modifier.padding(top = 16.dp)).fillMaxWidth().weight(1f).background(mediaBg),
            ) {
                Box(
                    Modifier.fillMaxSize().pointerInput(immersive, zoomed) {
                        if (!zoomed) {
                            var total = 0f
                            detectVerticalDragGestures(
                                onDragStart = { total = 0f },
                                onDragEnd = { if (total > 120.dp.toPx()) back() },
                                onDragCancel = { },
                            ) { c, dy -> total += dy; c.consume() }
                        }
                    },
                ) {
                    HorizontalPager(
                        pager, Modifier.fillMaxSize(),
                        userScrollEnabled = !pb.seeking && !zoomed,
                        beyondViewportPageCount = 1,
                        key = { items.getOrNull(it)?.id ?: it },
                    ) { page ->
                        val m = items.getOrNull(page) ?: return@HorizontalPager
                        val isActive = page == pager.settledPage
                        if (m.type == MediaType.PHOTO) {
                            ZoomablePhoto(m, isActive, onZoomed = { zoomed = it }, onTap = toggleControls)
                        } else {
                            PlayablePage(m, isActive, pb, zones, toggleControls)
                        }
                    }
                }

                if (cur.type == MediaType.VIDEO || cur.type == MediaType.AUDIO_SPACE) ZoneFeedback(zones)

                if (pb.seeking) {
                    Mono(
                        clock(pb.seekMs) + " / " + clock(pb.duration),
                        Modifier.align(Alignment.Center).background(Color.Black.copy(alpha = 0.7f)).padding(horizontal = 16.dp, vertical = 10.dp),
                        size = 34.sp, color = t.accent, weight = FontWeight.ExtraBold, maxLines = 1,
                    )
                }

                if (!immersive && cur.type != MediaType.AUDIO_SPACE) {
                    FullscreenButton(
                        exit = false, onClick = { fullscreen = true },
                        modifier = Modifier.align(Alignment.BottomEnd).padding(10.dp).background(Color.Black.copy(alpha = 0.5f)),
                        tint = Color.White, border = Color.White.copy(alpha = 0.35f),
                    )
                }

                if (!immersive && items.size > 1) {
                    Mono(
                        "${pager.currentPage + 1}/${items.size}",
                        Modifier.align(Alignment.TopEnd).background(t.bg.copy(alpha = 0.75f)).padding(horizontal = 8.dp, vertical = 4.dp),
                        size = 11.sp, color = t.accent, weight = FontWeight.ExtraBold,
                    )
                }

                if (immersive) {
                    Fade(controlsVisible || pb.seeking, Modifier.fillMaxSize(), inMs = 120, outMs = 200) {
                        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))) {
                            Row(
                                Modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.45f)).padding(horizontal = 12.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                TuiButton("< ret", if (fullscreen) "Quitter le plein écran" else "Retour à la bibliothèque", back)
                                Mono(headerInfo(cur), Modifier.weight(1f).padding(horizontal = 8.dp), size = 12.sp, color = Color.White.copy(alpha = 0.7f), maxLines = 1, align = TextAlign.Center)
                                if (items.size > 1) Mono("${pager.currentPage + 1}/${items.size}", size = 12.sp, color = t.accent, weight = FontWeight.ExtraBold)
                            }
                            Box(Modifier.weight(1f))
                            if (showSeek) {
                                Column(Modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.45f)).padding(horizontal = 16.dp)) {
                                    Scrub(pb)
                                    Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                        PlayToggle(pb, Modifier.width(120.dp), size = 13.sp)
                                        Mono(clock(if (pb.seeking) pb.seekMs else pb.position) + " / " + clock(pb.duration), size = 13.sp, color = Color.White.copy(alpha = 0.85f), maxLines = 1)
                                        Box(Modifier.weight(1f))
                                        if (cur.type == MediaType.AUDIO_SPACE) SpeedButton(pb, Modifier.width(96.dp))
                                        FullscreenButton(exit = fullscreen, onClick = { fullscreen = !fullscreen; interaction++ }, tint = Color.White, border = Color.White.copy(alpha = 0.35f))
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (!immersive) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        val who = "@" + cur.authorHandle.removePrefix("@").ifBlank { cur.authorName }
                        Mono(
                            who + " · " + DateUtils.getRelativeTimeSpanString(cur.createdAt, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS),
                            size = 12.sp, color = t.accent,
                        )
                        Mono(cur.text.ifBlank { cur.authorName.ifBlank { cur.fileName } }, size = 16.sp, weight = FontWeight.ExtraBold, lineHeight = 22.sp, maxLines = 3, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    }

                    if (showSeek) {
                        Column {
                            TimeRow(pb)
                            Scrub(pb)
                            if (cur.type == MediaType.AUDIO_SPACE) SpaceControls(pb)
                            else PlayToggle(pb, Modifier.fillMaxWidth().height(52.dp), size = 15.sp)
                        }
                    }

                    Column(
                        Modifier.fillMaxWidth().drawDashedTop(t.line).padding(top = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Meta("taille", "${compactSize(cur.sizeBytes)} · ${cur.mimeType.substringAfter('/', cur.mimeType)}" +
                            if (cur.width != null && cur.height != null) " · ${cur.width}×${cur.height}" else "")
                        Meta("chemin", "$folderLabel/${cur.fileName}")
                    }

                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TuiButton("partager", "Partager ce média", { share(ctx, cur) }, Modifier.weight(1f).height(52.dp), size = 12.sp)
                        TuiButton(
                            if (cur.platform == Platform.X) "ouvrir tweet" else "ouvrir post",
                            "Ouvrir le post dans l'app ${cur.platform.label}", { openPost(ctx, cur) },
                            Modifier.weight(1f).height(52.dp), size = 12.sp,
                        )
                        TuiButton("rm", "Supprimer ce média", { confirmDelete = true }, Modifier.weight(1f).height(52.dp), kind = BtnKind.Danger, size = 12.sp)
                    }
                }
            }
        }
    }

    if (confirmDelete) {
        TuiDialog("rm ${cur.fileName}", { confirmDelete = false }) {
            Mono("Supprimer « ${cur.fileName} » ? Le fichier et son entrée seront effacés, sans retour possible.", size = 12.sp, lineHeight = 18.sp)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TuiButton("[ annuler ]", "Annuler la suppression", { confirmDelete = false }, Modifier.weight(1f))
                TuiButton("[ rm ${cur.fileName.take(12)} ]", "Supprimer définitivement ${cur.fileName}", {
                    confirmDelete = false
                    onDelete(cur)
                }, Modifier.weight(1.4f), kind = BtnKind.Danger)
            }
        }
    }
}

@Composable
private fun Fade(visible: Boolean, modifier: Modifier = Modifier, inMs: Int, outMs: Int, content: @Composable () -> Unit) {
    AnimatedVisibility(visible, modifier, enter = fadeIn(tween(inMs)), exit = fadeOut(tween(outMs))) { content() }
}

@Composable
private fun Meta(k: String, v: String) {
    Row {
        Mono(k.padEnd(8), size = 11.sp, color = T.colors.muted)
        Mono(v, Modifier.weight(1f), size = 11.sp)
    }
}

private fun Modifier.drawDashedTop(color: Color): Modifier = this.drawBehind {
    drawLine(
        color, Offset(0f, 0f), Offset(size.width, 0f), 1.dp.toPx(),
        pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx())),
    )
}

@Composable
private fun PlayToggle(pb: Playback, modifier: Modifier, size: androidx.compose.ui.unit.TextUnit = 16.sp) {
    TuiButton(
        if (pb.playing) "❚❚ pause" else "▶ play",
        if (pb.playing) "Mettre en pause" else "Lecture",
        { pb.toggle() },
        modifier, kind = BtnKind.AccentOutline, size = size,
    )
}

@Composable
private fun SpeedButton(pb: Playback, modifier: Modifier) {
    TuiButton(String.format(Locale.US, "x%.2f", pb.speed).trimEnd('0').trimEnd('.'), "Vitesse de lecture", {
        val next = SPEEDS[(SPEEDS.indexOfFirst { it == pb.speed } + 1) % SPEEDS.size]
        pb.speed = next
        pb.player.playbackParameters = PlaybackParameters(next)
    }, modifier)
}

@Composable
private fun SpaceControls(pb: Playback) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TuiButton("-15s", "Reculer de 15 secondes", { pb.skip(-15_000) }, Modifier.weight(1f))
        PlayToggle(pb, Modifier.weight(1.4f), size = 14.sp)
        TuiButton("+15s", "Avancer de 15 secondes", { pb.skip(15_000) }, Modifier.weight(1f))
        SpeedButton(pb, Modifier.weight(1f))
    }
}

private fun headerInfo(m: DownloadedMedia): String {
    val ext = m.fileName.substringAfterLast('.', "").lowercase()
    return listOfNotNull(
        m.platform.badge.lowercase(),
        ext.ifBlank { null },
        m.height?.takeIf { it > 0 && m.type != MediaType.AUDIO_SPACE }?.let { "${it}p" },
        compactSize(m.sizeBytes),
    ).joinToString(" · ")
}

private fun copy(ctx: Context, label: String, text: String) {
    (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(label, text))
}

private fun share(ctx: Context, m: DownloadedMedia) {
    val i = Intent(Intent.ACTION_SEND).apply {
        type = m.mimeType.ifBlank { "*/*" }
        val uri = m.contentUri.toUri()
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newRawUri(m.fileName, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    ctx.startActivity(Intent.createChooser(i, "Partager").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

private fun openPost(ctx: Context, m: DownloadedMedia) {
    if (m.sourceUrl.isBlank()) return
    val uri = m.sourceUrl.toUri()
    // D'abord l'app de la plateforme (X ou Instagram, même si ses liens ne lui sont pas associés), sinon le navigateur.
    val inApp = Intent(Intent.ACTION_VIEW, uri).setPackage(m.platform.appPackage).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    val opened = runCatching { ctx.startActivity(inApp) }.isSuccess
    if (!opened) runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}
