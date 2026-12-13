package app.tiroir.extract

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.floor
import kotlin.math.max

/**
 * Constantes "fragiles" côté X/Twitter, regroupées ici pour être mises à jour facilement.
 * Vérifiées le 2026-12-12 (sans compte, avec guest token).
 *
 * Où retrouver les valeurs à jour :
 *  - yt-dlp : yt_dlp/extractor/twitter.py (_AUTH, _GRAPHQL_ENDPOINT, AudioSpaceById)
 *  - le bundle JS du site x.com (le nouveau client "x-web" Relay utilise d'autres ids, ex.
 *    TweetResultByRestId = xBkKE4nKrQakPeV3-kd3Kg avec la variable "restId", AudioSpaceById =
 *    JOZB-b0VRxis1nB8h7vZOw avec "spaceId" ; les ids "classiques" ci-dessous marchent toujours).
 */
internal object XApi {
    /** Bearer public de l'app web X (identique depuis des années). */
    const val BEARER =
        "AAAAAAAAAAAAAAAAAAAAANRILgAAAAAAnNwIzUejRCOuH5E6I8xnZz4puTs%3D1Zv7ttfk8LF81IUq16cHjhLTvJu4FA33AGWWjCpTnA"

    const val GUEST_ACTIVATE_URL = "https://api.x.com/1.1/guest/activate.json"
    const val GRAPHQL_BASE = "https://x.com/i/api/graphql/"
    const val REST_BASE = "https://x.com/i/api/1.1/"
    const val SYNDICATION_URL = "https://cdn.syndication.twimg.com/tweet-result"

    /** queryIds essayés dans l'ordre (le suivant est tenté si l'un renvoie 404/422). */
    val TWEET_RESULT_QUERY_IDS = listOf("2ICDjqPd81tulZcYrtpTuQ")
    val AUDIO_SPACE_QUERY_IDS = listOf("zm3JmUpYWDXIUsf_33-ZrA")

    /** Broadcasts (lives vidéo, ex-Periscope) : GraphQL BroadcastQuery (variables {"id"}, sans features). */
    val BROADCAST_QUERY_IDS = listOf("0THBwNgta8LrS-cno61adw")

    /** Repli REST pour les broadcasts (pas de queryId ; ne renvoie pas le pseudo de l'auteur). */
    const val BROADCAST_SHOW_URL = "https://api.x.com/1.1/broadcasts/show.json"

    val TWEET_FEATURES: JSONObject
        get() = JSONObject()
            .put("creator_subscriptions_tweet_preview_api_enabled", true)
            .put("tweetypie_unmention_optimization_enabled", true)
            .put("responsive_web_edit_tweet_api_enabled", true)
            .put("graphql_is_translatable_rweb_tweet_is_translatable_enabled", true)
            .put("view_counts_everywhere_api_enabled", true)
            .put("longform_notetweets_consumption_enabled", true)
            .put("responsive_web_twitter_article_tweet_consumption_enabled", false)
            .put("tweet_awards_web_tipping_enabled", false)
            .put("freedom_of_speech_not_reach_fetch_enabled", true)
            .put("standardized_nudges_misinfo", true)
            .put("tweet_with_visibility_results_prefer_gql_limited_actions_policy_enabled", true)
            .put("longform_notetweets_rich_text_read_enabled", true)
            .put("longform_notetweets_inline_media_enabled", true)
            .put("responsive_web_graphql_exclude_directive_enabled", true)
            .put("verified_phone_label_enabled", false)
            .put("responsive_web_media_download_video_enabled", false)
            .put("responsive_web_graphql_skip_user_profile_image_extensions_enabled", false)
            .put("responsive_web_graphql_timeline_navigation_enabled", true)
            .put("responsive_web_enhance_cards_enabled", false)

    val SPACE_FEATURES: JSONObject
        get() = JSONObject()
            .put("spaces_2022_h2_clipping", true)
            .put("spaces_2022_h2_spaces_communities", true)
            .put("responsive_web_graphql_exclude_directive_enabled", true)
            .put("verified_phone_label_enabled", false)
            .put("creator_subscriptions_tweet_preview_api_enabled", true)
            .put("responsive_web_graphql_skip_user_profile_image_extensions_enabled", false)
            .put("responsive_web_graphql_timeline_navigation_enabled", true)

    /** Durée de vie qu'on accorde à un guest token avant d'en redemander un. */
    const val GUEST_TOKEN_TTL_MS = 60L * 60L * 1000L
}

/** Client HTTP partagé (extraction + HLS). */
internal object TiroirHttp {
    const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/131.0.0.0 Mobile Safari/537.36"

    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .callTimeout(5, TimeUnit.MINUTES)
            .build()
    }

    /** Client sans suivi de redirections (résolution manuelle de t.co). */
    val noRedirectClient: OkHttpClient by lazy {
        client.newBuilder().followRedirects(false).followSslRedirects(false).build()
    }
}

/** Exécute un appel OkHttp de façon suspendue et annulable. */
internal suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { runCatching { cancel() } }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (!cont.isCancelled) cont.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            // Si la coroutine a été annulée entre-temps, on ferme la réponse pour ne rien fuiter.
            if (cont.isActive) cont.resume(response) else response.close()
        }
    })
}

object TwitterExtractor {

    private const val HOSTS =
        "(?:x\\.com|twitter\\.com|fxtwitter\\.com|vxtwitter\\.com|fixupx\\.com|fixvx\\.com|twittpr\\.com|xcancel\\.com|nitter\\.net|periscope\\.tv|pscp\\.tv|t\\.co)"

