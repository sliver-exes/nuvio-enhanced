package com.nuvio.app.features.library

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Language
import androidx.compose.runtime.Composable
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.browser_title
import org.jetbrains.compose.resources.stringResource

/** Globe icon in the Library top bar: opens the in-app browser. Folds into the header's more menu on narrow screens. */
@Composable
internal fun libraryBrowserAction(onClick: () -> Unit): LibraryHeaderAction =
    LibraryHeaderAction(
        key = "browser",
        label = stringResource(Res.string.browser_title),
        icon = Icons.Rounded.Language,
        onClick = onClick,
    )
