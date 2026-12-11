package io.github.mockturtlesoup.rewereader.translate

import android.content.Context
import android.util.Log
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import io.github.mockturtlesoup.rewereader.core.dict.Dictionary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import java.io.FileNotFoundException

sealed interface ModelState {
    data object Checking : ModelState
    data object NotDownloaded : ModelState
    data object Downloading : ModelState
    data object Ready : ModelState
    data class Failed(val message: String) : ModelState
}

/**
 * Word lookups come from the bundled dictionary; misses and sentences go to ML Kit's on-device
 * German model, which is downloaded once over Wi-Fi.
 */
class TranslationService(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val dictionaries: Map<String, Deferred<Dictionary?>> = mapOf(
        "de" to scope.async(Dispatchers.IO) { loadDict("de", "dict/de-en.tsv", "dict/de-lemma.tsv") },
        "en" to scope.async(Dispatchers.IO) { loadDict("en", "dict/en-de.tsv", null) },
    )

    private val _model = MutableStateFlow<ModelState>(ModelState.Checking)
    val modelState: StateFlow<ModelState> = _model.asStateFlow()

    private val translators = HashMap<String, Translator>()

    init {
        scope.launch { checkModel(autoDownload = true) }
    }

    private fun loadDict(lang: String, path: String, lemmaPath: String?): Dictionary? = try {
        val dict = context.assets.open(path).bufferedReader()
        val lemma = lemmaPath?.let { p -> try { context.assets.open(p).bufferedReader() } catch (_: FileNotFoundException) { null } }
        dict.use { d -> lemma.use { l -> Dictionary.load(lang, d, l) } }.also { Log.i(TAG, "dictionary $lang: ${it.size} entries") }
    } catch (e: FileNotFoundException) {
        Log.w(TAG, "no bundled dictionary $path")
        null
    }

    private suspend fun checkModel(autoDownload: Boolean) {
        try {
            val models = RemoteModelManager.getInstance().getDownloadedModels(TranslateRemoteModel::class.java).await()
            if (models.any { it.language == TranslateLanguage.GERMAN }) {
                _model.value = ModelState.Ready
            } else {
                _model.value = ModelState.NotDownloaded
                if (autoDownload) downloadModel()
            }
        } catch (e: Exception) {
            _model.value = ModelState.Failed(explain(e))
        }
    }

    fun downloadModel(wifiOnly: Boolean = true) {
        if (_model.value == ModelState.Downloading || _model.value == ModelState.Ready) return
        _model.value = ModelState.Downloading
        scope.launch {
            try {
                val conditions = DownloadConditions.Builder().apply { if (wifiOnly) requireWifi() }.build()
                translator("de").downloadModelIfNeeded(conditions).await()
                translator("en").downloadModelIfNeeded(conditions).await()
                _model.value = ModelState.Ready
            } catch (e: Exception) {
                Log.w(TAG, "model download failed", e)
                _model.value = ModelState.Failed(explain(e))
            }
        }
    }

    private fun explain(e: Exception): String {
        val msg = e.message ?: e.javaClass.simpleName
        return if (msg.contains("Google Play", true) || msg.contains("GmsCore", true) || msg.contains("API_UNAVAILABLE", true) || msg.contains("SERVICE_", true)) {
            "Sentence translation needs Google Play services. On a Boox: Settings → Apps → turn on Google Play, then reopen the app."
        } else {
            "Could not download the translation model ($msg). Connect to Wi-Fi and try again."
        }
    }

    private fun translator(from: String): Translator = synchronized(translators) {
        translators.getOrPut(from) {
            val opts = TranslatorOptions.Builder()
                .setSourceLanguage(if (from == "de") TranslateLanguage.GERMAN else TranslateLanguage.ENGLISH)
                .setTargetLanguage(if (from == "de") TranslateLanguage.ENGLISH else TranslateLanguage.GERMAN)
                .build()
            Translation.getClient(opts)
        }
    }

    /** Looks [word] up in the bundled dictionary only. */
    suspend fun dictionaryLookup(word: String, from: String): Dictionary.Result? =
        dictionaries[from]?.await()?.lookup(word)

    /**
     * The translation shown for a tapped word: dictionary first, then ML Kit. Returns null when
     * neither has an answer.
     */
    suspend fun translateWord(word: String, from: String): String? {
        dictionaryLookup(word, from)?.let { return it.display() }
        return machine(word, from)
    }

    suspend fun translateSentence(sentence: String, from: String): String? = machine(sentence, from)

    private suspend fun machine(text: String, from: String): String? {
        if (_model.value != ModelState.Ready) return null
        return try {
            withTimeoutOrNull(10_000) { translator(from).translate(text).await() }
        } catch (e: Exception) {
            Log.w(TAG, "translate failed", e)
            null
        }
    }

    /** Guesses the direction for one word when the book's language is unknown. */
    suspend fun guessLanguage(word: String): String {
        val de = dictionaries["de"]?.await()?.lookup(word) != null
        val en = dictionaries["en"]?.await()?.lookup(word) != null
        return if (en && !de) "en" else "de"
    }

    companion object { private const val TAG = "Translation" }
}
