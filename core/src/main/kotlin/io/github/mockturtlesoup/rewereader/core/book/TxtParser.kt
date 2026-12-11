package io.github.mockturtlesoup.rewereader.core.book

import io.github.mockturtlesoup.rewereader.core.text.LanguageDetector
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/** Parses plain-text books: UTF-8 with a Windows-1252 (Latin-1) fallback, split into chapters. */
object TxtParser {

    private const val CHUNK = 20_000

    private val HEADING = Regex(
        "^(?:(?:chapter|kapitel|teil|part|book|buch|prologue?|epilog(?:ue)?|vorwort|nachwort|einleitung|introduction)\\b.{0,60}" +
            "|[IVXLC]{1,7}\\.?|\\d{1,3}\\.?|[A-ZÄÖÜ][A-ZÄÖÜ .,'!?-]{2,50})$",
        RegexOption.IGNORE_CASE,
    )
    private val CHAPTER_WORD = Regex("^(?:chapter|kapitel|teil|part|book|buch)\\b", RegexOption.IGNORE_CASE)

    fun decode(bytes: ByteArray): String {
        var start = 0
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) start = 3
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            decoder.decode(ByteBuffer.wrap(bytes, start, bytes.size - start)).toString()
        } catch (_: CharacterCodingException) {
            String(bytes, Charset.forName("windows-1252"))
        }
    }

    fun parse(file: File): Book = parse(decode(file.readBytes()), file.nameWithoutExtension)

    fun parse(raw: String, fallbackTitle: String): Book {
        val text = raw.replace("\r\n", "\n").replace('\r', '\n').replace("­", "")
        val lines = text.split('\n')
        val hasBlankLines = lines.count { it.isBlank() } > lines.size / 50
        // Paragraphs: blank-line separated, or one per line when the file has no blank lines.
        val paragraphs = ArrayList<String>()
        if (hasBlankLines) {
            val cur = StringBuilder()
            for (l in lines) {
                if (l.isBlank()) {
                    if (cur.isNotEmpty()) { paragraphs += cur.toString(); cur.setLength(0) }
                } else {
                    if (cur.isNotEmpty()) cur.append(' ')
                    cur.append(l.trim())
                }
            }
            if (cur.isNotEmpty()) paragraphs += cur.toString()
        } else {
            lines.filter { it.isNotBlank() }.mapTo(paragraphs) { it.trim() }
        }
        if (paragraphs.isEmpty()) paragraphs += ""

        // Chapter headings: short paragraphs that look like headings. Only trust the "Chapter N" kind
        // if there are several; otherwise fall back to fixed-size chunks.
        val headingIdx = paragraphs.indices.filter { i -> paragraphs[i].length <= 70 && CHAPTER_WORD.containsMatchIn(paragraphs[i]) }
        val splitAt: Set<Int> = when {
            headingIdx.size >= 2 -> headingIdx.toSet()
            else -> {
                val generic = paragraphs.indices.filter { i -> paragraphs[i].length <= 60 && HEADING.matches(paragraphs[i]) && i + 1 < paragraphs.size && paragraphs[i + 1].length > 60 }
                if (generic.size >= 3) generic.toSet() else emptySet()
            }
        }

        val chapters = ArrayList<Chapter>()
        var builder = ContentBuilder()
        var title: String? = null
        var size = 0
        fun flush() {
            val c = builder.build("")
            if (c.length > 0) chapters += c.copy(title = title ?: (if (chapters.isEmpty() && splitAt.isNotEmpty()) "Start" else "Part ${chapters.size + 1}"))
            builder = ContentBuilder(); title = null; size = 0
        }
        for ((i, p) in paragraphs.withIndex()) {
            if (i in splitAt) {
                flush()
                title = p
                builder.beginParagraph(ParaKind.H2)
                builder.text(p)
                builder.endParagraph()
                builder.gap()
                continue
            }
            if (splitAt.isEmpty() && size >= CHUNK) flush()
            builder.beginParagraph(ParaKind.BODY)
            builder.text(p)
            builder.endParagraph()
            size += p.length
        }
        flush()
        if (chapters.isEmpty()) chapters += Chapter("Part 1", listOf(TextSegment(0, " ", emptyList(), listOf(Para(0, 1, ParaKind.BODY)))))

        val sample = text.take(20_000)
        return Book(
            title = fallbackTitle,
            author = "",
            language = LanguageDetector.detect(sample),
            chapters = chapters,
            toc = chapters.mapIndexed { i, c -> TocEntry(c.title, i, 0, 0) },
            resources = ResourceSource { null },
        )
    }
}
