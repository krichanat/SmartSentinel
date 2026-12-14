package com.smartsentinel.ui.components

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier

/** The app-wide [SharedTransitionScope] (set around the NavHost). */
val LocalSharedTransitionScope = compositionLocalOf<SharedTransitionScope?> { null }

/** The navigation destination's animated scope (set inside each composable destination). */
val LocalNavAnimatedScope = compositionLocalOf<AnimatedVisibilityScope?> { null }

/**
 * Material "container transform" (m3.material.io/styles/motion/transitions/transition-patterns):
 * a card on one screen and the page it opens share their bounds, so the card grows into the page and
 * shrinks back. Implemented with Compose's shared bounds API, as in the Android shared element guide.
 */
@Composable
fun Modifier.containerTransform(key: Any): Modifier {
    val shared = LocalSharedTransitionScope.current ?: return this
    val animated = LocalNavAnimatedScope.current ?: return this
    return with(shared) {
        this@containerTransform.sharedBounds(rememberSharedContentState(key), animated)
    }
}