    /** Lien candidat dans un texte (avec ou sans schéma, sous-domaines acceptés). */
    private val LINK_RE = Regex(
        "(?i)(?<![\\w.@-])(?:https?://)?(?:[a-z0-9-]+\\.)*$HOSTS/[^\\s<>\"'()\\[\\]{}]+"
    )
    private val SPACE_PATH_RE = Regex("(?i)^/i/spaces/([A-Za-z0-9]+)")
    private val BROADCAST_PATH_RE = Regex("(?i)^/i/broadcasts/([A-Za-z0-9]+)")
    /** periscope.tv/w/<id> ou pscp.tv/w/<id> (anciens liens Periscope = broadcasts X). */
    private val PERISCOPE_PATH_RE = Regex("(?i)^/w/([A-Za-z0-9]+)")
    private val STATUS_PATH_RE =
        Regex("(?i)^/(?:i/web/|i/|([A-Za-z0-9_]{1,30})/)?status(?:es)?/(\\d{1,25})")
    private val TCO_PATH_RE = Regex("^/([A-Za-z0-9]+)")

    private sealed class Target {
        data class Tweet(val id: String, val user: String?) : Target()
        data class Space(val id: String) : Target()
        data class Broadcast(val id: String) : Target()
        data class Short(val code: String) : Target()
    }

    // ---------------------------------------------------------------------------------------
    // findUrl
    // ---------------------------------------------------------------------------------------

    /**
     * Trouve dans un texte partagé le premier lien de tweet / Space exploitable et le renvoie
     * sous forme normalisée (https://x.com/...). Un lien t.co est renvoyé tel quel : il est
     * résolu (réseau) par [extract].
     */
    fun findUrl(sharedText: String): String? = findUrlAt(sharedText)?.second

    /** Comme [findUrl], avec la position du lien dans le texte (pour départager plusieurs plateformes). */
    internal fun findUrlAt(sharedText: String): Pair<Int, String>? {
        var shortLink: Pair<Int, String>? = null
        for (m in LINK_RE.findAll(sharedText)) {
            val raw = m.value.trimEnd('.', ',', ';', ':', '!', '?', '…')
            when (val t = parseTarget(raw)) {
                is Target.Tweet, is Target.Space, is Target.Broadcast -> return m.range.first to normalize(t)
                is Target.Short -> if (shortLink == null) shortLink = m.range.first to normalize(t)
                null -> Unit
            }
        }
        return shortLink
    }

    /** Vrai si [url] est un lien t.co (à résoudre). */
    internal fun isShortLink(url: String): Boolean = url.startsWith("https://t.co/")

    private fun normalize(t: Target): String = when (t) {
        is Target.Tweet -> if (t.user != null) "https://x.com/${t.user}/status/${t.id}" else "https://x.com/i/status/${t.id}"
        is Target.Space -> "https://x.com/i/spaces/${t.id}"
        is Target.Broadcast -> "https://x.com/i/broadcasts/${t.id}"
        is Target.Short -> "https://t.co/${t.code}"
    }

    private fun parseTarget(rawUrl: String): Target? {
        val withScheme = if (rawUrl.startsWith("http://", true) || rawUrl.startsWith("https://", true)) rawUrl else "https://$rawUrl"
        val url = withScheme.toHttpUrlOrNull() ?: return null
        val host = url.host.lowercase()
        val path = url.encodedPath
        if (host == "t.co") {
            val code = TCO_PATH_RE.find(path)?.groupValues?.get(1) ?: return null
            return Target.Short(code)
        }
        if (host == "periscope.tv" || host.endsWith(".periscope.tv") || host == "pscp.tv" || host.endsWith(".pscp.tv")) {
            return PERISCOPE_PATH_RE.find(path)?.let { Target.Broadcast(it.groupValues[1]) }
        }
        val known = listOf(
            "x.com", "twitter.com", "fxtwitter.com", "vxtwitter.com", "fixupx.com", "fixvx.com",
            "twittpr.com", "xcancel.com", "nitter.net",
        )
        if (known.none { host == it || host.endsWith(".$it") }) return null
        SPACE_PATH_RE.find(path)?.let { return Target.Space(it.groupValues[1]) }
        BROADCAST_PATH_RE.find(path)?.let { return Target.Broadcast(it.groupValues[1]) }
        STATUS_PATH_RE.find(path)?.let { m ->
            val user = m.groupValues[1].takeIf { it.isNotEmpty() && !it.equals("i", true) }
            return Target.Tweet(m.groupValues[2], user)
        }
        return null
    }

    // ---------------------------------------------------------------------------------------
    // extract
    // ---------------------------------------------------------------------------------------

    /** Extrait les médias d'un tweet ou la rediffusion d'un Space. Lance [ExtractionException]. */
    suspend fun extract(url: String): TweetInfo = withContext(Dispatchers.IO) {
        try {
            var target = parseTarget(url.trim()) ?: findUrl(url)?.let { parseTarget(it) }
                ?: throw ExtractionException("Lien non reconnu : partage un lien de post X (ou Space) ou de post Instagram.")
            if (target is Target.Short) {
                val resolved = resolveShortLink(target.code)
                target = parseTarget(resolved)
                    ?: throw ExtractionException("Le lien t.co ne mène pas à un post ou un Space X ($resolved).")
                if (target is Target.Short) throw ExtractionException("Impossible de résoudre le lien t.co.")
            }
            when (val t = target) {
                is Target.Space -> extractSpace(t.id)
                is Target.Broadcast -> extractBroadcast(t.id, null)
                is Target.Tweet -> extractTweet(t.id, t.user)
                is Target.Short -> throw ExtractionException("Impossible de résoudre le lien t.co.")
            }
        } catch (e: ExtractionException) {
            throw e
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: IOException) {
            throw ExtractionException("Erreur réseau : vérifie ta connexion et réessaie (${e.message ?: e.javaClass.simpleName}).", e)
        } catch (e: JSONException) {
            throw ExtractionException("Réponse de X inattendue (format modifié ?).", e)
        }
    }

    // ---------------------------------------------------------------------------------------
    // t.co
    // ---------------------------------------------------------------------------------------

