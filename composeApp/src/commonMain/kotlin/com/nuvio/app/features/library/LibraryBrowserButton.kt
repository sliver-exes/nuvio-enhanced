package com.nuvio.app.features.library

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.browser_title
import org.jetbrains.compose.resources.stringResource

/** Globe icon beside Downloads in the Library top bar: opens the in-app browser. */
@Composable
internal fun LibraryBrowserButton(onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        Icon(
            imageVector = Icons.Rounded.Language,
            contentDescription = stringResource(Res.string.browser_title),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
