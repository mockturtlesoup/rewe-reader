package io.github.mockturtlesoup.rewereader.reader

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.Density
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import io.github.mockturtlesoup.rewereader.ReaderApp
import io.github.mockturtlesoup.rewereader.core.book.Book
import io.github.mockturtlesoup.rewereader.core.book.EpubParser
import io.github.mockturtlesoup.rewereader.core.book.TxtParser
import io.github.mockturtlesoup.rewereader.core.sync.Position
import io.github.mockturtlesoup.rewereader.core.sync.ProgressDecision
import io.github.mockturtlesoup.rewereader.core.sync.ProgressMerge
import io.github.mockturtlesoup.rewereader.core.text.Words
import io.github.mockturtlesoup.rewereader.data.Bookmark
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import kotlin.math.max
import kotlin.math.min

enum class Panel { NONE, APPEARANCE, TOC, BOOKMARKS, SEARCH }

/** A word or sentence on the current page. [box] is in content coordinates. */
data class TextHit(val segmentIndex: Int, val start: Int, val end: Int, val text: String, val box: Rect)

data class PopupState(val hit: TextHit, val sentence: Boolean, val translation: String?, val loading: Boolean)

data class JumpBack(val chapter: Int, val offset: Int, val pageLabel: String)

data class SearchHit(val chapter: Int, val offset: Int, val length: Int, val chapterTitle: String, val snippet: String)

class ReaderViewModel(application: Application, val bookId: String) : AndroidViewModel(application) {
    private val app = application as ReaderApp
    private val library = app.library
    private val translation = app.translation
    private val sync = app.sync

    var book by mutableStateOf<Book?>(null); private set
    var error by mutableStateOf<String?>(null); private set

    var chapter by mutableIntStateOf(0); private set
    var page by mutableIntStateOf(0); private set
    var current by mutableStateOf<ChapterLayout?>(null); private set

    /** Pages per chapter, filled in as the background pagination proceeds. */
    var pageCounts by mutableStateOf<List<Int?>>(emptyList()); private set
    private var pageOffsets: Array<IntArray?> = emptyArray()

    var controls by mutableStateOf(false)
    var panel by mutableStateOf(Panel.NONE)
    var popup by mutableStateOf<PopupState?>(null); private set
    var jumpBack by mutableStateOf<JumpBack?>(null); private set
    /** Another device saved a different place more recently, behind this one: ask whether to go there. */
    var syncOffer by mutableStateOf<Position?>(null); private set
    /** Incremented to ask the screen for a full e-ink refresh. */
    var refreshRequests by mutableIntStateOf(0); private set

    var searchResults by mutableStateOf<List<SearchHit>>(emptyList()); private set
    var searching by mutableStateOf(false); private set
    var searchQuery by mutableStateOf("")
    /** Found text to underline after a search jump: chapter, start, end. */
    var searchMark by mutableStateOf<Triple<Int, Int, Int>?>(null); private set

    private var spec: LayoutSpec? = null
    private var paginator: Paginator? = null
    private val cache = LinkedHashMap<Int, ChapterLayout>(4, 0.75f, true)
    private var paginationJob: Job? = null
    private var popupJob: Job? = null
    private var searchJob: Job? = null
    private val navLock = Mutex()
    private var turnsSinceRefresh = 0

    @OptIn(ExperimentalCoroutinesApi::class)
    private val layoutDispatcher = Dispatchers.Default.limitedParallelism(1)

    /** Position to restore once the first layout is ready: chapter and character offset. */
    private var pendingChapter = 0
    private var pendingOffset = 0

    val entry get() = library.get(bookId)

