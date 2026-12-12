package com.nuvio.app.features.webresolver

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import com.nuvio.app.core.ui.NuvioBottomSheetActionRow
import com.nuvio.app.core.ui.NuvioModalBottomSheet
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.dismissNuvioBottomSheet
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.ui.nuvioSafeBottomPadding
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_cancel
import nuvio.composeapp.generated.resources.web_resolver_message
import nuvio.composeapp.generated.resources.web_resolver_open
import nuvio.composeapp.generated.resources.web_resolver_title
import org.jetbrains.compose.resources.stringResource

/** Compact prompt shown when a source answered with a web page; Open leads to [WebResolverScreen]. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WebResolverSheet(
    onOpen: () -> Unit,
    onDismiss: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()

    fun dismissAfter(action: () -> Unit) {
        action()
        scope.launch { dismissNuvioBottomSheet(sheetState = sheetState, onDismiss = onDismiss) }
    }

    NuvioModalBottomSheet(
        onDismissRequest = { scope.launch { dismissNuvioBottomSheet(sheetState = sheetState, onDismiss = onDismiss) } },
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = nuvioSafeBottomPadding(tokens.spacing.screenHorizontal)),
        ) {
            Text(
                text = stringResource(Res.string.web_resolver_title),
                style = MaterialTheme.typography.titleLarge,
                color = tokens.colors.textPrimary,
                modifier = Modifier.padding(horizontal = tokens.spacing.screenHorizontal, vertical = NuvioTokens.Space.s8),
            )
            Text(
                text = stringResource(Res.string.web_resolver_message),
                style = MaterialTheme.typography.bodyMedium,
                color = tokens.colors.textSecondary,
                modifier = Modifier.padding(horizontal = tokens.spacing.screenHorizontal, vertical = NuvioTokens.Space.s4),
            )
            NuvioBottomSheetActionRow(
                icon = Icons.Rounded.Language,
                title = stringResource(Res.string.web_resolver_open),
                onClick = { dismissAfter(onOpen) },
            )
            NuvioBottomSheetActionRow(
                icon = Icons.Rounded.Close,
                title = stringResource(Res.string.action_cancel),
                onClick = { dismissAfter {} },
            )
        }
    }
}
