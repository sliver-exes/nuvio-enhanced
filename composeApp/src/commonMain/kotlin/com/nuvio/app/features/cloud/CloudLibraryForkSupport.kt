package com.nuvio.app.features.cloud

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/*
 * Fork additions to the debrid cloud library: the last good list is kept when a refresh fails, and the list of the
 * previous session shows at once while the refresh runs. CloudLibraryRepository calls these through ForkLibraryHooks.
 */

/** A provider whose refresh failed keeps the items it had before, so an outage does not blank the Cloud tab. */
internal fun CloudLibraryUiState.keepingItemsOnFailure(previous: CloudLibraryUiState): CloudLibraryUiState =
    copy(
        providers = providers.map { providerState ->
            if (providerState.errorMessage.isNullOrBlank() || providerState.items.isNotEmpty()) {
                return@map providerState
            }
            val previousItems = previous.providers
                .firstOrNull { it.providerId == providerState.providerId }
                ?.items
                .orEmpty()
            if (previousItems.isEmpty()) providerState else providerState.copy(items = previousItems)
        },
    )

/** Shows the cached list of [signature] (provider and key hash per connection) while nothing is loaded yet. */
internal suspend fun restoreCloudLibraryCache(state: MutableStateFlow<CloudLibraryUiState>, signature: List<String>) {
    if (signature.isEmpty() || state.value.providers.any { it.items.isNotEmpty() }) return
    val cached = withContext(Dispatchers.Default) { CloudLibraryCacheStore.load(signature) } ?: return
    state.update { current ->
        if (current.providers.any { it.items.isNotEmpty() }) current else current.copy(
            isLoaded = true,
            isEnabled = true,
            providers = cached.map { providerState -> providerState.copy(isLoading = current.isRefreshing) },
        )
    }
}

/** What a finished refresh publishes: failed providers keep their old items, and the result is cached for the next start. */
internal fun finishCloudLibraryRefresh(
    refreshed: CloudLibraryUiState,
    previous: CloudLibraryUiState,
    signature: List<String>,
): CloudLibraryUiState =
    refreshed.keepingItemsOnFailure(previous).also { CloudLibraryCacheStore.save(signature, it.providers) }
