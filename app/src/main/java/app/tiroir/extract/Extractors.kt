package app.tiroir.extract

/**
 * Routeur d'extracteurs : trouve le premier lien exploitable d'un texte partagé (X ou Instagram)
 * et confie l'extraction à l'extracteur de la plateforme correspondante.
 */
object Extractors {

    /**
     * Premier lien reconnu dans [sharedText], toutes plateformes confondues (forme normalisée).
     * Un lien t.co (à résoudre) ne passe qu'après un lien direct d'une autre plateforme.
     */
    fun findUrl(sharedText: String): String? {
        val x = TwitterExtractor.findUrlAt(sharedText)
        val ig = InstagramExtractor.findUrlAt(sharedText)
        return when {
            x == null -> ig?.second
            ig == null -> x.second
            TwitterExtractor.isShortLink(x.second) -> ig.second
            else -> if (ig.first < x.first) ig.second else x.second
        }
    }

    /** Plateforme d'un lien (déjà normalisé ou brut) ; null si aucune ne le reconnaît. */
    fun platformOf(url: String): Platform? = when {
        InstagramExtractor.findUrlAt(url) != null -> Platform.INSTAGRAM
        TwitterExtractor.findUrlAt(url) != null -> Platform.X
        else -> null
    }

    /** Extrait les médias du post désigné par [url] (ou du premier lien qu'il contient). */
    suspend fun extract(url: String): TweetInfo {
        val target = findUrl(url) ?: throw ExtractionException(
            "Lien non reconnu : partage un lien de post X (ou Space) ou de post Instagram.",
        )
        return when (platformOf(target)) {
            Platform.INSTAGRAM -> InstagramExtractor.extract(target)
            else -> TwitterExtractor.extract(target)
        }
    }
}
