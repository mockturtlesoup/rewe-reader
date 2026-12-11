package io.github.mockturtlesoup.rewereader.core.book

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.io.File
import java.net.URLDecoder
import java.util.zip.ZipFile

class BookFormatException(message: String) : Exception(message)

/** Metadata that can be read cheaply, without parsing chapters. */
data class BookMeta(val title: String, val author: String, val language: String?, val coverPath: String?)

/** Parses reflowable EPUB 2 and 3 files. */
class EpubParser(private val file: File) {

    private class Item(val id: String, val path: String, val mediaType: String, val properties: String)

    private class Package(
        val opfPath: String,
        val meta: BookMeta,
        val items: Map<String, Item>,
        val spine: List<Item>,
        val navItem: Item?,
        val ncxItem: Item?,
    )

    private fun readText(zip: ZipFile, path: String): String? {
        val entry = zip.getEntry(path) ?: zip.entries().asSequence().firstOrNull { it.name.equals(path, ignoreCase = true) }
        ?: return null
        return zip.getInputStream(entry).use { it.readBytes() }.toString(Charsets.UTF_8)
    }

    private fun readPackage(zip: ZipFile): Package {
        val container = readText(zip, "META-INF/container.xml") ?: throw BookFormatException("Not an EPUB: no container.xml")
        val opfPath = Jsoup.parse(container, "", Parser.xmlParser()).selectFirst("rootfile")?.attr("full-path")
            ?.takeIf { it.isNotEmpty() } ?: throw BookFormatException("No package document")
        val opfText = readText(zip, opfPath) ?: throw BookFormatException("Missing $opfPath")
        val opf = Jsoup.parse(opfText, "", Parser.xmlParser())
        val base = opfPath.substringBeforeLast('/', "")

        fun meta(name: String): String? = opf.getElementsByTag("dc:$name").firstOrNull()?.text()?.trim()?.ifEmpty { null }
            ?: opf.getElementsByTag(name).firstOrNull { it.parent()?.normalName()?.endsWith("metadata") == true }?.text()?.trim()?.ifEmpty { null }

        val items = LinkedHashMap<String, Item>()
        for (e in opf.select("manifest > item")) {
            val href = e.attr("href")
            if (href.isEmpty()) continue
            items[e.attr("id")] = Item(e.attr("id"), resolvePath(base, href), e.attr("media-type"), e.attr("properties"))
        }
        val spine = opf.select("spine > itemref").mapNotNull { items[it.attr("idref")] }
        if (spine.isEmpty()) throw BookFormatException("EPUB has no chapters")
        val nav = items.values.firstOrNull { it.properties.split(' ').contains("nav") }
        val ncxId = opf.selectFirst("spine")?.attr("toc")
        val ncx = ncxId?.let { items[it] } ?: items.values.firstOrNull { it.mediaType == "application/x-dtbncx+xml" }

        val coverId = opf.select("meta[name=cover]").firstOrNull()?.attr("content")
        val cover = items.values.firstOrNull { it.properties.split(' ').contains("cover-image") }
            ?: coverId?.let { items[it] }?.takeIf { it.mediaType.startsWith("image/") }
            ?: items.values.firstOrNull { it.mediaType.startsWith("image/") && (it.id.contains("cover", true) || it.path.contains("cover", true)) }

        val language = meta("language")?.lowercase()?.substringBefore('-')?.substringBefore('_')?.take(2)
        return Package(
            opfPath,
            BookMeta(
                title = meta("title") ?: file.nameWithoutExtension,
                author = opf.getElementsByTag("dc:creator").joinToString(", ") { it.text().trim() }.ifEmpty { meta("creator") ?: "" },
                language = language,
                coverPath = cover?.path,
            ),
            items, spine, nav, ncx,
        )
    }

    fun readMeta(): BookMeta = ZipFile(file).use { readPackage(it).meta }

    fun readResource(path: String): ByteArray? = ZipFile(file).use { zip ->
        val entry = zip.getEntry(path) ?: return null
        zip.getInputStream(entry).use { it.readBytes() }
    }

