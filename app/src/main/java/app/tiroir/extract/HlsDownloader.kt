package app.tiroir.extract

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.io.IOException
import java.io.OutputStream

/**
 * Téléchargeur HLS minimal : master playlist -> meilleure variante -> media playlist,
 * puis concaténation des segments dans [OutputStream].
 *
 * - Segments MPEG-TS : concaténés tels quels (fichier .ts lisible).
 * - Segments audio "packed" (.aac ADTS des Spaces) : les tags ID3 (horodatage HLS en tête et
 *   métadonnées intercalées) sont retirés, ce qui donne un flux ADTS propre (.aac) lisible par ExoPlayer.
 * - fMP4 : le segment d'init (#EXT-X-MAP) est écrit une seule fois en tête.
 * - Flux chiffrés (#EXT-X-KEY autre que NONE) : non pris en charge.
 */
object HlsDownloader {

    /** Nombre de segments téléchargés en avance (l'écriture reste dans l'ordre). */
    private const val PARALLELISM = 3
    private const val MAX_ATTEMPTS = 3
    private const val MAX_PLAYLIST_DEPTH = 3

    private data class ByteRange(val length: Long, val offset: Long)
    private data class Segment(val url: String, val range: ByteRange?)
    private data class MediaPlaylist(val init: Segment?, val segments: List<Segment>, val ended: Boolean)

    /** Télécharge une playlist HLS (master ou media) et écrit le flux concaténé dans [out].
     *  onProgress(octetsFaits, octetsTotalEstimés ou -1). Annulable via la coroutine.
     *
     *  Reprise : [startSegment] = nombre de segments déjà écrits (le segment d'init fMP4 n'est écrit
     *  que si 0), [startBytes] = octets déjà présents dans la sortie (compte de progression).
     *  [onSegmentDone] (segmentsÉcrits, octetsTotauxÉcrits) est appelé après l'écriture complète de
     *  chaque segment : c'est le point de reprise. Lève [ResumeMismatchException] si la playlist a
     *  moins de segments que [startSegment] (découpage différent : il faut repartir de zéro). */
    suspend fun download(
        playlistUrl: String,
        out: OutputStream,
        onProgress: (Long, Long) -> Unit,
        startSegment: Int = 0,
        startBytes: Long = 0L,
        onSegmentDone: ((Int, Long) -> Unit)? = null,
    ) {
        withContext(Dispatchers.IO) {
            onProgress(startBytes, -1L)
            val playlist = resolveMediaPlaylist(playlistUrl)
            if (playlist.segments.isEmpty()) {
                throw ExtractionException("La playlist HLS ne contient aucun segment.")
            }
            val total = playlist.segments.size
            if (startSegment > total) throw ResumeMismatchException(startSegment, total)

            var done = startBytes
            if (startSegment == 0) {
                playlist.init?.let { init ->
                    val bytes = fetchBytesWithRetry(init)
                    out.write(bytes)
                    done += bytes.size
                }
            }

            var segmentsDone = startSegment

            coroutineScope {
                val window = ArrayDeque<Deferred<ByteArray>>()
                var next = startSegment
                while (next < total && window.size < PARALLELISM) {
                    val seg = playlist.segments[next++]
                    window.addLast(async { fetchBytesWithRetry(seg) })
                }
                while (window.isNotEmpty()) {
                    ensureActive()
                    val raw = window.removeFirst().await()
                    if (next < total) {
                        val seg = playlist.segments[next++]
                        window.addLast(async { fetchBytesWithRetry(seg) })
                    }
                    val data = cleanPackedAudio(raw)
                    out.write(data)
                    segmentsDone++
                    done += data.size
                    onSegmentDone?.invoke(segmentsDone, done)
                    val estimate = if (segmentsDone == total) done
                    else done + (done / segmentsDone) * (total - segmentsDone)
                    onProgress(done, estimate)
                }
            }
            out.flush()
            onProgress(done, done)
        }
    }

    /** La playlist (rafraîchie) ne correspond plus au point de reprise. */
    class ResumeMismatchException(val startSegment: Int, val total: Int) :
        IOException("Playlist HLS modifiée ($total segments, reprise demandée au segment $startSegment)")

    // ---------------------------------------------------------------------------------------
    // Playlists
    // ---------------------------------------------------------------------------------------

