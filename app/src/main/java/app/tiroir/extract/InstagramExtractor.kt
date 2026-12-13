package app.tiroir.extract

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException

/**
 * Constantes "fragiles" côté Instagram, regroupées ici pour être mises à jour facilement.
 * Vérifiées le 2026-12-13, sans compte.
 *
 * Ce qui marche réellement aujourd'hui (dans l'ordre essayé par [InstagramExtractor]) :
 *  1. la page publique du post (www.instagram.com/p/<sc>/) : le HTML embarque, dans des balises
 *     `<script data-sjs>`, la réponse Relay préchargée `xig_polaris_media.if_not_gated_logged_out`
 *     (format « API mobile » : video_versions, image_versions2, carousel_media, video_dash_manifest…) ;
 *  2. la page embed (…/embed/captioned/) : `contextJSON` → `gql_data.shortcode_media` (format
 *     GraphQL web) — photos et métadonnées complètes, mais pas d'URL vidéo (video_url absent) ;
 *  3. GraphQL web PolarisPostActionLoadPostQueryQuery (doc_id ci-dessous, variable "shortcode"),
 *     avec LSD/CSRF de la page 1 : souvent refusé sans compte (401 « Please wait a few minutes »).
 *
 * Où retrouver les valeurs à jour :
 *  - yt-dlp : yt_dlp/extractor/instagram.py (doc_id, X-IG-App-ID, repli "data-sjs" sur la page)
 *  - cobalt : api/src/processing/services/instagram.js (embed contextJSON, doc_id GraphQL)
 *  - gallery-dl : gallery_dl/extractor/instagram.py (liens /share/)
 */
internal object IgApi {
    const val BASE = "https://www.instagram.com"

    /** App id de l'app web Instagram (en-tête X-IG-App-ID). */
    const val WEB_APP_ID = "936619743392459"
    const val ASBD_ID = "129477"

    /** GraphQL web (repli 3). */
    const val GRAPHQL_URL = "https://www.instagram.com/graphql/query"
    const val POST_QUERY_NAME = "PolarisPostActionLoadPostQueryQuery"
    val POST_QUERY_DOC_IDS = listOf("8845758582119845")

    /** Clés de la réponse Relay préchargée dans la page du post (repli 1). */
    const val PREFETCH_KEY = "xig_polaris_media"
    const val PREFETCH_MEDIA_KEY = "if_not_gated_logged_out"
    const val PREFETCH_ALT_KEY = "xdt_api__v1__media__shortcode__web_info"

    /** Navigateur de bureau : la page mobile ne précharge pas toujours le média. */
    const val USER_AGENT =
        "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/131.0.0.0 Safari/537.36"

    /** Au-delà de 11 caractères + 28, un shortcode désigne un post de compte privé. */
    const val PRIVATE_SHORTCODE_MIN_LEN = 29
}

object InstagramExtractor {

    private const val HOSTS = "(?:instagram\\.com|instagr\\.am)"

    private val LINK_RE = Regex(
        "(?i)(?<![\\w.@-])(?:https?://)?(?:[a-z0-9-]+\\.)*$HOSTS/[^\\s<>\"'()\\[\\]{}]+"
    )

    /** /p/<sc>, /reel/<sc>, /reels/<sc>, /tv/<sc>, éventuellement précédés de /<username>/. */
    private val POST_PATH_RE =
        Regex("^/(?:([A-Za-z0-9_.]{1,30})/)?(p|reels?|tv)/([A-Za-z0-9_-]{5,})", RegexOption.IGNORE_CASE)
    /** Liens courts de l'app : /share/<id>, /share/p/<id>, /share/reel/<id>. */
    private val SHARE_PATH_RE = Regex("^/share/(?:(p|reels?|tv)/)?([A-Za-z0-9_-]+)", RegexOption.IGNORE_CASE)
    /** Stories et highlights (hors périmètre). */
    private val STORY_PATH_RE = Regex("^/(?:stories|s)/", RegexOption.IGNORE_CASE)