    fun parse(): Book {
        val zip = ZipFile(file)
        try {
            val pkg = readPackage(zip)
            val chapterIndexByPath = HashMap<String, Int>()
            val chapters = ArrayList<Chapter>()
            for (item in pkg.spine) {
                if (!item.mediaType.contains("html") && !item.mediaType.contains("xml")) continue
                val text = readText(zip, item.path) ?: continue
                val doc = Jsoup.parse(text, "", Parser.htmlParser())
                val dir = item.path.substringBeforeLast('/', "")
                val builder = HtmlContent.convert(doc.body()) { src -> if (src.startsWith("data:")) null else resolvePath(dir, src) }
                val chapter = builder.build("")
                if (chapter.length == 0) {
                    // Keep an index for links into this file, pointing at the next chapter.
                    chapterIndexByPath[item.path] = chapters.size
                    continue
                }
                chapterIndexByPath[item.path] = chapters.size
                chapters += chapter.copy(title = builder.firstHeading()?.take(120) ?: doc.title().trim())
            }
            if (chapters.isEmpty()) throw BookFormatException("EPUB has no readable text")
            for (k in chapterIndexByPath.keys.toList()) chapterIndexByPath[k] = chapterIndexByPath[k]!!.coerceAtMost(chapters.lastIndex)

            val toc = readToc(zip, pkg, chapterIndexByPath, chapters)
            // Prefer TOC titles for chapters.
            val titled = chapters.mapIndexed { i, c ->
                val t = toc.firstOrNull { it.chapterIndex == i }?.title
                if (t != null && t.isNotBlank()) c.copy(title = t) else c.copy(title = c.title.ifBlank { "Chapter ${i + 1}" })
            }
            val path = file
            return Book(
                title = pkg.meta.title,
                author = pkg.meta.author,
                language = pkg.meta.language,
                chapters = titled,
                toc = toc.ifEmpty { titled.mapIndexed { i, c -> TocEntry(c.title, i, 0, 0) } },
                resources = ResourceSource { p -> ZipFile(path).use { z -> z.getEntry(p)?.let { e -> z.getInputStream(e).use { it.readBytes() } } } },
                coverPath = pkg.meta.coverPath,
            )
        } finally {
            zip.close()
        }
    }

    private fun readToc(zip: ZipFile, pkg: Package, index: Map<String, Int>, chapters: List<Chapter>): List<TocEntry> {
        val out = ArrayList<TocEntry>()
        fun add(title: String, href: String, baseDir: String, depth: Int) {
            if (title.isBlank() || href.isBlank()) return
            val path = resolvePath(baseDir, href.substringBefore('#'))
            val ci = index[path] ?: return
            val frag = href.substringAfter('#', "")
            val offset = if (frag.isNotEmpty()) chapters[ci].anchors[frag] ?: 0 else 0
            out += TocEntry(title.trim().replace(Regex("\\s+"), " "), ci, offset, depth)
        }
        pkg.navItem?.let { nav ->
            val text = readText(zip, nav.path) ?: return@let
            val doc: Document = Jsoup.parse(text, "", Parser.htmlParser())
            val tocNav = doc.select("nav").firstOrNull { it.attr("epub:type").contains("toc") } ?: doc.selectFirst("nav")
            val dir = nav.path.substringBeforeLast('/', "")
            fun walk(ol: Element, depth: Int) {
                for (li in ol.children().filter { it.normalName() == "li" }) {
                    val a = li.children().firstOrNull { it.normalName() == "a" || it.normalName() == "span" }
                    if (a != null && a.normalName() == "a") add(a.text(), a.attr("href"), dir, depth)
                    li.children().filter { it.normalName() == "ol" || it.normalName() == "ul" }.forEach { walk(it, depth + 1) }
                }
            }
            tocNav?.children()?.filter { it.normalName() == "ol" || it.normalName() == "ul" }?.forEach { walk(it, 0) }
        }
        if (out.isEmpty()) pkg.ncxItem?.let { ncx ->
            val text = readText(zip, ncx.path) ?: return@let
            val doc = Jsoup.parse(text, "", Parser.xmlParser())
            val dir = ncx.path.substringBeforeLast('/', "")
            fun walk(parent: Element, depth: Int) {
                for (np in parent.children().filter { it.normalName() == "navpoint" || it.tagName() == "navPoint" }) {
                    val label = np.children().firstOrNull { it.tagName().equals("navLabel", true) }?.text() ?: ""
                    val src = np.children().firstOrNull { it.tagName().equals("content", true) }?.attr("src") ?: ""
                    add(label, src, dir, depth)
                    walk(np, depth + 1)
                }
            }
            doc.getElementsByTag("navMap").firstOrNull()?.let { walk(it, 0) }
        }
        return out
    }

    companion object {
        fun resolvePath(baseDir: String, href: String): String {
            val decoded = try { URLDecoder.decode(href.replace("+", "%2B"), "UTF-8") } catch (_: Exception) { href }
            val parts = ArrayList<String>()
            if (!decoded.startsWith("/") && baseDir.isNotEmpty()) parts.addAll(baseDir.split('/'))
            for (p in decoded.split('/')) {
                when (p) {
                    "", "." -> Unit
                    ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex)
                    else -> parts += p
                }
            }
            return parts.joinToString("/")
        }
    }
}
