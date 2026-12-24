package com.nuvio.app.features.downloads

internal expect object DownloadsStorage {
    fun loadPayload(): String?
    fun savePayload(payload: String)

    /** A specific profile's list, for transfers that finish while another profile is active. */
    fun loadPayload(profileId: Int): String?
    fun savePayload(profileId: Int, payload: String)

    /** Keeps [payload], a store with items that no longer decode, under a backup key. Written once per profile. */
    fun backupUnreadablePayload(profileId: Int, payload: String)
    fun loadOfflineMetadataPayload(): String?
    fun saveOfflineMetadataPayload(payload: String)
    fun getDownloadLocationUri(): String?
    fun setDownloadLocationUri(uri: String?)
    fun clearUnfinishedDownloads()
}