    private sealed class Target {
        data class Post(val kind: String, val shortcode: String) : Target()
        data class Share(val kind: String?, val id: String) : Target()
        data class Story(val path: String) : Target()
    }

    // ---------------------------------------------------------------------------------------
    // findUrl
    // ---------------------------------------------------------------------------------------

    /** Premier lien de post / reel Instagram d'un texte, normalisé (https://www.instagram.com/p/<sc>/). */
    fun findUrl(sharedText: String): String? = findUrlAt(sharedText)?.second

    internal fun findUrlAt(sharedText: String): Pair<Int, String>? {
        for (m in LINK_RE.findAll(sharedText)) {
            val raw = m.value.trimEnd('.', ',', ';', ':', '!', '?', '…')
            val t = parseTarget(raw) ?: continue
            return m.range.first to normalize(t)
        }
        return null
    }

    private fun normalize(t: Target): String = when (t) {
        is Target.Post -> "${IgApi.BASE}/${t.kind}/${t.shortcode}/"
        is Target.Share -> "${IgApi.BASE}/share/" + (t.kind?.let { "$it/" } ?: "") + "${t.id}/"
        is Target.Story -> IgApi.BASE + t.path
    }

    private fun parseTarget(rawUrl: String): Target? {
        val withScheme = if (rawUrl.startsWith("http://", true) || rawUrl.startsWith("https://", true)) rawUrl else "https://$rawUrl"
        val url = withScheme.toHttpUrlOrNull() ?: return null
        val host = url.host.lowercase()
        if (listOf("instagram.com", "instagr.am").none { host == it || host.endsWith(".$it") }) return null
        val path = url.encodedPath
        if (STORY_PATH_RE.containsMatchIn(path)) return Target.Story(path)
        SHARE_PATH_RE.find(path)?.let { m ->
            return Target.Share(m.groupValues[1].lowercase().takeIf { it.isNotEmpty() }?.let(::kindOf), m.groupValues[2])
        }
        POST_PATH_RE.find(path)?.let { m ->
            if (m.groupValues[1].equals("stories", true)) return Target.Story(path)
            return Target.Post(kindOf(m.groupValues[2].lowercase()), m.groupValues[3])
        }
        return null
    }

    private fun kindOf(k: String) = when (k) {
        "reel", "reels" -> "reel"
        "tv" -> "tv"
        else -> "p"
    }

    // ---------------------------------------------------------------------------------------
    // extract
    // ---------------------------------------------------------------------------------------

    private const val LOGIN_MSG = "Instagram demande une connexion pour ce post (compte privé ou limite atteinte)."
    private const val NOT_FOUND_MSG = "Post Instagram introuvable (supprimé ou lien invalide)."

    /** Extrait les médias d'un post / reel / vidéo Instagram public. Lance [ExtractionException]. */
    suspend fun extract(url: String): TweetInfo = withContext(Dispatchers.IO) {
        try {
            var target = parseTarget(url.trim()) ?: findUrl(url)?.let { parseTarget(it) }
                ?: throw ExtractionException("Lien non reconnu : partage un lien de post X (ou Space) ou de post Instagram.")
            if (target is Target.Share) {
                val resolved = resolveShare(target)
                target = parseTarget(resolved)
                    ?: throw ExtractionException("Le lien de partage Instagram ne mène pas à un post ($resolved).")
            }
            when (val t = target) {
                is Target.Story -> throw ExtractionException(
                    "Stories et highlights Instagram : non pris en charge (seulement posts, reels et vidéos).",
                )
                is Target.Share -> throw ExtractionException("Impossible de résoudre le lien de partage Instagram.")
                is Target.Post -> extractPost(t)
            }
        } catch (e: ExtractionException) {
            throw e
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: IOException) {
            throw ExtractionException("Erreur réseau : vérifie ta connexion et réessaie (${e.message ?: e.javaClass.simpleName}).", e)
        } catch (e: JSONException) {
            throw ExtractionException("Réponse d'Instagram inattendue (format modifié ?).", e)
        }
    }

