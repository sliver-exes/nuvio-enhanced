package com.nuvio.app.features.rclone

/** Pure part of "Download selected": the files the user ticked, minus those downloaded or queued already. */
internal object RcloneSelectedDownloadLogic {
    /**
     * The plan for exactly [files] (duplicates by remote+path dropped, natural order). Files whose video id is in
     * [blockedVideoIds] are counted in [FolderDownloadPlan.skipped]. Total size = sum of the known sizes.
     */
    fun select(files: List<IndexHit>, blockedVideoIds: Set<String>): FolderDownloadPlan =
        RcloneFolderDownloadLogic.select(files, folder = "", includeSubfolders = true, blockedVideoIds = blockedVideoIds)
}
