package com.nuvio.app.features.rclone

import android.app.Application
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.features.library.LibrarySortOption
import com.nuvio.app.features.library.LibraryWatchedFilter
import com.nuvio.app.features.library.buildCloudProjection
import com.nuvio.app.features.library.buildCloudSections
import com.nuvio.app.features.library.libraryVerticalContent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private fun hit(path: String) = RcloneLiveLogic.hitFor("Nuvio", path, 1000L)

/**
 * Discover > Cloud draws poster cards in every view: the list of remotes, a folder, the Titles view and a search. Each test
 * builds the state, takes the cards the screen would take ([cloudGridCards]), and renders them through the grid composable the
 * Downloaded page and the Discover catalogs use ([libraryVerticalContent]); every card's name must be on screen, and the
 * number of cards that reach the grid equals the number of entries in the view.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RcloneDiscoverCardsUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val hits = listOf(hit("Course/Dune (2021).mkv"), hit("Course/Show.S01E01.mkv"), hit("Course/Show.S01E02.mkv"))

    private fun render(state: RcloneDiscoverState, runs: Map<String, IndexRunState> = emptyMap(), expected: Int): List<CloudCard> {
        val view = cloudGridView(state, cloudTitlesMode(state, runs))
        val cards = cloudGridCards(state, view).cards
        assertEquals(expected, cards.size)
        val projection = buildCloudProjection(
            sections = buildCloudSections(cards) { null },
            selectedType = null,
            sortOption = LibrarySortOption.DEFAULT,
            selectedGenre = null,
            selectedYear = null,
            watchedFilter = LibraryWatchedFilter.ALL,
            isWatched = { false },
        )
        assertEquals(expected, projection.entries.size)
        compose.setContent {
            NuvioTheme {
                LazyColumn {
                    libraryVerticalContent(
                        projection = projection,
                        columns = 4,
                        releaseInfoFor = { it.releaseInfo.orEmpty() },
                        watchedKeys = emptySet(),
                        fullyWatchedSeriesKeys = emptySet(),
                        posterPattern = "",
                        onPosterClick = {},
                        onPosterLongClick = { _, _ -> },
                    )
                }
            }
        }
        return cards
    }

    private fun assertCardsDrawn(cards: List<CloudCard>) {
        assertTrue(cards.isNotEmpty())
        for (card in cards) compose.onNodeWithText(card.title).assertExists()
    }

    @Test
    fun theRootDrawsOneCardPerRemote() {
        val state = RcloneDiscoverState(activeRemotes = listOf("Nuvio"), view = CloudFolderView(listOf("Nuvio"), emptyList()))
        assertCardsDrawn(render(state, expected = 1))
    }

    @Test
    fun aFolderDrawsFolderMovieAndSeriesCards() {
        val state = RcloneDiscoverState(
            activeRemotes = listOf("Nuvio"), path = "Nuvio/Course",
            view = CloudFolderView(listOf("Recordings", "Notes"), hits.take(2)),
        )
        assertCardsDrawn(render(state, expected = 4))
    }

    @Test
    fun theTitlesViewDrawsSeriesAndMovieCards() {
        val state = RcloneDiscoverState(activeRemotes = listOf("Nuvio"), path = "Nuvio/Course", titlesMode = true, titles = RcloneTitles.group(hits))
        assertCardsDrawn(render(state, mapOf("Nuvio" to IndexRunState.Idle), expected = 2))
    }

    @Test
    fun aSearchDrawsItsResultsAsCards() {
        val found = RcloneCloudLibrary.build(hits, emptyList(), listOf("Nuvio"), RcloneBrowseState())
        val state = RcloneDiscoverState(activeRemotes = listOf("Nuvio"), path = "Nuvio/Course", query = "dune", searchCards = found)
        assertCardsDrawn(render(state, expected = found.size))
    }
}