    /** instagram.com/share/… → redirection 302 vers /p/<sc>/ ou /reel/<sc>/. */
    private suspend fun resolveShare(t: Target.Share): String {
        var current = normalize(t)
        repeat(4) {
            // Pas d'UA de navigateur : avec un navigateur, Instagram renvoie une page HTML au lieu du 302.
            val req = Request.Builder().url(current).build()
            TiroirHttp.noRedirectClient.newCall(req).await().use { resp ->
                val location = resp.header("Location")
                if (resp.isRedirect && location != null) {
                    current = resp.request.url.resolve(location)?.toString() ?: location
                    val next = parseTarget(current)
                    if (next != null && next !is Target.Share) return current
                    if (next == null) {
                        val path = current.toHttpUrlOrNull()?.encodedPath.orEmpty()
                        if (path.startsWith("/accounts/login")) throw ExtractionException(LOGIN_MSG)
                        return current
                    }
                    return@repeat
                }
                throw ExtractionException("Impossible de résoudre le lien de partage Instagram (HTTP ${resp.code}).")
            }
        }
        return current
    }

    /** Session anonyme glanée sur la page du post (pour le repli GraphQL). */
    private class Session(val cookies: MutableMap<String, String> = LinkedHashMap(), var lsd: String? = null, var csrf: String? = null)

    /** Accumule les signaux d'échec pour choisir le message final. */
    private class Failures {
        var loginWall = false
        var notFound = false
        /** Page « coquille » sans données : supprimé, privé ou limite (Instagram ne dit pas lequel). */
        var emptyPage = false
        var dashOnly: String? = null
        val notes = ArrayList<String>()
    }

    private suspend fun extractPost(t: Target.Post): TweetInfo {
        val sc = t.shortcode
        val sourceUrl = "${IgApi.BASE}/${t.kind}/$sc/"
        val session = Session()
        val fail = Failures()

        // 1. page du post (réponse Relay préchargée)
        val fromPage = runStep(fail, "page") { fromPostPage(sc, session, fail) }
        fromPage?.let { p -> build(p, sc, sourceUrl, fail)?.let { return it } }

        // 2. embed (photos ; vidéos seulement si video_url présent)
        val fromEmbed = runStep(fail, "embed") { fromEmbed(sc, fail) }
        fromEmbed?.let { p -> build(p, sc, sourceUrl, fail)?.let { return it } }

        // 3. GraphQL web
        val fromGql = runStep(fail, "graphql") { fromGraphQl(sc, session, fail) }
        fromGql?.let { p -> build(p, sc, sourceUrl, fail)?.let { return it } }

        failWith(fail, sc)
    }

    private fun failWith(fail: Failures, sc: String): Nothing {
        fail.dashOnly?.let { throw ExtractionException(it) }
        if (fail.notFound && !fail.loginWall) throw ExtractionException(NOT_FOUND_MSG)
        if (sc.length >= IgApi.PRIVATE_SHORTCODE_MIN_LEN) {
            throw ExtractionException("Ce post vient d'un compte Instagram privé : connexion requise.")
        }
        if (fail.emptyPage) throw ExtractionException(
            "Instagram ne renvoie pas ce post sans connexion (supprimé, compte privé ou limite atteinte : réessaie plus tard).",
        )
        throw ExtractionException(LOGIN_MSG)
    }

    private inline fun <T> runStep(fail: Failures, name: String, block: () -> T?): T? = try {
        block()
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: IOException) {
        fail.notes += "$name: ${e.message}"; null
    } catch (e: JSONException) {
        fail.notes += "$name: JSON"; null
    } catch (e: ExtractionException) {
        fail.notes += "$name: ${e.message}"; null
    }

    // ---------------------------------------------------------------------------------------
    // Sources
    // ---------------------------------------------------------------------------------------