    init {
        val e = library.get(bookId)
        if (e == null) {
            error = "This book is no longer in the library."
        } else {
            pendingChapter = e.chapter
            pendingOffset = e.offset
            library.update(bookId) { it.copy(lastOpened = System.currentTimeMillis()) }
            viewModelScope.launch {
                try {
                    // Look up the position saved by other devices while the book is parsed; don't wait long for it.
                    val remote = async { if (sync.enabled) withTimeoutOrNull(REMOTE_WAIT_MS) { sync.remotePosition(bookId) } else null }
                    val b = withContext(Dispatchers.IO) {
                        val f = library.file(e)
                        if (e.format == "epub") EpubParser(f).parse() else TxtParser.parse(f).copy(title = e.title)
                    }
                    when (val d = ProgressMerge.decide(sync.localPosition(e), remote.await())) {
                        is ProgressDecision.TakeRemote -> { pendingChapter = d.remote.chapter; pendingOffset = d.remote.offset }
                        is ProgressDecision.Ask -> syncOffer = d.remote
                        is ProgressDecision.KeepLocal -> Unit
                    }
                    pendingChapter = pendingChapter.coerceIn(0, b.chapters.lastIndex)
                    pageCounts = List(b.chapters.size) { null }
                    pageOffsets = arrayOfNulls(b.chapters.size)
                    book = b
                    spec?.let { s -> startPagination(b, s) }
                } catch (ex: Exception) {
                    error = "Could not open this book: ${ex.message ?: ex.javaClass.simpleName}"
                }
            }
        }
    }

    val language: String?
        get() = app.settings.state.value.languageOverride ?: entry?.language ?: book?.language

    /** Called by the screen with the current text area size and style. Re-paginates on change. */
    fun setLayout(newSpec: LayoutSpec, measurer: TextMeasurer, density: Density) {
        if (newSpec == spec) return
        // Keep the reading position across re-pagination.
        current?.pages?.getOrNull(page)?.let { pendingChapter = chapter; pendingOffset = it.startOffset }
        spec = newSpec
        layoutMeasurer = measurer
        layoutDensity = density
        book?.let { startPagination(it, newSpec) }
    }

    private var layoutMeasurer: TextMeasurer? = null
    private var layoutDensity: Density? = null

