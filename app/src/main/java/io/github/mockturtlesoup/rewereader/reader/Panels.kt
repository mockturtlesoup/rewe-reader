package io.github.mockturtlesoup.rewereader.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mockturtlesoup.rewereader.ReaderApp
import io.github.mockturtlesoup.rewereader.data.Bookmark
import io.github.mockturtlesoup.rewereader.data.EinkMode
import io.github.mockturtlesoup.rewereader.data.FontChoice
import io.github.mockturtlesoup.rewereader.data.Lighting
import io.github.mockturtlesoup.rewereader.translate.ModelState
import java.util.Locale
import kotlin.math.roundToInt

/** A full-screen sheet with a title and a close button. Appears in one frame, no animation. */
@Composable
fun PanelFrame(title: String, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .clickable(enabled = true, onClick = {}, indication = null, interactionSource = null),
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, "Close") }
        }
        HorizontalDivider(thickness = 2.dp, color = MaterialTheme.colorScheme.onSurface)
        content()
    }
}

@Composable
fun ChoiceRow(options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEachIndexed { i, label ->
            if (i == selected) {
                Button(onClick = { onSelect(i) }, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text(label, maxLines = 1, fontSize = 13.sp) }
            } else {
                OutlinedButton(onClick = { onSelect(i) }, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text(label, maxLines = 1, fontSize = 13.sp) }
            }
        }
    }
}

@Composable
private fun Label(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 18.dp, bottom = 8.dp))
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable { onChange(!checked) }, verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun Stepper(value: String, onMinus: () -> Unit, onPlus: () -> Unit, minusLabel: String = "−", plusLabel: String = "+") {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(onClick = onMinus, modifier = Modifier.width(72.dp).heightIn(min = 56.dp)) { Text(minusLabel, fontSize = 18.sp) }
        Text(value, modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center, fontSize = 18.sp)
        OutlinedButton(onClick = onPlus, modifier = Modifier.width(72.dp).heightIn(min = 56.dp)) { Text(plusLabel, fontSize = 18.sp) }
    }
}

@Composable
fun AppearancePanel(vm: ReaderViewModel, app: ReaderApp, onDismiss: () -> Unit) {
    val s by app.settings.state.collectAsState()
    val model by app.translation.modelState.collectAsState()
    val lastKey by MainKeys.lastKey
    PanelFrame("Appearance", onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
            Label("Text size")
            Stepper(
                "${(s.textScale * 100).roundToInt()}%",
                onMinus = { app.settings.update { it.copy(textScale = ((it.textScale - 0.1f).coerceAtLeast(0.7f) * 10).roundToInt() / 10f) } },
                onPlus = { app.settings.update { it.copy(textScale = ((it.textScale + 0.1f).coerceAtMost(2.5f) * 10).roundToInt() / 10f) } },
                minusLabel = "A−", plusLabel = "A+",
            )
            Label("Lighting")
            ChoiceRow(listOf("Bright", "Sepia", "Dark"), s.lighting.ordinal) { i -> app.settings.update { it.copy(lighting = Lighting.entries[i]) } }
            Label("Font")
            ChoiceRow(FontChoice.entries.take(2).map { it.label }, FontChoice.entries.indexOf(s.font).takeIf { it < 2 } ?: -1) { i ->
                app.settings.update { it.copy(font = FontChoice.entries[i]) }
            }
            Spacer(Modifier.height(8.dp))
            ChoiceRow(FontChoice.entries.drop(2).map { it.label }, (FontChoice.entries.indexOf(s.font) - 2).takeIf { it >= 0 } ?: -1) { i ->
                app.settings.update { it.copy(font = FontChoice.entries[i + 2]) }
            }
            Label("Line spacing")
            val spacings = listOf(1.2f, 1.4f, 1.7f)
            ChoiceRow(listOf("Compact", "Normal", "Loose"), spacings.indexOfFirst { kotlin.math.abs(it - s.lineSpacing) < 0.01f }) { i ->
                app.settings.update { it.copy(lineSpacing = spacings[i]) }
            }
            Label("Margins")
            ChoiceRow(listOf("Narrow", "Medium", "Wide"), s.margins) { i -> app.settings.update { it.copy(margins = i) } }

            Label("Translation")
            Text("Book language", style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(6.dp))
            val detected = vm.entry?.language ?: vm.book?.language
            val langOptions = listOf(null, "de", "en")
            ChoiceRow(
                listOf("Auto" + (detected?.let { " (${it.uppercase(Locale.ROOT)})" } ?: ""), "German", "English"),
                langOptions.indexOf(s.languageOverride),
            ) { i -> app.settings.update { it.copy(languageOverride = langOptions[i]) } }
            Spacer(Modifier.height(10.dp))
            when (val m = model) {
                ModelState.Ready -> Text("Sentence translation is ready and works offline.")
                ModelState.Checking -> Text("Checking the translation model…")
                ModelState.Downloading -> Text("Downloading the German translation model (about 30 MB)…")
                ModelState.NotDownloaded -> {
                    Text("Sentence translation needs a one-time download of about 30 MB.")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { app.translation.downloadModel(wifiOnly = true) }) { Text("Download on Wi-Fi") }
                        OutlinedButton(onClick = { app.translation.downloadModel(wifiOnly = false) }) { Text("Use any network") }
                    }
                }
                is ModelState.Failed -> {
                    Text(m.message)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { app.translation.downloadModel(wifiOnly = true) }) { Text("Try again") }
                        OutlinedButton(onClick = { app.translation.downloadModel(wifiOnly = false) }) { Text("Use any network") }
                    }
                }
            }

            Label("E-ink and buttons")
            Text("E-ink mode" + if (ReaderApp.isOnyx) " (Boox detected)" else "", style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(6.dp))
            ChoiceRow(EinkMode.entries.map { it.label }, s.einkMode.ordinal) { i -> app.settings.update { it.copy(einkMode = EinkMode.entries[i]) } }
            Spacer(Modifier.height(10.dp))
            Text("Full refresh every", style = MaterialTheme.typography.bodyMedium)
            Stepper(
                if (s.refreshEvery == 0) "Never" else "${s.refreshEvery} pages",
                onMinus = { app.settings.update { it.copy(refreshEvery = (it.refreshEvery - 1).coerceAtLeast(0)) } },
                onPlus = { app.settings.update { it.copy(refreshEvery = (it.refreshEvery + 1).coerceAtMost(20)) } },
            )
            SwitchRow("Swap page-turn buttons", s.swapButtons) { v -> app.settings.update { it.copy(swapButtons = v) } }
            SwitchRow("Swipe to turn pages", s.swipeToTurn) { v -> app.settings.update { it.copy(swipeToTurn = v) } }
            Text(
                if (lastKey < 0) "Press a page-turn button to see its key code." else "Last key pressed: code $lastKey",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

@Composable
fun TocPanel(vm: ReaderViewModel, onDismiss: () -> Unit) {
    val book = vm.book ?: return
    val currentIndex = book.toc.indexOfLast { it.chapterIndex < vm.chapter || (it.chapterIndex == vm.chapter && it.offset <= (vm.current?.pages?.getOrNull(vm.page)?.startOffset ?: 0)) }
    val state = rememberLazyListState(initialFirstVisibleItemIndex = (currentIndex - 3).coerceAtLeast(0))
    PanelFrame("Table of Contents", onDismiss) {
        LazyColumn(state = state, modifier = Modifier.fillMaxSize()) {
            itemsIndexed(book.toc) { i, e ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .clickable { vm.goTo(e.chapterIndex, e.offset) }
                        .padding(start = (16 + 20 * e.depth.coerceAtMost(4)).dp, end = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        e.title, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis,
                        fontWeight = if (i == currentIndex) FontWeight.Bold else FontWeight.Normal,
                    )
                    vm.globalPageForOffset(e.chapterIndex, e.offset)?.let { Text("${it + 1}", fontSize = 14.sp) }
                }
                HorizontalDivider()
            }
        }
    }
}