    private suspend fun resolveShortLink(code: String): String {
        var current = "https://t.co/$code"
        repeat(6) {
            val req = Request.Builder().url(current)
                // Avec un UA de navigateur, t.co renvoie une page HTML (meta refresh) au lieu d'un 301.
                .header("User-Agent", "curl/8.4.0")
                .build()
            TiroirHttp.noRedirectClient.newCall(req).await().use { resp ->
                val location = resp.header("Location")
                if (resp.isRedirect && location != null) {
                    val next = resp.request.url.resolve(location)?.toString() ?: location
                    val unsafe = "https://twitter.com/safety/unsafe_link_warning?unsafe_link="
                    current = if (next.startsWith(unsafe)) next.removePrefix(unsafe) else next
                    val host = current.toHttpUrlOrNull()?.host?.lowercase()
                    if (host != "t.co") return current
                    return@repeat
                }
                // Repli : page HTML avec l'URL dans un meta refresh / <title>.
                val body = resp.body?.string().orEmpty()
                Regex("(?i)URL=([^\"'>\\s]+)").find(body)?.let { return it.groupValues[1] }
                Regex("(?i)<title>(https?://[^<]+)</title>").find(body)?.let { return it.groupValues[1] }
                throw ExtractionException("Impossible de résoudre le lien t.co (HTTP ${resp.code}).")
            }
        }
        return current
    }

    // ---------------------------------------------------------------------------------------
    // Tweets
    // ---------------------------------------------------------------------------------------

    /** Données communes aux deux sources (syndication / GraphQL). */
    private class RawTweet(
        val id: String,
        val handle: String,
        val name: String,
        val text: String,
        val media: JSONArray,          // forme "extended_entities.media" / "mediaDetails"
        val quotedMedia: JSONArray,
        val cardMedia: JSONArray,      // médias d'une unified_card
        val spaceIds: List<String>,    // Spaces liés dans le tweet
        val broadcast: BroadcastRef?,  // live vidéo lié (carte "…:broadcast" ou lien /i/broadcasts/)
    )

    private suspend fun extractTweet(id: String, userHint: String?): TweetInfo {
        var syndicationError: String? = null
        var raw: RawTweet? = null
        try {
            raw = fetchSyndication(id)
        } catch (e: ExtractionException) {
            syndicationError = e.message
        } catch (e: IOException) {
            syndicationError = e.message
        } catch (e: JSONException) {
            syndicationError = "réponse illisible"
        }

        if (raw == null || (!raw.hasMedia() && raw.broadcast == null && raw.spaceIds.isEmpty())) {
            // Repli GraphQL (guest token) : tweets sensibles, cartes, ou syndication indisponible.
            try {
                val gql = fetchGraphQlTweet(id)
                if (raw == null || gql.hasMedia() || gql.spaceIds.isNotEmpty() || gql.broadcast != null) raw = gql
            } catch (e: ExtractionException) {
                if (raw == null) {
                    // Le message de la syndication (ex. "supprimé par son auteur") est plus précis.
                    val msg = syndicationError?.takeIf { it.startsWith("Post ") }
                        ?: e.message ?: "Impossible de récupérer ce post."
                    throw ExtractionException(msg, e)
                }
            } catch (e: IOException) {
                if (raw == null) throw ExtractionException(
                    "Impossible de récupérer ce post (${syndicationError ?: e.message}).", e,
                )
            }
        }
        val tweet = raw ?: throw ExtractionException("Impossible de récupérer ce post.")

        val handle = tweet.handle.ifEmpty { userHint ?: "x" }
        val sourceUrl = "https://x.com/$handle/status/${tweet.id}"
        val base = "${sanitize(handle)}_${tweet.id}"

        val mediaArray = when {
            tweet.media.length() > 0 -> tweet.media
            tweet.cardMedia.length() > 0 -> tweet.cardMedia
            else -> tweet.quotedMedia
        }
        val items = parseMediaArray(mediaArray, base)

        if (items.isEmpty()) {
            tweet.broadcast?.let { return extractBroadcast(it.id, it) }
            tweet.spaceIds.firstOrNull()?.let { return extractSpace(it) }
            throw ExtractionException("Ce post ne contient ni vidéo, ni photo, ni GIF téléchargeable.")
        }
        return TweetInfo(
            id = tweet.id,
            authorHandle = handle,
            authorName = tweet.name.ifEmpty { handle },
            text = cleanText(tweet.text, mediaArray),
            sourceUrl = sourceUrl,
            media = items,
        )
    }

    private fun RawTweet.hasMedia() =
        media.length() > 0 || quotedMedia.length() > 0 || cardMedia.length() > 0

    // --- Syndication ----------------------------------------------------------------------

    private suspend fun fetchSyndication(id: String): RawTweet {
        val url = XApi.SYNDICATION_URL.toHttpUrlOrNull()!!.newBuilder()
            .addQueryParameter("id", id)
            .addQueryParameter("lang", "fr")
            .addQueryParameter("token", syndicationToken(id))
            .build()
        val req = Request.Builder().url(url)
            .header("User-Agent", TiroirHttp.USER_AGENT)
            .header("Accept", "application/json")
            .build()
        val body = TiroirHttp.client.newCall(req).await().use { resp ->
            if (resp.code == 404) throw ExtractionException("Post introuvable (supprimé ou privé).")
            if (!resp.isSuccessful) throw ExtractionException("Syndication HTTP ${resp.code}")
            resp.body?.string().orEmpty()
        }
        if (!body.trimStart().startsWith("{")) throw ExtractionException("Syndication : réponse non JSON")
        val json = JSONObject(body)
        when (json.optString("__typename")) {
            "TweetTombstone" -> throw ExtractionException(
                tombstoneText(json) ?: "Ce post n'est pas accessible publiquement.",
            )
            "", "Tweet" -> Unit
        }
        if (json.length() == 0 || !json.has("id_str")) {
            throw ExtractionException("Syndication : réponse vide")
        }
        val user = json.optJSONObject("user") ?: JSONObject()
        val quoted = json.optJSONObject("quoted_tweet")
        return RawTweet(
            id = json.optString("id_str", id),
            handle = user.optString("screen_name"),
            name = user.optString("name"),
            text = json.optString("text"),
            media = json.optJSONArray("mediaDetails") ?: JSONArray(),
            quotedMedia = quoted?.optJSONArray("mediaDetails") ?: JSONArray(),
            cardMedia = unifiedCardMedia(json.optJSONObject("card")),
            spaceIds = spaceIdsFromEntities(json.optJSONObject("entities")),
            broadcast = broadcastRef(json.optJSONObject("card"), json.optJSONObject("entities")),
        )
    }

