package io.github.mockturtlesoup.rewereader.core.text

/** Word and sentence boundaries in book text. */
object Words {

    fun isWordChar(c: Char): Boolean = c.isLetterOrDigit()

    private fun isJoiner(c: Char) = c == '\'' || c == '’' || c == '-' || c == '‐'

    /** Range [start, end) of the word at [offset], or null if [offset] is not on a word. */
    fun wordAt(text: CharSequence, offset: Int): IntRange? {
        if (offset < 0 || offset >= text.length) return null
        if (!isWordChar(text[offset])) return null
        var s = offset
        while (s > 0 && (isWordChar(text[s - 1]) || (isJoiner(text[s - 1]) && s >= 2 && isWordChar(text[s - 2])))) s--
        var e = offset + 1
        while (e < text.length && (isWordChar(text[e]) || (isJoiner(text[e]) && e + 1 < text.length && isWordChar(text[e + 1])))) e++
        return s until e
    }

    private fun isTerminator(c: Char) = c == '.' || c == '!' || c == '?' || c == '…'
    private fun isCloser(c: Char) = c == '"' || c == '\'' || c == '”' || c == '’' || c == '“' || c == '«' || c == '»' || c == '‹' || c == '›' || c == ')' || c == '‚' || c == '‘' || c == '„'

    /** Range [start, end) of the sentence around [offset], trimmed of surrounding spaces. Never crosses a paragraph. */
    fun sentenceAt(text: CharSequence, offset: Int): IntRange {
        val o = offset.coerceIn(0, maxOf(0, text.length - 1))
        var s = o
        while (s > 0) {
            val c = text[s - 1]
            if (c == '\n') break
            if (c.isWhitespace() && s >= 2) {
                // Look back past closing quotes for a terminator.
                var k = s - 2
                while (k >= 0 && isCloser(text[k])) k--
                if (k >= 0 && isTerminator(text[k]) && !isAbbreviation(text, k)) break
            }
            s--
        }
        var e = o
        while (e < text.length) {
            val c = text[e]
            if (c == '\n') break
            e++
            if (isTerminator(c) && !isAbbreviation(text, e - 1)) {
                while (e < text.length && (isTerminator(text[e]) || isCloser(text[e]))) e++
                if (e >= text.length || text[e].isWhitespace()) break
            }
        }
        while (s < e && text[s].isWhitespace()) s++
        while (e > s && text[e - 1].isWhitespace()) e--
        return s until e
    }

    private val ABBREV = setOf(
        "mr", "mrs", "ms", "dr", "st", "prof", "z.b", "zb", "bzw", "usw", "ca", "vgl", "nr", "etc", "e.g", "i.e", "u.a", "d.h", "jr", "sr", "vs",
    )

    private fun isAbbreviation(text: CharSequence, dot: Int): Boolean {
        if (text[dot] != '.') return false
        var s = dot
        while (s > 0 && (text[s - 1].isLetter() || text[s - 1] == '.')) s--
        val w = text.subSequence(s, dot).toString().lowercase()
        if (w.length == 1 && w[0].isLetter() && text.getOrNull(dot + 1)?.isWhitespace() == true &&
            text.getOrNull(dot + 2)?.isUpperCase() == true && s > 0 && text[s - 1] == ' ' && text.getOrNull(s - 2)?.isUpperCase() == true
        ) return true // initials like "J. R. R."
        return w in ABBREV
    }

    fun tokens(text: String): Sequence<String> = sequence {
        var i = 0
        while (i < text.length) {
            if (isWordChar(text[i])) {
                val r = wordAt(text, i)!!
                yield(text.substring(r.first, r.last + 1))
                i = r.last + 1
            } else i++
        }
    }

    /** Lowercases nothing; strips surrounding punctuation and elision marks. */
    fun clean(word: String): String = word.trim { !it.isLetterOrDigit() }
}