    private fun pageRequest(url: String, cookies: Map<String, String>? = null): Request.Builder =
        Request.Builder().url(url)
            .header("User-Agent", IgApi.USER_AGENT)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8")
            .header("Accept-Language", "en-US,en;q=0.9")
            .header("Sec-Fetch-Dest", "document")
            .header("Sec-Fetch-Mode", "navigate")
            .header("Sec-Fetch-Site", "none")
            .header("Sec-Fetch-User", "?1")
            .header("Upgrade-Insecure-Requests", "1")
            .apply { if (!cookies.isNullOrEmpty()) header("Cookie", cookieHeader(cookies)) }

    private fun cookieHeader(c: Map<String, String>) = c.entries.joinToString("; ") { "${it.key}=${it.value}" }

    private fun collectCookies(resp: Response, into: MutableMap<String, String>) {
        for (h in resp.headers("Set-Cookie")) {
            val kv = h.substringBefore(';')
            val k = kv.substringBefore('=', "").trim()
            val v = kv.substringAfter('=', "").trim()
            if (k.isNotEmpty() && v.isNotEmpty() && v != "\"\"") into[k] = v
        }
    }

    /** Vrai si la réponse a été redirigée vers la page de connexion. */
    private fun Response.isLoginRedirect(): Boolean {
        val p = request.url.encodedPath
        return p.startsWith("/accounts/login") || p.startsWith("/challenge")
    }

    private suspend fun fromPostPage(sc: String, session: Session, fail: Failures): JSONObject? {
        val html = TiroirHttp.client.newCall(pageRequest("${IgApi.BASE}/p/$sc/").build()).await().use { resp ->
            collectCookies(resp, session.cookies)
            resp.priorResponse?.let { collectCookies(it, session.cookies) }
            if (resp.isLoginRedirect()) { fail.loginWall = true; return null }
            if (resp.code == 404) { fail.notFound = true; return null }
            if (resp.code == 429 || resp.code == 401) { fail.loginWall = true; return null }
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            resp.body?.string().orEmpty()
        }
        session.lsd = LSD_RE.find(html)?.groupValues?.get(1)
        session.csrf = CSRF_RE.find(html)?.groupValues?.get(1) ?: session.cookies["csrftoken"]

        val media = findPrefetchedMedia(html)
        if (media == null) {
            // Page « coquille » sans données : limite atteinte, post privé ou supprimé.
            if (html.contains("\"require_login\":true")) fail.loginWall = true else fail.emptyPage = true
            return null
        }
        return media
    }

    /** Cherche la réponse Relay préchargée dans les `<script … data-sjs>` de la page. */
    internal fun findPrefetchedMedia(html: String): JSONObject? {
        var from = 0
        while (true) {
            val tag = html.indexOf("<script", from)
            if (tag < 0) return null
            val close = html.indexOf('>', tag)
            if (close < 0) return null
            val end = html.indexOf("</script>", close)
            if (end < 0) return null
            from = end + 9
            val attrs = html.substring(tag, close)
            if (!attrs.contains("data-sjs")) continue
            val body = html.substring(close + 1, end)
            if (!body.contains(IgApi.PREFETCH_KEY) && !body.contains(IgApi.PREFETCH_ALT_KEY)) continue
            val root = runCatching { JSONObject(body) }.getOrNull() ?: continue
            findKey(root, IgApi.PREFETCH_KEY)?.let { polaris ->
                (polaris as? JSONObject)?.optJSONObject(IgApi.PREFETCH_MEDIA_KEY)?.let { return it }
            }
            findKey(root, IgApi.PREFETCH_ALT_KEY)?.let { info ->
                (info as? JSONObject)?.optJSONArray("items")?.optJSONObject(0)?.let { return it }
            }
        }
    }

    /** Recherche en profondeur de la première valeur non nulle associée à [key]. */
    private fun findKey(node: Any?, key: String, depth: Int = 0): Any? {
        if (depth > 60) return null
        when (node) {
            is JSONObject -> {
                if (node.has(key) && !node.isNull(key)) return node.get(key)
                val it = node.keys()
                while (it.hasNext()) findKey(node.opt(it.next()), key, depth + 1)?.let { return it }
            }
            is JSONArray -> for (i in 0 until node.length()) findKey(node.opt(i), key, depth + 1)?.let { return it }
        }
        return null
    }

