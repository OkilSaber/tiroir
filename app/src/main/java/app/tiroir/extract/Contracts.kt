package app.tiroir.extract

/**
 * Contrat partagé entre l'extraction (TwitterExtractor / HlsDownloader)
 * et le reste de l'app (service de téléchargement, historique, UI).
 * Ne pas modifier sans coordonner les deux côtés.
 */

enum class MediaType { VIDEO, PHOTO, GIF, AUDIO_SPACE }

/**
 * Plateforme d'origine d'un post. Persistée par son nom (historique, jobs.json) ;
 * absente des anciens fichiers = [X].
 */
enum class Platform(
    /** Badge court affiché sur les tuiles (style TUI). */
    val badge: String,
    /** Nom lisible dans les messages. */
    val label: String,
    /** Paquet de l'app officielle, pour ouvrir le post dedans. */
    val appPackage: String,
) {
    X("X", "X", "com.twitter.android"),
    INSTAGRAM("IG", "Instagram", "com.instagram.android");

    companion object {
        /** Lecture tolérante d'une valeur persistée (null / inconnue = X, valeur des anciennes versions). */
        fun parse(name: String?): Platform = entries.firstOrNull { it.name == name } ?: X
    }
}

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

/**
 * Un post (tweet, Space, broadcast X, ou post Instagram) et ses médias.
 * Le nom est historique : il sert aussi pour Instagram via [platform].
 */
data class TweetInfo(
    /** Id du tweet, id du Space (ex. "1YqKDqWqdPdKV") ou shortcode Instagram. */
    val id: String,
    val authorHandle: String,
    val authorName: String,
    val text: String,
    val sourceUrl: String,
    val media: List<MediaItem>,
    val platform: Platform = Platform.X,
)

class ExtractionException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Point d'entrée : [Extractors] (Extractors.kt) route vers TwitterExtractor / InstagramExtractor.
 *
 *  Signature attendue de chaque extracteur :
 *  object TwitterExtractor / InstagramExtractor {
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
