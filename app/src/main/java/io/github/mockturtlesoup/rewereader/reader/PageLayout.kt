package io.github.mockturtlesoup.rewereader.reader

import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.em
import io.github.mockturtlesoup.rewereader.core.book.Book
import io.github.mockturtlesoup.rewereader.core.book.Chapter
import io.github.mockturtlesoup.rewereader.core.book.ImageSegment
import io.github.mockturtlesoup.rewereader.core.book.InlineStyle
import io.github.mockturtlesoup.rewereader.core.book.ParaKind
import io.github.mockturtlesoup.rewereader.core.book.TextSegment
import kotlin.math.max
import kotlin.math.min

/** Everything that changes how text is laid out. A change means re-paginating. */
data class LayoutSpec(
    val widthPx: Int,
    val heightPx: Int,
    val fontSize: TextUnit,
    val lineSpacing: Float,
    val fontFamily: FontFamily,
    val language: String?,
)

sealed interface SegmentLayout {
    val segmentIndex: Int
}

class TextSegmentLayout(override val segmentIndex: Int, val segment: TextSegment, val layout: TextLayoutResult) : SegmentLayout

class ImageSegmentLayout(
    override val segmentIndex: Int,
    val segment: ImageSegment,
    val bitmap: ImageBitmap?,
    val width: Float,
    val height: Float,
) : SegmentLayout

/** A horizontal band of one segment, drawn at [dstTop] on the page. */
data class Slice(val segmentIndex: Int, val srcTop: Float, val srcBottom: Float, val dstTop: Float) {
    val height: Float get() = srcBottom - srcTop
}

data class Page(val slices: List<Slice>, val startOffset: Int, val endOffset: Int)

class ChapterLayout(val chapterIndex: Int, val segments: List<SegmentLayout>, val pages: List<Page>) {
    fun pageForOffset(offset: Int): Int {
        if (pages.isEmpty()) return 0
        var idx = 0
        for (i in pages.indices) if (pages[i].startOffset <= offset) idx = i else break
        return idx
    }
}