    private suspend fun fromEmbed(sc: String, fail: Failures): JSONObject? {
        val html = TiroirHttp.client.newCall(pageRequest("${IgApi.BASE}/p/$sc/embed/captioned/").build()).await().use { resp ->
            if (resp.isLoginRedirect()) { fail.loginWall = true; return null }
            if (resp.code == 404) { fail.notFound = true; return null }
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            resp.body?.string().orEmpty()
        }
        val init = EMBED_INIT_RE.find(html)?.groupValues?.get(1) ?: return null
        val ctx = JSONObject(JSONObject(init).optString("contextJSON").ifEmpty { return null })
        val gql = ctx.optJSONObject("gql_data") ?: return null
        return gql.optJSONObject("shortcode_media") ?: gql.optJSONObject("xdt_shortcode_media")
    }

    private suspend fun fromGraphQl(sc: String, session: Session, fail: Failures): JSONObject? {
        val lsd = session.lsd ?: return null
        val variables = JSONObject()
            .put("shortcode", sc)
            .put("fetch_tagged_user_count", JSONObject.NULL)
            .put("hoisted_comment_id", JSONObject.NULL)
            .put("hoisted_reply_id", JSONObject.NULL)
        for (docId in IgApi.POST_QUERY_DOC_IDS) {
            val form = FormBody.Builder()
                .add("av", "0").add("__d", "www").add("__user", "0").add("__a", "1").add("__comet_req", "7")
                .add("lsd", lsd)
                .add("fb_api_caller_class", "RelayModern")
                .add("fb_api_req_friendly_name", IgApi.POST_QUERY_NAME)
                .add("variables", variables.toString())
                .add("server_timestamps", "true")
                .add("doc_id", docId)
                .build()
            val req = Request.Builder().url(IgApi.GRAPHQL_URL).post(form)
                .header("User-Agent", IgApi.USER_AGENT)
                .header("Accept", "*/*")
                .header("Origin", IgApi.BASE)
                .header("Referer", "${IgApi.BASE}/p/$sc/")
                .header("Sec-Fetch-Dest", "empty").header("Sec-Fetch-Mode", "cors").header("Sec-Fetch-Site", "same-origin")
                .header("X-IG-App-ID", IgApi.WEB_APP_ID)
                .header("X-ASBD-ID", IgApi.ASBD_ID)
                .header("X-FB-LSD", lsd)
                .header("X-FB-Friendly-Name", IgApi.POST_QUERY_NAME)
                .apply { session.csrf?.let { header("X-CSRFToken", it) } }
                .apply { if (session.cookies.isNotEmpty()) header("Cookie", cookieHeader(session.cookies)) }
                .build()
            val body = TiroirHttp.client.newCall(req).await().use { resp ->
                if (resp.code == 401 || resp.code == 429 || resp.isLoginRedirect()) { fail.loginWall = true; return null }
                if (resp.code == 404) return@use null
                if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
                resp.body?.string().orEmpty()
            } ?: continue
            if (!body.trimStart().startsWith("{")) { fail.loginWall = true; return null }
            val json = JSONObject(body)
            if (json.optBoolean("require_login")) { fail.loginWall = true; return null }
            val data = json.optJSONObject("data") ?: continue
            if (data.has("xdt_shortcode_media") && data.isNull("xdt_shortcode_media")) {
                // Réponse valide mais vide : privé, supprimé ou réservé aux comptes connectés.
                fail.loginWall = true; return null
            }
            return data.optJSONObject("xdt_shortcode_media") ?: data.optJSONObject("shortcode_media")
        }
        return null
    }

    // ---------------------------------------------------------------------------------------
    // Parsing (deux formats : « API mobile » et « GraphQL web »)
    // ---------------------------------------------------------------------------------------

