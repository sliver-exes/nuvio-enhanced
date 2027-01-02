package com.nuvio.app.features.fork

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nuvio.app.core.ui.PlatformBackHandler
import com.nuvio.app.core.ui.glass.ambientLiquidGlass
import com.nuvio.app.features.player.InfoRow
import com.nuvio.app.features.player.PlayerEngineController
import com.nuvio.app.features.player.SectionHeader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

// fork:player:media-info - the "i" button after the player's badges and the sheet it opens. The sheet is the look of
// PlaybackInfoModal (glass card, orange section headers, label/value rows). Closed, it costs one boolean read.

internal object ForkMediaInfoState {
    var visible by mutableStateOf(false)
}

/** Circle "i" sized like a badge row item; taps open the sheet. */
@Composable
internal fun ForkMediaInfoButton(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(28.dp)
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.08f))
            .border(1.dp, Color.White.copy(alpha = 0.12f), CircleShape)
            .clickable { ForkMediaInfoState.visible = true },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Rounded.Info,
            contentDescription = stringResource(Res.string.fork_media_info_button),
            tint = Color.White,
            modifier = Modifier.size(18.dp),
        )
    }
}

/** Reads the values when it opens, then at most once a second while it stays open. */
@Composable
internal fun ForkMediaInfoSheetHost(controller: PlayerEngineController?, sourceUrl: String?) {
    val visible = ForkMediaInfoState.visible
    PlatformBackHandler(enabled = visible) { ForkMediaInfoState.visible = false }
    AnimatedVisibility(visible = visible, enter = fadeIn(tween(200)), exit = fadeOut(tween(200))) {
        ForkMediaInfoSheet(controller, forkHostOfUrl(sourceUrl), onDismiss = { ForkMediaInfoState.visible = false })
    }
}

@Composable
private fun ForkMediaInfoSheet(controller: PlayerEngineController?, sourceHost: String?, onDismiss: () -> Unit) {
    var raw by remember { mutableStateOf<ForkMediaRaw?>(null) }
    LaunchedEffect(controller) {
        if (controller == null) return@LaunchedEffect
        while (true) {
            try {
                val read = controller.forkMediaInfoRaw()
                if (read != raw) raw = read
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // an engine that cannot answer right now leaves the last values up
            }
            delay(1_000)
        }
    }
    val sections = remember(raw, sourceHost) { raw?.let { forkMediaInfoSections(it, sourceHost) }.orEmpty() }
    val shape = RoundedCornerShape(24.dp)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .clickable(indication = null, interactionSource = remember { MutableInteractionSource() }, onClick = onDismiss)
            .background(Color.Black.copy(alpha = 0.65f)),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .widthIn(max = 520.dp)
                .fillMaxWidth(0.9f)
                .heightIn(max = 560.dp)
                .clip(shape)
                .ambientLiquidGlass(
                    shape = shape,
                    tint = Color(0xFF16161B).copy(alpha = 0.74f),
                    fallback = Color(0xFF1E1E24),
                    blurRadius = 28.dp,
                    refractionHeight = 10.dp,
                    refractionAmount = 18.dp,
                    fallbackBrush = Brush.verticalGradient(listOf(Color(0xFF1E1E24), Color(0xFF0F0F12))),
                )
                .border(1.dp, Color.White.copy(alpha = 0.12f), shape)
                .clickable(indication = null, interactionSource = remember { MutableInteractionSource() }, onClick = {}),
        ) {
            Column(modifier = Modifier.padding(24.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(Res.string.fork_media_info_title),
                        color = Color.White,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.size(36.dp).background(Color.White.copy(alpha = 0.08f), RoundedCornerShape(18.dp)),
                    ) {
                        Icon(Icons.Rounded.Close, contentDescription = stringResource(Res.string.action_close), tint = Color.White, modifier = Modifier.size(18.dp))
                    }
                }
                HorizontalDivider(color = Color.White.copy(alpha = 0.1f))
                if (sections.isEmpty()) {
                    Box(Modifier.fillMaxWidth().padding(vertical = 48.dp), contentAlignment = Alignment.Center) {
                        Text(
                            text = stringResource(Res.string.fork_media_info_empty),
                            color = Color.White.copy(alpha = 0.55f),
                            fontSize = 15.sp,
                            textAlign = TextAlign.Center,
                        )
                    }
                } else {
                    Column(modifier = Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                        sections.forEach { ForkInfoSectionView(it) }
                    }
                }
            }
        }
    }
}

