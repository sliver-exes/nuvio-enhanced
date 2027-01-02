package com.nuvio.app.features.details.components

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DetailActionLayoutTest {
    private val button = 52f
    private val padding = 32f // 16 dp page padding on each side

    private fun rowWidth(screenDp: Float) = minOf(screenDp - padding, 420f)

    /** Widest the row can get: play min + gap + n slots + more, must never exceed the width. */
    private fun used(plan: DetailActionPlan, width: Float, pinned: Int = 0): Float =
        MIN_PLAY_WIDTH_DP + (1 + pinned + plan.inlineCount) * (button + DETAIL_ACTION_GAP_DP) + 0f

    @Test
    fun sixActionsAt360OverflowTheRest() {
        val width = rowWidth(360f)
        val plan = planDetailActions(width, button, actionCount = 6)
        assertEquals(2, plan.inlineCount)
        assertEquals(4, plan.overflowCount)
        assertTrue(used(plan, width) <= width)
    }

    @Test
    fun sixActionsAt411OverflowTheRest() {
        val width = rowWidth(411f)
        val plan = planDetailActions(width, button, actionCount = 6)
        assertEquals(3, plan.inlineCount)
        assertEquals(3, plan.overflowCount)
        assertTrue(used(plan, width) <= width)
    }

    @Test
    fun fewActionsStayInlineAt411() {
        val plan = planDetailActions(rowWidth(411f), button, actionCount = 3)
        assertTrue(plan.fitsInline)
        assertEquals(3, plan.inlineCount)
    }

    @Test
    fun pinnedActionTakesASlot() {
        val width = rowWidth(411f)
        val plan = planDetailActions(width, button, actionCount = 6, pinnedCount = 1)
        assertEquals(2, plan.inlineCount)
        assertTrue(used(plan, width, pinned = 1) <= width)
    }

    @Test
    fun tinyWidthPutsEverythingInMenu() {
        val plan = planDetailActions(120f, button, actionCount = 4)
        assertEquals(0, plan.inlineCount)
        assertEquals(4, plan.overflowCount)
    }

    @Test
    fun noActionsNoMore() {
        assertEquals(DetailActionPlan(0, 0), planDetailActions(328f, button, actionCount = 0))
    }

    @Test
    fun everyWidthFromNarrowToTabletFits() {
        var screen = 300f
        while (screen <= 900f) {
            val width = rowWidth(screen)
            for (count in 0..8) for (pinned in 0..1) {
                val plan = planDetailActions(width, button, count, pinned)
                assertEquals(count, plan.inlineCount + plan.overflowCount)
                if (plan.inlineCount > 0 || count > 0) {
                    assertTrue(used(plan, width, pinned) <= width || plan.inlineCount == 0, "screen=$screen count=$count pinned=$pinned")
                }
            }
            screen += 7f
        }
    }
}
