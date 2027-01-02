package com.nuvio.app.features.details.components

/**
 * How the details action row spends its width.
 *
 * The row is: play (never narrower than [MIN_PLAY_WIDTH_DP]), an optional pinned action, the
 * secondary actions and the "more" button. [inlineCount] secondary actions fit next to the play
 * button; when there are more actions than that, [overflowCount] of them live in the more menu
 * instead of running off the screen edge.
 */
internal data class DetailActionPlan(
    val inlineCount: Int,
    val overflowCount: Int,
) {
    /** True when every action fits inline, so "more" expands the row in place. */
    val fitsInline: Boolean get() = overflowCount == 0
}

internal const val DETAIL_ACTION_GAP_DP = 12f
internal const val MIN_PLAY_WIDTH_DP = 96f

/**
 * @param availableWidthDp width the row may use.
 * @param buttonDp edge of one round action button.
 * @param actionCount secondary actions the screen offers (after platform/device filtering).
 * @param pinnedCount round buttons that are always visible besides play and more (0 or 1).
 */
internal fun planDetailActions(
    availableWidthDp: Float,
    buttonDp: Float,
    actionCount: Int,
    pinnedCount: Int = 0,
    gapDp: Float = DETAIL_ACTION_GAP_DP,
    minPlayDp: Float = MIN_PLAY_WIDTH_DP,
): DetailActionPlan {
    if (actionCount <= 0) return DetailActionPlan(inlineCount = 0, overflowCount = 0)
    val slot = buttonDp + gapDp
    // play + (gap + more) + pinned slots; what is left is shared by the inline actions.
    val free = availableWidthDp - minPlayDp - slot - pinnedCount * slot
    val fit = if (free <= 0f) 0 else (free / slot).toInt()
    val inline = minOf(fit, actionCount)
    return DetailActionPlan(inlineCount = inline, overflowCount = actionCount - inline)
}
