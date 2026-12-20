package io.github.mockturtlesoup.rewereader.reader

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.mockturtlesoup.rewereader.R
import io.github.mockturtlesoup.rewereader.ReaderApp
import io.github.mockturtlesoup.rewereader.data.FontChoice
import io.github.mockturtlesoup.rewereader.ui.AppIcons
import io.github.mockturtlesoup.rewereader.ui.PageColors
import io.github.mockturtlesoup.rewereader.ui.pageColors
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Handles a page key. Returns true if the key was used. */
typealias KeyHandler = (keyCode: Int, down: Boolean) -> Boolean

private val DYSLEXIC = FontFamily(Font(R.font.opendyslexic))

@Composable
fun ReaderScreen(bookId: String, onClose: () -> Unit, setKeyHandler: (KeyHandler?) -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as ReaderApp

    // A view model store tied to this screen, so a closed book frees its memory.
    val store = remember(bookId) { ViewModelStore() }
    DisposableEffect(store) { onDispose { store.clear() } }
    val owner = remember(store) { object : ViewModelStoreOwner { override val viewModelStore = store } }
    val vm: ReaderViewModel = viewModel(viewModelStoreOwner = owner, key = bookId, factory = ReaderViewModel.Factory(app, bookId))

    val settings by app.settings.state.collectAsState()
    val books by app.library.books.collectAsState()
    val entry = books.firstOrNull { it.id == bookId }
    val eink = ReaderApp.isEink(settings)
    val colors = pageColors(settings.lighting, eink)

    // Full-screen reading: hide the system bars while the reader is open.
    val view = LocalView.current
    DisposableEffect(Unit) {
        val window = (view.context as? Activity)?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose { controller?.show(WindowInsetsCompat.Type.systemBars()) }
    }

    // Hardware page-turn buttons (Boox) and volume keys (phone).
    val swap by rememberUpdatedState(settings.swapButtons)
    DisposableEffect(vm) {
        setKeyHandler { code, down ->
            if (vm.panel != Panel.NONE) return@setKeyHandler false
            val dir = when (code) {
                android.view.KeyEvent.KEYCODE_PAGE_DOWN, android.view.KeyEvent.KEYCODE_VOLUME_DOWN,
                android.view.KeyEvent.KEYCODE_DPAD_RIGHT, android.view.KeyEvent.KEYCODE_DPAD_DOWN -> 1
                android.view.KeyEvent.KEYCODE_PAGE_UP, android.view.KeyEvent.KEYCODE_VOLUME_UP,
                android.view.KeyEvent.KEYCODE_DPAD_LEFT, android.view.KeyEvent.KEYCODE_DPAD_UP -> -1
                else -> 0
            }
            if (dir == 0) return@setKeyHandler false
            if (down) { if ((dir > 0) != swap) vm.next() else vm.previous() }
            true
        }
        onDispose { setKeyHandler(null) }
    }

    BackHandler {
        when {
            vm.popup != null -> vm.closePopup()
            vm.panel != Panel.NONE -> { vm.panel = Panel.NONE }
            vm.controls -> vm.controls = false
            else -> onClose()
        }
    }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(colors.background)
            .windowInsetsPadding(WindowInsets.displayCutout),
    ) {
        val density = LocalDensity.current
        val marginH = listOf(14.dp, 26.dp, 42.dp)[settings.margins.coerceIn(0, 2)]
        val marginTop = 34.dp
        val marginBottom = 34.dp
        val contentW = maxWidth - marginH * 2
        val contentH = maxHeight - marginTop - marginBottom
        val padL = with(density) { marginH.toPx() }
        val padT = with(density) { marginTop.toPx() }
        val measurer = rememberTextMeasurer(cacheSize = 0)
        val baseSize = if (eink) 19f else 18f
        val family = when (settings.font) {
            FontChoice.BOOK, FontChoice.SERIF -> FontFamily.Serif
            FontChoice.SANS -> FontFamily.SansSerif
            FontChoice.DYSLEXIC -> DYSLEXIC
        }
        val book = vm.book
        val spec = LayoutSpec(
            widthPx = with(density) { contentW.roundToPx() },
            heightPx = with(density) { contentH.roundToPx() },
            fontSize = (baseSize * settings.textScale).sp,
            lineSpacing = settings.lineSpacing,
            fontFamily = family,
            language = settings.languageOverride ?: entry?.language ?: book?.language,
        )
        LaunchedEffect(spec, book) { vm.setLayout(spec, measurer, density) }

        val slop = with(density) { 6.dp.toPx() }
        val swipeThreshold = with(density) { 48.dp.toPx() }
        val widthPx = with(density) { maxWidth.toPx() }
        val heightPx = with(density) { maxHeight.toPx() }

        // The page.
        Canvas(
            Modifier
                .offset(marginH, marginTop)
                .size(contentW, contentH),
        ) {
            drawPage(vm, colors)
        }

        // Taps, long-presses and optional swipes over the whole screen.
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(vm, padL, padT, widthPx, heightPx) {
                    detectTapGestures(
                        onTap = { pos ->
                            if (vm.popup != null) { vm.closePopup(); return@detectTapGestures }
                            if (vm.panel != Panel.NONE) return@detectTapGestures
                            val hit = vm.wordAt(Offset(pos.x - padL, pos.y - padT), slop)
                            when {
                                hit != null -> vm.showWord(hit)
                                pos.y < heightPx * 0.1f -> vm.toggleBookmark()
                                pos.x < widthPx / 3f -> vm.previous()
                                pos.x > widthPx * 2f / 3f -> vm.next()
                                else -> vm.controls = !vm.controls
                            }
                        },
                        onLongPress = { pos ->
                            if (vm.popup != null) { vm.closePopup(); return@detectTapGestures }
                            vm.sentenceAt(Offset(pos.x - padL, pos.y - padT), slop)?.let { vm.showSentence(it) }
                        },
                    )
                }
                .pointerInput(vm, settings.swipeToTurn) {
                    if (!settings.swipeToTurn) return@pointerInput
                    var total = 0f
                    detectHorizontalDragGestures(
                        onDragStart = { total = 0f },
                        onDragEnd = {
                            if (abs(total) > swipeThreshold && vm.popup == null) {
                                if (total < 0) vm.next() else vm.previous()
                            }
                        },
                        onHorizontalDrag = { change, dx -> total += dx; change.consume() },
                    )
                },
        )

        // Bookmark ribbon.
        if (entry != null && vm.bookmarksOnPage(entry.bookmarks).isNotEmpty()) {
            Icon(
                AppIcons.Bookmark, contentDescription = "Bookmarked",
                tint = colors.text,
                modifier = Modifier.align(Alignment.TopEnd).padding(end = marginH).size(22.dp, 30.dp),
            )
        }

        // Status line.
        Footer(vm, colors, Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = marginH).height(marginBottom))

        if (book == null || vm.current == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                val err = vm.error
                if (err != null) Text(err, color = colors.text, modifier = Modifier.padding(32.dp), textAlign = TextAlign.Center)
                else if (eink) Text("Opening…", color = colors.text) else CircularProgressIndicator()
            }
        }

        vm.jumpBack?.let { jb ->
            if (!vm.controls) {
                OutlinedButton(
                    onClick = { vm.goBack() },
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = marginBottom + 4.dp),
                ) { Text("Back to ${jb.pageLabel}") }
            }
        }

        if (vm.controls && vm.panel == Panel.NONE) {
            Controls(vm, colors, onClose)
        }

        vm.syncOffer?.let { p ->
            if (vm.current != null) {
                val ago = android.text.format.DateUtils.getRelativeTimeSpanString(p.savedAt).toString().lowercase()
                val where = p.device.ifBlank { "another device" }
                AlertDialog(
                    onDismissRequest = { vm.dismissSyncOffer() },
                    title = { Text("Go to your other place?") },
                    text = { Text("On $where you were at ${(p.fraction * 100).roundToInt()}% ($ago). Here you're further along.") },
                    confirmButton = { TextButton(onClick = { vm.acceptSyncOffer() }) { Text("Go there") } },
                    dismissButton = { TextButton(onClick = { vm.dismissSyncOffer() }) { Text("Stay here") } },
                )
            }
        }

        vm.popup?.let { p ->
            val anchor = p.hit.box.translate(padL, padT)
            TranslationPopup(p, anchor, colors)
        }

        when (vm.panel) {
            Panel.NONE -> Unit
            Panel.APPEARANCE -> AppearancePanel(vm, app, onDismiss = { vm.panel = Panel.NONE })
            Panel.TOC -> TocPanel(vm, onDismiss = { vm.panel = Panel.NONE })
            Panel.BOOKMARKS -> BookmarksPanel(vm, entry?.bookmarks.orEmpty(), onDismiss = { vm.panel = Panel.NONE })
            Panel.SEARCH -> SearchPanel(vm, onDismiss = { vm.panel = Panel.NONE })
        }

        // Full e-ink refresh every N page turns: one blank frame in the page colour, then the page
        // redraws in full, which clears ghosting. Popups, panels and controls never trigger it.
        var flash by remember { mutableStateOf(false) }
        LaunchedEffect(vm.refreshRequests) {
            if (vm.refreshRequests > 0 && eink) {
                flash = true
                delay(120)
                flash = false
            }
        }
        if (flash) Box(Modifier.fillMaxSize().background(colors.background))
    }
}