    /** Construit le [TweetInfo] ; null si le post n'a aucun média exploitable dans ce format. */
    private fun build(post: JSONObject, sc: String, sourceUrl: String, fail: Failures): TweetInfo? {
        val isGraph = post.has("__typename") && (post.has("display_url") || post.has("edge_sidecar_to_children") || post.has("is_video"))
        val owner = post.optJSONObject("user") ?: post.optJSONObject("owner")
        val handle = str(owner, "username") ?: "instagram"
        val name = str(owner, "full_name")?.takeIf { it.isNotBlank() } ?: handle
        val caption = str(post.optJSONObject("caption"), "text")
            ?: post.optJSONObject("edge_media_to_caption")?.optJSONArray("edges")?.optJSONObject(0)
                ?.optJSONObject("node")?.let { str(it, "text") }
            ?: ""
        val code = str(post, "code") ?: str(post, "shortcode") ?: sc
        val base = "${sanitize(handle)}_ig_${sanitize(code)}"

        val nodes: List<JSONObject> = if (isGraph) {
            val edges = post.optJSONObject("edge_sidecar_to_children")?.optJSONArray("edges")
            if (edges != null && edges.length() > 0) (0 until edges.length()).mapNotNull { edges.optJSONObject(it)?.optJSONObject("node") }
            else listOf(post)
        } else {
            val carousel = post.optJSONArray("carousel_media")
            if (carousel != null && carousel.length() > 0) (0 until carousel.length()).mapNotNull { carousel.optJSONObject(it) }
            else listOf(post)
        }

        val items = ArrayList<MediaItem>()
        for ((i, node) in nodes.withIndex()) {
            val item = (if (isGraph) graphItem(node) else apiItem(node, fail)) ?: return null // format incomplet : source suivante
            val n = i + 1
            items += item.copy(fileName = "${base}_$n.${item.fileName}")
        }
        if (items.isEmpty()) return null
        return TweetInfo(
            id = code,
            authorHandle = handle,
            authorName = name,
            text = caption.trim(),
            sourceUrl = sourceUrl,
            media = items,
            platform = Platform.INSTAGRAM,
        )
    }

    /** Format « API mobile » (page préchargée, i.instagram.com). [MediaItem.fileName] = extension seule. */
    private fun apiItem(x: JSONObject, fail: Failures): MediaItem? {
        val image = bestImage(x.optJSONObject("image_versions2")?.optJSONArray("candidates"))
        val ow = x.optInt("original_width").takeIf { it > 0 }
        val oh = x.optInt("original_height").takeIf { it > 0 }
        val versions = x.optJSONArray("video_versions")
        val isVideo = x.optInt("media_type") == 2 || (versions != null && versions.length() > 0)
        if (!isVideo) {
            val url = image?.url ?: str(x, "display_uri") ?: return null
            val ext = imageExt(url)
            return MediaItem(
                url = url, type = MediaType.PHOTO, fileName = ext, mimeType = imageMime(ext),
                width = image?.width ?: ow, height = image?.height ?: oh,
            )
        }

        val progressive = bestVideoVersion(versions)
        val dash = str(x, "video_dash_manifest")?.let { parseDash(it) }
        // has_audio == false : la piste DASH vidéo (fichier MP4 autonome) est complète et souvent
        // de meilleure définition que la version progressive proposée sans compte.
        val silent = x.has("has_audio") && !x.isNull("has_audio") && !x.optBoolean("has_audio")
        val bestDash = dash?.videos?.maxWithOrNull(compareBy<DashRep>({ it.width * it.height }, { it.bandwidth }))
        val useDash = bestDash != null && ((silent && !dash.hasAudio) || (progressive == null && !dash.hasAudio))
        if (progressive == null && !useDash) {
            if (bestDash != null) {
                fail.dashOnly = "Vidéo Instagram disponible seulement en DASH (audio et vidéo séparés) : non prise en charge."
            }
            return null
        }
        val durationMs = x.optDouble("video_duration").takeIf { !it.isNaN() && it > 0 }?.let { (it * 1000).toLong() }
            ?: dash?.durationMs
        return if (useDash && bestDash != null) {
            MediaItem(
                url = bestDash.url, type = MediaType.VIDEO, fileName = "mp4", mimeType = "video/mp4",
                durationMs = durationMs, width = bestDash.width.takeIf { it > 0 }, height = bestDash.height.takeIf { it > 0 },
                thumbnailUrl = image?.url,
            )
        } else {
            val p = progressive!!
            MediaItem(
                url = p.url, type = MediaType.VIDEO, fileName = "mp4", mimeType = "video/mp4",
                durationMs = durationMs, width = p.width, height = p.height, thumbnailUrl = image?.url,
            )
        }
    }

