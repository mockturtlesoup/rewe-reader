package io.github.mockturtlesoup.rewereader.core.text

/** Tells German from English by counting common function words. */
object LanguageDetector {
    private val DE = setOf(
        "der", "die", "das", "und", "ist", "nicht", "ich", "sie", "er", "es", "ein", "eine", "zu", "den", "mit",
        "sich", "auf", "dem", "für", "auch", "wie", "aber", "noch", "wir", "nur", "wenn", "war", "hat", "doch", "schon",
    )
    private val EN = setOf(
        "the", "and", "is", "not", "you", "he", "she", "it", "a", "to", "of", "in", "that", "with", "was",
        "for", "on", "as", "his", "her", "they", "at", "be", "this", "have", "from", "but", "had", "what", "were",
    )

    /** Returns "de", "en" or null when the sample has too few words to tell. */
    fun detect(sample: String): String? {
        var de = 0
        var en = 0
        for (w in Words.tokens(sample)) {
            val l = w.lowercase()
            if (l in DE) de++
            if (l in EN) en++
        }
        if (de + en < 5) return null
        return if (de >= en) "de" else "en"
    }
}
