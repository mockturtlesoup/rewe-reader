package io.github.mockturtlesoup.rewereader.core.book

/**
 * Accumulates text, inline styles and paragraphs into the segments of one chapter.
 * Paragraphs are separated by '\n'. Images split the text into separate segments.
 */
class ContentBuilder {
    private val segments = mutableListOf<Segment>()
    private val anchors = mutableMapOf<String, Int>()

    private var sb = StringBuilder()
    private var spans = mutableListOf<StyleSpan>()
    private var paras = mutableListOf<Para>()
    private var segmentStart = 0

    private var paraStart = -1
    private var paraKind = ParaKind.BODY
    private var pendingSpace = false
    private val openStyles = ArrayDeque<Pair<InlineStyle, Int>>()

    /** Kind of the previous finished paragraph, to decide on indent. */
    private var lastKind: ParaKind? = null

    val currentOffset: Int get() = segmentStart + sb.length + (if (pendingSpace && paraStart >= 0) 1 else 0)

    fun anchor(id: String) {
        if (id.isNotEmpty() && id !in anchors) anchors[id] = segmentStart + sb.length + (if (paraStart < 0 && sb.isNotEmpty()) 1 else 0)
    }

    fun beginParagraph(kind: ParaKind) {
        endParagraph()
        paraKind = kind
    }

    /** Appends text. Whitespace is collapsed unless [preserve] is true. */
    fun text(raw: String, preserve: Boolean = false) {
        val t = raw.replace("­", "")
        if (preserve) {
            for (line in t.split('\n').withIndex()) {
                if (line.index > 0) lineBreak()
                if (line.value.isNotEmpty()) {
                    ensureParagraph()
                    sb.append(line.value)
                }
            }
            return
        }
        for (ch in t) {
            if (ch.isWhitespace() && ch != ' ') {
                if (paraStart >= 0 && sb.length > paraStart) pendingSpace = true
            } else {
                ensureParagraph()
                if (pendingSpace) {
                    sb.append(' ')
                    pendingSpace = false
                }
                sb.append(ch)
            }
        }
    }

    private fun ensureParagraph() {
        if (paraStart >= 0) return
        if (sb.isNotEmpty()) sb.append('\n')
        // Restart open inline styles at the new paragraph.
        val restarted = openStyles.map { it.first to sb.length }
        openStyles.clear(); openStyles.addAll(restarted)
        paraStart = sb.length
        pendingSpace = false
    }

    /** Forced line break (<br>): ends the paragraph; the next one continues without indent. */
    fun lineBreak() {
        val kind = paraKind
        if (paraStart < 0) {
            // Empty line: keep a little vertical space.
            return
        }
        endParagraph()
        paraKind = when (kind) {
            ParaKind.BODY -> ParaKind.BODY_NO_INDENT
            else -> kind
        }
    }

    fun endParagraph() {
        pendingSpace = false
        if (paraStart < 0) return
        while (sb.length > paraStart && sb[sb.length - 1] == ' ') sb.setLength(sb.length - 1)
        if (sb.length == paraStart) {
            // Nothing but spaces: drop the paragraph.
            if (paraStart > 0) sb.setLength(paraStart - 1)
            paraStart = -1
            paraKind = ParaKind.BODY
            spans.removeAll { it.end > sb.length }
            return
        }
        // Close open styles at paragraph end, they restart in the next paragraph.
        for ((style, start) in openStyles) if (sb.length > start) spans += StyleSpan(start, sb.length, style)
        val restarted = openStyles.map { it.first to -1 }
        openStyles.clear(); openStyles.addAll(restarted)
        var kind = paraKind
        if (kind == ParaKind.BODY && (lastKind == null || lastKind!!.isBreak())) kind = ParaKind.BODY_NO_INDENT
        paras += Para(paraStart, sb.length, kind)
        lastKind = kind
        paraStart = -1
        paraKind = ParaKind.BODY
    }

    fun gap() {
        endParagraph()
        if (lastKind == ParaKind.GAP) return
        if (sb.isEmpty() && segments.isEmpty()) return
        if (sb.isNotEmpty()) sb.append('\n')
        paras += Para(sb.length, sb.length + 1, ParaKind.GAP)
        sb.append('​')
        lastKind = ParaKind.GAP
    }

    fun pushStyle(style: InlineStyle) {
        if (pendingSpace && paraStart >= 0) {
            sb.append(' ')
            pendingSpace = false
        }
        openStyles.addLast(style to if (paraStart >= 0) sb.length else -1)
    }

    fun popStyle(style: InlineStyle) {
        val idx = openStyles.indexOfLast { it.first == style }
        if (idx < 0) return
        val (_, start) = openStyles.removeAt(idx)
        val s = if (start < 0) (if (paraStart >= 0) paraStart else return) else start
        if (sb.length > s) spans += StyleSpan(s, sb.length, style)
    }

    fun image(path: String, alt: String) {
        endParagraph()
        flushText()
        segments += ImageSegment(segmentStart, path, alt)
        segmentStart += 1
        lastKind = ParaKind.GAP
    }

    private fun flushText() {
        // Trim a trailing gap.
        if (paras.isNotEmpty() && paras.last().kind == ParaKind.GAP && paras.last().end == sb.length) {
            val g = paras.removeAt(paras.lastIndex)
            sb.setLength(maxOf(0, g.start - 1))
        }
        if (sb.isNotEmpty()) {
            val text = sb.toString()
            segments += TextSegment(segmentStart, text, spans.filter { it.end <= text.length }.toList(), paras.toList())
            segmentStart += text.length
        }
        sb = StringBuilder(); spans = mutableListOf(); paras = mutableListOf()
    }

    fun build(title: String): Chapter {
        endParagraph()
        flushText()
        return Chapter(title, segments.toList(), anchors.toMap())
    }

    /** Text of the first heading, used as a fallback chapter title. */
    fun firstHeading(): String? {
        for (s in segments) if (s is TextSegment) {
            val p = s.paragraphs.firstOrNull { it.kind in HEADINGS } ?: continue
            return s.text.substring(p.start, p.end)
        }
        val p = paras.firstOrNull { it.kind in HEADINGS } ?: return null
        return sb.substring(p.start, p.end)
    }

    private fun ParaKind.isBreak() = this == ParaKind.GAP || this in HEADINGS || this == ParaKind.CENTER

    companion object {
        val HEADINGS = setOf(ParaKind.H1, ParaKind.H2, ParaKind.H3, ParaKind.H4)
    }
}
