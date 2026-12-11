package io.github.mockturtlesoup.rewereader.core.book

/** Inline style applied to a range of a [TextSegment]. Offsets are relative to the segment. */
data class StyleSpan(val start: Int, val end: Int, val style: InlineStyle)

enum class InlineStyle { BOLD, ITALIC, MONO, SMALL, SUPER, SUB }

enum class ParaKind {
    /** Ordinary body paragraph: first line indented. */
    BODY,
    /** Body paragraph that follows a heading, gap or line break: no indent. */
    BODY_NO_INDENT,
    H1, H2, H3, H4,
    QUOTE,
    LIST_ITEM,
    PRE,
    CENTER,
    /** Vertical space: a single zero-width character drawn at a small size. */
    GAP,
}

/** A paragraph inside a [TextSegment]: [start, end) relative to the segment, excluding the trailing newline. */
data class Para(val start: Int, val end: Int, val kind: ParaKind)

sealed interface Segment {
    /** Offset of the segment's first character in the chapter's text. */
    val start: Int
    val length: Int
}

data class TextSegment(
    override val start: Int,
    val text: String,
    val spans: List<StyleSpan>,
    val paragraphs: List<Para>,
) : Segment {
    override val length: Int get() = text.length
}

data class ImageSegment(override val start: Int, val path: String, val alt: String) : Segment {
    override val length: Int get() = 1
}

/**
 * One spine item (EPUB) or text chunk (TXT). Positions in a book are (chapter index, character offset),
 * where the offset counts characters of all text segments, and 1 for each image.
 */
data class Chapter(
    val title: String,
    val segments: List<Segment>,
    /** Element id to chapter offset, for table-of-contents links. */
    val anchors: Map<String, Int> = emptyMap(),
) {
    val length: Int get() = segments.lastOrNull()?.let { it.start + it.length } ?: 0

    /** The chapter's plain text, with U+FFFC for images. Offsets match chapter offsets. */
    val plainText: String by lazy {
        buildString {
            for (s in segments) when (s) {
                is TextSegment -> append(s.text)
                is ImageSegment -> append('￼')
            }
        }
    }
}

data class TocEntry(val title: String, val chapterIndex: Int, val offset: Int, val depth: Int)

/** Reads images and other files that belong to a book. */
fun interface ResourceSource {
    fun read(path: String): ByteArray?
}

data class Book(
    val title: String,
    val author: String,
    /** ISO 639-1 code from metadata or detection, e.g. "de" or "en"; null when unknown. */
    val language: String?,
    val chapters: List<Chapter>,
    val toc: List<TocEntry>,
    val resources: ResourceSource,
    val coverPath: String? = null,
) {
    val totalLength: Long get() = chapters.sumOf { it.length.toLong() }
}
