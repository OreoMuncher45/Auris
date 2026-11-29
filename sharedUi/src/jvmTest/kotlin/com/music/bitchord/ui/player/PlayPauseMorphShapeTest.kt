package com.music.bitchord.ui.player

import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Vectors the morph can't read fall back to the plain icon swap instead of
 * crashing. Both are refused before any outline is sampled, so no Skia path is
 * needed here.
 */
class PlayPauseMorphShapeTest {
    private fun vector(content: ImageVector.Builder.() -> ImageVector.Builder) =
        ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
            .content()
            .build()

    private val play = vector {
        path(fill = SolidColor(androidx.compose.ui.graphics.Color.Black)) {
            moveTo(8f, 5f); lineTo(19f, 12f); lineTo(8f, 19f); close()
        }
    }

    private val pause = vector {
        path(fill = SolidColor(androidx.compose.ui.graphics.Color.Black)) {
            moveTo(6f, 5f); lineTo(10f, 5f); lineTo(10f, 19f); lineTo(6f, 19f); close()
            moveTo(14f, 5f); lineTo(18f, 5f); lineTo(18f, 19f); lineTo(14f, 19f); close()
        }
    }

    @Test
    fun `a one-bar pause has no split and keeps the plain swap`() {
        val oneBar = vector {
            path(fill = SolidColor(androidx.compose.ui.graphics.Color.Black)) {
                moveTo(6f, 5f); lineTo(18f, 5f); lineTo(18f, 19f); lineTo(6f, 19f); close()
            }
        }
        assertNull(buildMorphContours(play, oneBar))
    }

    @Test
    fun `a group at the root is not taken for a path`() {
        val grouped = vector {
            addGroup(name = "g")
            path(fill = SolidColor(androidx.compose.ui.graphics.Color.Black)) {
                moveTo(8f, 5f); lineTo(19f, 12f); lineTo(8f, 19f); close()
            }
            clearGroup()
        }
        assertNull(buildMorphContours(grouped, pause))
    }
}
