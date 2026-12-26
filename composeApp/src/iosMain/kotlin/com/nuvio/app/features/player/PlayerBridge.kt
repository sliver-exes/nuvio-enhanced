package com.nuvio.app.features.player

import platform.UIKit.UIViewController

/**
 * Bridge interface for the MPV player.
 * Swift side implements this and registers a factory at app startup.
 */
interface NuvioPlayerBridge {
    fun createPlayerViewController(): UIViewController
    fun loadFile(url: String)
    fun setDemuxerLavfOptions(options: String)
    fun loadFileWithAudio(
        videoUrl: String,
        audioUrl: String?,
        headersJson: String?,
        subtitlesJson: String? = null,
        // libmpv `demuxer-lavf-o` value (ClearKey keys), empty to clear it.
        lavfOptions: String? = null
    )
    fun play()
    fun pause()
    fun seekTo(positionMs: Long)
    fun seekBy(offsetMs: Long)
    fun setSystemControlHandler(handler: PlayerSystemControlHandler?)
    fun getKeepsPlaybackInBackground(): Boolean
    fun retry()
    fun isPictureInPictureSupported(): Boolean
    fun getTracksGeneration(): Long
    fun startPictureInPicture()
    fun setVideoZoom(scale: Double)
    fun setExperimentalSinglePrimaryPictureInPictureEnabled(enabled: Boolean)
    fun updateNowPlayingMetadata(
        title: String,
        subtitle: String?,
        artworkUrl: String?,
    )
    fun clearNowPlayingInfo()
    fun configureVideoOutput(
        hardwareDecoder: String,
        targetColorspaceHint: Boolean,
        toneMapping: String,
        hdrComputePeak: Boolean,
        targetPrimaries: String,
        targetTransfer: String,
        extendedDynamicRange: Boolean,
        deband: Boolean,
        interpolation: Boolean,
        brightness: Int,
        contrast: Int,
        saturation: Int,
        gamma: Int,
    )
    fun configureAudioOutput(audioOutput: String)
    fun setAnimeShaderPaths(paths: List<String>)
    fun setMotionInterpolation(enabled: Boolean)
    fun setNightMode(enabled: Boolean, filter: String, label: String)
    fun isNightModeSupported(): Boolean
    fun setPlaybackSpeed(speed: Float)
    fun getVolume(): Float
    fun setVolume(volume: Float)
    fun setMuted(muted: Boolean)
    fun setEmbeddedPreviewMode(enabled: Boolean)
    fun setResizeMode(mode: Int) // 0=Fit, 1=Fill, 2=Zoom
    fun syncVideoSurfaceLayout(width: Double, height: Double)
    fun getAudioTrackCount(): Int
    fun getAudioTrackIndex(at: Int): Int
    fun getAudioTrackId(at: Int): String
    fun getAudioTrackLabel(at: Int): String
    fun getAudioTrackLang(at: Int): String
    fun isAudioTrackSelected(at: Int): Boolean
    fun getSubtitleTrackCount(): Int
    fun getSubtitleTrackIndex(at: Int): Int
    fun getSubtitleTrackId(at: Int): String
    fun getSubtitleTrackLabel(at: Int): String
    fun getSubtitleTrackLang(at: Int): String
    fun isSubtitleTrackSelected(at: Int): Boolean
    fun getSubtitleTrackCodec(at: Int): String
    fun selectAudioTrack(trackId: Int)
    fun applyAudioLanguagePreferences(languages: List<String>)
    fun selectSubtitleTrack(trackId: Int)
    fun setSubtitleUrl(url: String)
    /**
     * Loads the local subtitle file at [path] in place of the external track loaded from
     * [replacedUrl], keeping that track's title and language. Earlier AutoSync copies are dropped.
     */
    fun replaceExternalSubtitle(replacedUrl: String, path: String)
    fun clearExternalSubtitle()
    fun clearExternalSubtitleAndSelect(trackId: Int)
    fun setSubtitleDelayMs(delayMs: Int)
    /** mpv `audio-delay`: positive values play the audio later than the video. */
    fun setAudioDelayMs(delayMs: Int)
    /**
     * Sets the user audio filter [label] (for example `@nuvio_amp`) to [filter], a full `af add` value. An empty
     * [filter] removes it. The bridge keeps the filters and puts them back after the mpv core is rebuilt.
     */
    fun setAudioFilter(label: String, filter: String)
    /**
     * Custom read-ahead from the Buffer page; [enabled] false goes back to the built-in cache. See
     * `MpvBufferOptions` for the mpv option behind each value.
     */
    fun configureBuffer(
        enabled: Boolean,
        readaheadSeconds: Int,
        resumeBelowSeconds: Int,
        rebufferSeconds: Int,
        backBufferSeconds: Int,
        maxBytes: Long,
    )
    fun setSubtitleTextHandler(handler: SubtitleTextHandler?)
    fun applySubtitleStyle(
        textColor: String,
        backgroundColor: String,
        outlineColor: String,
        outlineSize: Float,
        bold: Boolean,
        fontSize: Float,
        subPos: Int,
        stripSdh: Boolean,
        styledOverlay: Boolean,
        outlineBlur: Int,
        customizeAss: Boolean,
        assScale: Double,
    )
    fun getIsLoading(): Boolean
    /** mpv has not loaded the current file yet. */
    fun getIsOpening(): Boolean
    fun getIsPlaying(): Boolean
    fun getIsEnded(): Boolean
    /** mpv's `seekable` property: false for a stream it cannot jump around in. */
    fun getIsSeekable(): Boolean
    fun getDurationMs(): Long
    fun getPositionMs(): Long
    fun networkSpeedBytesPerSecond(): Long
    fun getBufferedMs(): Long
    fun getPlaybackSpeed(): Float
    fun getVideoWidth(): Int
    fun getVideoHeight(): Int
    fun getErrorMessage(): String
    /** The connection dropped and the player is waiting to reopen the source at the same position. */
    fun getIsReconnecting(): Boolean
    /** True once after playback started on the retry that dropped an unplayable audio track. */
    fun consumeAudioDroppedNotice(): Boolean
    fun getMediaInfoJson(): String
    fun setKeyboardShortcutsEnabled(enabled: Boolean)
    fun setKeyboardShortcutHandler(handler: ((String) -> Unit)?)
    fun getProperty(name: String): String
    fun destroy()
    fun releaseForExit()
}

fun interface SubtitleTextHandler {
    fun onTextChanged(text: String)
}

/**
 * Registry for the player bridge factory.
 * Swift calls [registerFactory] during app startup before Compose is initialized.
 */
object NuvioPlayerBridgeFactory {
    private var factoryRef: NuvioPlayerBridgeCreator? = null

    fun registerFactory(creator: NuvioPlayerBridgeCreator) {
        this.factoryRef = creator
    }

    fun create(): NuvioPlayerBridge? = factoryRef?.createBridge()

    val isRegistered: Boolean get() = factoryRef != null
}

/**
 * Interface for creating bridge instances.
 * Swift implements this to provide the factory.
 */
interface NuvioPlayerBridgeCreator {
    fun createBridge(): NuvioPlayerBridge
}