    private fun tombstoneText(json: JSONObject): String? =
        json.optJSONObject("tombstone")?.optJSONObject("text")?.optString("text")
            ?.let { stripLearnMore(it) }?.takeIf { it.isNotBlank() }
            ?.let { "Post indisponible : $it" }

    private fun stripLearnMore(s: String): String =
        s.replace(Regex("\\s*(Learn more|En savoir plus)\\.?\\s*$"), "").trim()

    /**
     * Token attendu par l'API syndication (formule du widget officiel / react-tweet) :
     * ((Number(id) / 1e15) * Math.PI).toString(36).replace(/(0+|\.)/g, '')
     * En pratique le serveur accepte n'importe quel token non vide, mais on reproduit la formule.
     */
    internal fun syndicationToken(id: String): String {
        val n = id.toDoubleOrNull() ?: return "a"
        return jsDoubleToRadix((n / 1e15) * Math.PI, 36).replace(Regex("(0+|\\.)"), "").ifEmpty { "a" }
    }

    /** Équivalent de Number.prototype.toString(radix) de V8 pour un double positif. */
    internal fun jsDoubleToRadix(value: Double, radix: Int): String {
        val chars = "0123456789abcdefghijklmnopqrstuvwxyz"
        var integer = floor(value)
        var fraction = value - integer
        var delta = max(0.5 * (Math.nextUp(value) - value), Math.nextUp(0.0))
        val frac = StringBuilder()
        if (fraction >= delta) {
            while (true) {
                fraction *= radix
                delta *= radix
                val digit = fraction.toInt()
                frac.append(chars[digit])
                fraction -= digit
                if (fraction > 0.5 || (fraction == 0.5 && (digit and 1) == 1)) {
                    if (fraction + delta > 1) {
                        while (true) {
                            if (frac.isEmpty()) {
                                integer += 1
                                break
                            }
                            val d = chars.indexOf(frac[frac.length - 1])
                            frac.setLength(frac.length - 1)
                            if (d + 1 < radix) {
                                frac.append(chars[d + 1])
                                break
                            }
                        }
                        break
                    }
                }
                if (fraction < delta) break
            }
        }
        val intPart = java.math.BigDecimal(integer).toBigInteger().toString(radix)
        return if (frac.isEmpty()) intPart else "$intPart.$frac"
    }

    // --- GraphQL --------------------------------------------------------------------------

    private suspend fun fetchGraphQlTweet(id: String): RawTweet {
        val variables = JSONObject()
            .put("tweetId", id)
            .put("withCommunity", false)
            .put("includePromotedContent", false)
            .put("withVoice", false)
        val data = graphQl(
            XApi.TWEET_RESULT_QUERY_IDS, "TweetResultByRestId", variables, XApi.TWEET_FEATURES,
            JSONObject().put("withArticleRichContentState", false),
        )
        var result = data.optJSONObject("tweetResult")?.optJSONObject("result")
            ?: throw ExtractionException("Post introuvable (supprimé, privé ou réservé aux comptes connectés).")
        if (result.optString("__typename") == "TweetWithVisibilityResults") {
            result = result.optJSONObject("tweet") ?: result
        }
        when (result.optString("__typename")) {
            "TweetTombstone", "TweetUnavailable" -> {
                val reason = result.optJSONObject("tombstone")?.optJSONObject("text")?.optString("text")
                    ?: result.optString("reason").takeIf { it.isNotBlank() }
                throw ExtractionException(
                    if (reason != null) "Post indisponible : ${stripLearnMore(reason)}"
                    else "Ce post n'est pas accessible sans compte (protégé, sensible ou supprimé).",
                )
            }
        }
        val legacy = result.optJSONObject("legacy")
            ?: throw ExtractionException("Post introuvable.")
        val user = result.optJSONObject("core")?.optJSONObject("user_results")?.optJSONObject("result")
        val handle = user?.optJSONObject("core")?.optString("screen_name")?.takeIf { it.isNotEmpty() }
            ?: user?.optJSONObject("legacy")?.optString("screen_name").orEmpty()
        val name = user?.optJSONObject("core")?.optString("name")?.takeIf { it.isNotEmpty() }
            ?: user?.optJSONObject("legacy")?.optString("name").orEmpty()
        val noteText = result.optJSONObject("note_tweet")?.optJSONObject("note_tweet_results")
            ?.optJSONObject("result")?.optString("text")?.takeIf { it.isNotEmpty() }

        var quoted = result.optJSONObject("quoted_status_result")?.optJSONObject("result")
        if (quoted?.optString("__typename") == "TweetWithVisibilityResults") quoted = quoted.optJSONObject("tweet")

        return RawTweet(
            id = legacy.optString("id_str", id),
            handle = handle,
            name = name,
            text = noteText ?: legacy.optString("full_text"),
            media = legacy.optJSONObject("extended_entities")?.optJSONArray("media") ?: JSONArray(),
            quotedMedia = quoted?.optJSONObject("legacy")?.optJSONObject("extended_entities")
                ?.optJSONArray("media") ?: JSONArray(),
            cardMedia = unifiedCardMedia(result.optJSONObject("card")?.optJSONObject("legacy")),
            spaceIds = spaceIdsFromEntities(legacy.optJSONObject("entities")),
            broadcast = broadcastRef(
                result.optJSONObject("card")?.optJSONObject("legacy"),
                legacy.optJSONObject("entities"),
            ),
        )
    }