private fun DrawScope.drawPage(vm: ReaderViewModel, colors: PageColors) {
    val cur = vm.current ?: return
    val pg = cur.pages.getOrNull(vm.page) ?: return
    val popup = vm.popup
    val mark = vm.searchMark?.takeIf { it.first == cur.chapterIndex }
    for (s in pg.slices) {
        when (val seg = cur.segments.getOrNull(s.segmentIndex)) {
            is TextSegmentLayout -> clipRect(0f, s.dstTop, size.width, s.dstTop + s.height) {
                translate(0f, s.dstTop - s.srcTop) {
                    drawText(seg.layout, color = colors.text)
                    if (popup != null && popup.hit.segmentIndex == s.segmentIndex) {
                        underline(seg.layout, popup.hit.start, popup.hit.end, colors.text)
                    }
                    if (mark != null) {
                        val st = seg.segment.start
                        val a = mark.second - st
                        val b = mark.third - st
                        if (a >= 0 && a < seg.segment.length) underline(seg.layout, a, min(b, seg.segment.length), colors.text)
                    }
                }
            }
            is ImageSegmentLayout -> seg.bitmap?.let { bmp ->
                drawImage(
                    bmp,
                    dstOffset = IntOffset(((size.width - seg.width) / 2f).roundToInt(), s.dstTop.roundToInt()),
                    dstSize = IntSize(seg.width.roundToInt(), seg.height.roundToInt()),
                )
            }
            null -> Unit
        }
    }
}

