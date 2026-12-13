package app.tiroir.extract

/**
 * Contrat partagé entre l'extraction (TwitterExtractor / HlsDownloader)
 * et le reste de l'app (service de téléchargement, historique, UI).
 * Ne pas modifier sans coordonner les deux côtés.
 */

enum class MediaType { VIDEO, PHOTO, GIF, AUDIO_SPACE }

data class MediaItem(
    /** URL directe du fichier, ou URL de playlist .m3u8 si [isHls]. */
    val url: String,
    val type: MediaType,
    /** Nom de fichier proposé, avec extension (ex. "nasa_1868_1.mp4"). */
    val fileName: String,
    val mimeType: String,
    val isHls: Boolean = false,
    val durationMs: Long? = null,
    val width: Int? = null,
    val height: Int? = null,
    /** Vignette (URL distante) si disponible. */
    val thumbnailUrl: String? = null,
)

data class TweetInfo(
    /** Id du tweet, ou id du Space (ex. "1YqKDqWqdPdKV"). */
    val id: String,
    val authorHandle: String,
    val authorName: String,
    val text: String,
    val sourceUrl: String,
    val media: List<MediaItem>,
)

class ExtractionException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Signature attendue (implémentée dans TwitterExtractor.kt) :
 *  object TwitterExtractor {
 *      fun findUrl(sharedText: String): String?
 *      suspend fun extract(url: String): TweetInfo   // lance ExtractionException
 *  }
 *
 *  Signature attendue (implémentée dans HlsDownloader.kt) :
 *  object HlsDownloader {
 *      /** Télécharge une playlist HLS (master ou media) et écrit le flux concaténé dans [out].
 *       *  onProgress(octetsFaits, octetsTotalEstimés ou -1). Annulable via la coroutine. */
 *      suspend fun download(playlistUrl: String, out: java.io.OutputStream, onProgress: (Long, Long) -> Unit,
 *                           startSegment: Int = 0, startBytes: Long = 0, onSegmentDone: ((Int, Long) -> Unit)? = null)
 *  }
 */
