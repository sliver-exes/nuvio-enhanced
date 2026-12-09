package com.nuvio.app.features.downloads

import com.nuvio.app.features.notifications.EpisodeReleaseNotificationPlatform
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.downloads_live_completed
import nuvio.composeapp.generated.resources.downloads_live_completed_episode
import nuvio.composeapp.generated.resources.downloads_live_failed
import org.jetbrains.compose.resources.getString
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationState
import platform.UserNotifications.UNAuthorizationStatusNotDetermined
import platform.UserNotifications.UNMutableNotificationContent
import platform.UserNotifications.UNNotificationRequest
import platform.UserNotifications.UNUserNotificationCenter
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import kotlin.coroutines.resume

/** Local notification when a download finishes or fails while the app is not in the foreground. */
internal object DownloadFinishNotifier {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var permissionAsked = false

    fun requestPermissionIfNeeded() {
        if (permissionAsked) return
        permissionAsked = true
        scope.launch {
            if (isNotDetermined()) EpisodeReleaseNotificationPlatform.requestAuthorization()
        }
    }

    fun notify(events: List<DownloadFinishEvent>) {
        events.forEach { event ->
            scope.launch {
                val title = event.item.notificationTitle()
                val body = bodyFor(event)
                dispatch_async(dispatch_get_main_queue()) {
                    if (UIApplication.sharedApplication.applicationState == UIApplicationState.UIApplicationStateActive) return@dispatch_async
                    val content = UNMutableNotificationContent().apply {
                        setTitle(title)
                        setBody(body)
                    }
                    val request = UNNotificationRequest.requestWithIdentifier(
                        identifier = "download_finished_${event.item.id}",
                        content = content,
                        trigger = null,
                    )
                    UNUserNotificationCenter.currentNotificationCenter()
                        .addNotificationRequest(request) { _ -> }
                }
            }
        }
    }

    private suspend fun bodyFor(event: DownloadFinishEvent): String = when (event.kind) {
        DownloadFinishKind.Completed -> if (event.item.episodeCode() != null) {
            getString(
                Res.string.downloads_live_completed_episode,
                event.item.seasonNumber ?: 0,
                event.item.episodeNumber ?: 0,
            )
        } else {
            getString(Res.string.downloads_live_completed)
        }
        DownloadFinishKind.Failed ->
            event.item.errorMessage?.takeIf { it.isNotBlank() } ?: getString(Res.string.downloads_live_failed)
    }

    private suspend fun isNotDetermined(): Boolean = suspendCancellableCoroutine { continuation ->
        UNUserNotificationCenter.currentNotificationCenter().getNotificationSettingsWithCompletionHandler { settings ->
            continuation.resume(settings?.authorizationStatus == UNAuthorizationStatusNotDetermined)
        }
    }
}