@Composable
fun BookmarksPanel(vm: ReaderViewModel, bookmarks: List<Bookmark>, onDismiss: () -> Unit) {
    val book = vm.book ?: return
    PanelFrame("Bookmarks", onDismiss) {
        if (bookmarks.isEmpty()) {
            Text("No bookmarks yet. Tap the top edge of a page to add one.", modifier = Modifier.padding(16.dp))
        }
        LazyColumn(Modifier.fillMaxSize()) {
            items(bookmarks) { b ->
                Row(Modifier.fillMaxWidth().clickable { vm.goTo(b.chapter, b.offset) }.padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(vertical = 10.dp)) {
                        val page = vm.globalPageForOffset(b.chapter, b.offset)
                        Text(
                            (if (page != null) "Page ${page + 1} · " else "") + (book.chapters.getOrNull(b.chapter)?.title ?: ""),
                            style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        Text(b.label, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    IconButton(onClick = { vm.deleteBookmark(b) }) { Icon(Icons.Filled.Close, "Delete bookmark") }
                }
                HorizontalDivider()
            }
        }
    }
}

@Composable
fun SearchPanel(vm: ReaderViewModel, onDismiss: () -> Unit) {
    PanelFrame("Search", onDismiss) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = vm.searchQuery,
                onValueChange = { vm.searchQuery = it },
                singleLine = true,
                placeholder = { Text("Search this book") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { vm.search(vm.searchQuery) }),
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Button(onClick = { vm.search(vm.searchQuery) }, modifier = Modifier.heightIn(min = 56.dp)) { Text("Search") }
        }
        when {
            vm.searching -> Text("Searching…", modifier = Modifier.padding(horizontal = 16.dp))
            vm.searchResults.isNotEmpty() -> Text(
                if (vm.searchResults.size >= 500) "500+ results" else "${vm.searchResults.size} results",
                style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
        LazyColumn(Modifier.fillMaxSize()) {
            items(vm.searchResults) { h ->
                Column(Modifier.fillMaxWidth().clickable { vm.openSearchHit(h) }.padding(horizontal = 16.dp, vertical = 10.dp)) {
                    Text(h.chapterTitle, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(h.snippet, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
                HorizontalDivider()
            }
        }
    }
}