    private fun startPagination(b: Book, s: LayoutSpec) {
        val measurer = layoutMeasurer ?: return
        val density = layoutDensity ?: return
        val p = Paginator(b, s, measurer, density)
        paginator = p
        paginationJob?.cancel()
        cache.clear()
        pageCounts = List(b.chapters.size) { null }
        pageOffsets = arrayOfNulls(b.chapters.size)
        paginationJob = viewModelScope.launch {
            try {
                val first = withContext(layoutDispatcher) { p.layoutChapter(pendingChapter, decodeImages = true) }
                record(first)
                cache[first.chapterIndex] = first
                chapter = first.chapterIndex
                page = first.pageForOffset(pendingOffset)
                current = first
                prefetchNeighbours()
                // Count pages of every chapter, for page numbers, the timeline and the table of contents.
                for (i in b.chapters.indices) {
                    if (pageOffsets[i] != null) continue
                    val l = withContext(layoutDispatcher) { p.layoutChapter(i, decodeImages = false) }
                    record(l)
                    yield()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Could not lay out this book: ${e.message ?: e.javaClass.simpleName}"
            }
        }
    }

    private fun record(l: ChapterLayout) {
        pageOffsets[l.chapterIndex] = IntArray(l.pages.size) { l.pages[it].startOffset }
        pageCounts = pageCounts.toMutableList().also { it[l.chapterIndex] = l.pages.size }
    }

    private suspend fun layoutFor(index: Int): ChapterLayout {
        cache[index]?.let { return it }
        val p = paginator ?: error("not laid out")
        val l = withContext(layoutDispatcher) { p.layoutChapter(index, decodeImages = true) }
        record(l)
        cache[index] = l
        while (cache.size > 3) cache.remove(cache.keys.first())
        return l
    }

    private fun prefetchNeighbours() {
        val b = book ?: return
        val c = chapter
        viewModelScope.launch {
            for (i in listOf(c + 1, c - 1)) if (i in b.chapters.indices && cache[i] == null) {
                try { layoutFor(i) } catch (e: CancellationException) { throw e } catch (_: Exception) { }
                cache[c] // touch, so the current chapter stays in the cache
            }
        }
    }

    // ---- Page numbers ----

    val totalPages: Int?
        get() = if (pageCounts.isNotEmpty() && pageCounts.all { it != null }) pageCounts.sumOf { it!! } else null

    fun globalPage(ch: Int, pg: Int): Int? {
        if (pageCounts.isEmpty() || pageCounts.take(ch).any { it == null }) return null
        return pageCounts.take(ch).sumOf { it!! } + pg
    }

    fun globalPageForOffset(ch: Int, offset: Int): Int? {
        val offs = pageOffsets.getOrNull(ch) ?: return null
        var p = 0
        for (i in offs.indices) if (offs[i] <= offset) p = i else break
        return globalPage(ch, p)
    }

    fun chapterStartPages(): List<Int> {
        val out = ArrayList<Int>()
        var sum = 0
        for (c in pageCounts) { out += sum; sum += c ?: return emptyList() }
        return out
    }

    // ---- Navigation ----

    fun next() = turn(+1)
    fun previous() = turn(-1)

    private fun turn(dir: Int) {
        if (popup != null) { closePopup(); return }
        viewModelScope.launch {
            navLock.withLock {
                val b = book ?: return@withLock
                val cur = current ?: return@withLock
                if (dir > 0) {
                    if (page + 1 < cur.pages.size) page++
                    else if (chapter + 1 < b.chapters.size) show(layoutFor(chapter + 1), 0)
                    else return@withLock
                } else {
                    if (page > 0) page--
                    else if (chapter > 0) { val l = layoutFor(chapter - 1); show(l, l.pages.lastIndex) }
                    else return@withLock
                }
                afterTurn()
            }
        }
    }

    private fun show(l: ChapterLayout, pg: Int) {
        val changed = l.chapterIndex != chapter
        current = l
        chapter = l.chapterIndex
        page = pg.coerceIn(0, max(0, l.pages.lastIndex))
        if (changed) prefetchNeighbours()
    }

    private fun afterTurn() {
        controls = false
        jumpBack = null
        searchMark = null
        savePosition()
        val s = app.settings.state.value
        if (ReaderApp.isEink(s) && s.refreshEvery > 0) {
            turnsSinceRefresh++
            if (turnsSinceRefresh >= s.refreshEvery) { turnsSinceRefresh = 0; refreshRequests++ }
        }
    }

    /** Jumps to a position and offers a way back. */
    fun goTo(ch: Int, offset: Int, remember: Boolean = true) {
        viewModelScope.launch {
            navLock.withLock {
                val cur = current
                if (remember && cur != null) {
                    val start = cur.pages.getOrNull(page)?.startOffset ?: 0
                    val gp = globalPage(chapter, page)
                    jumpBack = JumpBack(chapter, start, if (gp != null) "page ${gp + 1}" else "previous page")
                }
                val l = layoutFor(ch)
                show(l, l.pageForOffset(offset))
                controls = false
                panel = Panel.NONE
                savePosition()
            }
        }
    }

    fun goBack() {
        val jb = jumpBack ?: return
        goTo(jb.chapter, jb.offset, remember = false)
        jumpBack = null
    }

    fun goToGlobalPage(target: Int) {
        val starts = chapterStartPages()
        if (starts.isEmpty()) return
        var ch = 0
        for (i in starts.indices) if (starts[i] <= target) ch = i
        val pg = target - starts[ch]
        val off = pageOffsets[ch]?.getOrNull(pg) ?: 0
        goTo(ch, off)
    }

    fun chapterStart() {
        if (page == 0 && chapter > 0) goTo(chapter - 1, 0) else goTo(chapter, 0)
    }

    fun nextChapter() {
        val b = book ?: return
        if (chapter + 1 < b.chapters.size) goTo(chapter + 1, 0)
    }

    private fun savePosition() {
        val cur = current ?: return
        val off = cur.pages.getOrNull(page)?.startOffset ?: 0
        val total = totalPages
        val gp = globalPage(chapter, page)
        val b = book ?: return
        val progress = if (total != null && gp != null && total > 0) (gp + 1f) / total
        else (chapter + (page + 1f) / max(1, cur.pages.size)) / b.chapters.size
        val prev = library.get(bookId)
        val moved = prev == null || prev.chapter != chapter || prev.offset != off
        val now = System.currentTimeMillis()
        library.update(bookId) {
            it.copy(chapter = chapter, offset = off, progress = progress.coerceIn(0f, 1f), lastOpened = now, progressAt = if (moved) now else it.progressAt)
        }
        if (moved) sync.pushPositionSoon(bookId)
    }

    /** Go to the place offered by another device; the jump-back chip returns here. */
    fun acceptSyncOffer() {
        val p = syncOffer ?: return
        syncOffer = null
        goTo(p.chapter.coerceIn(0, (book?.chapters?.lastIndex ?: 0).coerceAtLeast(0)), p.offset)
    }

    fun dismissSyncOffer() {
        syncOffer = null
        // Make this device's place the newest, so other devices take it.
        val now = System.currentTimeMillis()
        library.update(bookId) { it.copy(progressAt = now) }
        sync.pushPositionNow(bookId)
    }

    override fun onCleared() {
        super.onCleared()
        sync.pushPositionNow(bookId)
    }

    // ---- Bookmarks ----

    fun bookmarksOnPage(bookmarks: List<Bookmark>): List<Bookmark> {
        val p = current?.pages?.getOrNull(page) ?: return emptyList()
        return bookmarks.filter { it.chapter == chapter && it.offset >= p.startOffset && it.offset < max(p.endOffset, p.startOffset + 1) }
    }

    fun toggleBookmark() {
        val e = entry ?: return
        val p = current?.pages?.getOrNull(page) ?: return
        val onPage = bookmarksOnPage(e.bookmarks)
        if (onPage.isNotEmpty()) {
            library.update(bookId) { it.copy(bookmarks = it.bookmarks - onPage.toSet()) }
        } else {
            val text = book?.chapters?.get(chapter)?.plainText ?: ""
            val label = text.substring(min(p.startOffset, text.length), min(p.startOffset + 120, text.length))
                .replace('\n', ' ').replace("​", "").replace("￼", "").trim().take(80)
            library.update(bookId) { it.copy(bookmarks = (it.bookmarks + Bookmark(chapter, p.startOffset, label, System.currentTimeMillis())).sortedWith(compareBy({ b -> b.chapter }, { b -> b.offset }))) }
        }
    }

    fun deleteBookmark(b: Bookmark) = library.update(bookId) { it.copy(bookmarks = it.bookmarks - b) }

    // ---- Hit testing and translation ----

    private fun locate(p: Offset): Triple<TextSegmentLayout, Slice, Offset>? {
        val cur = current ?: return null
        val pg = cur.pages.getOrNull(page) ?: return null
        for (s in pg.slices) {
            if (p.y < s.dstTop || p.y >= s.dstTop + s.height) continue
            val seg = cur.segments.getOrNull(s.segmentIndex) as? TextSegmentLayout ?: return null
            return Triple(seg, s, Offset(p.x, p.y - s.dstTop + s.srcTop))
        }
        return null
    }

    private fun toContent(slice: Slice, r: Rect): Rect = r.translate(0f, slice.dstTop - slice.srcTop)

    /** The word under [p] (content coordinates), or null if the point is not on a word. */
    fun wordAt(p: Offset, slop: Float): TextHit? {
        val (seg, slice, local) = locate(p) ?: return null
        val layout = seg.layout
        val text = seg.segment.text
        val off = layout.getOffsetForPosition(local)
        for (c in listOf(off, off - 1)) {
            if (c < 0 || c >= text.length || !Words.isWordChar(text[c])) continue
            val box = layout.getBoundingBox(c)
            if (!box.inflate(slop).contains(local)) continue
            val r = Words.wordAt(text, c) ?: continue
            val first = layout.getBoundingBox(r.first)
            val last = layout.getBoundingBox(r.last)
            val wordBox = if (layout.getLineForOffset(r.first) == layout.getLineForOffset(r.last)) {
                Rect(min(first.left, last.left), min(first.top, last.top), max(first.right, last.right), max(first.bottom, last.bottom))
            } else box
            return TextHit(slice.segmentIndex, r.first, r.last + 1, text.substring(r.first, r.last + 1), toContent(slice, wordBox))
        }
        return null
    }

    /** The sentence around [p], or null if the point is not on text. */
    fun sentenceAt(p: Offset, slop: Float): TextHit? {
        val (seg, slice, local) = locate(p) ?: return null
        val layout = seg.layout
        val text = seg.segment.text
        val off = layout.getOffsetForPosition(local).coerceIn(0, max(0, text.length - 1))
        val box = layout.getBoundingBox(off)
        if (!box.inflate(slop * 3).contains(local)) return null
        val r = Words.sentenceAt(text, off)
        if (r.isEmpty()) return null
        val sentence = text.substring(r.first, r.last + 1).replace("​", "").trim()
        if (sentence.isEmpty() || sentence.none { it.isLetter() }) return null
        // Box: the visible lines of the sentence on this page.
        val top = max(layout.getBoundingBox(r.first).top, slice.srcTop)
        val bottom = min(layout.getBoundingBox(r.last).bottom, slice.srcBottom)
        val rect = Rect(0f, top, layout.size.width.toFloat(), max(bottom, top + 1f))
        return TextHit(slice.segmentIndex, r.first, r.last + 1, sentence, toContent(slice, rect))
    }

    fun showWord(hit: TextHit) {
        popupJob?.cancel()
        popup = PopupState(hit, sentence = false, translation = null, loading = true)
        popupJob = viewModelScope.launch {
            val from = language ?: translation.guessLanguage(hit.text)
            val t = translation.translateWord(hit.text, from)
            if (popup?.hit == hit) popup = popup?.copy(translation = t, loading = false)
        }
    }

    fun showSentence(hit: TextHit) {
        popupJob?.cancel()
        popup = PopupState(hit, sentence = true, translation = null, loading = true)
        popupJob = viewModelScope.launch {
            val from = language ?: translation.guessLanguage(hit.text.split(' ').firstOrNull { it.length > 3 } ?: hit.text)
            val t = translation.translateSentence(hit.text, from)
            if (popup?.hit == hit) popup = popup?.copy(translation = t, loading = false)
        }
    }

    fun closePopup() {
        popupJob?.cancel()
        popup = null
    }

    // ---- Search ----

    fun search(query: String) {
        val b = book ?: return
        searchJob?.cancel()
        val q = query.trim()
        if (q.length < 2) { searchResults = emptyList(); return }
        searching = true
        searchJob = viewModelScope.launch {
            val results = withContext(Dispatchers.Default) {
                val out = ArrayList<SearchHit>()
                for ((ci, c) in b.chapters.withIndex()) {
                    val text = c.plainText
                    var i = text.indexOf(q, ignoreCase = true)
                    while (i >= 0 && out.size < 500) {
                        val s = max(0, i - 40)
                        val e = min(text.length, i + q.length + 60)
                        val snippet = (if (s > 0) "…" else "") + text.substring(s, e).replace('\n', ' ').replace("​", "").replace("￼", "") + (if (e < text.length) "…" else "")
                        out += SearchHit(ci, i, q.length, c.title, snippet)
                        i = text.indexOf(q, i + q.length, ignoreCase = true)
                    }
                    yield()
                }
                out
            }
            searchResults = results
            searching = false
        }
    }

    fun openSearchHit(h: SearchHit) {
        goTo(h.chapter, h.offset)
        searchMark = Triple(h.chapter, h.offset, h.offset + h.length)
    }

    companion object {
        private const val REMOTE_WAIT_MS = 3_000L
    }

    class Factory(private val app: Application, private val bookId: String) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = ReaderViewModel(app, bookId) as T
    }
}
