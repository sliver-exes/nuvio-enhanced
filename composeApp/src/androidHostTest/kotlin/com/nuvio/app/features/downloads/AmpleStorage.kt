package com.nuvio.app.features.downloads

import android.content.Context
import org.robolectric.shadows.ShadowStatFs

/**
 * Robolectric answers every StatFs query with zero free blocks unless stats are registered, which
 * the downloader's free-space check reads as a full phone. Registers about 400 GB for the app's files.
 */
internal fun registerAmpleStorage(context: Context) {
    ShadowStatFs.registerStats(context.filesDir, 100_000_000, 100_000_000, 100_000_000)
}