/** Builds styled text and paginates chapters for one [LayoutSpec]. */
class Paginator(
    private val book: Book,
    private val spec: LayoutSpec,
    private val measurer: TextMeasurer,
    private val density: Density,
) {
    private val baseStyle = TextStyle(
        fontSize = spec.fontSize,
        fontFamily = spec.fontFamily,
        lineHeight = spec.lineSpacing.em,
        lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
        hyphens = Hyphens.Auto,
        lineBreak = LineBreak.Paragraph,
        localeList = spec.language?.let { LocaleList(it) },
    )

    fun layoutChapter(index: Int, decodeImages: Boolean): ChapterLayout {
        val chapter = book.chapters[index]
        val segs = chapter.segments.mapIndexed { i, s ->
            when (s) {
                is TextSegment -> TextSegmentLayout(i, s, measure(s))
                is ImageSegment -> image(i, s, decodeImages)
            }
        }
        return ChapterLayout(index, segs, paginate(chapter, segs))
    }

    private fun measure(seg: TextSegment): TextLayoutResult =
        measurer.measure(
            text = styled(seg),
            style = baseStyle,
            constraints = Constraints(maxWidth = spec.widthPx),
            density = density,
            skipCache = true,
        )

    private fun styled(seg: TextSegment): AnnotatedString {
        val b = AnnotatedString.Builder(seg.text)
        val len = seg.text.length
        for (p in seg.paragraphs) {
            val end = min(len, p.end + 1) // include the newline that ends the paragraph
            b.addStyle(paragraphStyle(p.kind), p.start, end)
            spanFor(p.kind)?.let { b.addStyle(it, p.start, p.end) }
        }
        for (s in seg.spans) {
            if (s.end <= s.start || s.end > len) continue
            b.addStyle(spanFor(s.style), s.start, s.end)
        }
        return b.toAnnotatedString()
    }

    private fun paragraphStyle(kind: ParaKind): ParagraphStyle = when (kind) {
        ParaKind.BODY -> ParagraphStyle(textAlign = TextAlign.Justify, textIndent = TextIndent(firstLine = 1.5.em))
        ParaKind.BODY_NO_INDENT -> ParagraphStyle(textAlign = TextAlign.Justify)
        ParaKind.H1, ParaKind.H2 -> ParagraphStyle(textAlign = TextAlign.Center, lineHeight = 1.25.em, hyphens = Hyphens.None)
        ParaKind.H3, ParaKind.H4 -> ParagraphStyle(textAlign = TextAlign.Start, lineHeight = 1.25.em, hyphens = Hyphens.None)
        ParaKind.QUOTE -> ParagraphStyle(textAlign = TextAlign.Start, textIndent = TextIndent(1.5.em, 1.5.em))
        ParaKind.LIST_ITEM -> ParagraphStyle(textAlign = TextAlign.Start, textIndent = TextIndent(0.5.em, 1.5.em))
        ParaKind.PRE -> ParagraphStyle(textAlign = TextAlign.Start, hyphens = Hyphens.None)
        ParaKind.CENTER -> ParagraphStyle(textAlign = TextAlign.Center)
        ParaKind.GAP -> ParagraphStyle(lineHeight = 1.em)
    }

    private fun spanFor(kind: ParaKind): SpanStyle? = when (kind) {
        ParaKind.H1 -> SpanStyle(fontSize = 1.5.em, fontWeight = FontWeight.Bold)
        ParaKind.H2 -> SpanStyle(fontSize = 1.3.em, fontWeight = FontWeight.Bold)
        ParaKind.H3 -> SpanStyle(fontSize = 1.15.em, fontWeight = FontWeight.Bold)
        ParaKind.H4 -> SpanStyle(fontWeight = FontWeight.Bold)
        ParaKind.GAP -> SpanStyle(fontSize = 0.6.em)
        ParaKind.PRE -> SpanStyle(fontFamily = FontFamily.Monospace, fontSize = 0.85.em)
        else -> null
    }

    private fun spanFor(style: InlineStyle): SpanStyle = when (style) {
        InlineStyle.BOLD -> SpanStyle(fontWeight = FontWeight.Bold)
        InlineStyle.ITALIC -> SpanStyle(fontStyle = FontStyle.Italic)
        InlineStyle.MONO -> SpanStyle(fontFamily = FontFamily.Monospace)
        InlineStyle.SMALL -> SpanStyle(fontSize = 0.85.em)
        InlineStyle.SUPER -> SpanStyle(fontSize = 0.7.em, baselineShift = BaselineShift.Superscript)
        InlineStyle.SUB -> SpanStyle(fontSize = 0.7.em, baselineShift = BaselineShift.Subscript)
    }

    private fun image(i: Int, seg: ImageSegment, decode: Boolean): ImageSegmentLayout {
        val bytes = try { book.resources.read(seg.path) } catch (_: Exception) { null }
        if (bytes == null) return ImageSegmentLayout(i, seg, null, 0f, 0f)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return ImageSegmentLayout(i, seg, null, 0f, 0f)
        // Small images (ornaments) stay small; others fill the width. Never taller than the page.
        val natural = bounds.outWidth * density.density
        var w = min(spec.widthPx.toFloat(), max(natural, if (bounds.outWidth >= 300) spec.widthPx.toFloat() else natural))
        var h = w * bounds.outHeight / bounds.outWidth
        val maxH = spec.heightPx * 0.95f
        if (h > maxH) { w *= maxH / h; h = maxH }
        val bmp = if (decode) {
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= w) sample *= 2
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
        } else null
        return ImageSegmentLayout(i, seg, bmp, w, h)
    }

    private fun paginate(chapter: Chapter, segs: List<SegmentLayout>): List<Page> {
        val pageH = spec.heightPx.toFloat()
        val pages = ArrayList<Page>()
        var slices = ArrayList<Slice>()
        var cursor = 0f
        var pageStart = -1
        var pageEnd = 0

        fun newPage() {
            if (slices.isNotEmpty()) pages += Page(slices, max(0, pageStart), pageEnd)
            slices = ArrayList(); cursor = 0f; pageStart = -1
        }

        for (sl in segs) {
            when (sl) {
                is TextSegmentLayout -> {
                    val layout = sl.layout
                    val n = layout.lineCount
                    var line = 0
                    while (line < n) {
                        // Skip blank gap lines at the top of a page.
                        if (cursor == 0f && isGapLine(sl, line)) { line++; continue }
                        val srcTop = layout.getLineTop(line)
                        var last = line - 1
                        while (last + 1 < n && layout.getLineBottom(last + 1) - srcTop <= pageH - cursor + 0.5f) last++
                        // Keep headings with the text that follows them.
                        if (last + 1 < n) {
                            var k = last
                            while (k >= line && isHeadingOrGapLine(sl, k)) k--
                            if (k < last && (k >= line || cursor > 0f)) last = k
                        }
                        if (last < line) {
                            if (cursor == 0f) last = line else { newPage(); continue }
                        }
                        val srcBottom = layout.getLineBottom(last)
                        slices += Slice(sl.segmentIndex, srcTop, srcBottom, cursor)
                        val startOff = sl.segment.start + layout.getLineStart(line)
                        if (pageStart < 0) pageStart = startOff
                        pageEnd = sl.segment.start + layout.getLineEnd(last)
                        cursor += srcBottom - srcTop
                        line = last + 1
                        if (line < n) newPage()
                    }
                }
                is ImageSegmentLayout -> {
                    if (sl.height <= 0f) continue
                    if (cursor > 0f && sl.height > pageH - cursor) newPage()
                    slices += Slice(sl.segmentIndex, 0f, sl.height, cursor)
                    if (pageStart < 0) pageStart = sl.segment.start
                    pageEnd = sl.segment.start + 1
                    cursor += sl.height
                }
            }
        }
        newPage()
        if (pages.isEmpty()) pages += Page(emptyList(), 0, chapter.length)
        return pages
    }

    private fun isHeadingOrGapLine(sl: TextSegmentLayout, line: Int): Boolean {
        if (isGapLine(sl, line)) return true
        val start = sl.layout.getLineStart(line)
        val para = sl.segment.paragraphs.firstOrNull { start >= it.start && start <= it.end } ?: return false
        return para.kind == ParaKind.H1 || para.kind == ParaKind.H2 || para.kind == ParaKind.H3 || para.kind == ParaKind.H4
    }

    private fun isGapLine(sl: TextSegmentLayout, line: Int): Boolean {
        val s = sl.layout.getLineStart(line)
        val e = sl.layout.getLineEnd(line)
        val text = sl.segment.text
        for (i in s until min(e, text.length)) {
            val c = text[i]
            if (c != '​' && c != '\n' && !c.isWhitespace()) return false
        }
        return true
    }
}