    private suspend fun resolveMediaPlaylist(startUrl: String): MediaPlaylist {
        var url = startUrl
        repeat(MAX_PLAYLIST_DEPTH) {
            val text = fetchText(url)
            if (!text.trimStart().startsWith("#EXTM3U")) {
                throw ExtractionException("Réponse inattendue : ce n'est pas une playlist HLS.")
            }
            val variant = pickBestVariant(text, url)
            if (variant == null) return parseMediaPlaylist(text, url)
            url = variant
        }
        throw ExtractionException("Playlist HLS trop imbriquée.")
    }

    /** Renvoie l'URL de la meilleure variante si [text] est une master playlist, sinon null. */
    private fun pickBestVariant(text: String, baseUrl: String): String? {
        val lines = text.lines().map { it.trim() }
        var best: String? = null
        var bestScore = Long.MIN_VALUE
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            if (line.startsWith("#EXT-X-STREAM-INF:")) {
                val attrs = parseAttributes(line.substringAfter(':'))
                val bandwidth = (attrs["AVERAGE-BANDWIDTH"] ?: attrs["BANDWIDTH"])?.toLongOrNull() ?: 0L
                val pixels = attrs["RESOLUTION"]?.split('x')?.let { p ->
                    (p.getOrNull(0)?.toLongOrNull() ?: 0L) * (p.getOrNull(1)?.toLongOrNull() ?: 0L)
                } ?: 0L
                // La résolution prime, puis le débit.
                val score = pixels * 1000L + bandwidth / 1000L
                var j = i + 1
                while (j < lines.size && (lines[j].isEmpty() || lines[j].startsWith("#"))) j++
                if (j < lines.size && score > bestScore) {
                    bestScore = score
                    best = resolveUrl(baseUrl, lines[j])
                }
                i = j
            }
            i++
        }
        return best
    }

    private fun parseMediaPlaylist(text: String, baseUrl: String): MediaPlaylist {
        val segments = ArrayList<Segment>()
        var init: Segment? = null
        var pendingRange: ByteRange? = null
        val lastEnd = HashMap<String, Long>()
        var ended = false

        for (raw in text.lines()) {
            val line = raw.trim()
            when {
                line.isEmpty() -> Unit
                line.startsWith("#EXT-X-KEY:") -> {
                    val method = parseAttributes(line.substringAfter(':'))["METHOD"] ?: "NONE"
                    if (!method.equals("NONE", ignoreCase = true)) {
                        throw ExtractionException("Flux HLS chiffré ($method) : non pris en charge.")
                    }
                }
                line.startsWith("#EXT-X-MAP:") -> {
                    val attrs = parseAttributes(line.substringAfter(':'))
                    val uri = attrs["URI"]
                    if (uri != null && init == null) {
                        val range = attrs["BYTERANGE"]?.let { parseByteRange(it, 0L) }
                        init = Segment(resolveUrl(baseUrl, uri), range)
                    }
                }
                line.startsWith("#EXT-X-BYTERANGE:") -> {
                    pendingRange = parseByteRange(line.substringAfter(':'), null)
                }
                line.startsWith("#EXT-X-ENDLIST") -> ended = true
                line.startsWith("#") -> Unit
                else -> {
                    val url = resolveUrl(baseUrl, line)
                    val range = pendingRange?.let { r ->
                        val offset = if (r.offset >= 0) r.offset else (lastEnd[url] ?: 0L)
                        lastEnd[url] = offset + r.length
                        ByteRange(r.length, offset)
                    }
                    segments.add(Segment(url, range))
                    pendingRange = null
                }
            }
        }
        return MediaPlaylist(init, segments, ended)
    }

    /** "n[@o]" ; offset = -1 si absent (à déduire du segment précédent). */
    private fun parseByteRange(value: String, defaultOffset: Long?): ByteRange? {
        val parts = value.trim().removeSurrounding("\"").split('@')
        val length = parts[0].toLongOrNull() ?: return null
        val offset = parts.getOrNull(1)?.toLongOrNull() ?: defaultOffset ?: -1L
        return ByteRange(length, offset)
    }

    /** Parse une liste d'attributs HLS : KEY=VALUE,KEY="VALUE, avec virgule". */
    private fun parseAttributes(s: String): Map<String, String> {
        val map = HashMap<String, String>()
        val re = Regex("""([A-Z0-9-]+)=("[^"]*"|[^,]*)""")
        for (m in re.findAll(s)) {
            map[m.groupValues[1]] = m.groupValues[2].removeSurrounding("\"")
        }
        return map
    }

    private fun resolveUrl(base: String, ref: String): String {
        val baseUrl = base.toHttpUrlOrNull() ?: return ref
        return baseUrl.resolve(ref)?.toString()
            ?: throw ExtractionException("URL de segment invalide dans la playlist HLS.")
    }

    // ---------------------------------------------------------------------------------------
    // Réseau
    // ---------------------------------------------------------------------------------------

    private suspend fun fetchText(url: String): String =
        String(fetchBytesWithRetry(Segment(url, null)), Charsets.UTF_8)

    private suspend fun fetchBytesWithRetry(seg: Segment): ByteArray {
        var lastError: Exception? = null
        for (attempt in 1..MAX_ATTEMPTS) {
            kotlin.coroutines.coroutineContext.ensureActive()
            try {
                return fetchBytes(seg)
            } catch (e: HttpStatusException) {
                lastError = e
                // Les erreurs client définitives ne servent à rien d'être réessayées.
                if (e.code in 400..499 && e.code != 408 && e.code != 429) break
            } catch (e: IOException) {
                lastError = e
            }
            if (attempt < MAX_ATTEMPTS) delay(700L * attempt)
        }
        val detail = when (val e = lastError) {
            is HttpStatusException -> "HTTP ${e.code}"
            null -> "erreur inconnue"
            else -> e.message ?: e.javaClass.simpleName
        }
        throw ExtractionException("Échec du téléchargement d'un segment après $MAX_ATTEMPTS essais ($detail).", lastError)
    }

    private suspend fun fetchBytes(seg: Segment): ByteArray {
        val builder = Request.Builder()
            .url(seg.url)
            .header("User-Agent", TiroirHttp.USER_AGENT)
            .header("Referer", "https://x.com/")
            .header("Origin", "https://x.com")
        seg.range?.let { r -> builder.header("Range", "bytes=${r.offset}-${r.offset + r.length - 1}") }
        TiroirHttp.client.newCall(builder.build()).await().use { resp ->
            if (!resp.isSuccessful) throw HttpStatusException(resp.code)
            val body = resp.body ?: throw IOException("Réponse vide")
            return body.bytes()
        }
    }

    internal class HttpStatusException(val code: Int) : IOException("HTTP $code")

    /**
     * Nettoie un segment audio HLS "packed" (ADTS, ex. Spaces) : ne garde que les trames ADTS
     * et retire tous les tags ID3v2 (horodatage en tête + métadonnées intercalées
     * "HydraAudioLevel"), pour obtenir un .aac brut propre. Les autres formats (MPEG-TS,
     * fMP4…) sont renvoyés tels quels.
     */
    internal fun cleanPackedAudio(data: ByteArray): ByteArray {
        if (data.isEmpty()) return data
        val startsWithId3 = isId3At(data, 0)
        val startsWithAdts = isAdtsSyncAt(data, 0)
        if (!startsWithId3 && !startsWithAdts) return data

        val out = java.io.ByteArrayOutputStream(data.size)
        var pos = 0
        while (pos < data.size) {
            if (isId3At(data, pos)) {
                val next = pos + id3TagLength(data, pos)
                if (next > data.size) break
                pos = next
                continue
            }
            if (isAdtsSyncAt(data, pos) && pos + 6 < data.size) {
                val frameLength = ((data[pos + 3].toInt() and 0x03) shl 11) or
                    ((data[pos + 4].toInt() and 0xFF) shl 3) or
                    ((data[pos + 5].toInt() and 0xE0) ushr 5)
                if (frameLength >= 7 && pos + frameLength <= data.size) {
                    out.write(data, pos, frameLength)
                    pos += frameLength
                    continue
                }
                if (frameLength >= 7) break // trame tronquée en fin de segment
            }
            pos++ // octet parasite : on resynchronise
        }
        return out.toByteArray()
    }

    private fun isId3At(d: ByteArray, p: Int) =
        d.size - p >= 10 && d[p] == 'I'.code.toByte() && d[p + 1] == 'D'.code.toByte() && d[p + 2] == '3'.code.toByte()

    private fun isAdtsSyncAt(d: ByteArray, p: Int) =
        d.size - p >= 2 && (d[p].toInt() and 0xFF) == 0xFF && (d[p + 1].toInt() and 0xF6) == 0xF0

    private fun id3TagLength(d: ByteArray, p: Int): Int {
        val flags = d[p + 5].toInt() and 0xFF
        val size = ((d[p + 6].toInt() and 0x7F) shl 21) or
            ((d[p + 7].toInt() and 0x7F) shl 14) or
            ((d[p + 8].toInt() and 0x7F) shl 7) or
            (d[p + 9].toInt() and 0x7F)
        return 10 + size + if (flags and 0x10 != 0) 10 else 0
    }
}
