package io.github.mockturtlesoup.rewereader.core

import io.github.mockturtlesoup.rewereader.core.book.EpubParser
import io.github.mockturtlesoup.rewereader.core.book.ImageSegment
import io.github.mockturtlesoup.rewereader.core.book.ParaKind
import io.github.mockturtlesoup.rewereader.core.book.TextSegment
import io.github.mockturtlesoup.rewereader.core.book.TxtParser
import io.github.mockturtlesoup.rewereader.core.dict.Dictionary
import io.github.mockturtlesoup.rewereader.core.text.LanguageDetector
import io.github.mockturtlesoup.rewereader.core.text.Words
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CoreTest {

    private val deDict = Dictionary.load(
        "de",
        """
        gehen	to go	to walk	going
        Haus	house	building
        Schlüssel	key
        Essen	food	meal
        essen	to eat
        Bank	bank	bench
        """.trimIndent().reader().buffered(),
        "ging\tgehen\nHäuser\tHaus\n".reader().buffered(),
    )

    private val enDict = Dictionary.load("en", "go\tgehen\tfahren\nchild\tdas Kind\nhappy\tglücklich\n".reader().buffered(), null)

    @Test fun lookupDirectAndLemma() {
        assertEquals("to go, to walk, going", deDict.lookup("gehen")!!.display())
        assertEquals("gehen", deDict.lookup("ging,")!!.headword)
        assertEquals("house, building", deDict.lookup("Häuser")!!.display())
        assertEquals("food, meal", deDict.lookup("Essen")!!.display())
        assertEquals("to eat", deDict.lookup("essen")!!.display())
        assertEquals("house + key", deDict.lookup("Hausschlüssel")!!.display())
        assertNull(deDict.lookup("Quatschwort"))
    }

    @Test fun englishLemmas() {
        assertEquals("gehen, fahren", enDict.lookup("went")!!.display())
        assertEquals("das Kind", enDict.lookup("children")!!.display())
        assertEquals("gehen, fahren", enDict.lookup("going")!!.display())
        assertEquals("glücklich", enDict.lookup("happier")!!.display())
    }

    @Test fun words() {
        val t = "Er sagte: „Das ist mein E-Mail-Konto.“ Dann ging er. Dr. Smith kam."
        val r = Words.wordAt(t, t.indexOf("E-Mail") + 2)!!
        assertEquals("E-Mail-Konto", t.substring(r.first, r.last + 1))
        assertNull(Words.wordAt(t, 2))
        val s = Words.sentenceAt(t, t.indexOf("ging"))
        assertEquals("Dann ging er.", t.substring(s.first, s.last + 1))
        val s2 = Words.sentenceAt(t, t.indexOf("Smith"))
        assertEquals("Dr. Smith kam.", t.substring(s2.first, s2.last + 1))
    }

    @Test fun languageDetection() {
        assertEquals("de", LanguageDetector.detect("Das ist nicht der Hund, den ich mit dir gesehen habe, und er war auch nicht da."))
        assertEquals("en", LanguageDetector.detect("This is not the dog that I saw with you, and he was not there at all."))
    }

    @Test fun txtChapters() {
        val text = buildString {
            append("Preface text here.\n\n")
            for (i in 1..3) {
                append("Kapitel $i\n\n")
                repeat(3) { append("Das ist ein langer Absatz Nummer $it im Kapitel $i, der nicht als Überschrift gilt und ziemlich lang ist.\n\n") }
            }
        }
        val book = TxtParser.parse(text, "Test")
        assertEquals(4, book.chapters.size)
        assertEquals("Kapitel 2", book.chapters[2].title)
        assertEquals("de", book.language)
        val seg = book.chapters[1].segments.first() as TextSegment
        assertEquals(ParaKind.H2, seg.paragraphs.first().kind)
    }

    @Test fun txtLatin1() {
        val bytes = "Größe".toByteArray(charset("windows-1252"))
        assertEquals("Größe", TxtParser.decode(bytes))
    }

    @Test fun epub() {
        val f = File.createTempFile("test", ".epub")
        ZipOutputStream(f.outputStream()).use { z ->
            fun put(name: String, s: String) { z.putNextEntry(ZipEntry(name)); z.write(s.toByteArray()); z.closeEntry() }
            put("mimetype", "application/epub+zip")
            put("META-INF/container.xml", """<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""")
            put("OEBPS/content.opf", """<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Der Test</dc:title><dc:creator>K</dc:creator><dc:language>de-DE</dc:language></metadata>
                <manifest><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/><item id="c1" href="text/c1.xhtml" media-type="application/xhtml+xml"/><item id="c2" href="text/c2.xhtml" media-type="application/xhtml+xml"/><item id="img" href="images/cover.jpg" media-type="image/jpeg" properties="cover-image"/></manifest>
                <spine><itemref idref="c1"/><itemref idref="c2"/></spine></package>""")
            put("OEBPS/nav.xhtml", """<html xmlns:epub="http://www.idpf.org/2007/ops"><body><nav epub:type="toc"><ol><li><a href="text/c1.xhtml">Eins</a></li><li><a href="text/c2.xhtml#s2">Zwei</a></li></ol></nav></body></html>""")
            put("OEBPS/text/c1.xhtml", """<html><body><h1>Kapitel Eins</h1><p>Erster <i>kursiver</i> Absatz.</p><p>Zweiter<br/>Absatz.</p><img src="../images/cover.jpg" alt="Bild"/><p>Danach.</p></body></html>""")
            put("OEBPS/text/c2.xhtml", """<html><body><p>Vorne.</p><h2 id="s2">Teil</h2><p>Text.</p></body></html>""")
            put("OEBPS/images/cover.jpg", "jpg")
        }
        val book = EpubParser(f).parse()
        assertEquals("Der Test", book.title)
        assertEquals("de", book.language)
        assertEquals(2, book.chapters.size)
        assertEquals("Eins", book.chapters[0].title)
        assertEquals("OEBPS/images/cover.jpg", book.coverPath)
        val c1 = book.chapters[0]
        assertTrue(c1.segments.any { it is ImageSegment && it.path == "OEBPS/images/cover.jpg" })
        val t = c1.segments.first() as TextSegment
        assertTrue(t.text.contains("Erster kursiver Absatz."), t.text)
        assertTrue(t.spans.any { t.text.substring(it.start, it.end) == "kursiver" })
        val toc2 = book.toc[1]
        assertEquals(1, toc2.chapterIndex)
        val c2text = book.chapters[1].plainText
        assertEquals("Teil", c2text.substring(toc2.offset, toc2.offset + 4))
        assertNotNull(book.resources.read("OEBPS/images/cover.jpg"))
        // Offsets: plain text length matches chapter length.
        assertEquals(c1.length, c1.plainText.length)
    }
}
