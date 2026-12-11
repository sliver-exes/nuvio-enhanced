package com.nuvio.app

import com.nuvio.app.core.ui.background.AppBackgroundHost
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.ImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.compose.setSingletonImageLoaderFactory
import coil3.request.CachePolicy
import coil3.request.crossfade
import coil3.svg.SvgDecoder
import com.nuvio.app.core.poster.CustomPosterFallbackInterceptor
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.core.ui.configurePlatformImageLoader
import com.nuvio.app.core.ui.platformProvidesImageLoader
import com.nuvio.app.features.servers.plex.PlexArtworkInterceptor
import com.nuvio.app.features.servers.silo.SiloArtworkInterceptor
import com.nuvio.app.features.settings.ThemeSettingsRepository

@OptIn(ExperimentalCoilApi::class)
@Composable
@Preview
fun App() {
    AppEnvironment {
        AppGate()
    }
}

@Composable
internal fun AppEnvironment(
    content: @Composable () -> Unit,
) {
    if (!platformProvidesImageLoader) {
        setSingletonImageLoaderFactory { context ->
            ImageLoader.Builder(context)
                .crossfade(true)
                .diskCachePolicy(CachePolicy.ENABLED)
                .memoryCachePolicy(CachePolicy.ENABLED)
                .components {
                    add(CustomPosterFallbackInterceptor())
                    add(PlexArtworkInterceptor())
                    add(SiloArtworkInterceptor())
                    add(SvgDecoder.Factory())
                    add(
                        coil3.network.ktor3.KtorNetworkFetcherFactory(
                            cacheStrategy = { coil3.network.cachecontrol.CacheControlCacheStrategy() },
                        ),
                    )
                }
                .configurePlatformImageLoader()
                .build()
        }
    }
    val selectedTheme by remember {
        ThemeSettingsRepository.ensureLoaded()
        ThemeSettingsRepository.selectedTheme
    }.collectAsStateWithLifecycle()
    val amoledEnabled by remember {
        ThemeSettingsRepository.amoledEnabled
    }.collectAsStateWithLifecycle()

    val customThemeColors by ThemeSettingsRepository.customThemeColors.collectAsStateWithLifecycle()

    val animatedAccent by ThemeSettingsRepository.animatedAccentEnabled.collectAsStateWithLifecycle()
    val accentStyle by ThemeSettingsRepository.animatedAccentStyle.collectAsStateWithLifecycle()

    NuvioTheme(
        appTheme = selectedTheme,
        amoled = amoledEnabled,
        customThemeColors = customThemeColors,
        animatedAccent = animatedAccent,
        accentStyle = accentStyle,
    ) {
        AppBackgroundHost {
            content()
        }
    }
}
