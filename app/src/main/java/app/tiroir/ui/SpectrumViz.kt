package app.tiroir.ui

import androidx.compose.foundation.layout.fillMaxSize
import android.content.Context
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

const val SPECTRUM_BANDS = 10
/** Largeur d'une barre, en caractères. */
private const val BAR_W = 3

/**
 * AudioProcessor passe-plat : copie le PCM tel quel vers la sortie et, quand [enabled], en tire un spectre
 * (FFT radix-2 maison, fenêtre 2048, pas 1024) publié dans une petite file circulaire horodatée.
 */
@OptIn(UnstableApi::class)
class SpectrumTap : BaseAudioProcessor() {
    @Volatile var enabled = false

    private val n = 2048
    private val hop = 1024
    private val win = FloatArray(n) { (0.5 - 0.5 * cos(2.0 * PI * it / n)).toFloat() }
    private val cosT = FloatArray(n / 2) { cos(2.0 * PI * it / n).toFloat() }
    private val sinT = FloatArray(n / 2) { -sin(2.0 * PI * it / n).toFloat() }
    private val rev = IntArray(n).also { r ->
        val bits = Integer.numberOfTrailingZeros(n)
        for (i in 0 until n) r[i] = Integer.reverse(i) ushr (32 - bits)
    }
    private val ring = FloatArray(n)          // derniers échantillons mono
    private var ringPos = 0
    private var sinceHop = 0
    private val re = FloatArray(n)
    private val im = FloatArray(n)
    private val mag = FloatArray(n / 2 + 1)
    private val bandLo = FloatArray(SPECTRUM_BANDS)
    private val bandHi = FloatArray(SPECTRUM_BANDS)
    private var channels = 2
    private var float = false

    // File de sortie (écrivain : thread audio ; lecteur : thread UI).
    val slots = 40
    private val slotLevels = Array(slots) { FloatArray(SPECTRUM_BANDS) }
    private val slotTs = LongArray(slots)
    @Volatile private var head = -1

    /** Copie dans [out] le plus récent spectre daté <= [atNanos] ; renvoie son horodatage (ou -1). */
    fun read(atNanos: Long, out: FloatArray): Long {
        val h = head
        if (h < 0) return -1
        var i = h
        for (k in 0 until slots) {
            val s = ((i % slots) + slots) % slots
            val ts = slotTs[s]
            if (ts != 0L && ts <= atNanos) {
                System.arraycopy(slotLevels[s], 0, out, 0, SPECTRUM_BANDS)
                return ts
            }
            i--
            if (i < 0 && h < slots) break
        }
        return -1
    }

