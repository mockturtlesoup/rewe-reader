package io.github.mockturtlesoup.rewereader.reader

import androidx.compose.runtime.mutableIntStateOf

/** The last key code the activity saw, shown in settings to help map e-reader buttons. */
object MainKeys {
    val lastKey = mutableIntStateOf(-1)
}
