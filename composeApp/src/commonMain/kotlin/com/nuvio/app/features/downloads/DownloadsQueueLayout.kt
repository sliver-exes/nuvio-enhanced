package com.nuvio.app.features.downloads

/**
 * Sizing rules for the rows of the downloads queue dialog. A row spends 24 dp on the checkbox, 40 dp on the
 * thumbnail and up to 3 x 32 dp on buttons, so on a 360 dp phone an indented episode row left ~50 dp for the
 * title; the thumbnail goes first when the row gets that tight.
 */
internal object QueueRowLayout {
    const val episodeIndentDp = 12f
    private const val CHECKBOX = 24f
    private const val THUMBNAIL = 40f
    private const val BUTTONS = 3 * 32f + 2 * 2f
    private const val GAP = 8f
    private const val MIN_TITLE = 96f

    /** [rowWidthDp] is the width inside the row's own padding. */
    fun showThumbnail(rowWidthDp: Float): Boolean =
        rowWidthDp - (CHECKBOX + THUMBNAIL + BUTTONS + 3 * GAP) >= MIN_TITLE

    fun titleWidth(rowWidthDp: Float, thumbnail: Boolean): Float {
        val fixed = CHECKBOX + BUTTONS + (if (thumbnail) THUMBNAIL + 3 * GAP else 2 * GAP)
        return rowWidthDp - fixed
    }
}
