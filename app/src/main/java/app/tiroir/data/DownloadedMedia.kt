package app.tiroir.data

import app.tiroir.extract.MediaType
import app.tiroir.extract.Platform
import org.json.JSONObject

enum class DownloadStatus { COMPLETED, FAILED }

data class DownloadedMedia(
    val id: String,
    val tweetId: String,
    val sourceUrl: String,
    val authorHandle: String,
    val authorName: String,
    val text: String,
    val type: MediaType,
    val fileName: String,
    val contentUri: String,
    val mimeType: String,
    val sizeBytes: Long,
    val durationMs: Long?,
    val width: Int?,
    val height: Int?,
    val thumbnailUrl: String?,
    val createdAt: Long,
    val status: DownloadStatus = DownloadStatus.COMPLETED,
    /** Plateforme d'origine ; absente des historiques antérieurs = X. */
    val platform: Platform = Platform.X,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("tweetId", tweetId)
        put("sourceUrl", sourceUrl)
        put("authorHandle", authorHandle)
        put("authorName", authorName)
        put("text", text)
        put("type", type.name)
        put("fileName", fileName)
        put("contentUri", contentUri)
        put("mimeType", mimeType)
        put("sizeBytes", sizeBytes)
        durationMs?.let { put("durationMs", it) }
        width?.let { put("width", it) }
        height?.let { put("height", it) }
        thumbnailUrl?.let { put("thumbnailUrl", it) }
        put("createdAt", createdAt)
        put("status", status.name)
        put("platform", platform.name)
    }

    companion object {
        fun fromJson(o: JSONObject): DownloadedMedia = DownloadedMedia(
            id = o.getString("id"),
            tweetId = o.getString("tweetId"),
            sourceUrl = o.optString("sourceUrl"),
            authorHandle = o.optString("authorHandle"),
            authorName = o.optString("authorName"),
            text = o.optString("text"),
            type = runCatching { MediaType.valueOf(o.getString("type")) }.getOrDefault(MediaType.VIDEO),
            fileName = o.optString("fileName"),
            contentUri = o.getString("contentUri"),
            mimeType = o.optString("mimeType"),
            sizeBytes = o.optLong("sizeBytes"),
            durationMs = if (o.has("durationMs")) o.getLong("durationMs") else null,
            width = if (o.has("width")) o.getInt("width") else null,
            height = if (o.has("height")) o.getInt("height") else null,
            thumbnailUrl = if (o.has("thumbnailUrl")) o.getString("thumbnailUrl") else null,
            createdAt = o.optLong("createdAt"),
            status = runCatching { DownloadStatus.valueOf(o.getString("status")) }
                .getOrDefault(DownloadStatus.COMPLETED),
            platform = Platform.parse(if (o.has("platform")) o.optString("platform") else null),
        )
    }
}
