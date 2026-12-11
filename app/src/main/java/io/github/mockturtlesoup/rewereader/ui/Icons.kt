package io.github.mockturtlesoup.rewereader.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/** Small icons drawn here so the app needs no extended icon set. */
object AppIcons {
    val Bookmark: ImageVector by lazy {
        ImageVector.Builder("bookmark", 24.dp, 24.dp, 24f, 24f).apply {
            path(fill = SolidColor(Color.Black)) {
                moveTo(6f, 3f); lineTo(18f, 3f); lineTo(18f, 21f); lineTo(12f, 16.5f); lineTo(6f, 21f); close()
            }
        }.build()
    }
    val BookmarkOutline: ImageVector by lazy {
        ImageVector.Builder("bookmark_outline", 24.dp, 24.dp, 24f, 24f).apply {
            path(fill = SolidColor(Color.Black), pathFillType = androidx.compose.ui.graphics.PathFillType.EvenOdd) {
                moveTo(6f, 3f); lineTo(18f, 3f); lineTo(18f, 21f); lineTo(12f, 16.5f); lineTo(6f, 21f); close()
                moveTo(8f, 5f); lineTo(8f, 17f); lineTo(12f, 14f); lineTo(16f, 17f); lineTo(16f, 5f); close()
            }
        }.build()
    }
    val Toc: ImageVector by lazy {
        ImageVector.Builder("toc", 24.dp, 24.dp, 24f, 24f).apply {
            path(fill = SolidColor(Color.Black)) {
                for (y in listOf(5f, 11f, 17f)) {
                    moveTo(3f, y); lineTo(5f, y); lineTo(5f, y + 2f); lineTo(3f, y + 2f); close()
                    moveTo(7f, y); lineTo(21f, y); lineTo(21f, y + 2f); lineTo(7f, y + 2f); close()
                }
            }
        }.build()
    }
}
