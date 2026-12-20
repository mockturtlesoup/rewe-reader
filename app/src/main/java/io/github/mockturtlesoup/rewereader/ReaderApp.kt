package io.github.mockturtlesoup.rewereader

import android.app.Application
import android.os.Build
import io.github.mockturtlesoup.rewereader.data.EinkMode
import io.github.mockturtlesoup.rewereader.data.Library
import io.github.mockturtlesoup.rewereader.data.ReaderSettings
import io.github.mockturtlesoup.rewereader.data.SettingsStore
import io.github.mockturtlesoup.rewereader.sync.DriveSync
import io.github.mockturtlesoup.rewereader.translate.TranslationService

class ReaderApp : Application() {
    lateinit var library: Library
        private set
    lateinit var settings: SettingsStore
        private set
    lateinit var translation: TranslationService
        private set
    lateinit var sync: DriveSync
        private set

    override fun onCreate() {
        super.onCreate()
        library = Library(this)
        settings = SettingsStore(this)
        translation = TranslationService(this)
        sync = DriveSync(this, library)
    }

    companion object {
        /** True on Onyx Boox devices. */
        val isOnyx: Boolean by lazy {
            Build.MANUFACTURER.equals("ONYX", ignoreCase = true) || Build.BRAND.contains("onyx", ignoreCase = true)
        }

        fun isEink(s: ReaderSettings) = when (s.einkMode) {
            EinkMode.AUTO -> isOnyx
            EinkMode.ON -> true
            EinkMode.OFF -> false
        }
    }
}