    // --- Médias ---------------------------------------------------------------------------

    /** Lit les binding_values d'une carte (objet clé->valeur en syndication, liste en GraphQL). */
    private fun cardString(card: JSONObject?, key: String): String? {
        val bv = card?.opt("binding_values") ?: return null
        val value: JSONObject? = when (bv) {
            is JSONObject -> bv.optJSONObject(key)
            is JSONArray -> (0 until bv.length()).asSequence()
                .mapNotNull { bv.optJSONObject(it) }
                .firstOrNull { it.optString("key") == key }
                ?.optJSONObject("value")
            else -> null
        }
        return value?.optString("string_value")?.takeIf { it.isNotEmpty() }
    }

    /** Médias d'une "unified_card" (vidéos sponsorisées / cartes média). */
    private fun unifiedCardMedia(card: JSONObject?): JSONArray {
        val out = JSONArray()
        val raw = cardString(card, "unified_card") ?: return out
        val entities = runCatching { JSONObject(raw).optJSONObject("media_entities") }.getOrNull() ?: return out
        val keys = entities.keys()
        while (keys.hasNext()) entities.optJSONObject(keys.next())?.let { out.put(it) }
        return out
    }

    /** Infos d'un broadcast lié à un tweet (la carte donne aussi l'auteur du live). */
    private class BroadcastRef(val id: String, val handle: String?, val name: String?, val title: String?)

    private fun broadcastRef(card: JSONObject?, entities: JSONObject?): BroadcastRef? {
        if (card != null && card.optString("name").endsWith(":broadcast")) {
            val id = cardString(card, "broadcast_id")
                ?: cardString(card, "broadcast_url")?.let { (parseTarget(it) as? Target.Broadcast)?.id }
            if (id != null) {
                return BroadcastRef(
                    id = id,
                    handle = cardString(card, "broadcaster_username"),
                    name = cardString(card, "broadcaster_display_name"),
                    title = cardString(card, "broadcast_title"),
                )
            }
        }
        val urls = entities?.optJSONArray("urls") ?: return null
        for (i in 0 until urls.length()) {
            val expanded = urls.optJSONObject(i)?.optString("expanded_url").orEmpty()
            (parseTarget(expanded) as? Target.Broadcast)?.let { return BroadcastRef(it.id, null, null, null) }
        }
        return null
    }

    private fun spaceIdsFromEntities(entities: JSONObject?): List<String> {
        val urls = entities?.optJSONArray("urls") ?: return emptyList()
        return (0 until urls.length()).mapNotNull { i ->
            val expanded = urls.optJSONObject(i)?.optString("expanded_url").orEmpty()
            (parseTarget(expanded) as? Target.Space)?.id
        }
    }

    private fun parseMediaArray(array: JSONArray, base: String): List<MediaItem> {
        val items = ArrayList<MediaItem>()
        for (i in 0 until array.length()) {
            val m = array.optJSONObject(i) ?: continue
            val index = items.size + 1
            val thumb = m.optString("media_url_https").takeIf { it.isNotEmpty() }
            val original = m.optJSONObject("original_info")
            val ow = original?.optInt("width", 0)?.takeIf { it > 0 }
            val oh = original?.optInt("height", 0)?.takeIf { it > 0 }
            when (m.optString("type")) {
                "photo" -> {
                    val src = thumb ?: continue
                    val (url, ext) = originalPhotoUrl(src)
                    items += MediaItem(
                        url = url,
                        type = MediaType.PHOTO,
                        fileName = "${base}_$index.$ext",
                        mimeType = when (ext) {
                            "png" -> "image/png"
                            "webp" -> "image/webp"
                            "gif" -> "image/gif"
                            else -> "image/jpeg"
                        },
                        width = ow,
                        height = oh,
                        thumbnailUrl = src,
                    )
                }
                "video", "animated_gif" -> {
                    val isGif = m.optString("type") == "animated_gif"
                    val info = m.optJSONObject("video_info") ?: continue
                    val variants = info.optJSONArray("variants") ?: continue
                    var bestMp4: JSONObject? = null
                    var bestBitrate = -1L
                    var hls: String? = null
                    for (v in 0 until variants.length()) {
                        val variant = variants.optJSONObject(v) ?: continue
                        val type = variant.optString("content_type")
                        val vurl = variant.optString("url")
                        if (vurl.isEmpty()) continue
                        if (type == "video/mp4") {
                            val br = variant.optLong("bitrate", 0L)
                            if (br > bestBitrate) {
                                bestBitrate = br
                                bestMp4 = variant
                            }
                        } else if (type.contains("mpegurl", ignoreCase = true)) {
                            hls = vurl
                        }
                    }
                    val duration = info.optLong("duration_millis", 0L).takeIf { it > 0 }
                    val type = if (isGif) MediaType.GIF else MediaType.VIDEO
                    if (bestMp4 != null) {
                        val vurl = bestMp4.optString("url")
                        val dims = Regex("/(\\d{2,5})x(\\d{2,5})/").find(vurl)
                        items += MediaItem(
                            url = vurl,
                            type = type,
                            fileName = "${base}_$index.mp4",
                            mimeType = "video/mp4",
                            durationMs = duration,
                            width = dims?.groupValues?.get(1)?.toIntOrNull() ?: ow,
                            height = dims?.groupValues?.get(2)?.toIntOrNull() ?: oh,
                            thumbnailUrl = thumb,
                        )
                    } else if (hls != null) {
                        items += MediaItem(
                            url = hls,
                            type = type,
                            fileName = "${base}_$index.ts",
                            mimeType = "video/mp2t",
                            isHls = true,
                            durationMs = duration,
                            width = ow,
                            height = oh,
                            thumbnailUrl = thumb,
                        )
                    }
                }
            }
        }
        return items
    }