private fun DrawScope.underline(layout: TextLayoutResult, start: Int, end: Int, color: Color) {
    if (end <= start) return
    val l0 = layout.getLineForOffset(start)
    val l1 = layout.getLineForOffset(end - 1)
    val stroke = 2.dp.toPx()
    for (l in l0..l1) {
        val x0 = if (l == l0) layout.getBoundingBox(start).left else layout.getLineLeft(l)
        val x1 = if (l == l1) layout.getBoundingBox(end - 1).right else layout.getLineRight(l)
        val y = layout.getLineBottom(l) - stroke
        drawLine(color, Offset(min(x0, x1), y), Offset(max(x0, x1), y), strokeWidth = stroke)
    }
}

@Composable
private fun Footer(vm: ReaderViewModel, colors: PageColors, modifier: Modifier) {
    val cur = vm.current ?: return
    val total = vm.totalPages
    val gp = vm.globalPage(vm.chapter, vm.page)
    val left = max(0, cur.pages.size - vm.page - 1)
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(
            if (total != null && gp != null) "${gp + 1} of $total" else "Page ${vm.page + 1}",
            color = colors.faint, fontSize = 12.sp,
        )
        Spacer(Modifier.weight(1f))
        Text(
            when (left) { 0 -> "Last page in chapter"; 1 -> "1 page left in chapter"; else -> "$left pages left in chapter" },
            color = colors.faint, fontSize = 12.sp,
        )
    }
}

@Composable
private fun Controls(vm: ReaderViewModel, colors: PageColors, onClose: () -> Unit) {
    val book = vm.book ?: return
    val cur = vm.current ?: return
    val entry = vm.entry
    val bookmarked = entry != null && vm.bookmarksOnPage(entry.bookmarks).isNotEmpty()
    Box(Modifier.fillMaxSize()) {
        // Top bar.
        Row(
            Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .background(colors.background)
                .bottomBorder(colors.text)
                .padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to library", tint = colors.text) }
            Text(book.title, color = colors.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f), fontWeight = FontWeight.Medium)
            TextButton(onClick = { vm.panel = Panel.APPEARANCE }) { Text("Aa", color = colors.text, fontSize = 20.sp, fontWeight = FontWeight.Bold) }
            IconButton(onClick = { vm.panel = Panel.SEARCH }) { Icon(Icons.Filled.Search, "Search", tint = colors.text) }
            IconButton(onClick = { vm.panel = Panel.BOOKMARKS }) { Icon(AppIcons.Toc, "Bookmarks", tint = colors.text) }
            IconButton(onClick = { vm.toggleBookmark() }) {
                Icon(if (bookmarked) AppIcons.Bookmark else AppIcons.BookmarkOutline, if (bookmarked) "Remove bookmark" else "Add bookmark", tint = colors.text)
            }
        }

        // Bottom: table of contents, chapter line, timeline.
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(colors.background)
                .topBorder(colors.text)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            OutlinedButton(onClick = { vm.panel = Panel.TOC }) { Text("Table of Contents", color = colors.text) }
            val into = vm.page
            val left = max(0, cur.pages.size - vm.page - 1)
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                TextButton(onClick = { vm.chapterStart() }, modifier = Modifier.size(64.dp, 48.dp)) { Text("$into", color = colors.text) }
                Text(
                    book.chapters[vm.chapter].title, color = colors.text, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center, modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { vm.nextChapter() }, modifier = Modifier.size(64.dp, 48.dp)) { Text("$left", color = colors.text) }
            }
            Timeline(vm, colors)
        }
    }
}

