@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package com.nuvio.app.features.thumbs

import com.nuvio.app.features.player.seekpreview.NuvioSeekPreviewRegistry
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.autoreleasepool
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import platform.AVFoundation.AVAssetImageGenerator
import platform.AVFoundation.AVURLAsset
import platform.CoreGraphics.CGImageRelease
import platform.CoreGraphics.CGSizeMake
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.CMTimeMakeWithSeconds
import platform.Foundation.NSCachesDirectory
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSFileManager
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSURL
import platform.Foundation.NSUserDomainMask
import platform.UIKit.UIImage
import platform.UIKit.UIImageJPEGRepresentation
import platform.posix.memcpy

internal actual fun videoFrameCacheDir(): String? {
    val caches = NSSearchPathForDirectoriesInDomains(NSCachesDirectory, NSUserDomainMask, true).firstOrNull() as? String ?: return null
    val directory = "$caches/video_frames"
    return if (NSFileManager.defaultManager.createDirectoryAtPath(directory, true, null, null)) directory else null
}

internal actual suspend fun grabVideoFrameJpeg(source: String, headers: Map<String, String>, maxWidthPx: Int, atMs: Long): ByteArray? =
    withContext(Dispatchers.Default) {
        // AVFoundation reads mp4, mov and m4v; the player's FFmpeg generator (when it is registered) reads the rest, like mkv.
        avFoundationFrame(source, headers, maxWidthPx, atMs) ?: ffmpegFrame(source, headers, maxWidthPx, atMs)
    }

private fun avFoundationFrame(source: String, headers: Map<String, String>, maxWidthPx: Int, atMs: Long): ByteArray? = autoreleasepool {
    try {
        val url = (if (source.contains("://")) NSURL.URLWithString(source) else NSURL.fileURLWithPath(source)) ?: return@autoreleasepool null
        val options: Map<Any?, Any?>? = if (headers.isEmpty()) null else mapOf("AVURLAssetHTTPHeaderFieldsKey" to headers)
        val asset = AVURLAsset(url, options)
        val durationSeconds = CMTimeGetSeconds(asset.duration)
        val atSeconds = if (durationSeconds.isFinite() && durationSeconds > 0.0) minOf(durationSeconds / 10.0, atMs / 1000.0) else 1.0
        val generator = AVAssetImageGenerator(asset)
        generator.appliesPreferredTrackTransform = true
        generator.maximumSize = CGSizeMake(maxWidthPx.toDouble(), maxWidthPx.toDouble())
        val tolerance = CMTimeMakeWithSeconds(5.0, 600)
        generator.requestedTimeToleranceBefore = tolerance
        generator.requestedTimeToleranceAfter = tolerance
        val image = memScoped {
            val error = alloc<ObjCObjectVar<NSError?>>()
            generator.copyCGImageAtTime(CMTimeMakeWithSeconds(atSeconds, 600), null, error.ptr)
        } ?: return@autoreleasepool null
        val jpeg = UIImageJPEGRepresentation(UIImage.imageWithCGImage(image), 0.8)
        CGImageRelease(image)
        jpeg?.toBytes()
    } catch (e: Throwable) {
        null
    }
}

private fun ffmpegFrame(source: String, headers: Map<String, String>, maxWidthPx: Int, atMs: Long): ByteArray? {
    val generator = NuvioSeekPreviewRegistry.create(source, headers) ?: return null
    return try {
        autoreleasepool { generator.frameJpeg(atMs.coerceAtMost(20_000L), maxWidthPx)?.toBytes() }
    } catch (e: Throwable) {
        null
    } finally {
        generator.close()
    }
}

private fun NSData.toBytes(): ByteArray {
    val size = length.toInt()
    if (size <= 0) return ByteArray(0)
    val result = ByteArray(size)
    result.usePinned { pinned -> memcpy(pinned.addressOf(0), bytes, length) }
    return result
}

internal actual fun videoFrameFileSystem(): okio.FileSystem = okio.FileSystem.SYSTEM

internal actual fun videoFrameTempDirectory(): okio.Path = okio.FileSystem.SYSTEM_TEMPORARY_DIRECTORY
