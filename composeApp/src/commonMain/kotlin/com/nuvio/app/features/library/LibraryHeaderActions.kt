package com.nuvio.app.features.library

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.LocalHeaderActionsBudget
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.details_actions_menu_label
import org.jetbrains.compose.resources.stringResource

/** Edge of one Library header icon button (was the 48 dp default; 40 dp is the app's compact icon button, see OpenDownloadsFolderButton). */
internal const val LIBRARY_HEADER_BUTTON_DP = 40f
internal const val LIBRARY_HEADER_ICON_DP = 22f
/** Gap between header icons; matches the 4 dp NuvioScreenHeader spaces its actions by. */
internal const val LIBRARY_HEADER_GAP_DP = 4f

internal data class LibraryHeaderPlan(val inlineCount: Int, val overflowCount: Int) {
    val fitsInline: Boolean get() = overflowCount == 0
}

/**
 * @param budgetDp width the actions may use.
 * @param actionCount icons that can move into the menu.
 * @param pinnedCount icons that always stay in the row (Add list, Downloads).
 */
internal fun planLibraryHeaderActions(
    budgetDp: Float,
    actionCount: Int,
    pinnedCount: Int,
    buttonDp: Float = LIBRARY_HEADER_BUTTON_DP,
    gapDp: Float = LIBRARY_HEADER_GAP_DP,
): LibraryHeaderPlan {
    if (actionCount <= 0) return LibraryHeaderPlan(0, 0)
    val slot = buttonDp + gapDp
    // n buttons take n * slot - gap.
    if ((actionCount + pinnedCount) * slot - gapDp <= budgetDp) return LibraryHeaderPlan(actionCount, 0)
    // Otherwise the more button takes a slot next to the pinned ones.
    val free = budgetDp + gapDp - (pinnedCount + 1) * slot
    val fit = if (free <= 0f) 0 else (free / slot).toInt()
    val inline = minOf(fit, actionCount)
    return LibraryHeaderPlan(inline, actionCount - inline)
}

internal class LibraryHeaderAction(
    val key: String,
    val label: String,
    val icon: ImageVector,
    val onClick: () -> Unit,
)

@Composable
internal fun LibraryHeaderIconButton(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    IconButton(onClick = onClick, modifier = modifier.size(LIBRARY_HEADER_BUTTON_DP.dp)) {
        Crossfade(targetState = icon, animationSpec = tween(durationMillis = 140), label = "libraryHeaderIcon") { shown ->
            Icon(
                imageVector = shown,
                contentDescription = label,
                modifier = Modifier.size(LIBRARY_HEADER_ICON_DP.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * The Library header icons: as many as fit next to the full title stay in the row, the rest move into a more menu
 * (same idea as the details action row). the [leading] (Add list) and [trailing] (Downloads) icons are never moved.
 */
@Composable
internal fun LibraryHeaderActions(
    actions: List<LibraryHeaderAction>,
    pinnedCount: Int,
    leading: @Composable () -> Unit,
    trailing: @Composable () -> Unit,
    moreLabel: String = stringResource(Res.string.details_actions_menu_label),
) {
    val budget = LocalHeaderActionsBudget.current
    val plan = if (budget == null) {
        LibraryHeaderPlan(actions.size, 0)
    } else {
        planLibraryHeaderActions(budget.value, actions.size, pinnedCount)
    }
    var menuOpen by remember { mutableStateOf(false) }
    Row(
        horizontalArrangement = Arrangement.spacedBy(LIBRARY_HEADER_GAP_DP.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading()
        actions.take(plan.inlineCount).forEach { action ->
            LibraryHeaderIconButton(action.label, action.icon, action.onClick)
        }
        if (!plan.fitsInline) {
            Box(modifier = Modifier.wrapContentSize()) {
                LibraryHeaderIconButton(
                    label = moreLabel,
                    icon = Icons.Rounded.MoreVert,
                    onClick = { menuOpen = true },
                )
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    actions.drop(plan.inlineCount).forEach { action ->
                        DropdownMenuItem(
                            text = { Text(action.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            leadingIcon = { Icon(imageVector = action.icon, contentDescription = null, modifier = Modifier.size(LIBRARY_HEADER_ICON_DP.dp)) },
                            onClick = {
                                menuOpen = false
                                action.onClick()
                            },
                        )
                    }
                }
            }
        }
        trailing()
    }
}
