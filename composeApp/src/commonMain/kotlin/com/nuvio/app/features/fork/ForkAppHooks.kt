package com.nuvio.app.fork

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.Modifier
import com.nuvio.app.AppIntroContent
import com.nuvio.app.LaunchAnimation
import com.nuvio.app.core.ui.nuvio
import androidx.compose.material3.MaterialTheme
import kotlinx.coroutines.CoroutineScope

/**
 * Area O6 (app shell, navigation, deep links, build). Upstream files call these one-liners, each marked
 * `// fork:app:<name>`; the map is docs/FORK-PATCHES-app.md.
 */
object ForkAppHooks {
    /**
     * Stops the Home hero trailer when Home is no longer the visible tab. The controller lives in the Home hero
     * (area O2); it sets this when the hero is reapplied. A no-op until then.
     */
    var stopHeroTrailer: () -> Unit = {}

    /**
     * Upstream's animated splash (a44d11fc6) plays once per launch; the fork gate runs after it.
     * Off when the system has animations turned off, like upstream. Read once per launch.
     */
    @Composable
    fun introAnimationEnabled(scope: CoroutineScope): Boolean {
        val enabled by rememberSaveable { mutableStateOf(scope.coroutineContext[MotionDurationScale]?.scaleFactor != 0f) }
        return enabled
    }

    /** The gate's Loading screen: upstream's splash animation only; with motion off the fork intro, never both. */
    @Composable
    fun AppIntro(
        playAnimation: Boolean,
        onAnimationFinished: () -> Unit,
        modifier: Modifier = Modifier,
        upstreamIntroPlayed: Boolean = false,
    ) {
        if (playAnimation) {
            Box(
                modifier = modifier.background(MaterialTheme.nuvio.colors.background),
                contentAlignment = Alignment.Center,
            ) {
                LaunchAnimation(onFinished = onAnimationFinished)
            }
        } else if (upstreamIntroPlayed) {
            // fork:app:splash - upstream's animation already played: wait on the plain background, no second animation
            Box(modifier = modifier.background(MaterialTheme.nuvio.colors.background))
        } else {
            AppIntroContent(modifier = modifier)
        }
    }
}
