package io.github.mockturtlesoup.rewereader.core.dict

import java.io.BufferedReader
import java.text.Normalizer

/**
 * A bundled word dictionary for one direction (German→English or English→German).
 *
 * File format (UTF-8, tab-separated), one entry per line:
 *   headword \t translation1 \t translation2 \t translation3
 * Translations are already ranked best-first by tools/build_dictionary.py.
 *
 * Lemma file (German only): form \t lemma [\t lemma2 ...]
 */
class Dictionary private constructor(
    val sourceLang: String,
    private val entries: Map<String, List<Entry>>,
    private val lemmas: Map<String, List<String>>,
) {
    data class Entry(val headword: String, val translations: List<String>)

    /** Result of a lookup. [parts] is set when a German compound was split. */
    data class Result(val headword: String, val translations: List<String>, val parts: List<Result> = emptyList()) {
        /** The text shown in the popup: the translations only. */
        fun display(max: Int = 3): String =
            if (parts.isNotEmpty()) parts.joinToString(" + ") { it.translations.first() }
            else translations.take(max).joinToString(", ")
    }

    val size: Int get() = entries.size

    fun lookup(rawWord: String): Result? {
        val word = normalize(rawWord)
        if (word.isEmpty()) return null
        direct(word)?.let { return it }
        // Hyphenated words: try the last part, then the whole without hyphens.
        if (word.contains('-')) {
            direct(word.replace("-", ""))?.let { return it }
            direct(word.substringAfterLast('-'))?.let { return it }
        }
        if (sourceLang == "de") splitCompound(word)?.let { return it }
        return null
    }

    private fun direct(word: String): Result? {
        find(word)?.let { return it }
        for (lemma in lemmaCandidates(word)) find(lemma)?.let { return it }
        return null
    }

    private fun find(word: String): Result? {
        val list = entries[word.lowercase()] ?: return null
        // Prefer an entry whose case matches exactly (German: "Essen" noun vs "essen" verb), then a
        // lowercase entry for a capitalised word at sentence start.
        val e = list.firstOrNull { it.headword == word }
            ?: list.firstOrNull { it.headword == word.lowercase() }
            ?: list.first()
        return Result(e.headword, e.translations)
    }

    private fun lemmaCandidates(word: String): List<String> {
        val out = LinkedHashSet<String>()
        lemmas[word]?.let(out::addAll)
        lemmas[word.lowercase()]?.let(out::addAll)
        val cap = word.lowercase().replaceFirstChar { it.uppercaseChar() }
        lemmas[cap]?.let(out::addAll)
        if (sourceLang == "en") out.addAll(EnglishLemmatizer.candidates(word.lowercase()))
        if (sourceLang == "de") out.addAll(germanSuffixCandidates(word))
        out.remove(word)
        return out.toList()
    }

    /** Simple fallbacks for German inflections the lemma table misses. */
    private fun germanSuffixCandidates(word: String): List<String> {
        val w = word.lowercase()
        val out = ArrayList<String>()
        for (suf in listOf("en", "er", "es", "em", "e", "n", "s", "st", "t", "et", "te", "ten", "test", "tet")) {
            if (w.length > suf.length + 2 && w.endsWith(suf)) {
                val stem = w.dropLast(suf.length)
                out += stem
                out += stem + "en"
                out += stem + "n"
            }
        }
        // Capitalised variants for nouns.
        if (word.first().isUpperCase()) return out.map { it.replaceFirstChar { c -> c.uppercaseChar() } } + out
        return out
    }

    private fun splitCompound(word: String): Result? {
        if (word.length < 7) return null
        val lower = word.lowercase()
        for (i in 3..lower.length - 4) {
            val tailRaw = lower.substring(i)
            val tail = direct(tailRaw.replaceFirstChar { it.uppercaseChar() }) ?: direct(tailRaw) ?: continue
            val headRaw = lower.substring(0, i)
            val head = headCandidates(headRaw).firstNotNullOfOrNull { h -> direct(h.replaceFirstChar { it.uppercaseChar() }) ?: direct(h) }
                ?: continue
            return Result(word, listOf(head.translations.first() + " " + tail.translations.first()), listOf(head, tail))
        }
        return null
    }

    private fun headCandidates(head: String): List<String> = buildList {
        add(head)
        if (head.endsWith("s") && head.length > 3) add(head.dropLast(1))
        if (head.endsWith("es") && head.length > 4) add(head.dropLast(2))
        if (head.endsWith("n") && head.length > 3) add(head.dropLast(1))
        if (head.endsWith("en") && head.length > 4) add(head.dropLast(2))
        if (head.endsWith("er") && head.length > 4) add(head.dropLast(2))
        add(head + "e")
        add(head + "en")
    }

    companion object {
        fun normalize(raw: String): String {
            val n = Normalizer.normalize(raw, Normalizer.Form.NFC).replace('’', '\'').replace('‐', '-')
            var s = n.trim { !it.isLetterOrDigit() }
            if (s.endsWith("'s")) s = s.dropLast(2)
            return s
        }

        fun load(sourceLang: String, dict: BufferedReader, lemma: BufferedReader?): Dictionary {
            val entries = HashMap<String, MutableList<Entry>>(60_000)
            dict.forEachLine { line ->
                if (line.isEmpty() || line.startsWith("#")) return@forEachLine
                val parts = line.split('\t')
                if (parts.size < 2) return@forEachLine
                val head = parts[0]
                entries.getOrPut(head.lowercase()) { ArrayList(1) } += Entry(head, parts.subList(1, parts.size).filter { it.isNotEmpty() })
            }
            val lemmas = HashMap<String, List<String>>(40_000)
            lemma?.forEachLine { line ->
                val parts = line.split('\t')
                if (parts.size >= 2) lemmas[parts[0]] = parts.subList(1, parts.size)
            }
            return Dictionary(sourceLang, entries, lemmas)
        }
    }
}