@Composable
private fun Timeline(vm: ReaderViewModel, colors: PageColors) {
    val total = vm.totalPages
    if (total == null || total < 2) {
        Text("Counting pages…", color = colors.faint, fontSize = 12.sp, modifier = Modifier.padding(8.dp))
        return
    }
    val gp = vm.globalPage(vm.chapter, vm.page) ?: 0
    var drag by remember { mutableStateOf<Float?>(null) }
    val starts = vm.chapterStartPages()
    val bookmarks = vm.entry?.bookmarks.orEmpty().mapNotNull { vm.globalPageForOffset(it.chapter, it.offset) }
    Box(Modifier.fillMaxWidth().height(48.dp)) {
        // Chapter breaks below the track, bookmarks above it.
        Canvas(Modifier.fillMaxSize().padding(horizontal = 10.dp)) {
            val w = size.width
            val mid = size.height / 2
            for (s in starts.drop(1)) {
                val x = w * s / (total - 1).toFloat()
                drawLine(colors.text, Offset(x, mid + 6.dp.toPx()), Offset(x, mid + 12.dp.toPx()), 1.5.dp.toPx())
            }
            for (b in bookmarks) {
                val x = w * b / (total - 1).toFloat()
                drawLine(colors.text, Offset(x, mid - 14.dp.toPx()), Offset(x, mid - 6.dp.toPx()), 3.dp.toPx())
            }
        }
        Slider(
            value = drag ?: gp.toFloat(),
            onValueChange = { drag = it },
            onValueChangeFinished = { drag?.let { vm.goToGlobalPage(it.roundToInt()) }; drag = null },
            valueRange = 0f..(total - 1).toFloat(),
            colors = SliderDefaults.colors(
                thumbColor = colors.text, activeTrackColor = colors.text, inactiveTrackColor = colors.faint,
            ),
            modifier = Modifier.fillMaxSize(),
        )
    }
    Text(
        drag?.let { "Go to page ${it.roundToInt() + 1} of $total" } ?: "Page ${gp + 1} of $total",
        color = colors.text, fontSize = 13.sp,
    )
}

@Composable
private fun TranslationPopup(p: PopupState, anchor: Rect, colors: PageColors) {
    val density = LocalDensity.current
    val gap = with(density) { 8.dp.roundToPx() }
    val edge = with(density) { 8.dp.roundToPx() }
    Layout(
        content = {
            Column(
                Modifier
                    .background(colors.background)
                    .border(2.dp, colors.text)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                if (p.sentence) {
                    Text(p.hit.text, color = colors.text, fontStyle = FontStyle.Italic, fontSize = 15.sp)
                    Spacer(Modifier.height(8.dp))
                }
                when {
                    p.loading -> Text("…", color = colors.text, fontSize = 18.sp)
                    p.translation != null -> Text(p.translation, color = colors.text, fontSize = if (p.sentence) 16.sp else 18.sp)
                    else -> Text("No translation found", color = colors.faint, fontSize = 15.sp)
                }
            }
        },
        modifier = Modifier.fillMaxSize(),
    ) { measurables, constraints ->
        val maxW = if (p.sentence) (constraints.maxWidth * 0.92f).toInt() else (constraints.maxWidth * 0.8f).toInt()
        val placeable = measurables.first().measure(Constraints(maxWidth = maxW))
        layout(constraints.maxWidth, constraints.maxHeight) {
            val below = anchor.bottom.roundToInt() + gap
            val y = if (below + placeable.height <= constraints.maxHeight - edge) below
            else max(edge, anchor.top.roundToInt() - gap - placeable.height)
            val x = (anchor.center.x - placeable.width / 2f).roundToInt()
                .coerceIn(edge, max(edge, constraints.maxWidth - placeable.width - edge))
            placeable.place(x, y)
        }
    }
}

private fun Modifier.bottomBorder(color: Color) =
    drawWithContent { drawContent(); drawLine(color, Offset(0f, size.height), Offset(size.width, size.height), 2.dp.toPx()) }

private fun Modifier.topBorder(color: Color) =
    drawWithContent { drawContent(); drawLine(color, Offset(0f, 0f), Offset(size.width, 0f), 2.dp.toPx()) }