    @Throws(AudioProcessor.UnhandledAudioFormatException::class)
    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        val enc = inputAudioFormat.encoding
        if (enc != C.ENCODING_PCM_16BIT && enc != C.ENCODING_PCM_FLOAT) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        float = enc == C.ENCODING_PCM_FLOAT
        channels = max(1, inputAudioFormat.channelCount)
        val sr = inputAudioFormat.sampleRate.toFloat()
        val fLo = 60f
        val fHi = min(12000f, sr / 2f * 0.92f)
        val ratio = fHi / fLo
        for (b in 0 until SPECTRUM_BANDS) {
            bandLo[b] = fLo * ratio.pow(b.toFloat() / SPECTRUM_BANDS) * n / sr
            bandHi[b] = fLo * ratio.pow((b + 1f) / SPECTRUM_BANDS) * n / sr
        }
        return inputAudioFormat
    }

    override fun onFlush() { resetAccum() }
    override fun onReset() { resetAccum() }

    private fun resetAccum() {
        ring.fill(0f); ringPos = 0; sinceHop = 0
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val size = inputBuffer.remaining()
        if (size == 0) return
        if (enabled) analyse(inputBuffer.duplicate().order(ByteOrder.nativeOrder()))
        val out = replaceOutputBuffer(size)
        out.put(inputBuffer)
        out.flip()
    }

    private fun analyse(b: ByteBuffer) {
        val ch = channels
        val bytes = if (float) 4 else 2
        val frames = b.remaining() / (bytes * ch)
        val inv = 1f / ch
        for (f in 0 until frames) {
            var s = 0f
            if (float) for (c in 0 until ch) s += b.getFloat() else for (c in 0 until ch) s += b.getShort() * (1f / 32768f)
            ring[ringPos] = s * inv
            ringPos = (ringPos + 1) and (n - 1)
            if (++sinceHop >= hop) { sinceHop = 0; fft() }
        }
    }

    private fun fft() {
        // ringPos pointe sur le plus ancien échantillon
        for (i in 0 until n) {
            val v = ring[(ringPos + i) and (n - 1)] * win[i]
            val r = rev[i]
            re[r] = v; im[r] = 0f
        }
        var len = 2
        while (len <= n) {
            val half = len shr 1
            val step = n / len
            var i = 0
            while (i < n) {
                var k = 0
                for (j in i until i + half) {
                    val wr = cosT[k]; val wi = sinT[k]
                    val xr = re[j + half] * wr - im[j + half] * wi
                    val xi = re[j + half] * wi + im[j + half] * wr
                    re[j + half] = re[j] - xr; im[j + half] = im[j] - xi
                    re[j] += xr; im[j] += xi
                    k += step
                }
                i += len
            }
            len = len shl 1
        }
        val norm = 4f / n
        for (i in 0..n / 2) mag[i] = sqrt(re[i] * re[i] + im[i] * im[i]) * norm

        val slot = (head + 1).let { if (it < 0) 0 else it } % slots
        val dst = slotLevels[slot]
        for (bnd in 0 until SPECTRUM_BANDS) {
            val lo = bandLo[bnd]; val hi = bandHi[bnd]
            var m: Float
            if (hi - lo < 1f) {
                val c = (lo + hi) * 0.5f
                val i0 = c.toInt().coerceIn(0, n / 2 - 1)
                val fr = c - i0
                m = mag[i0] * (1 - fr) + mag[i0 + 1] * fr
            } else {
                m = 0f
                for (i in floor(lo).toInt()..min(ceil(hi).toInt(), n / 2)) if (mag[i] > m) m = mag[i]
            }
            val db = 20f * 0.4342945f * ln(m + 1e-7f) + 14f * bnd / SPECTRUM_BANDS   // pente +14 dB sur le spectre
            dst[bnd] = ((db + 62f) / 52f).coerceIn(0f, 1f)
        }
        slotTs[slot] = SystemClock.elapsedRealtimeNanos()
        head = if (head < 0) 0 else head + 1
    }
}

@OptIn(UnstableApi::class)
class SpectrumRenderersFactory(ctx: Context, private val tap: SpectrumTap) : DefaultRenderersFactory(ctx) {
    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioOutputPlaybackParameters: Boolean,
    ): AudioSink = DefaultAudioSink.Builder(context)
        .setEnableFloatOutput(enableFloatOutput)
        .setEnableAudioTrackPlaybackParams(enableAudioOutputPlaybackParameters)
        .setAudioProcessors(arrayOf<AudioProcessor>(tap))
        .build()
}

private const val SYNC_DELAY_MS = 140L      // latence moyenne du tampon de sortie
private const val GLYPHS = " ▁▂▃▄▅▆▇█"

