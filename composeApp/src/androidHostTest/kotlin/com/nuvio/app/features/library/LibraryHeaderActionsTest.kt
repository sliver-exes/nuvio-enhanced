package com.nuvio.app.features.library

import android.app.Application
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.NuvioScreenHeader
import com.nuvio.app.core.ui.NuvioTheme
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LibraryHeaderActionsTest {
    @get:Rule
    val compose = createComposeRule()

    // --- planner -----------------------------------------------------------------------------

    @Test
    fun everythingStaysInlineWhenItFits() {
        // 5 movable + Downloads = 6 buttons: 6 * 44 - 4 = 260 dp.
        assertEquals(LibraryHeaderPlan(5, 0), planLibraryHeaderActions(260f, actionCount = 5, pinnedCount = 1))
    }

    @Test
    fun oneDpShortFoldsIntoTheMenuAndKeepsTheMoreSlot() {
        val plan = planLibraryHeaderActions(259f, actionCount = 5, pinnedCount = 1)
        // 259 + 4 - 2 slots (Downloads + more) * 44 = 175 -> 3 more icons.
        assertEquals(LibraryHeaderPlan(3, 2), plan)
    }

    @Test
    fun planNeverUsesMoreThanTheBudget() {
        for (budget in 0..400) {
            for (count in 0..7) {
                for (pinned in 0..2) {
                    val plan = planLibraryHeaderActions(budget.toFloat(), count, pinned)
                    assertEquals(count, plan.inlineCount + plan.overflowCount)
                    val buttons = plan.inlineCount + pinned + (if (plan.overflowCount > 0) 1 else 0)
                    val used = buttons * (LIBRARY_HEADER_BUTTON_DP + LIBRARY_HEADER_GAP_DP) - LIBRARY_HEADER_GAP_DP
                    // Too small a budget even for the pinned icons + more cannot be helped; anything bigger must fit.
                    if (budget >= (pinned + 1) * 44 - 4) assertTrue(used <= budget, "budget=$budget count=$count pinned=$pinned used=$used")
                }
            }
        }
    }

    @Test
    fun buttonStaysATouchTarget() {
        assertTrue(LIBRARY_HEADER_BUTTON_DP >= 40f)
    }

    // --- real header: Library > Downloaded, six icons ---------------------------------------

    @Test
    @Config(qualifiers = "w360dp-h800dp")
    fun downloadedTitleIsFullAndNothingClippedAt360() = checkHeader(360)

    @Test
    @Config(qualifiers = "w411dp-h900dp")
    fun downloadedTitleIsFullAndNothingClippedAt411() = checkHeader(411)

    private fun checkHeader(widthDp: Int) {
        val labels = listOf("Layout", "Calendar", "Folder", "Queue", "Browser")
        val icons = listOf(Icons.Rounded.GridView, Icons.Rounded.CalendarMonth, Icons.Rounded.Folder, Icons.Rounded.Schedule, Icons.Rounded.Language)
        compose.setContent {
            NuvioTheme(darkTheme = true) {
                NuvioScreenHeader(
                    title = "Downloads",
                    modifier = Modifier.padding(horizontal = 16.dp),
                    reserveTitleForActions = true,
                    actions = {
                        LibraryHeaderActions(
                            actions = labels.mapIndexed { i, l -> LibraryHeaderAction(l, l, icons[i]) {} },
                            pinnedCount = 1,
                            leading = {},
                            trailing = { LibraryHeaderIconButton("Downloads button", Icons.Rounded.Language, {}) },
                            moreLabel = "More",
                        )
                    },
                )
            }
        }
        compose.waitForIdle()

        val title = compose.onNodeWithText("Downloads").fetchSemanticsNode()
        val layout = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        title.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layout)
        val result = layout.single()
        assertEquals(1, result.lineCount)
        assertFalse(result.hasVisualOverflow, "title is cut at $widthDp dp")
        assertFalse(result.isLineEllipsized(0), "title is ellipsized at $widthDp dp")

        val titleRight = title.boundsInRoot.right
        val shown = (labels + listOf("More", "Downloads button")).flatMap { label ->
            compose.onAllNodesWithContentDescription(label).fetchSemanticsNodes().map { label to it.boundsInRoot }
        }
        assertTrue(shown.any { it.first == "Downloads button" })
        val pxPerDp = compose.density.density
        shown.forEach { (label, b) ->
            assertTrue(b.left >= 0f && b.right <= widthDp * pxPerDp + 0.5f, "$label clipped at $widthDp dp: $b")
            assertTrue(b.left >= titleRight - 0.5f, "$label overlaps the title at $widthDp dp")
            assertTrue(b.width >= LIBRARY_HEADER_BUTTON_DP * pxPerDp - 0.5f, "$label tap target too small: ${b.width}")
        }
        // Whatever is not in the row is in the menu: every action is either visible or reachable through More.
        val inline = shown.count { it.first in labels }
        val hasMore = shown.any { it.first == "More" }
        assertTrue(inline == labels.size || hasMore, "icons hidden without a More button at $widthDp dp")
    }
}