    /** Format « GraphQL web » (embed, /graphql/query). [MediaItem.fileName] = extension seule. */
    private fun graphItem(node: JSONObject): MediaItem? {
        val dims = node.optJSONObject("dimensions")
        val w = dims?.optInt("width")?.takeIf { it > 0 }
        val h = dims?.optInt("height")?.takeIf { it > 0 }
        val display = bestDisplayResource(node.optJSONArray("display_resources")) ?: str(node, "display_url")
        if (node.optBoolean("is_video")) {
            val url = str(node, "video_url") ?: return null
            val dur = node.optDouble("video_duration").takeIf { !it.isNaN() && it > 0 }?.let { (it * 1000).toLong() }
            return MediaItem(
                url = url, type = MediaType.VIDEO, fileName = "mp4", mimeType = "video/mp4",
                durationMs = dur, width = w, height = h, thumbnailUrl = display,
            )
        }
        val url = display ?: return null
        val ext = imageExt(url)
        return MediaItem(url = url, type = MediaType.PHOTO, fileName = ext, mimeType = imageMime(ext), width = w, height = h)
    }

    private class Img(val url: String, val width: Int?, val height: Int?)

    /** Plus grande image ; sans dimensions, la première candidate est l'originale (pas de « sWxH » ni de recadrage). */
    private fun bestImage(candidates: JSONArray?): Img? {
        if (candidates == null || candidates.length() == 0) return null
        val all = (0 until candidates.length()).mapNotNull { i ->
            val c = candidates.optJSONObject(i) ?: return@mapNotNull null
            val u = str(c, "url") ?: return@mapNotNull null
            Img(u, c.optInt("width").takeIf { it > 0 }, c.optInt("height").takeIf { it > 0 })
        }
        if (all.isEmpty()) return null
        return if (all.all { it.width != null && it.height != null }) all.maxBy { it.width!! * it.height!! } else all.first()
    }

    private fun bestDisplayResource(res: JSONArray?): String? {
        if (res == null || res.length() == 0) return null
        var best: JSONObject? = null
        for (i in 0 until res.length()) {
            val r = res.optJSONObject(i) ?: continue
            if (best == null || r.optInt("config_width") * r.optInt("config_height") > best.optInt("config_width") * best.optInt("config_height")) best = r
        }
        return best?.let { str(it, "src") }
    }

    private class Video(val url: String, val width: Int?, val height: Int?)

    private fun bestVideoVersion(versions: JSONArray?): Video? {
        if (versions == null || versions.length() == 0) return null
        val all = (0 until versions.length()).mapNotNull { i ->
            val v = versions.optJSONObject(i) ?: return@mapNotNull null
            val u = str(v, "url") ?: return@mapNotNull null
            Video(u, v.optInt("width").takeIf { it > 0 }, v.optInt("height").takeIf { it > 0 })
        }
        if (all.isEmpty()) return null
        // Sans dimensions (cas sans compte), la première version est la meilleure proposée.
        return all.maxWithOrNull(compareBy { (it.width ?: 0) * (it.height ?: 0) }).takeIf { it?.width != null } ?: all.first()
    }

    private class DashRep(val url: String, val width: Int, val height: Int, val bandwidth: Long)
    private class Dash(val videos: List<DashRep>, val hasAudio: Boolean, val durationMs: Long?)

