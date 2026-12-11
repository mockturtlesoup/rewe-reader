package io.github.mockturtlesoup.rewereader.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class Lighting { BRIGHT, SEPIA, DARK }
enum class FontChoice(val label: String) { BOOK("Book default"), SERIF("Serif"), SANS("Sans"), DYSLEXIC("OpenDyslexic") }
enum class EinkMode(val label: String) { AUTO("Automatic"), ON("On"), OFF("Off") }

data class ReaderSettings(
    val textScale: Float = 1.0f,
    val lighting: Lighting = Lighting.BRIGHT,
    val font: FontChoice = FontChoice.BOOK,
    /** Line height as a multiple of the font size. */
    val lineSpacing: Float = 1.4f,
    /** 0 = narrow, 1 = medium, 2 = wide. */
    val margins: Int = 1,
    /** Full e-ink refresh every N page turns; 0 = never. */
    val refreshEvery: Int = 6,
    val einkMode: EinkMode = EinkMode.AUTO,
    val swapButtons: Boolean = false,
    val swipeToTurn: Boolean = true,
    /** "de", "en" or null for the book's own language. */
    val languageOverride: String? = null,
)

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(read())
    val state: StateFlow<ReaderSettings> = _state.asStateFlow()

    private fun read(): ReaderSettings {
        val d = ReaderSettings()
        return ReaderSettings(
            textScale = prefs.getFloat("textScale", d.textScale),
            lighting = enumOr(prefs.getString("lighting", null), d.lighting),
            font = enumOr(prefs.getString("font", null), d.font),
            lineSpacing = prefs.getFloat("lineSpacing", d.lineSpacing),
            margins = prefs.getInt("margins", d.margins),
            refreshEvery = prefs.getInt("refreshEvery", d.refreshEvery),
            einkMode = enumOr(prefs.getString("einkMode", null), d.einkMode),
            swapButtons = prefs.getBoolean("swapButtons", d.swapButtons),
            swipeToTurn = prefs.getBoolean("swipeToTurn", d.swipeToTurn),
            languageOverride = prefs.getString("languageOverride", null),
        )
    }

    fun update(transform: (ReaderSettings) -> ReaderSettings) {
        val s = transform(_state.value)
        _state.value = s
        prefs.edit()
            .putFloat("textScale", s.textScale)
            .putString("lighting", s.lighting.name)
            .putString("font", s.font.name)
            .putFloat("lineSpacing", s.lineSpacing)
            .putInt("margins", s.margins)
            .putInt("refreshEvery", s.refreshEvery)
            .putString("einkMode", s.einkMode.name)
            .putBoolean("swapButtons", s.swapButtons)
            .putBoolean("swipeToTurn", s.swipeToTurn)
            .putString("languageOverride", s.languageOverride)
            .apply()
    }

    private inline fun <reified T : Enum<T>> enumOr(name: String?, default: T): T =
        name?.let { n -> enumValues<T>().firstOrNull { it.name == n } } ?: default
}
