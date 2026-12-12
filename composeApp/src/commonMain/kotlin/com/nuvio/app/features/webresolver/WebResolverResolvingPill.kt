package com.nuvio.app.features.webresolver

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.nuvio
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_cancel
import nuvio.composeapp.generated.resources.web_resolver_resolving
import org.jetbrains.compose.resources.stringResource

/** Compact "Resolving link..." indicator shown while the automatic tiers run; the close button cancels them. */
@Composable
internal fun WebResolverResolvingPill(onCancel: () -> Unit, modifier: Modifier = Modifier) {
    val tokens = MaterialTheme.nuvio
    Row(
        modifier = modifier
            .navigationBarsPadding()
            .padding(bottom = NuvioTokens.Space.s8)
            .clip(CircleShape)
            .background(tokens.colors.surfaceElevated)
            .padding(start = NuvioTokens.Space.s8),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(16.dp),
            strokeWidth = 2.dp,
            color = tokens.colors.accent,
        )
        Text(
            text = stringResource(Res.string.web_resolver_resolving),
            style = MaterialTheme.typography.bodyMedium,
            color = tokens.colors.textPrimary,
            modifier = Modifier.padding(horizontal = NuvioTokens.Space.s8),
        )
        IconButton(onClick = onCancel, modifier = Modifier.size(36.dp)) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = stringResource(Res.string.action_cancel),
                tint = tokens.colors.textSecondary,
            )
        }
    }
}