    /** Lecture minimale du MPD Instagram : chaque Representation a un BaseURL = MP4 autonome. */
    private fun parseDash(mpd: String): Dash {
        val videos = ArrayList<DashRep>()
        var hasAudio = false
        for (set in ADAPTATION_RE.findAll(mpd)) {
            val setAttrs = set.groupValues[1]
            val setBody = set.groupValues[2]
            for (rep in REPRESENTATION_RE.findAll(setBody)) {
                val attrs = rep.groupValues[1]
                val mime = attr(attrs, "mimeType") ?: attr(setAttrs, "mimeType") ?: attr(setAttrs, "contentType") ?: ""
                if (mime.startsWith("audio")) { hasAudio = true; continue }
                if (!mime.startsWith("video")) continue
                val url = BASE_URL_RE.find(rep.groupValues[2])?.groupValues?.get(1)?.let(::xmlUnescape)?.trim() ?: continue
                videos += DashRep(
                    url,
                    attr(attrs, "width")?.toIntOrNull() ?: 0,
                    attr(attrs, "height")?.toIntOrNull() ?: 0,
                    attr(attrs, "bandwidth")?.toLongOrNull() ?: 0,
                )
            }
            if ((attr(setAttrs, "contentType") ?: "").startsWith("audio")) hasAudio = true
        }
        val dur = DURATION_RE.find(mpd)?.let { m ->
            val h = m.groupValues[1].toDoubleOrNull() ?: 0.0
            val mi = m.groupValues[2].toDoubleOrNull() ?: 0.0
            val s = m.groupValues[3].toDoubleOrNull() ?: 0.0
            ((h * 3600 + mi * 60 + s) * 1000).toLong().takeIf { it > 0 }
        }
        return Dash(videos, hasAudio, dur)
    }

    private fun attr(attrs: String, name: String): String? =
        Regex("\\b$name=\"([^\"]*)\"").find(attrs)?.groupValues?.get(1)

    private fun xmlUnescape(s: String) = s.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
        .replace("&quot;", "\"").replace("&apos;", "'")

    private fun imageExt(url: String): String {
        val last = url.toHttpUrlOrNull()?.pathSegments?.lastOrNull().orEmpty()
        val ext = last.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "jpg", "jpeg" -> "jpg"
            "webp", "png", "heic" -> ext
            else -> "jpg"
        }
    }

    private fun imageMime(ext: String) = when (ext) {
        "webp" -> "image/webp"
        "png" -> "image/png"
        "heic" -> "image/heic"
        else -> "image/jpeg"
    }

    /** Chaîne non vide, ou null (JSONObject.NULL / absente / "null"). */
    private fun str(o: JSONObject?, key: String): String? {
        if (o == null || !o.has(key) || o.isNull(key)) return null
        val v = o.opt(key)
        return (v as? String)?.takeIf { it.isNotEmpty() }
    }

    private fun sanitize(s: String): String =
        s.replace(Regex("[^A-Za-z0-9_-]"), "_").take(40).ifEmpty { "ig" }

    private val LSD_RE = Regex("\\[\"LSD\",\\[\\],\\{\"token\":\"([^\"]+)\"")
    private val CSRF_RE = Regex("\"csrf_token\":\"([^\"]+)\"")
    private val EMBED_INIT_RE = Regex("\"init\",\\[\\],\\[(.*?)\\]\\],")
    private val ADAPTATION_RE = Regex("<AdaptationSet([^>]*)>(.*?)</AdaptationSet>", RegexOption.DOT_MATCHES_ALL)
    private val REPRESENTATION_RE = Regex("<Representation([^>]*)>(.*?)</Representation>", RegexOption.DOT_MATCHES_ALL)
    private val BASE_URL_RE = Regex("<BaseURL>(.*?)</BaseURL>", RegexOption.DOT_MATCHES_ALL)
    private val DURATION_RE = Regex("mediaPresentationDuration=\"PT(?:([\\d.]+)H)?(?:([\\d.]+)M)?(?:([\\d.]+)S)?\"")
}