/** Visualiseur ASCII temps réel. N'analyse que si [active] et l'écran est au premier plan. */
@Composable
fun SpectrumView(tap: SpectrumTap, active: Boolean, modifier: Modifier = Modifier) {
    val t = T.colors
    val animated = rememberAnimationsEnabled()
    var resumed by remember { mutableStateOf(true) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { resumed = true }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { resumed = false }
    val run = active && resumed && animated
    DisposableEffect(run) {
        tap.enabled = run
        onDispose { tap.enabled = false }
    }

    val bands = SPECTRUM_BANDS
    val shown = remember { FloatArray(bands) }
    val peak = remember { FloatArray(bands) }
    val peakAge = remember { FloatArray(bands) }
    val target = remember { FloatArray(bands) }
    val sig = remember { IntArray(bands * 2) }
    var tick by remember { mutableLongStateOf(0L) }

    BoxWithConstraints(modifier) {
        val density = LocalDensity.current
        val gap = 1
        val cols = bands * (BAR_W + gap) - gap
        val maxW = constraints.maxWidth.toFloat()
        val fontPx = (maxW / (cols * 0.6f)).coerceIn(with(density) { 7.sp.toPx() }, with(density) { 32.sp.toPx() })
        val rows = 10
        val sb = remember { StringBuilder() }
        val pk = remember { StringBuilder() }

        if (!animated) {
            // reduced motion : barres statiques basses
            for (b in 0 until bands) shown[b] = 0.10f + 0.08f * (1 + sin(b * 0.7f))
        }

        LaunchedEffect(run, rows) {
            if (!run) {
                // retombée douce puis arrêt
                var last = 0L
                while (shown.any { it > 0.002f } || peak.any { it > 0.002f }) {
                    val now = withFrameNanos { it }
                    val dt = if (last == 0L) 0.016f else ((now - last) / 1e9f).coerceAtMost(0.05f)
                    last = now
                    val k = 1f - 0.85f.pow(dt * 60f)
                    for (b in 0 until bands) { shown[b] -= shown[b] * k; peak[b] = max(0f, peak[b] - 1.2f * dt) }
                    tick++
                }
                if (!animated) { for (b in 0 until bands) { shown[b] = 0.10f + 0.08f * (1 + sin(b * 0.7f)); peak[b] = 0f }; tick++ }
                return@LaunchedEffect
            }
            var last = 0L
            while (true) {
                val now = withFrameNanos { it }
                val dt = if (last == 0L) 0.016f else ((now - last) / 1e9f).coerceAtMost(0.05f)
                last = now
                val nowRt = SystemClock.elapsedRealtimeNanos()
                val ts = tap.read(nowRt - SYNC_DELAY_MS * 1_000_000L, target)
                val stale = ts < 0 || nowRt - SYNC_DELAY_MS * 1_000_000L - ts > 150_000_000L
                val up = 1f - 0.4f.pow(dt * 60f)      // attaque rapide (~0.6/frame)
                val down = 1f - 0.85f.pow(dt * 60f)   // retombée douce (~0.15/frame)
                for (b in 0 until bands) {
                    val tg = if (stale) 0f else target[b]
                    shown[b] += (tg - shown[b]) * (if (tg > shown[b]) up else down)
                    if (shown[b] >= peak[b]) { peak[b] = shown[b]; peakAge[b] = 0f }
                    else { peakAge[b] += dt; if (peakAge[b] > 0.35f) peak[b] = max(shown[b], peak[b] - 0.9f * dt) }
                }
                tick++
            }
        }

        // Dessin direct (pas de texte) : hauteurs quantifiées par 1/8 de case comme ▁▂▃▄▅▆▇█,
        // mais sans débordement, sans retour à la ligne ni jour entre les caractères.
        val accent = t.accent
        val muted = t.muted
        androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
            tick // lu ici pour que chaque nouvelle frame redessine
            val total = rows * 8
            val gapR = 0.45f
            val maxBar = 56.dp.toPx()
            val bw = min(maxBar, size.width * 0.92f / (bands + (bands - 1) * gapR))
            val gw = bw * gapR
            val fullW = bands * bw + (bands - 1) * gw
            val x0 = (size.width - fullW) / 2f
            val barH = min(size.height * 0.86f, fullW * 0.62f)
            val y0 = (size.height + barH) / 2f   // base des barres
            val step = barH / total
            val capH = max(2.dp.toPx(), step * 0.9f)
            for (b in 0 until bands) {
                val q = (shown[b] * total + 0.5f).toInt().coerceIn(0, total)
                val pq = (peak[b] * total + 0.5f).toInt().coerceIn(0, total)
                val x = x0 + b * (bw + gw)
                if (q > 0) drawRect(accent, androidx.compose.ui.geometry.Offset(x, y0 - q * step), androidx.compose.ui.geometry.Size(bw, q * step))
                if (pq > q + 4) drawRect(muted, androidx.compose.ui.geometry.Offset(x, y0 - pq * step), androidx.compose.ui.geometry.Size(bw, capH))
            }
        }
    }
}
