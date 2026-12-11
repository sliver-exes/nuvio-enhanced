package com.nuvio.app.features.updater

import android.app.Application
import android.content.Context
import android.content.pm.ApplicationInfo
import com.nuvio.app.core.build.AppVersionConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withContext
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AppUpdaterControllerTest {
    private lateinit var scope: CoroutineScope
    private lateinit var preferences: UpdatePreferences

    @BeforeTest
    fun initialize() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("nuvio_updater", Context.MODE_PRIVATE).edit().clear().commit()
        context.applicationInfo.flags = context.applicationInfo.flags or ApplicationInfo.FLAG_DEBUGGABLE
        AndroidAppUpdaterPlatform.initialize(context)
        preferences = UpdatePreferences("1.1.0")
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    }

    @AfterTest
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun forcedChecksDoNotOfferEqualOrOlderVersions() {
        listOf(AppVersionConfig.VERSION_NAME, "0.0.0").forEach { tag ->
            val controller = controller { Result.success(update(tag)) }
            controller.checkForUpdates(force = true, showNoUpdateFeedback = false)

            assertFalse(controller.uiState.value.isUpdateAvailable)
            assertFalse(controller.uiState.value.showDialog)
            assertNull(controller.uiState.value.update)
        }
    }

    @Test
    fun manualChecksCanShowAnIgnoredNewerRelease() {
        AppUpdaterPlatform.setIgnoredTag("999.0.0")
        val controller = controller { Result.success(update("999.0.0")) }

        controller.checkForUpdates(force = false, showNoUpdateFeedback = false)
        assertFalse(controller.uiState.value.showDialog)
        controller.checkForUpdates(force = true, showNoUpdateFeedback = false)
        assertTrue(controller.uiState.value.showDialog)
        assertTrue(controller.uiState.value.isUpdateAvailable)
    }

    @Test
    fun skippedVersionHidesBannerUntilANewerTagAppears() {
        val controller = controller { Result.success(update("999.0.0")) }
        controller.checkForUpdates(force = false, showNoUpdateFeedback = false)
        controller.ignoreThisVersion()
        assertNull(controller.uiState.value.update)
        assertFalse(controller.uiState.value.showDialog)

        controller.checkForUpdates(force = false, showNoUpdateFeedback = false)
        assertNull(controller.uiState.value.update)
        assertFalse(controller.uiState.value.isUpdateAvailable)

        val newer = controller { Result.success(update("999.1.0")) }
        newer.checkForUpdates(force = false, showNoUpdateFeedback = false)
        assertTrue(newer.uiState.value.isUpdateAvailable)
    }

    @Test
    fun automaticPromptShowsOnceThenStaysQuietInTheSameProcess() {
        val session = UpdatePromptSession()
        val first = controller(session) { Result.success(update("999.0.0")) }
        first.checkForUpdates(force = false, showNoUpdateFeedback = false)
        assertTrue(first.uiState.value.showDialog)

        first.dismissDialog()
        first.checkForUpdates(force = false, showNoUpdateFeedback = false)
        assertFalse(first.uiState.value.showDialog)

        // Activity recreation builds a new controller inside the same process.
        val recreated = controller(session) { Result.success(update("999.0.0")) }
        recreated.checkForUpdates(force = false, showNoUpdateFeedback = false)
        assertFalse(recreated.uiState.value.showDialog)

        // The explicit "Check for updates" action still shows the result.
        recreated.checkForUpdates(force = true, showNoUpdateFeedback = true)
        assertTrue(recreated.uiState.value.showDialog)
    }

    @Test
    fun coldStartPromptsAgainWhenUpdateStillExists() {
        val dismissed = controller(UpdatePromptSession()) { Result.success(update("999.0.0")) }
        dismissed.checkForUpdates(force = false, showNoUpdateFeedback = false)
        dismissed.dismissDialog()

        val coldStart = controller(UpdatePromptSession()) { Result.success(update("999.0.0")) }
        coldStart.checkForUpdates(force = false, showNoUpdateFeedback = false)
        assertTrue(coldStart.uiState.value.showDialog)
    }

    @Test
    fun channelChangeDiscardsPendingUpdate() {
        val controller = controller { Result.success(update("999.0.0")) }
        controller.checkForUpdates(force = true, showNoUpdateFeedback = false)
        assertTrue(controller.uiState.value.showDialog)

        preferences.setChannel(UpdateChannel.BETA)

        assertEquals(AppUpdaterUiState(updateChannel = UpdateChannel.BETA), controller.uiState.value)
    }

    @Test
    fun channelChangeChecksNewChannelAndIgnoresLateResults() {
        val context = RuntimeEnvironment.getApplication()
        context.applicationInfo.flags = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE.inv()
        val oldResult = CompletableDeferred<Result<AppUpdate>>()
        val requestedChannels = mutableListOf<UpdateChannel>()
        val controller = controller { channel ->
            requestedChannels += channel
            if (channel == UpdateChannel.STABLE) {
                withContext(NonCancellable) { oldResult.await() }
            } else {
                Result.success(update("999.0.0-beta.1"))
            }
        }
        controller.checkForUpdates(force = false, showNoUpdateFeedback = false)
        preferences.setChannel(UpdateChannel.BETA)
        oldResult.complete(Result.success(update("999.0.0")))

        assertEquals(listOf(UpdateChannel.STABLE, UpdateChannel.BETA), requestedChannels)
        assertEquals(UpdateChannel.BETA, controller.uiState.value.updateChannel)
        assertEquals("999.0.0-beta.1", controller.uiState.value.update?.tag)
        assertTrue(controller.uiState.value.showDialog)
        assertFalse(controller.uiState.value.isChecking)
    }

    @Test
    fun noEligibleReleaseDoesNotOpenErrorDialog() {
        val controller = controller { Result.failure(NoChannelReleaseException()) }
        controller.checkForUpdates(force = true, showNoUpdateFeedback = false)

        assertFalse(controller.uiState.value.showDialog)
        assertFalse(controller.uiState.value.isChecking)
        assertNull(controller.uiState.value.errorMessage)
    }

    @Test
    fun channelChangeCancelsDebugDownloadAndClearsItsState() {
        val controller = controller { error("Debug channel changes should not check for updates") }
        controller.showDebugTestUpdate()
        controller.downloadUpdate()
        assertTrue(controller.uiState.value.isDownloading)

        preferences.setChannel(UpdateChannel.BETA)

        assertEquals(AppUpdaterUiState(updateChannel = UpdateChannel.BETA), controller.uiState.value)
    }

    private fun controller(
        session: UpdatePromptSession = UpdatePromptSession(),
        fetch: suspend (UpdateChannel) -> Result<AppUpdate>,
    ) = AppUpdaterController(scope, preferences, session, fetch)

    private fun update(tag: String) = AppUpdate(
        tag = tag,
        title = tag,
        notes = "",
        releaseUrl = null,
        assetName = "app.apk",
        assetUrl = "https://example.com/app.apk",
        assetSizeBytes = null,
    )
}
