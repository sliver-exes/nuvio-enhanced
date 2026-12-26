package com.nuvio.app.features.rclone

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogSurface
import com.nuvio.app.core.ui.NuvioAsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_cancel
import nuvio.composeapp.generated.resources.action_play
import nuvio.composeapp.generated.resources.rclone_art_apply_folder
import nuvio.composeapp.generated.resources.rclone_art_kind_anime
import nuvio.composeapp.generated.resources.rclone_art_kind_movie
import nuvio.composeapp.generated.resources.rclone_art_kind_series
import nuvio.composeapp.generated.resources.rclone_art_lookup
import nuvio.composeapp.generated.resources.rclone_art_more
import nuvio.composeapp.generated.resources.rclone_art_no_info
import nuvio.composeapp.generated.resources.rclone_art_no_results
import nuvio.composeapp.generated.resources.rclone_art_not_this
import nuvio.composeapp.generated.resources.rclone_art_search_failed
import nuvio.composeapp.generated.resources.rclone_art_search_hint
import nuvio.composeapp.generated.resources.rclone_art_setting_lookup
import nuvio.composeapp.generated.resources.rclone_art_setting_lookup_hint
import nuvio.composeapp.generated.resources.rclone_art_setting_mobile
import nuvio.composeapp.generated.resources.rclone_art_setting_thumbs
import nuvio.composeapp.generated.resources.rclone_art_setting_thumbs_hint
import org.jetbrains.compose.resources.stringResource

