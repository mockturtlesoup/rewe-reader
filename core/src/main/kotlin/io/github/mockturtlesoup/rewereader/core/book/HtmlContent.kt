package io.github.mockturtlesoup.rewereader.core.book

import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode

/** Converts an XHTML document body into chapter segments. */
object HtmlContent {

    private val SKIP = setOf("head", "script", "style", "noscript", "template", "title", "nav-hidden", "rt", "rp")
    private val BLOCK = setOf(
        "p", "div", "section", "article", "aside", "header", "footer", "main", "body", "figure", "figcaption",
        "ul", "ol", "dl", "dt", "dd", "table", "thead", "tbody", "tfoot", "tr", "caption", "center", "address",
        "nav", "hgroup",
    )

    /**
     * @param resolve maps an image src (relative to the document) to a path readable from the book's resources.
     */
    fun convert(body: Element, resolve: (String) -> String?): ContentBuilder {
        val b = ContentBuilder()
        walk(body, b, resolve, pre = false)
        return b
    }

    private fun walk(node: Node, b: ContentBuilder, resolve: (String) -> String?, pre: Boolean) {
        when (node) {
            is TextNode -> b.text(node.wholeText, preserve = pre)
            is Element -> element(node, b, resolve, pre)
            else -> Unit
        }
    }

    private fun children(e: Element, b: ContentBuilder, resolve: (String) -> String?, pre: Boolean) {
        for (c in e.childNodes()) walk(c, b, resolve, pre)
    }

    private fun element(e: Element, b: ContentBuilder, resolve: (String) -> String?, pre: Boolean) {
        val tag = e.normalName().substringAfter(':')
        if (tag in SKIP) return
        if (e.attr("hidden").isNotEmpty() || e.attr("style").replace(" ", "").contains("display:none")) return
        if (e.hasAttr("epub:type") && e.attr("epub:type").contains("pagebreak")) {
            e.id().takeIf { it.isNotEmpty() }?.let { b.anchor(it) }
            return
        }
        val isHeading = tag.length == 2 && tag[0] == 'h' && tag[1] in '1'..'6'
        if (!isHeading) e.id().takeIf { it.isNotEmpty() }?.let { b.anchor(it) }
        e.attr("name").takeIf { tag == "a" && it.isNotEmpty() }?.let { b.anchor(it) }

        when (tag) {
            "h1", "h2", "h3", "h4", "h5", "h6" -> {
                b.gap()
                e.id().takeIf { it.isNotEmpty() }?.let { b.anchor(it) }
                b.beginParagraph(
                    when (tag) {
                        "h1" -> ParaKind.H1; "h2" -> ParaKind.H2; "h3" -> ParaKind.H3; else -> ParaKind.H4
                    },
                )
                children(e, b, resolve, pre)
                b.endParagraph()
                b.gap()
            }
            "p" -> {
                val kind = when {
                    isCentered(e) -> ParaKind.CENTER
                    else -> ParaKind.BODY
                }
                b.beginParagraph(kind)
                children(e, b, resolve, pre)
                b.endParagraph()
            }
            "blockquote" -> {
                b.gap()
                quoteDepth(b) { children(e, b, resolve, pre) }
                b.gap()
            }
            "li" -> {
                b.beginParagraph(ParaKind.LIST_ITEM)
                val parent = e.parent()
                if (parent != null && parent.normalName() == "ol") {
                    b.text("${e.elementSiblingIndex() + 1}. ")
                } else {
                    b.text("• ")
                }
                children(e, b, resolve, pre)
                b.endParagraph()
            }
            "pre" -> {
                b.beginParagraph(ParaKind.PRE)
                b.pushStyle(InlineStyle.MONO)
                children(e, b, resolve, pre = true)
                b.popStyle(InlineStyle.MONO)
                b.endParagraph()
            }
            "br" -> b.lineBreak()
            "hr" -> {
                b.gap()
                b.beginParagraph(ParaKind.CENTER)
                b.text("* * *")
                b.endParagraph()
                b.gap()
            }
            "img", "image" -> {
                val src = e.attr("src").ifEmpty { e.attr("xlink:href") }.ifEmpty { e.attr("href") }
                val path = if (src.isNotEmpty()) resolve(src) else null
                if (path != null) b.image(path, e.attr("alt"))
            }
            "svg" -> {
                // Only the <image> inside an svg wrapper (common for covers).
                e.getElementsByTag("image").firstOrNull()?.let { element(it, b, resolve, pre) }
            }
            "td", "th" -> {
                children(e, b, resolve, pre)
                b.text(" ")
            }
            "b", "strong" -> styled(InlineStyle.BOLD, e, b, resolve, pre)
            "i", "em", "cite", "dfn", "var" -> styled(InlineStyle.ITALIC, e, b, resolve, pre)
            "code", "tt", "kbd", "samp" -> styled(InlineStyle.MONO, e, b, resolve, pre)
            "small" -> styled(InlineStyle.SMALL, e, b, resolve, pre)
            "sup" -> styled(InlineStyle.SUPER, e, b, resolve, pre)
            "sub" -> styled(InlineStyle.SUB, e, b, resolve, pre)
            "span" -> {
                val st = e.attr("style").lowercase()
                val styles = buildList {
                    if (st.contains("italic")) add(InlineStyle.ITALIC)
                    if (st.contains("font-weight:bold") || st.contains("font-weight: bold") || st.contains("font-weight:700")) add(InlineStyle.BOLD)
                }
                styles.forEach { b.pushStyle(it) }
                children(e, b, resolve, pre)
                styles.reversed().forEach { b.popStyle(it) }
            }
            else -> {
                if (tag in BLOCK) {
                    val centered = tag == "center" || isCentered(e)
                    b.endParagraph()
                    if (tag == "figure" || tag == "table") b.gap()
                    if (centered && e.children().none { it.normalName() in BLOCK || it.normalName() == "p" }) {
                        b.beginParagraph(ParaKind.CENTER)
                        children(e, b, resolve, pre)
                        b.endParagraph()
                    } else {
                        children(e, b, resolve, pre)
                        b.endParagraph()
                    }
                    if (tag == "figure" || tag == "table") b.gap()
                } else {
                    children(e, b, resolve, pre)
                }
            }
        }
    }

    private inline fun quoteDepth(b: ContentBuilder, block: () -> Unit) {
        b.pushStyle(InlineStyle.ITALIC)
        block()
        b.endParagraph()
        b.popStyle(InlineStyle.ITALIC)
    }

    private fun styled(style: InlineStyle, e: Element, b: ContentBuilder, resolve: (String) -> String?, pre: Boolean) {
        b.pushStyle(style)
        children(e, b, resolve, pre)
        b.popStyle(style)
    }

    private fun isCentered(e: Element): Boolean {
        val st = e.attr("style").replace(" ", "").lowercase()
        if (st.contains("text-align:center")) return true
        val cls = e.className().lowercase()
        return cls.split(' ').any { it == "center" || it == "centered" || it == "centre" }
    }
}