    /** pbs.twimg.com/media/XXX.jpg -> pbs.twimg.com/media/XXX?format=jpg&name=orig */
    private fun originalPhotoUrl(src: String): Pair<String, String> {
        val http = src.toHttpUrlOrNull() ?: return src to "jpg"
        val last = http.pathSegments.lastOrNull().orEmpty()
        val ext = http.queryParameter("format")
            ?: last.substringAfterLast('.', "").takeIf { it.isNotEmpty() && it.length <= 4 }
            ?: "jpg"
        val stem = last.substringBeforeLast('.')
        val segments = http.pathSegments.dropLast(1) + stem
        val url = http.newBuilder()
            .encodedPath("/" + segments.joinToString("/"))
            .query(null)
            .addQueryParameter("format", ext)
            .addQueryParameter("name", "orig")
            .build()
        return url.toString() to ext.lowercase()
    }

    private fun cleanText(text: String, media: JSONArray): String {
        var t = text
        for (i in 0 until media.length()) {
            val u = media.optJSONObject(i)?.optString("url").orEmpty()
            if (u.isNotEmpty()) t = t.replace(u, "")
        }
        return t.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", "\"").replace("&#39;", "'").trim()
    }

    private fun sanitize(s: String): String =
        s.replace(Regex("[^A-Za-z0-9_-]"), "_").take(40).ifEmpty { "x" }

    // ---------------------------------------------------------------------------------------
    // Spaces
    // ---------------------------------------------------------------------------------------

    private suspend fun extractSpace(spaceId: String): TweetInfo {
        val variables = JSONObject()
            .put("id", spaceId)
            .put("isMetatagsQuery", true)
            .put("withReplays", true)
            .put("withListeners", true)
        val data = graphQl(XApi.AUDIO_SPACE_QUERY_IDS, "AudioSpaceById", variables, XApi.SPACE_FEATURES, null)
        val metadata = data.optJSONObject("audioSpace")?.optJSONObject("metadata")
            ?: throw ExtractionException("Space introuvable (supprimé, privé ou lien invalide).")

        val creator = metadata.optJSONObject("creator_results")?.optJSONObject("result")
        val handle = creator?.optJSONObject("core")?.optString("screen_name")?.takeIf { it.isNotEmpty() }
            ?: creator?.optJSONObject("legacy")?.optString("screen_name")?.takeIf { it.isNotEmpty() }
            ?: "x"
        val name = creator?.optJSONObject("core")?.optString("name")?.takeIf { it.isNotEmpty() }
            ?: creator?.optJSONObject("legacy")?.optString("name")?.takeIf { it.isNotEmpty() }
            ?: handle
        val avatar = (creator?.optJSONObject("avatar")?.optString("image_url")?.takeIf { it.isNotEmpty() }
            ?: creator?.optJSONObject("legacy")?.optString("profile_image_url_https")?.takeIf { it.isNotEmpty() })
            ?.replace("_normal.", "_400x400.")
        val title = metadata.optString("title").takeIf { it.isNotBlank() } ?: "Space de @$handle"

        when (metadata.optString("state").lowercase()) {
            "notstarted", "prepublished" -> throw ExtractionException("Ce Space n'a pas encore commencé : rien à télécharger pour l'instant.")
            "running" -> throw ExtractionException(
                "Ce Space est en direct. Le téléchargement sera possible une fois terminé, si l'hôte a activé la rediffusion.",
            )
            "canceled" -> throw ExtractionException("Ce Space a été annulé.")
        }
        if (!metadata.optBoolean("is_space_available_for_replay", false)) {
            throw ExtractionException(
                "Ce Space n'a pas de rediffusion : l'hôte ne l'a pas activée (ou elle a été supprimée). Impossible de le télécharger.",
            )
        }
        val mediaKey = metadata.optString("media_key").takeIf { it.isNotEmpty() }
            ?: throw ExtractionException("Rediffusion introuvable pour ce Space (media_key absent).")

        val location = playbackUrl(mediaKey, "ce Space")

        val started = metadata.optLong("started_at", 0L)
        val ended = metadata.optLong("ended_at", 0L)
        val duration = if (started > 0 && ended > started) ended - started else null

        val isVideo = metadata.optString("content_type") == "video_spaces" || !location.contains("audio-space")
        val base = "${sanitize(handle)}_space_$spaceId"
        val item = if (isVideo) {
            MediaItem(
                url = location,
                type = MediaType.VIDEO,
                fileName = "$base.ts",
                mimeType = "video/mp2t",
                isHls = true,
                durationMs = duration,
                thumbnailUrl = avatar,
            )
        } else {
            MediaItem(
                url = location,
                type = MediaType.AUDIO_SPACE,
                fileName = "$base.aac",
                mimeType = "audio/aac",
                isHls = true,
                durationMs = duration,
                thumbnailUrl = avatar,
            )
        }
        return TweetInfo(
            id = spaceId,
            authorHandle = handle,
            authorName = name,
            text = title,
            sourceUrl = "https://x.com/i/spaces/$spaceId",
            media = listOf(item),
        )
    }

    // ---------------------------------------------------------------------------------------
    // Broadcasts (lives vidéo X, ex-Periscope)
    // ---------------------------------------------------------------------------------------

    /** Métadonnées d'un broadcast, normalisées depuis GraphQL ou broadcasts/show.json. */
    private class BroadcastMeta(
        val id: String,
        val state: String,
        val availableForReplay: Boolean,
        val mediaKey: String?,
        val title: String?,
        val handle: String?,
        val name: String?,
        val imageUrl: String?,
        val startMs: Long,
        val endMs: Long,
        val width: Int?,
        val height: Int?,
    )

    private suspend fun extractBroadcast(broadcastId: String, ref: BroadcastRef?): TweetInfo {
        val meta = fetchBroadcastMeta(broadcastId)
            ?: throw ExtractionException("Live introuvable (supprimé, privé ou lien invalide).")

        when (meta.state.lowercase()) {
            "running" -> throw ExtractionException(
                "Ce live est en cours : réessaie quand il sera terminé (si la rediffusion est activée).",
            )
            "notstarted", "prepublished" -> throw ExtractionException("Ce live n'a pas encore commencé.")
        }
        if (!meta.availableForReplay) {
            throw ExtractionException(
                "La rediffusion de ce live n'est pas disponible (désactivée par l'auteur, expirée ou supprimée).",
            )
        }
        val mediaKey = meta.mediaKey
            ?: throw ExtractionException("Rediffusion introuvable pour ce live (media_key absent).")
        val location = playbackUrl(mediaKey, "ce live")

        val handle = meta.handle ?: ref?.handle ?: "x"
        val name = meta.name ?: ref?.name ?: handle
        val title = meta.title ?: ref?.title ?: "Live de @$handle"
        val duration = if (meta.startMs > 0 && meta.endMs > meta.startMs) meta.endMs - meta.startMs else null
        return TweetInfo(
            id = meta.id,
            authorHandle = handle,
            authorName = name,
            text = title,
            sourceUrl = "https://x.com/i/broadcasts/${meta.id}",
            media = listOf(
                MediaItem(
                    url = location,
                    type = MediaType.VIDEO,
                    // Les segments sont du MPEG-TS : concaténés tels quels (lisible par ExoPlayer).
                    fileName = "${sanitize(handle)}_broadcast_${meta.id}.ts",
                    mimeType = "video/mp2t",
                    isHls = true,
                    durationMs = duration,
                    width = meta.width,
                    height = meta.height,
                    thumbnailUrl = meta.imageUrl,
                ),
            ),
        )
    }

    /** GraphQL BroadcastQuery d'abord (donne l'auteur), puis repli sur broadcasts/show.json. */
    private suspend fun fetchBroadcastMeta(id: String): BroadcastMeta? {
        val gqlError: ExtractionException
        try {
            val data = graphQl(XApi.BROADCAST_QUERY_IDS, "BroadcastQuery", JSONObject().put("id", id), null, null)
            val b = data.optJSONObject("broadcast")
            if (b != null && b.optString("broadcast_id").isNotEmpty()) {
                val user = b.optJSONObject("user_results")?.optJSONObject("result")
                return BroadcastMeta(
                    id = b.optString("broadcast_id"),
                    state = b.optString("state"),
                    availableForReplay = b.optBoolean("available_for_replay", false),
                    mediaKey = b.optString("media_key").takeIf { it.isNotEmpty() },
                    title = b.optString("status").takeIf { it.isNotBlank() },
                    handle = user?.optJSONObject("core")?.optString("screen_name")?.takeIf { it.isNotEmpty() }
                        ?: user?.optJSONObject("legacy")?.optString("screen_name")?.takeIf { it.isNotEmpty() },
                    name = user?.optJSONObject("core")?.optString("name")?.takeIf { it.isNotEmpty() }
                        ?: user?.optJSONObject("legacy")?.optString("name")?.takeIf { it.isNotEmpty() },
                    imageUrl = b.optString("image_url").takeIf { it.isNotEmpty() },
                    startMs = b.optLong("start_time", 0L),
                    endMs = b.optLong("end_time", 0L),
                    width = b.optInt("width", 0).takeIf { it > 0 },
                    height = b.optInt("height", 0).takeIf { it > 0 },
                )
            }
            gqlError = ExtractionException("Live introuvable (supprimé, privé ou lien invalide).")
        } catch (e: ExtractionException) {
            if (e.message?.contains("limite les requêtes") == true) throw e
            return fetchBroadcastShow(id) ?: throw e
        } catch (e: JSONException) {
            return fetchBroadcastShow(id)
        }
        return fetchBroadcastShow(id) ?: throw gqlError
    }

    private suspend fun fetchBroadcastShow(id: String): BroadcastMeta? {
        val url = XApi.BROADCAST_SHOW_URL.toHttpUrlOrNull()!!.newBuilder()
            .addQueryParameter("ids", id)
            .addQueryParameter("include_events", "false")
            .build()
        val r = apiGet(url.toString())
        if (r.code !in 200..299) return null
        val b = runCatching { JSONObject(r.body).optJSONObject("broadcasts")?.optJSONObject(id) }.getOrNull()
            ?: return null
        return BroadcastMeta(
            id = b.optString("id", id),
            state = b.optString("state"),
            availableForReplay = b.optBoolean("available_for_replay", false),
            mediaKey = b.optString("media_key").takeIf { it.isNotEmpty() },
            title = b.optString("status").takeIf { it.isNotBlank() },
            handle = b.optString("username").takeIf { it.isNotEmpty() },
            name = b.optString("user_display_name").takeIf { it.isNotEmpty() },
            imageUrl = b.optString("image_url").takeIf { it.isNotEmpty() },
            startMs = b.optLong("start_ms", 0L),
            endMs = b.optLong("end_ms", 0L),
            width = b.optInt("width", 0).takeIf { it > 0 },
            height = b.optInt("height", 0).takeIf { it > 0 },
        )
    }

    /** live_video_stream/status/<media_key> -> URL de la playlist m3u8 (Spaces et broadcasts). */
    private suspend fun playbackUrl(mediaKey: String, what: String): String {
        val r = apiGet(XApi.REST_BASE + "live_video_stream/status/" + mediaKey)
        if (r.code == 404) throw ExtractionException("La rediffusion de $what n'existe plus (supprimée).")
        if (r.code !in 200..299) throw ExtractionException("Erreur de l'API X (HTTP ${r.code}).")
        val source = JSONObject(r.body).optJSONObject("source")
        val location = source?.optString("noRedirectPlaybackUrl")?.takeIf { it.isNotEmpty() }
            ?: source?.optString("location")?.takeIf { it.isNotEmpty() }
            ?: throw ExtractionException("La rediffusion de $what n'est pas (ou plus) disponible.")
        if (location.contains("/live_video_stream/geoblocked/")) {
            throw ExtractionException("La rediffusion de $what est bloquée dans ton pays.")
        }
        return location
    }

    // ---------------------------------------------------------------------------------------
    // API X (guest token)
    // ---------------------------------------------------------------------------------------

    @Volatile private var guestToken: String? = null
    @Volatile private var guestTokenAt: Long = 0L
    private val guestLock = Any()

    private suspend fun guestToken(forceRefresh: Boolean): String {
        val now = System.currentTimeMillis()
        if (!forceRefresh) {
            guestToken?.let { if (now - guestTokenAt < XApi.GUEST_TOKEN_TTL_MS) return it }
        }
        val req = Request.Builder().url(XApi.GUEST_ACTIVATE_URL)
            .post(ByteArray(0).toRequestBody(null))
            .header("Authorization", "Bearer ${XApi.BEARER}")
            .header("User-Agent", TiroirHttp.USER_AGENT)
            .build()
        val token = TiroirHttp.client.newCall(req).await().use { resp ->
            if (resp.code == 429) throw ExtractionException("X limite les requêtes : réessaie dans quelques minutes.")
            if (!resp.isSuccessful) throw ExtractionException("Impossible d'obtenir un jeton invité auprès de X (HTTP ${resp.code}).")
            JSONObject(resp.body?.string().orEmpty()).optString("guest_token")
        }
        if (token.isEmpty()) throw ExtractionException("Impossible d'obtenir un jeton invité auprès de X.")
        synchronized(guestLock) {
            guestToken = token
            guestTokenAt = System.currentTimeMillis()
        }
        return token
    }

    private class ApiResult(val code: Int, val body: String)

    /** GET authentifié (bearer + guest token), avec un nouvel essai si le jeton a expiré. */
    private suspend fun apiGet(url: String): ApiResult {
        var refresh = false
        repeat(2) { attempt ->
            val req = Request.Builder().url(url)
                .header("Authorization", "Bearer ${XApi.BEARER}")
                .header("x-guest-token", guestToken(refresh))
                .header("User-Agent", TiroirHttp.USER_AGENT)
                .header("Referer", "https://x.com/")
                .header("x-twitter-active-user", "yes")
                .header("x-twitter-client-language", "fr")
                .header("Accept", "*/*")
                .build()
            val result = TiroirHttp.client.newCall(req).await().use { resp ->
                ApiResult(resp.code, resp.body?.string().orEmpty())
            }
            val tokenProblem = result.code == 401 || result.code == 403 ||
                (result.code == 200 && result.body.contains("\"code\":239")) // Bad guest token
            if (tokenProblem && attempt == 0) {
                refresh = true
                return@repeat
            }
            if (result.code == 429) throw ExtractionException("X limite les requêtes : réessaie dans quelques minutes.")
            return result
        }
        throw ExtractionException("X refuse l'accès sans compte à ce contenu.")
    }

    /** Appelle une opération GraphQL en essayant chaque queryId connu. Renvoie l'objet "data". */
    private suspend fun graphQl(
        queryIds: List<String>,
        operation: String,
        variables: JSONObject,
        features: JSONObject?,
        fieldToggles: JSONObject?,
    ): JSONObject {
        var lastError = "aucun queryId"
        for (queryId in queryIds) {
            val builder = (XApi.GRAPHQL_BASE + queryId + "/" + operation).toHttpUrlOrNull()!!.newBuilder()
                .addQueryParameter("variables", variables.toString())
            features?.let { builder.addQueryParameter("features", it.toString()) }
            fieldToggles?.let { builder.addQueryParameter("fieldToggles", it.toString()) }
            val r = apiGet(builder.build().toString())
            if (r.code == 404 || r.code == 422 || (r.code == 400 && !r.body.trimStart().startsWith("{\"data\""))) {
                // queryId obsolète ou features/variables refusées : essayer le suivant.
                lastError = "HTTP ${r.code}" + graphQlErrors(r.body)?.let { " : $it" }.orEmpty()
                continue
            }
            if (r.code !in 200..299) throw ExtractionException("Erreur de l'API X (HTTP ${r.code}).")
            val json = JSONObject(r.body)
            val data = json.optJSONObject("data")
            if (data == null || data.length() == 0) {
                val err = graphQlErrors(r.body)
                if (err != null && err.contains("not authorized", ignoreCase = true)) {
                    throw ExtractionException("Ce contenu n'est visible qu'avec un compte X connecté.")
                }
                if (err != null && !err.equals("Dependency: Unspecified", ignoreCase = true)) {
                    throw ExtractionException("Erreur de l'API X : $err")
                }
                return data ?: JSONObject()
            }
            return data
        }
        throw ExtractionException(
            "L'API de X a changé ($operation, $lastError) : l'application doit être mise à jour.",
        )
    }

    private fun graphQlErrors(body: String): String? = runCatching {
        val errors = JSONObject(body).optJSONArray("errors") ?: return@runCatching null
        (0 until errors.length()).mapNotNull { errors.optJSONObject(it)?.optString("message") }
            .filter { it.isNotBlank() }.distinct().joinToString(", ").ifEmpty { null }
    }.getOrNull()
}
