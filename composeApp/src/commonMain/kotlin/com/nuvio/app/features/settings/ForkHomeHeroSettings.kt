package com.nuvio.app.features.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.build.AppFeaturePolicy
import com.nuvio.app.core.build.TrailerPlaybackMode
import com.nuvio.app.features.home.HomeCatalogSettingsRepository
import com.nuvio.app.features.home.HomeHeroStyle
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.settings_hero_trailer_start_delay
import nuvio.composeapp.generated.resources.settings_hero_trailer_start_delay_description
import nuvio.composeapp.generated.resources.settings_hero_trailer_start_delay_instant
import nuvio.composeapp.generated.resources.settings_hero_trailer_start_delay_value
import nuvio.composeapp.generated.resources.settings_hero_trailer_start_unmuted
import nuvio.composeapp.generated.resources.settings_hero_trailer_start_unmuted_description
import nuvio.composeapp.generated.resources.settings_homescreen_hero_style
import nuvio.composeapp.generated.resources.settings_homescreen_hero_style_card
import nuvio.composeapp.generated.resources.settings_homescreen_hero_style_card_description
import nuvio.composeapp.generated.resources.settings_homescreen_hero_style_description
import nuvio.composeapp.generated.resources.settings_homescreen_hero_style_full_bleed
import nuvio.composeapp.generated.resources.settings_homescreen_hero_style_full_bleed_description
import nuvio.composeapp.generated.resources.settings_homescreen_hero_trailer_playback
import nuvio.composeapp.generated.resources.settings_homescreen_hero_trailer_playback_description
import org.jetbrains.compose.resources.stringResource

/**
 * Fork rows of Homescreen settings: hero style (full-bleed or card) and the Home hero trailer
 * (playback, start with sound, start delay). Upstream's page adds one call to this.
 */
internal fun LazyListScope.forkHomeHeroSettings(isTablet: Boolean, heroEnabled: Boolean) {
    if (!heroEnabled) return
    item {
        val state by HomeCatalogSettingsRepository.uiState.collectAsStateWithLifecycle()
        val trailerSupported = AppFeaturePolicy.heroTrailerPlaybackSupported &&
            AppFeaturePolicy.trailerPlaybackMode == TrailerPlaybackMode.IN_APP
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            HeroStyleOptions(isTablet = isTablet, selectedStyle = state.heroStyle)
            if (trailerSupported) {
                SettingsGroup(isTablet = isTablet) {
                    SettingsSwitchRow(
                        title = stringResource(Res.string.settings_homescreen_hero_trailer_playback),
                        description = stringResource(Res.string.settings_homescreen_hero_trailer_playback_description),
                        checked = state.heroTrailerPlaybackEnabled,
                        isTablet = isTablet,
                        onCheckedChange = HomeCatalogSettingsRepository::setHeroTrailerPlaybackEnabled,
                    )
                    if (state.heroTrailerPlaybackEnabled) {
                        SettingsGroupDivider(isTablet = isTablet)
                        SettingsSwitchRow(
                            title = stringResource(Res.string.settings_hero_trailer_start_unmuted),
                            description = stringResource(Res.string.settings_hero_trailer_start_unmuted_description),
                            checked = state.heroTrailerStartUnmuted,
                            isTablet = isTablet,
                            onCheckedChange = HomeCatalogSettingsRepository::setHeroTrailerStartUnmuted,
                        )
                        SettingsGroupDivider(isTablet = isTablet)
                        SettingsSliderRow(
                            title = stringResource(Res.string.settings_hero_trailer_start_delay),
                            description = stringResource(Res.string.settings_hero_trailer_start_delay_description),
                            value = state.heroTrailerStartDelaySeconds,
                            formatValue = { seconds ->
                                if (seconds <= 0) {
                                    stringResource(Res.string.settings_hero_trailer_start_delay_instant)
                                } else {
                                    stringResource(Res.string.settings_hero_trailer_start_delay_value, seconds)
                                }
                            },
                            valueRange = HomeCatalogSettingsRepository.MIN_HERO_TRAILER_START_DELAY_SECONDS..
                                HomeCatalogSettingsRepository.MAX_HERO_TRAILER_START_DELAY_SECONDS,
                            step = 1,
                            isTablet = isTablet,
                            onValueChange = HomeCatalogSettingsRepository::setHeroTrailerStartDelaySeconds,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HeroStyleOptions(isTablet: Boolean, selectedStyle: HomeHeroStyle) {
    SettingsGroup(isTablet = isTablet) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(Res.string.settings_homescreen_hero_style),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = stringResource(Res.string.settings_homescreen_hero_style_description),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HeroStyleOption(
                    modifier = Modifier.weight(1f),
                    style = HomeHeroStyle.FULL_BLEED,
                    selectedStyle = selectedStyle,
                    title = stringResource(Res.string.settings_homescreen_hero_style_full_bleed),
                    description = stringResource(Res.string.settings_homescreen_hero_style_full_bleed_description),
                )
                HeroStyleOption(
                    modifier = Modifier.weight(1f),
                    style = HomeHeroStyle.CARD,
                    selectedStyle = selectedStyle,
                    title = stringResource(Res.string.settings_homescreen_hero_style_card),
                    description = stringResource(Res.string.settings_homescreen_hero_style_card_description),
                )
            }
        }
    }
}

@Composable
private fun HeroStyleOption(
    modifier: Modifier,
    style: HomeHeroStyle,
    selectedStyle: HomeHeroStyle,
    title: String,
    description: String,
) {
    val selected = selectedStyle == style
    val containerColor = if (selected) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
    } else {
        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
    }
    Surface(
        modifier = modifier
            .heightIn(min = if (selected) 92.dp else 88.dp)
            .clickable { HomeCatalogSettingsRepository.setHeroStyle(style) },
        shape = RoundedCornerShape(14.dp),
        color = containerColor,
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
