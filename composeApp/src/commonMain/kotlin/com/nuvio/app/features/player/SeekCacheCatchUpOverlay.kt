package com.nuvio.app.features.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.features.downloads.SeekCacheState
import com.nuvio.app.features.downloads.SeekCaches
import kotlinx.coroutines.flow.MutableStateFlow
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.player_seek_caching
import org.jetbrains.compose.resources.stringResource

private val NO_CACHE = MutableStateFlow(SeekCacheState())

/**
 * Progress of a seek cache that is streaming through bytes it already passed to reach the playhead
 * (a backward seek beyond a rolling window, or a long skip ahead). Nothing is drawn otherwise.
 */
@Composable
internal fun SeekCacheCatchUpOverlay(sourceUrl: String, modifier: Modifier = Modifier) {
    val state = remember(sourceUrl) { SeekCaches.session(sourceUrl)?.state ?: NO_CACHE }
    val progress = state.collectAsStateWithLifecycle().value.catchUp ?: return
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            Modifier.clip(RoundedCornerShape(12.dp)).background(Color.Black.copy(alpha = 0.7f)).padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(stringResource(Res.string.player_seek_caching), color = Color.White)
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.padding(top = 8.dp).width(160.dp))
        }
    }
}
