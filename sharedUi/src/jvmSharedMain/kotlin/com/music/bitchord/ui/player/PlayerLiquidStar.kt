package com.music.bitchord.ui.player

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.music.bitchord.ui.haptics.Haptic
import com.music.bitchord.ui.haptics.rememberHaptics
import com.music.bitchord.ui.motion.LiquidStarIcon

/**
 * The player's like button: a star that fills like liquid when it is liked.
 *
 * The fill is the same star the icon set draws, filled from the bottom with a
 * wave that carries the momentum of the fill and slops back once it settles.
 * The outline stays: a star that has no line around it is a blob.
 *
 * It is drawn rather than tinted because a tint cannot slosh. Everything else
 * about it is the ordinary bare glyph the player uses — no disc, no label —
 * so the only thing that changes is the way it says yes.
 */
@Composable
internal fun LiquidStarButton(
    liked: Boolean,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    /** The colour the star and its liquid are drawn in. */
    tint: Color,
    haptic: Haptic = Haptic.Tap,
    glyphSize: Dp = 24.dp,
    touchSize: Dp = 40.dp,
) {
    val haptics = rememberHaptics()
    Box(
        modifier = modifier
            .size(touchSize)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) {
                haptics.play(haptic)
                onClick()
            },
        contentAlignment = Alignment.Center,
    ) {
        LiquidStarIcon(
            liked = liked,
            modifier = Modifier.size(glyphSize),
            liquid = tint,
            outline = tint,
        )
    }
}
