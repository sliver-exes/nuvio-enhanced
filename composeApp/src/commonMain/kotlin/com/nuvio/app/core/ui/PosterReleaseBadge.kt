package com.nuvio.app.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp

/**
 * Compact pill on a poster corner for titles that are not out yet, e.g. "Mar 2027".
 * Sits top-start so it never collides with the watched badge at top-end.
 */
@Composable
fun BoxScope.NuvioPosterReleaseBadge(
    text: String?,
    modifier: Modifier = Modifier,
    padding: Dp = NuvioTokens.Space.s6,
) {
    if (text.isNullOrBlank()) return
    val tokens = MaterialTheme.nuvio
    Row(
        modifier = modifier
            .align(Alignment.TopStart)
            .padding(padding)
            .clip(tokens.shapes.chip)
            .background(Color.Black.copy(alpha = 0.62f))
            .padding(horizontal = NuvioTokens.Space.s6, vertical = NuvioTokens.Space.s3),
        horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s3),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.Schedule,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(NuvioTokens.Icon.xs),
        )
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
