package io.github.mockturtlesoup.rewereader

import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import io.github.mockturtlesoup.rewereader.data.Lighting
import io.github.mockturtlesoup.rewereader.reader.KeyHandler
import io.github.mockturtlesoup.rewereader.reader.MainKeys
import io.github.mockturtlesoup.rewereader.reader.ReaderScreen
import io.github.mockturtlesoup.rewereader.ui.LibraryScreen
import io.github.mockturtlesoup.rewereader.ui.ReaderTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private var keyHandler: KeyHandler? = null
    private val openRequest = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            // Draw the page behind a camera cutout too, instead of a black band.
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        val app = application as ReaderApp
        if (savedInstanceState == null) handleIntent(intent)
        setContent {
            val settings by app.settings.state.collectAsState()
            val eink = ReaderApp.isEink(settings)
            var openId by rememberSaveable { mutableStateOf<String?>(null) }
            val request by openRequest
            LaunchedEffect(request) {
                request?.let { openId = it; openRequest.value = null }
            }
            ReaderTheme(eink = eink, dark = openId != null && settings.lighting == Lighting.DARK) {
                val id = openId
                if (id == null) {
                    LibraryScreen(onOpen = { openId = it })
                } else {
                    ReaderScreen(id, onClose = { openId = null }, setKeyHandler = { keyHandler = it })
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_VIEW) return
        val uri = intent.data ?: return
        val app = application as ReaderApp
        lifecycleScope.launch {
            try {
                openRequest.value = app.library.import(uri).id
            } catch (e: Exception) {
                Toast.makeText(this@MainActivity, e.message ?: "Could not open this file", Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) MainKeys.lastKey.intValue = event.keyCode
        val handler = keyHandler
        if (handler != null && event.repeatCount == 0) {
            if (handler(event.keyCode, event.action == KeyEvent.ACTION_DOWN)) return true
        } else if (handler != null && isPageKey(event.keyCode)) {
            return true // swallow auto-repeat of page keys
        }
        return super.dispatchKeyEvent(event)
    }

    private fun isPageKey(code: Int) = code in setOf(
        KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_UP,
    )
}