/** A video of the folder on screen: its art (sidecar, online poster or thumbnail), a menu and a tap to play. */
@Composable
internal fun RcloneVideoRow(
    remote: String,
    folder: String,
    video: RcloneVideo,
    listing: RcloneFolder,
    onPlay: () -> Unit,
) {
    val request = remember(remote, folder, video, listing) { ArtRequest(remote, folder, video, listing) }
    val version by RcloneArt.version.collectAsStateWithLifecycle()
    // Runs only while the row is on screen: scrolling away cancels the lookup or the frame grab.
    val info by produceState(RcloneArtInfo.None, request, version) {
        value = try {
            RcloneArt.resolve(request)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            RcloneArtInfo.None
        }
    }
    var menu by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 3.dp)
            .clickable(onClick = onPlay),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 10.dp, top = 8.dp, bottom = 8.dp, end = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ArtBox(info)
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = info.title ?: video.name,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val detail = listOfNotNull(
                    video.name.takeIf { info.matched },
                    formatRcloneSize(video.size).ifEmpty { null },
                ).joinToString(" · ")
                if (detail.isNotEmpty()) {
                    Text(
                        text = detail,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Box {
                IconButton(onClick = { menu = true }) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = stringResource(Res.string.rclone_art_more),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(Res.string.action_play)) },
                        onClick = {
                            menu = false
                            onPlay()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(Res.string.rclone_art_lookup)) },
                        onClick = {
                            menu = false
                            scope.launch { RcloneArt.requestLookup(request) }
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(Res.string.rclone_art_not_this)) },
                        onClick = {
                            menu = false
                            RcloneArt.openFix(request)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun ArtBox(info: RcloneArtInfo) {
    Box(
        modifier = Modifier
            .size(64.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
        contentAlignment = Alignment.Center,
    ) {
        val image = info.image
        val poster = info.posterUrl
        when {
            image != null -> Image(
                bitmap = image,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )

            poster != null -> NuvioAsyncImage(
                imageUrl = poster,
                contentDescription = "",
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )

            else -> Icon(
                imageVector = Icons.Rounded.Movie,
                contentDescription = null,
                modifier = Modifier.size(22.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** "Not this?": search both sources, pick the right title for this file or its folder. */
@Composable
internal fun RcloneFixDialogHost() {
    val target by RcloneArt.fixTarget.collectAsStateWithLifecycle()
    target?.let { request -> FixDialog(request, onDismiss = RcloneArt::closeFix) }
}

@Composable
private fun FixDialog(request: ArtRequest, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val parsed = remember(request) { RcloneLookupNames.query(request.path, RcloneNameParser.parse(request.video.name)) }
    var query by rememberSaveable(request.path) { mutableStateOf(parsed.title) }
    var wholeFolder by rememberSaveable(request.path) { mutableStateOf(parsed.isEpisode) }
    var results by remember { mutableStateOf<List<ArtCandidate>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }

    fun search() {
        scope.launch {
            busy = true
            failed = false
            results = try {
                RcloneArt.search(query)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed = true
                null
            }
            busy = false
        }
    }
    LaunchedEffect(request.path) { search() }

    fun pick(candidate: ArtCandidate?) {
        scope.launch {
            RcloneArt.choose(request, candidate, wholeFolder)
            onDismiss()
        }
    }

    DialogSurface(onDismissRequest = onDismiss, title = stringResource(Res.string.rclone_art_not_this), message = request.video.name) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text(stringResource(Res.string.rclone_art_search_hint)) },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { search() }),
        )
        Row(
            modifier = Modifier.fillMaxWidth().clickable { wholeFolder = !wholeFolder },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(checked = wholeFolder, onCheckedChange = { wholeFolder = it })
            Text(
                text = stringResource(Res.string.rclone_art_apply_folder),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        val found = results
        when {
            busy -> Box(modifier = Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
            }

            failed -> Text(
                text = stringResource(Res.string.rclone_art_search_failed),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            found != null && found.isEmpty() -> Text(
                text = stringResource(Res.string.rclone_art_no_results),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            found != null -> Column(
                modifier = Modifier.fillMaxWidth().heightIn(max = 300.dp).verticalScroll(rememberScrollState()),
            ) {
                found.forEach { candidate -> CandidateRow(candidate, onClick = { pick(candidate) }) }
            }
        }
        TextButton(onClick = { pick(null) }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(Res.string.rclone_art_no_info))
        }
        DialogButtons {
            DialogButton(text = stringResource(Res.string.action_cancel), onClick = onDismiss)
        }
    }
}

@Composable
private fun CandidateRow(candidate: ArtCandidate, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(width = 40.dp, height = 56.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
        ) {
            candidate.posterUrl?.let {
                NuvioAsyncImage(
                    imageUrl = it,
                    contentDescription = "",
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = candidate.title,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val kind = when (candidate.media) {
                ArtMedia.Movie -> stringResource(Res.string.rclone_art_kind_movie)
                ArtMedia.Tv -> stringResource(Res.string.rclone_art_kind_series)
                ArtMedia.Anime -> stringResource(Res.string.rclone_art_kind_anime)
            }
            Text(
                text = listOfNotNull(candidate.year?.toString(), kind).joinToString(" · "),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** The three art switches of the settings dialog. */
@Composable
internal fun ArtSettingsRows(
    autoLookup: Boolean,
    thumbnails: Boolean,
    thumbsOnMobileData: Boolean,
    onChange: (autoLookup: Boolean, thumbnails: Boolean, thumbsOnMobileData: Boolean) -> Unit,
) {
    SwitchRow(stringResource(Res.string.rclone_art_setting_lookup), stringResource(Res.string.rclone_art_setting_lookup_hint), autoLookup) {
        onChange(it, thumbnails, thumbsOnMobileData)
    }
    SwitchRow(stringResource(Res.string.rclone_art_setting_thumbs), stringResource(Res.string.rclone_art_setting_thumbs_hint), thumbnails) {
        onChange(autoLookup, it, thumbsOnMobileData)
    }
    if (thumbnails) {
        SwitchRow(stringResource(Res.string.rclone_art_setting_mobile), null, thumbsOnMobileData) {
            onChange(autoLookup, thumbnails, it)
        }
    }
}

@Composable
private fun SwitchRow(title: String, hint: String?, checked: Boolean, onChecked: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable { onChecked(!checked) },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(text = title, style = MaterialTheme.typography.bodyMedium)
            if (hint != null) {
                Text(
                    text = hint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Switch(checked = checked, onCheckedChange = onChecked)
    }
}