@Composable
private fun ForkInfoSectionView(section: ForkInfoSection) {
    val title = when (section.kind) {
        ForkSectionKind.General -> stringResource(Res.string.fork_media_info_section_general)
        ForkSectionKind.Video -> stringResource(Res.string.fork_media_info_section_video)
        ForkSectionKind.Audio -> stringResource(Res.string.fork_media_info_section_audio, section.number)
        ForkSectionKind.Subtitle -> stringResource(Res.string.fork_media_info_section_subtitle, section.number)
    }
    val yes = stringResource(Res.string.fork_media_info_yes)
    Row(verticalAlignment = Alignment.CenterVertically) {
        SectionHeader(title = title)
        if (section.selected) {
            Text(
                text = stringResource(Res.string.fork_media_info_selected),
                color = Color.White.copy(alpha = 0.55f),
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(start = 8.dp, top = 12.dp),
            )
        }
    }
    section.rows.forEach { row ->
        val value = when {
            row.flag -> yes
            row.key == ForkInfoKey.Decoding -> stringResource(
                if (row.value == "hardware") Res.string.fork_media_info_decoding_hardware else Res.string.fork_media_info_decoding_software,
            )
            else -> row.value
        }
        InfoRow(label = forkInfoLabel(row.key), value = value)
    }
}

@Composable
private fun forkInfoLabel(key: ForkInfoKey): String = stringResource(
    when (key) {
        ForkInfoKey.Container -> Res.string.fork_media_info_container
        ForkInfoKey.FileSize -> Res.string.fork_media_info_file_size
        ForkInfoKey.Bitrate -> Res.string.fork_media_info_bitrate
        ForkInfoKey.Duration -> Res.string.fork_media_info_duration
        ForkInfoKey.Source -> Res.string.fork_media_info_source
        ForkInfoKey.Codec -> Res.string.fork_media_info_codec
        ForkInfoKey.Profile -> Res.string.fork_media_info_profile
        ForkInfoKey.Resolution -> Res.string.fork_media_info_resolution
        ForkInfoKey.DisplayResolution -> Res.string.fork_media_info_display_resolution
        ForkInfoKey.FrameRate -> Res.string.fork_media_info_frame_rate
        ForkInfoKey.BitDepth -> Res.string.fork_media_info_bit_depth
        ForkInfoKey.DynamicRange -> Res.string.fork_media_info_dynamic_range
        ForkInfoKey.ColorSpace -> Res.string.fork_media_info_color_space
        ForkInfoKey.Decoder -> Res.string.fork_media_info_decoder
        ForkInfoKey.Decoding -> Res.string.fork_media_info_decoding
        ForkInfoKey.Channels -> Res.string.fork_media_info_channels
        ForkInfoKey.SampleRate -> Res.string.fork_media_info_sample_rate
        ForkInfoKey.Language -> Res.string.fork_media_info_language
        ForkInfoKey.Title -> Res.string.fork_media_info_track_title
        ForkInfoKey.Forced -> Res.string.fork_media_info_forced
        ForkInfoKey.Default -> Res.string.fork_media_info_default
        ForkInfoKey.External -> Res.string.fork_media_info_external
    },
)

/** The host of a network source, never the path or query (they can carry a token); null for a local file. */
internal fun forkHostOfUrl(url: String?): String? {
    val u = url?.trim() ?: return null
    val afterScheme = u.substringAfter("://", "").ifEmpty { return null }
    val scheme = u.substringBefore("://").lowercase()
    if (scheme == "file" || scheme == "content") return null
    val authority = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
    return authority.substringAfterLast('@').substringBefore(':').takeIf { it.isNotBlank() }
}
