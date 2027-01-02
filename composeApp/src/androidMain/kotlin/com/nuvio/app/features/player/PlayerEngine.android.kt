package com.nuvio.app.features.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.util.Log
import android.util.TypedValue
import android.graphics.RectF
import android.media.MediaFormat
import android.os.Build
import android.os.Handler
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.Toast
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import com.nuvio.app.features.streams.redactedForLogs
import com.nuvio.app.features.usenet.UsenetPlayback
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.VideoSize
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.DefaultAudioTrackBufferSizeProvider
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.extractor.ts.TsExtractor
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import androidx.media3.ui.CaptionStyleCompat
import com.nuvio.app.features.audiosync.AudioSyncFallback
import com.nuvio.app.features.audiosync.AudioSyncSettings
import com.nuvio.app.features.audiosync.AudioSyncTaps
import com.nuvio.app.features.audiosync.MpvAudioSyncHost
import com.nuvio.app.features.downloads.GrowingLocalFiles
import com.nuvio.app.features.downloads.isLocalPlaybackSource
import com.nuvio.app.features.downloads.SeekCaches
import com.nuvio.app.features.autosync.AutoSyncExtractorsFactory
import com.nuvio.app.features.autosync.AutoSyncPreferencesRepository
import com.nuvio.app.features.autosync.LIBMPV_AUTOSYNC_FILE_PREFIX
import com.nuvio.app.features.autosync.rememberAutoSyncCoordinator
import com.nuvio.app.features.player.aiostreams.AiostreamsAss
import com.nuvio.app.features.player.aiostreams.AiostreamsAssEngine
import com.nuvio.app.features.player.anime.AnimeShaderStatusTracker
import com.nuvio.app.features.player.anime.AnimeShaders
import com.nuvio.app.features.player.bluray.BlurayPlaybackSession
import com.nuvio.app.features.player.swdecoder.SoftwareVideoRenderer
import com.nuvio.app.features.autosync.rememberLibmpvAutoSyncCoordinator
import com.nuvio.app.R
import com.nuvio.app.core.logging.InAppLogger
import com.nuvio.app.core.memory.PlaybackShaderGuard
import com.nuvio.app.core.memory.ShaderLoad
import com.nuvio.app.core.network.NetworkHold
import com.nuvio.app.core.network.SourceKind
import com.nuvio.app.core.network.sourceKind
import com.nuvio.app.features.streams.normalizeStreamType
import `is`.xyz.mpv.MPV
import `is`.xyz.mpv.MPVNode
import `is`.xyz.mpv.Utils
import com.nuvio.tv.libass.media.widget.AssSubtitleSurfaceView
import kotlinx.coroutines.delay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

private const val TAG = "NuvioPlayer"
private const val PLAYER_DIAGNOSTIC_TAG = "NuvioPlayerDiag"
private const val FIRST_FRAME_POLL_MS = 500L
private const val FIRST_FRAME_TIMEOUT_MS = 10_000L

private class AttachedSidecarSubtitle(
    val url: String,
    val headers: Map<String, String>,
    val useLibass: Boolean,
)

private class PlaybackDiagnostics {
    var prepareStartedAtMs: Long = 0L
    var attempt: Int = 0
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
actual fun PlatformPlayerSurface(
    sourceUrl: String,
    sourceAudioUrl: String?,
    sourceHeaders: Map<String, String>,
    sourceResponseHeaders: Map<String, String>,
    clearKeys: String?,
    externalSubtitles: List<com.nuvio.app.features.streams.StreamSubtitle>,
    streamType: String?,
    useYoutubeChunkedPlayback: Boolean,
    modifier: Modifier,
    playWhenReady: Boolean,
    initialPositionMs: Long?,
    initialProgressFraction: Float?,
    initialPositionRequestKey: String?,
    resizeMode: PlayerResizeMode,
    playbackEngine: AndroidPlaybackEngine?,
    animeContent: Boolean,
    useNativeController: Boolean,
    discPlaybackEnabled: Boolean,
    liveStream: Boolean,
    controlsVisible: Boolean,
    onInitialPositionHandled: (key: String, handled: Boolean) -> Unit,
    onControllerReady: (PlayerEngineController) -> Unit,
    onSnapshot: (PlayerPlaybackSnapshot) -> Unit,
    onError: (String?) -> Unit,
) {
    val playerSettings = remember {
        PlayerSettingsRepository.ensureLoaded()
        PlayerSettingsRepository.uiState.value
    }
    val playerSourceKey = listOf(
        sourceUrl,
        sourceAudioUrl.orEmpty(),
        sanitizePlaybackHeaders(sourceHeaders),
        sanitizePlaybackResponseHeaders(sourceResponseHeaders),
        normalizeStreamType(streamType).orEmpty(),
        useYoutubeChunkedPlayback,
        initialPositionRequestKey.orEmpty(),
        clearKeys.orEmpty(),
    )

    val castBridge = rememberPlayerCastBridge(enabled = !useYoutubeChunkedPlayback)
    if (castBridge != null) {
        SideEffect {
            castBridge.bind(
                source = PlayerCastSource(
                    url = sourceUrl,
                    audioUrl = sourceAudioUrl,
                    responseHeaders = sanitizePlaybackResponseHeaders(sourceResponseHeaders),
                    streamType = streamType,
                    initialPositionMs = initialPositionMs,
                ),
                snapshotSink = onSnapshot,
                controllerSink = onControllerReady,
            )
        }
    }
    val surfaceOnControllerReady: (PlayerEngineController) -> Unit =
        if (castBridge != null) castBridge::onLocalControllerReady else onControllerReady
    val surfaceOnSnapshot: (PlayerPlaybackSnapshot) -> Unit =
        if (castBridge != null) castBridge::onLocalSnapshot else onSnapshot
    val surfaceOnError: (String?) -> Unit = { message ->
        if (message == null || castBridge?.isCasting != true) onError(message)
    }

    // libmpv decrypts ClearKey DASH and MP4 through FFmpeg, but FFmpeg's HLS demuxer rejects
    // SAMPLE-AES-CTR key tags, so an encrypted HLS stream stays on ExoPlayer.
    val clearKeysNeedExoPlayer = clearKeys != null && remember(sourceUrl, sourceResponseHeaders, streamType) {
        playbackMediaItemFromUrl(sourceUrl, sanitizePlaybackResponseHeaders(sourceResponseHeaders), normalizeStreamType(streamType))
            .localConfiguration?.mimeType == MimeTypes.APPLICATION_M3U8
    }
    val requestedEngine = if (clearKeysNeedExoPlayer) {
        AndroidPlaybackEngine.ExoPlayer
    } else {
        playbackEngine ?: playerSettings.androidPlaybackEngine
    }
    val activeEngine by remember(playerSourceKey, requestedEngine) {
        mutableStateOf(requestedEngine.initialAndroidEngine())
    }

    LaunchedEffect(activeEngine, playerSourceKey, requestedEngine) {
        InAppLogger.info(
            "Player/Android",
            "engine=$activeEngine configured=$requestedEngine url=${InAppLogger.redactUrl(sourceUrl)} " +
                "audio=${!sourceAudioUrl.isNullOrBlank()} subtitles=${externalSubtitles.size} " +
                "streamType=${normalizeStreamType(streamType) ?: "unknown"}",
        )
    }

    when (activeEngine) {
        ResolvedAndroidPlaybackEngine.ExoPlayer -> ExoPlayerSurface(
            sourceUrl = sourceUrl,
            sourceAudioUrl = sourceAudioUrl,
            sourceHeaders = sourceHeaders,
            sourceResponseHeaders = sourceResponseHeaders,
            clearKeys = clearKeys,
            externalSubtitles = externalSubtitles,
            streamType = streamType,
            useYoutubeChunkedPlayback = useYoutubeChunkedPlayback,
            modifier = modifier,
            playWhenReady = playWhenReady && castBridge?.isCasting != true,
            initialPositionMs = initialPositionMs,
            initialProgressFraction = initialProgressFraction,
            initialPositionRequestKey = initialPositionRequestKey,
            resizeMode = resizeMode,
            useNativeController = useNativeController,
            animeContent = animeContent,
            discPlaybackEnabled = discPlaybackEnabled,
            liveStream = liveStream,
            controlsVisible = controlsVisible,
            onInitialPositionHandled = onInitialPositionHandled,
            onControllerReady = surfaceOnControllerReady,
            onSnapshot = surfaceOnSnapshot,
            onError = surfaceOnError,
        )
        ResolvedAndroidPlaybackEngine.Libmpv -> {
            val libmpvStartPositionMs = initialPositionMs?.takeIf { it > 0L } ?: 0L
            val libmpvStartFraction = initialProgressFraction.resumeStartFraction(libmpvStartPositionMs)
            LaunchedEffect(initialPositionRequestKey) {
                initialPositionRequestKey?.let { key ->
                    onInitialPositionHandled(key, libmpvStartPositionMs > 0L || libmpvStartFraction != null)
                }
            }
            LibmpvPlayerSurface(
                sourceUrl = sourceUrl,
                sourceAudioUrl = sourceAudioUrl,
                sourceHeaders = sourceHeaders,
                clearKeys = clearKeys,
                externalSubtitles = externalSubtitles,
                modifier = modifier,
                playWhenReady = playWhenReady && castBridge?.isCasting != true,
                resizeMode = resizeMode,
                videoOutput = playerSettings.androidLibmpvVideoOutput,
                hardwareDecodingEnabled = playerSettings.androidLibmpvHardwareDecodingEnabled,
                yuv420pEnabled = playerSettings.androidLibmpvYuv420pEnabled,
                animeUpscaleEnabled = animeContent && playerSettings.androidAnimeUpscaleEnabled,
                animeLineSharpenEnabled = animeContent && playerSettings.androidAnimeLineSharpenEnabled,
                videoEnhanceMode = playerSettings.videoEnhanceMode,
                animeContent = animeContent,
                preferredSubtitleLanguage = playerSettings.preferredSubtitleLanguage,
                startPositionMs = libmpvStartPositionMs,
                startFraction = libmpvStartFraction,
                controlsVisible = controlsVisible,
                onControllerReady = surfaceOnControllerReady,
                onSnapshot = surfaceOnSnapshot,
                onError = surfaceOnError,
            )
        }
    }
    if (castBridge != null) {
        PlayerCastOverlay(bridge = castBridge, modifier = modifier)
    }
}

private enum class ResolvedAndroidPlaybackEngine {
    ExoPlayer,
    Libmpv,
}

private fun AndroidPlaybackEngine.initialAndroidEngine(): ResolvedAndroidPlaybackEngine =
    when (this) {
        AndroidPlaybackEngine.Auto,
        AndroidPlaybackEngine.ExoPlayer -> ResolvedAndroidPlaybackEngine.ExoPlayer
        AndroidPlaybackEngine.Libmpv -> ResolvedAndroidPlaybackEngine.Libmpv
    }

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun ExoPlayerSurface(
    sourceUrl: String,
    sourceAudioUrl: String?,
    sourceHeaders: Map<String, String>,
    sourceResponseHeaders: Map<String, String>,
    clearKeys: String?,
    externalSubtitles: List<com.nuvio.app.features.streams.StreamSubtitle>,
    streamType: String?,
    useYoutubeChunkedPlayback: Boolean,
    modifier: Modifier,
    playWhenReady: Boolean,
    initialPositionMs: Long?,
    initialProgressFraction: Float?,
    initialPositionRequestKey: String?,
    resizeMode: PlayerResizeMode,
    useNativeController: Boolean,
    animeContent: Boolean,
    discPlaybackEnabled: Boolean,
    liveStream: Boolean,
    controlsVisible: Boolean,
    onInitialPositionHandled: (key: String, handled: Boolean) -> Unit,
    onControllerReady: (PlayerEngineController) -> Unit,
    onSnapshot: (PlayerPlaybackSnapshot) -> Unit,
    onError: (String?) -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestOnSnapshot = rememberUpdatedState(onSnapshot)
    val latestOnError = rememberUpdatedState(onError)
    val latestAnimeContent = rememberUpdatedState(animeContent)
    val latestOnInitialPositionHandled = rememberUpdatedState(onInitialPositionHandled)
    val latestPlayWhenReady = rememberUpdatedState(playWhenReady)
    val coroutineScope = rememberCoroutineScope()

    val playerSettings = remember {
        PlayerSettingsRepository.ensureLoaded()
        PlayerSettingsRepository.uiState.value
    }

    val sanitizedSourceHeaders = remember(sourceHeaders) {
        sanitizePlaybackHeaders(sourceHeaders)
    }
    val sanitizedSourceResponseHeaders = remember(sourceResponseHeaders) {
        sanitizePlaybackResponseHeaders(sourceResponseHeaders)
    }
    val normalizedStreamType = remember(streamType) {
        normalizeStreamType(streamType)
    }
    val playbackDrm = remember(sourceUrl) { PlaybackDrmRegistry.forUrl(sourceUrl) }
    // ClearKey DRM answered locally from the stream's keys; null for clear streams.
    val drmSessionManagerProvider = remember(playbackDrm, sanitizedSourceHeaders, clearKeys) {
        playbackDrm?.exoDrmSessionManagerProvider(sanitizedSourceHeaders) ?: clearKeys?.let { keys ->
            Log.i(TAG, "DRM: ClearKey with ${keys.count { it == ',' } + 1} key(s)")
            DrmSessionManagerProvider { ClearKeyDrmSessionManager(keys) }
        }
    }
    val useLibmpvAss = playerSettings.useLibmpvAss && AiostreamsAss.isAvailable
    val useLibass = playerSettings.useLibass && !useLibmpvAss
    val aiostreamsAss = remember {
        if (useLibmpvAss) AiostreamsAssEngine(context, playerSettings.tunnelingEnabled) else null
    }
    val libassRenderMode = playerSettings.libassRenderMode
    val playerSourceKey = listOf(
        sourceUrl,
        sourceAudioUrl.orEmpty(),
        sanitizedSourceHeaders,
        sanitizedSourceResponseHeaders,
        normalizedStreamType.orEmpty(),
        useYoutubeChunkedPlayback,
        initialPositionRequestKey.orEmpty(),
        clearKeys.orEmpty(),
    )
    // Tracks whether an ASS track was actively selected and video effects need activation.
    // When this flips to true, the player remember key changes and player rebuilds with effects.
    var videoEffectsNeeded by remember(playerSourceKey) { mutableStateOf(false) }
    var animeRebuildGeneration by remember(playerSourceKey) { mutableStateOf(0) }
    var animeEnhancementStatus by remember(playerSourceKey) { mutableStateOf<AnimeEnhancementStatus?>(null) }
    val animeStatusTracker = remember(playerSourceKey) {
        val mainHandler = Handler(android.os.Looper.getMainLooper())
        AnimeShaderStatusTracker { status -> mainHandler.post { animeEnhancementStatus = status } }
    }
    val exoVideoEffects = remember(playerSourceKey) { ExoVideoEffectsHolder() }
    val playbackDiagnostics = remember(playerSourceKey) { PlaybackDiagnostics() }
    var subtitleDelayMs by remember(playerSourceKey) { mutableStateOf(0) }
    var selectedExternalSubtitleMimeType by remember(playerSourceKey) { mutableStateOf<String?>(null) }
    // Addon subtitle attached by media reload. A player rebuild (libass VIDEO_EFFECT) prepares
    // resolvedMediaItem again, so it must carry this subtitle or the selection is lost.
    var attachedAddonSubtitleConfig by remember(playerSourceKey) {
        mutableStateOf<MediaItem.SubtitleConfiguration?>(null)
    }
    // Addon subtitle shown through the sidecar. The sidecar controller belongs to one player, so a
    // rebuild (HDR switch, anime effects, decoder fallback) must start it again on the new one.
    var attachedSidecarSubtitle by remember(playerSourceKey) {
        mutableStateOf<AttachedSidecarSubtitle?>(null)
    }
    val latestSubtitleDelayMs = rememberUpdatedState(subtitleDelayMs)
    // Read by the loading and playback threads; outlives player rebuilds of the same surface.
    val audioDelayUs = remember { AtomicLong(0L) }
    // Read by the playback thread's audio sink; every rebuilt player picks up the current gain.
    val audioAmplificationDb = remember { AtomicInteger(AUDIO_AMPLIFICATION_MIN_DB) }
    val centerMixLevelDb = remember { AtomicInteger(0) }
    // Starts at the saved level so the first audio of the session already has it.
    val nightMode = remember { AtomicReference(playerSettings.effectiveNightMode) }
    // Read when a codec is configured; the player is rebuilt at the current position when it changes.
    val hdrOutputEnabled = remember { AtomicBoolean(playerSettings.hdrEnabled) }
    // The current player's FFmpeg audio renderer, for center mix changes during playback.
    val ffmpegAudioRenderer = remember { AtomicReference<FfmpegAudioRenderer?>(null) }
    val cueNormalizingOutputRef = remember(playerSourceKey) { AtomicReference<CueNormalizingTextOutput?>(null) }
    val latestExternalSubtitleMimeType = rememberUpdatedState(selectedExternalSubtitleMimeType)
    val latestLibassRenderMode = rememberUpdatedState(libassRenderMode)
    val latestTunnelingEnabled = rememberUpdatedState(playerSettings.tunnelingEnabled)
    var playerViewRef by remember { mutableStateOf<PlayerView?>(null) }
    var videoAspectRatio by remember(playerSourceKey) { mutableStateOf(0f) }
    val latestVideoAspectRatio = rememberUpdatedState(videoAspectRatio)
    val latestControlsVisible = rememberUpdatedState(controlsVisible)
    var currentSubtitleStyle by remember { mutableStateOf(SubtitleStyleState.DEFAULT) }
    val subtitlePresenter = remember(playerSourceKey) { SubtitleCuePresenter { currentSubtitleStyle } }
    val builtInRtlSession = remember(playerSourceKey) { PlayerSubtitleRtlFix.newSession() }
    var lastSelectedTextTrackKey by remember(playerSourceKey) { mutableStateOf<String?>(null) }
    var sidecarControllerRef by remember { mutableStateOf<SidecarSubtitleController?>(null) }
    val subtitleStyleGuard = remember { SubtitleStyleGuard() }
    var decoderPriorityOverride by remember(playerSourceKey) { mutableStateOf<Int?>(null) }
    // Set by the first-frame watchdog for a Dolby Vision profile 7 source, whatever the setting says.
    var mapDv7Override by remember(playerSourceKey) { mutableStateOf(false) }
    var firstFrameWatchdogDone by remember(playerSourceKey) { mutableStateOf(false) }
    var fallbackStartPositionMs by remember(playerSourceKey) { mutableStateOf<Long?>(null) }
    var initializedVideoDecoderName by remember(playerSourceKey) { mutableStateOf<String?>(null) }
    var initializedAudioDecoderName by remember(playerSourceKey) { mutableStateOf<String?>(null) }
    var playerChapters by remember(playerSourceKey) { mutableStateOf<List<PlayerChapter>>(emptyList()) }
    var chaptersProbeDone by remember(playerSourceKey) { mutableStateOf(false) }
    var playbackResumeGeneration by remember(playerSourceKey) { mutableStateOf(0) }
    val stallSession = remember(playerSourceKey) { PlaybackReopenSession(initialPositionMs) }
    // A new source starts without a rendered frame, so errors before the first frame fall back quickly.
    remember(playerSourceKey) { NetworkRetry.sourceRendered = false }
    // A network error that reached the player: wait for the network, then open the source again at the same position.
    var reconnectAttempt by remember(playerSourceKey) { mutableStateOf(0) }
    var reconnectPending by remember(playerSourceKey) { mutableStateOf(false) }
    val fractionResume = remember(playerSourceKey) {
        FractionResumeHold(initialProgressFraction.resumeStartFraction(initialPositionMs ?: 0L))
    }
    val effectiveDecoderPriority = decoderPriorityOverride ?: playerSettings.decoderPriority
    val effectiveMapDv7ToHevc = mapDv7Override || playerSettings.mapDV7ToHevc
    val volumeBoostAudioProcessor = remember(playerSourceKey) {
        PlayerOutputAudioProcessor(stereoDownmixEnabled = !playerSettings.androidAudioPassthroughEnabled)
    }

    var resolvedMediaItem by remember(playerSourceKey, externalSubtitles) {
        mutableStateOf(
            playbackMediaItemFromUrl(
                url = sourceUrl,
                responseHeaders = sanitizedSourceResponseHeaders,
                streamType = normalizedStreamType,
            ).buildUpon()
                .setMediaId(sourceUrl)
                .apply {
                    val subtitleConfigs = startupSubtitleConfigurations(externalSubtitles)
                    if (subtitleConfigs.isNotEmpty()) {
                        setSubtitleConfigurations(subtitleConfigs)
                    }
                }
                .build(),
        )
    }

    var probeAttempted by remember(playerSourceKey) { mutableStateOf(false) }

    val isLocalFileSource = remember(resolvedMediaItem) {
        resolvedMediaItem.isLocalFileSource()
    }

    val extractorsFactory = remember(sourceUrl, liveStream) {
        fun build(matroskaFlags: Int) = DefaultExtractorsFactory()
            .setTsExtractorFlags(
                DefaultTsPayloadReaderFactory.FLAG_ENABLE_HDMV_DTS_AUDIO_STREAMS or liveTsExtractorFlags(liveStream),
            )
            .setTsExtractorTimestampSearchBytes(1500 * TsExtractor.TS_PACKET_SIZE)
            .setMatroskaExtractorFlags(matroskaFlags)
            .let { factory -> // AutoSync hook: no observation while disabled.
                AutoSyncPreferencesRepository.ensureLoaded()
                if (AutoSyncPreferencesRepository.preferredSubtitleAutoSyncOnStart.value) {
                    AudioSyncFallback.initialize(context)
                    val audioDelegate = if (AudioSyncSettings.fallbackEnabled.value) {
                        AudioSyncTaps.wrapExtractors(factory, sourceUrl)
                    } else {
                        factory
                    }
                    AutoSyncExtractorsFactory(audioDelegate, sourceUrl)
                } else factory
            }
            .let { factory -> aiostreamsAss?.extractors(factory) ?: factory }
        NoRangeAwareExtractorsFactory(
            rangeCapable = build(matroskaFlags = 0),
            noRange = { build(matroskaFlags = MatroskaExtractor.FLAG_DISABLE_SEEK_FOR_CUES) },
        )
    }
    val networkBytesRead = remember(playerSourceKey) { AtomicLong(0L) }
    val networkSpeedSampler = remember(playerSourceKey) { ByteRateSampler() }
    val dataSourceFactory = remember(
        context,
        sourceUrl,
        sanitizedSourceHeaders,
        sanitizedSourceResponseHeaders,
        useYoutubeChunkedPlayback,
        externalSubtitles,
        liveStream,
    ) {
        val loopbackSource = isLoopbackPlaybackSource(sourceUrl)
        PlatformPlaybackDataSourceFactory.create(
            context = context,
            defaultRequestHeaders = sanitizedSourceHeaders,
            defaultResponseHeaders = sanitizedSourceResponseHeaders,
            useYoutubeChunkedPlayback = useYoutubeChunkedPlayback,
            useLongReadTimeout = loopbackSource,
            externalSubtitles = externalSubtitles,
        ).let { factory ->
            val hls = playbackMediaItemFromUrl(
                url = sourceUrl,
                responseHeaders = sanitizedSourceResponseHeaders,
                streamType = normalizedStreamType,
            ).localConfiguration?.mimeType == MimeTypes.APPLICATION_M3U8
            if (hls) HlsParameterSetInitDataSource.Factory(factory) else factory
        }.withPlaybackBuffering(
            context = context,
            settings = playerSettings,
            // A live channel never ends and never repeats: the VOD disk cache would replay an old
            // session's bytes and then ask the server for a byte range, and read-ahead only adds delay.
            bufferedUrls = if (liveStream || useYoutubeChunkedPlayback || isLoopbackPlaybackSource(sourceUrl)) {
                emptySet()
            } else {
                listOfNotNull(sourceUrl, sourceAudioUrl?.takeIf { it.isNotBlank() })
                    .filter {
                        isProgressivePlaybackSource(it, sanitizedSourceResponseHeaders, normalizedStreamType)
                    }
                    .toSet()
            },
        ).countingNetworkBytes(networkBytesRead).withGrowingLocalFiles()
    }
    val bluraySession = remember(playerSourceKey, discPlaybackEnabled) {
        val adaptive = normalizedStreamType in setOf("hls", "m3u8", "dash", "mpd", "smoothstreaming", "ss")
        if (!discPlaybackEnabled || !sourceAudioUrl.isNullOrBlank() || useYoutubeChunkedPlayback || adaptive) {
            null
        } else {
            BlurayPlaybackSession(
                sourceUrl = sourceUrl,
                metadataFactory = PlatformPlaybackDataSourceFactory.create(
                    context = context,
                    defaultRequestHeaders = sanitizedSourceHeaders,
                    defaultResponseHeaders = sanitizedSourceResponseHeaders,
                    useYoutubeChunkedPlayback = false,
                    useLongReadTimeout = isLoopbackPlaybackSource(sourceUrl),
                ),
            )
        }
    }
    var discSnapshotVersion by remember(playerSourceKey) { mutableStateOf(0) }

    LaunchedEffect(playerSourceKey) {
        InAppLogger.info(
            "ExoPlayer/Android",
            "prepare source url=${InAppLogger.redactUrl(sourceUrl)} audio=${!sourceAudioUrl.isNullOrBlank()} " +
                "subtitles=${externalSubtitles.size} requestHeaders=${InAppLogger.headerKeys(sanitizedSourceHeaders)} " +
                "responseHeaderOverrides=${InAppLogger.headerKeys(sanitizedSourceResponseHeaders)} " +
                "streamType=${normalizedStreamType ?: "unknown"} youtubeChunked=$useYoutubeChunkedPlayback " +
                "drm=${playbackDrm?.logDescription ?: "none"}",
        )
    }

    fun ExoPlayer.setPlaybackMediaItem(videoMediaItem: MediaItem, startPositionMs: Long? = null) {
        val discSource = bluraySession?.mediaSource(dataSourceFactory, videoMediaItem)
        if (discSource != null) {
            val delayedSource = AudioDelayMediaSource(discSource, audioDelayUs::get)
            if (startPositionMs != null) {
                setMediaSource(delayedSource, startPositionMs.coerceAtLeast(0L))
            } else {
                setMediaSource(delayedSource)
            }
        } else if (!sourceAudioUrl.isNullOrBlank()) {
            // AIOStreams ASS scripts keep their own parser; otherwise reuse the libass factory so
            // addon ASS subtitles render the same way as sources the player builds itself.
            val mediaSourceFactory = aiostreamsAss?.let { ass ->
                DefaultMediaSourceFactory(dataSourceFactory, extractorsFactory)
                    .setLoadErrorHandlingPolicy(HlsRenditionFallbackPolicy())
                    .apply { setSubtitleParserFactory(ass.scripts()) }
            } ?: getAssMediaSourceFactoryCompat()
                ?: DefaultMediaSourceFactory(dataSourceFactory, extractorsFactory).apply {
                    setLoadErrorHandlingPolicy(HlsRenditionFallbackPolicy())
                    drmSessionManagerProvider?.let(::setDrmSessionManagerProvider)
                }
            val videoSource = mediaSourceFactory.createMediaSource(videoMediaItem)
            val audioSource = mediaSourceFactory.createMediaSource(playbackMediaItemFromUrl(sourceAudioUrl))
            val mergedSource = AudioDelayMediaSource(MergingMediaSource(videoSource, audioSource), audioDelayUs::get)
            if (startPositionMs != null) {
                setMediaSource(mergedSource, startPositionMs.coerceAtLeast(0L))
            } else {
                setMediaSource(mergedSource)
            }
        } else if (liveStream) {
            setMediaSource(
                AudioDelayMediaSource(
                    createLiveMediaSource(dataSourceFactory, extractorsFactory, videoMediaItem, drmSessionManagerProvider),
                    audioDelayUs::get,
                ),
            )
        } else if (startPositionMs != null) {
            setMediaItem(videoMediaItem, startPositionMs.coerceAtLeast(0L))
        } else {
            setMediaItem(videoMediaItem)
        }
    }

    val exoPlayer = remember(
        sourceUrl,
        sourceAudioUrl,
        sanitizedSourceHeaders,
        sanitizedSourceResponseHeaders,
        drmSessionManagerProvider,
        normalizedStreamType,
        useYoutubeChunkedPlayback,
        effectiveDecoderPriority,
        effectiveMapDv7ToHevc,
        initialPositionRequestKey,
        videoEffectsNeeded,
        animeRebuildGeneration,
        liveStream,
    ) {
        aiostreamsAss?.reset(
            PlatformPlaybackDataSourceFactory.create(
                context = context,
                defaultRequestHeaders = sanitizedSourceHeaders,
                defaultResponseHeaders = sanitizedSourceResponseHeaders,
                useYoutubeChunkedPlayback = false,
                useLongReadTimeout = isLoopbackPlaybackSource(sourceUrl),
            ),
        )
        // Bluetooth headphones and speakers are stereo: decode audio with FFmpeg and mix surround
        // down to a clean 2.0, so dialogue keeps its level against music and effects.
        val bluetoothOutput = context.isMediaOutputBluetooth()
        val audioDownmix = when {
            bluetoothOutput -> FfmpegAudioDownmix(
                channels = AudioOutputChannels.CHANNELS_2_0,
                normalize = !playerSettings.maintainOriginalAudioOnDownmix,
            )
            playerSettings.effectiveDownmixEnabled -> FfmpegAudioDownmix(
                channels = playerSettings.audioOutputChannels,
                normalize = !playerSettings.maintainOriginalAudioOnDownmix,
            )
            else -> null
        }
        Log.i(TAG, "Audio downmix: ${audioDownmix?.channels?.settingValue ?: "off"} (bluetooth=$bluetoothOutput)")
        val renderersFactory = SubtitleOffsetRenderersFactory(
            context = context,
            subtitleDelayUsProvider = { latestSubtitleDelayMs.value.toLong() * 1_000L },
            audioDelayUsProvider = audioDelayUs::get,
            audioAmplificationDbProvider = audioAmplificationDb::get,
            nightModeProvider = nightMode::get,
            hdrOutputProvider = hdrOutputEnabled::get,
            audioDownmix = audioDownmix,
            preferAppAudioDecoder = bluetoothOutput,
            centerMixLevelDbProvider = centerMixLevelDb::get,
            onFfmpegAudioRenderer = ffmpegAudioRenderer::set,
            shouldNormalizeCuePositionProvider = {
                latestExternalSubtitleMimeType.value == MimeTypes.TEXT_VTT
            },
            shouldStripSdhProvider = { currentSubtitleStyle.stripSdh },
            volumeBoostAudioProcessor = volumeBoostAudioProcessor,
            audioPassthroughEnabled = playerSettings.androidAudioPassthroughEnabled,
            rtlSession = builtInRtlSession,
            presentCues = { cues ->
                val format = playerViewRef?.player?.currentTracks?.groups
                    ?.firstOrNull { it.type == C.TRACK_TYPE_TEXT && it.isSelected }
                    ?.getTrackFormat(0)
                if (sidecarControllerRef?.isSidecarActive() == true) emptyList()
                else subtitlePresenter.present(cues, format?.sampleMimeType != MimeTypes.TEXT_SSA && format?.codecs != MimeTypes.TEXT_SSA)
            },
            videoBoundsFractionProvider = {
                playerViewRef?.videoBoundsFraction(latestVideoAspectRatio.value)
            },
            onTextOutputCreated = cueNormalizingOutputRef::set,
        )
            .setExtensionRendererMode(effectiveDecoderPriority)
            .setEnableDecoderFallback(true)
            .setMapDV7ToHevc(effectiveMapDv7ToHevc)

        val trackSelector = DefaultTrackSelector(context).apply {
            var parameters = buildUponParameters()
                .setAllowInvalidateSelectionsOnRendererCapabilitiesChange(true)
            if (playerSettings.tunnelingEnabled) {
                parameters = parameters.setTunnelingEnabled(true)
            }
            val captioningManager = context.getSystemService(Context.CAPTIONING_SERVICE)
                as? android.view.accessibility.CaptioningManager
            if (captioningManager != null) {
                if (!runCatching { captioningManager.isEnabled }.getOrDefault(false)) {
                    parameters = parameters.setIgnoredTextSelectionFlags(
                        parameters.build().ignoredTextSelectionFlags or C.SELECTION_FLAG_DEFAULT
                    )
                }
                runCatching { captioningManager.locale }.getOrNull()?.let { locale ->
                    parameters = parameters.setPreferredTextLanguage(locale.isO3Language)
                }
            }
            if (playerSettings.subtitleStyle.useForcedSubtitles) {
                parameters = parameters.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            } else {
                parameters = parameters.setIgnoredTextSelectionFlags(
                    parameters.build().ignoredTextSelectionFlags or C.SELECTION_FLAG_FORCED
                )
            }
            setParameters(parameters)
        }

        val loadControl = playerSettings.buildPlaybackLoadControl(
            localFileSource = isLocalFileSource,
            loopbackSource = isLoopbackPlaybackSource(sourceUrl),
        )
            .let { control -> if (liveStream) LiveStartLoadControl(control) else control }
            .let { control -> MemoryPressureLoadControl(control) }

        val liveShaders = PlayerSettingsRepository.uiState.value.animeToggles()
            .shaderLoad(latestAnimeContent.value, enhance = false)
            .steppedDown(PlaybackShaderGuard.steps.value)
        val animeUpscaleEnabled = liveShaders.animeUpscale
        val animeLineSharpenEnabled = liveShaders.animeLineSharpen
        val animeVideoEffects = if (playerSettings.tunnelingEnabled) {
            emptyList()
        } else {
            AnimeShaders.exoVideoEffects(
                context = context,
                upscaleEnabled = animeUpscaleEnabled,
                lineSharpenEnabled = animeLineSharpenEnabled,
                statusTracker = animeStatusTracker,
            )
        }

        InAppLogger.info(
            "ExoPlayer/Android",
            "Initializing ExoPlayer decoderPriority=${effectiveDecoderPriority.decoderPriorityName()} " +
                "decoderFallback=true tunneling=${playerSettings.tunnelingEnabled} libass=$useLibass " +
                "libassRenderMode=$libassRenderMode mapDV7ToHevc=$effectiveMapDv7ToHevc " +
                "animeUpscale=$animeUpscaleEnabled " +
                "animeLineSharpen=$animeLineSharpenEnabled " +
                "animeEffects=${animeVideoEffects.isNotEmpty()}",
        )

        // Audio focus is handled by PlayerAudioFocus, so a denied request (e.g. during a call)
        // doesn't stop playback.
        val playerBuilder = ExoPlayer.Builder(context)
            .setAudioAttributes(playbackAudioAttributes, false)
            .setTrackSelector(trackSelector)
            .setLoadControl(loadControl)
            // A network stream holds a WakeLock and a WifiLock while it plays (media3 ExoPlayerImpl.updateWakeAndWifiLock);
            // a local file needs neither.
            .setWakeMode(if (NetworkRetry.isNetworkSource(sourceUrl)) C.WAKE_MODE_NETWORK else C.WAKE_MODE_NONE)

        val player = if (useLibass) {
            // Set render scale before building the player
            val scaleValue = when (playerSettings.libassRenderScale) {
                "THREE_QUARTER" -> 0.75f
                "HALF" -> 0.5f
                "THIRD" -> 0.33f
                "QUARTER" -> 0.25f
                else -> 1.0f
            }
            com.nuvio.tv.libass.media.AssHandler.setRenderScale(scaleValue)
            playerBuilder.buildWithAssSupportCompat(
                context = context,
                dataSourceFactory = dataSourceFactory,
                extractorsFactory = extractorsFactory,
                renderersFactory = renderersFactory,
                audioDelayUsProvider = audioDelayUs::get,
                drmSessionManagerProvider = drmSessionManagerProvider,
            ).also { builtPlayer ->
                builtPlayer.getAssHandlerCompat()?.applyAssFontScaleCompat(
                    playerSettings.assSubtitleStyle.assScale.toFloat(),
                )
                // Apply video effects only when ASS track was detected as selected.
                // On first init videoEffectsNeeded is false. When onTracksChanged
                // detects a selected ASS track, it flips to true which triggers a
                // player rebuild via the remember key.
                var assVideoEffects = emptyList<Effect>()
                if (videoEffectsNeeded) {
                    val effectiveMode = when {
                        playerSettings.tunnelingEnabled -> "OVERLAY"
                        animeVideoEffects.isNotEmpty() -> "VIDEO_EFFECT"
                        else -> playerSettings.libassRenderMode
                    }
                    if (effectiveMode != "OVERLAY") {
                        builtPlayer.getAssHandlerCompat()?.let { handler ->
                            assVideoEffects = listOf(com.nuvio.tv.libass.media.effect.AssVideoEffectAsync(handler))
                        }
                    }
                }
                val videoEffects = animeVideoEffects + assVideoEffects
                if (videoEffects.isNotEmpty()) {
                    builtPlayer.setVideoEffects(videoEffects)
                }
                exoVideoEffects.update(
                    pipelineConfigured = videoEffects.isNotEmpty(),
                    animeBuilt = animeVideoEffects.isNotEmpty(),
                    upscaleEnabled = animeUpscaleEnabled,
                    lineSharpenEnabled = animeLineSharpenEnabled,
                )
            }
        } else {
            val mediaSourceFactory = DefaultMediaSourceFactory(
                dataSourceFactory,
                extractorsFactory,
            )
            mediaSourceFactory.setLoadErrorHandlingPolicy(HlsRenditionFallbackPolicy())
            aiostreamsAss?.let { mediaSourceFactory.setSubtitleParserFactory(it.scripts()) }
            drmSessionManagerProvider?.let(mediaSourceFactory::setDrmSessionManagerProvider)

            playerBuilder
                .setRenderersFactory(renderersFactory)
                .setMediaSourceFactory(AudioDelayMediaSourceFactory(mediaSourceFactory, audioDelayUs::get))
                .build()
                .also { builtPlayer ->
                    if (animeVideoEffects.isNotEmpty()) {
                        builtPlayer.setVideoEffects(animeVideoEffects)
                    }
                    exoVideoEffects.update(
                        pipelineConfigured = animeVideoEffects.isNotEmpty(),
                        animeBuilt = animeVideoEffects.isNotEmpty(),
                        upscaleEnabled = animeUpscaleEnabled,
                        lineSharpenEnabled = animeLineSharpenEnabled,
                    )
                }
        }

        player.applySubtitleTrackPreferences(
            preferredLanguage = playerSettings.preferredSubtitleLanguage,
            useForcedSubtitles = playerSettings.subtitleStyle.useForcedSubtitles,
            autoSelectionApplied = false,
            hasActiveSubtitle = false,
            useCustomSubtitles = false,
        )
        player
    }

    val nowPlayingController = remember(context, exoPlayer) {
        AndroidPlayerNowPlayingController(
            context = context,
            controls = AndroidPlayerNowPlayingController.PlaybackControls(
                play = {
                    exoPlayer.playWhenReady = true
                    exoPlayer.play()
                },
                pause = exoPlayer::pause,
                seekTo = { positionMs -> exoPlayer.seekTo(positionMs.coerceAtLeast(0L)) },
                seekBy = { offsetMs ->
                    exoPlayer.seekTo((exoPlayer.currentPosition + offsetMs).coerceAtLeast(0L))
                },
            ),
        )
    }

    val exoMediaInfoCache = remember(exoPlayer) { ExoMediaInfoCache() }
    val liveEdgeRejoin = remember(exoPlayer) { if (liveStream) LiveEdgeRejoin() else null }

    fun dispatchExoPlayerSnapshot() {
        val snapshot = exoPlayer.snapshot(
            initializedVideoDecoderName,
            initializedAudioDecoderName,
            playerChapters,
            exoMediaInfoCache,
        ).copy(animeEnhancement = animeEnhancementStatus)
            .let { base ->
                base.copy(
                    isReconnecting = NetworkRetry.isNetworkSource(sourceUrl) && NetworkRetry.sourceRendered &&
                        (reconnectPending || (base.isLoading && !PlaybackNetworkState.isOnline())),
                )
            }
            .withFractionResumeHold(fractionResume)
            .let { base ->
                val session = bluraySession
                if (session == null || !session.hasTitles) {
                    base
                } else {
                    val extra = session.isExtraPlaying
                    base.copy(
                        isEnded = base.isEnded && !extra,
                        discTitles = session.titles(),
                        activeDiscTitleIndex = session.activeIndex,
                        discExtraPlaying = extra,
                        discFeaturePositionMs = session.featurePositionMs,
                    )
                }
            }
        latestOnSnapshot.value(snapshot)
        nowPlayingController.syncPlayback(snapshot)
    }

    fun releaseFractionResumeHold() {
        if (!fractionResume.isHolding) return
        fractionResume.fraction = null
        exoPlayer.playWhenReady = latestPlayWhenReady.value
        dispatchExoPlayerSnapshot()
    }

    // While a seek cache fills, the Matroska Cues at the end of the file are not looked for (see
    // NoRangeAwareExtractorsFactory), so the stream cannot seek. Once the cache is whole, preparing the same
    // item again at the same position reads them from the finished file and unlocks seeking.
    LaunchedEffect(exoPlayer, playerSourceKey) {
        val session = SeekCaches.session(sourceUrl) ?: return@LaunchedEffect
        session.state.first { it.complete }
        while (exoPlayer.playbackState != Player.STATE_READY) delay(500)
        if (exoPlayer.isCurrentMediaItemSeekable) return@LaunchedEffect
        val item = exoPlayer.currentMediaItem ?: return@LaunchedEffect
        val wasPlaying = exoPlayer.playWhenReady
        val positionMs = exoPlayer.currentPosition
        InAppLogger.info("ExoPlayer/Android", "Seek cache complete, preparing again at ${positionMs}ms to unlock seeking")
        exoPlayer.setPlaybackMediaItem(item, positionMs)
        exoPlayer.prepare()
        exoPlayer.playWhenReady = wasPlaying
    }

    LaunchedEffect(exoPlayer, playerSourceKey) {
        if (chaptersProbeDone || useYoutubeChunkedPlayback) return@LaunchedEffect
        // The chapter probe reads the finished file, which a download still running has not made yet.
        if (GrowingLocalFiles.forUrl(sourceUrl) != null) return@LaunchedEffect
        if (!PlayerSettingsRepository.uiState.value.androidExoChaptersEnabled) return@LaunchedEffect
        if (!isProgressivePlaybackSource(sourceUrl, sanitizedSourceResponseHeaders, normalizedStreamType)) {
            return@LaunchedEffect
        }
        while (
            exoPlayer.playbackState != Player.STATE_READY ||
            exoPlayer.duration == C.TIME_UNSET ||
            exoPlayer.isCurrentMediaItemLive
        ) {
            delay(500)
        }
        val chapterDataSourceFactory = PlatformPlaybackDataSourceFactory.create(
            context = context,
            defaultRequestHeaders = sanitizedSourceHeaders,
            defaultResponseHeaders = sanitizedSourceResponseHeaders,
            useYoutubeChunkedPlayback = false,
            useLongReadTimeout = isLoopbackPlaybackSource(sourceUrl),
        )
        val chapters = withTimeoutOrNull(20_000L) {
            PlayerChapterReader.read(sourceUrl, chapterDataSourceFactory)
        }.orEmpty()
        chaptersProbeDone = true
        if (chapters.isNotEmpty()) {
            playerChapters = chapters
            dispatchExoPlayerSnapshot()
        }
    }

    DisposableEffect(nowPlayingController) {
        onDispose { nowPlayingController.release() }
    }

    val audioFocus = remember(context, exoPlayer) {
        PlayerAudioFocus(
            context = context,
            playWhenReady = { exoPlayer.playWhenReady },
            pause = exoPlayer::pause,
            resume = exoPlayer::play,
        )
    }

    DisposableEffect(audioFocus) {
        onDispose { audioFocus.abandon() }
    }

    LaunchedEffect(exoPlayer, resolvedMediaItem, initialPositionRequestKey, playbackResumeGeneration) {
        val mediaItem = attachedAddonSubtitleConfig?.let { config ->
            resolvedMediaItem.buildUpon().setSubtitleConfigurations(listOf(config)).build()
        } ?: resolvedMediaItem
        InAppLogger.info(
            "ExoPlayer/Android",
            "load mediaItem uri=${InAppLogger.redactUrl(mediaItem.localConfiguration?.uri?.toString() ?: sourceUrl)} " +
                "mime=${mediaItem.localConfiguration?.mimeType ?: "unknown"} startPositionMs=${fallbackStartPositionMs ?: 0L}",
        )
        val requestedStartPositionMs = stallSession.prepareStartPositionMs(fallbackStartPositionMs)
        val mediaMimeType = mediaItem.localConfiguration?.mimeType
        if (bluraySession != null && mediaMimeType != MimeTypes.APPLICATION_M3U8 &&
            mediaMimeType != MimeTypes.APPLICATION_MPD && mediaMimeType != MimeTypes.APPLICATION_SS
        ) {
            if (bluraySession.resolveBeforePlayback() != null) {
                InAppLogger.info("ExoPlayer/Android", "Blu-ray source detected url=${InAppLogger.redactUrl(sourceUrl)}")
                discSnapshotVersion += 1
            }
        }
        playbackDiagnostics.attempt += 1
        playbackDiagnostics.prepareStartedAtMs = SystemClock.elapsedRealtime()
        Log.i(
            PLAYER_DIAGNOSTIC_TAG,
            "prepare begin attempt=${playbackDiagnostics.attempt} " +
                "source=${diagnosticPlaybackSource(sourceUrl)} audioSource=${!sourceAudioUrl.isNullOrBlank()} " +
                "mime=${mediaItem.localConfiguration?.mimeType ?: "auto"} " +
                "startPositionMs=${requestedStartPositionMs ?: 0L}",
        )
        // A Usenet engine link's startup is timed from here to its first frame.
        UsenetPlayback.markStartup(sourceUrl, "prepare")
        exoPlayer.setPlaybackMediaItem(mediaItem, requestedStartPositionMs)
        if (fractionResume.isHolding) exoPlayer.playWhenReady = false
        exoPlayer.prepare()
        if (!stallSession.isReopening(fallbackStartPositionMs)) {
            initialPositionRequestKey?.let { key ->
                latestOnInitialPositionHandled.value(
                    key,
                    requestedStartPositionMs != null || fractionResume.isHolding,
                )
            }
        }
    }

    val pendingSubtitleTrackIndex = remember { mutableListOf<Int>() }
    val pendingAudioTrackSelection = remember { mutableListOf<TrackSelectionSnapshot>() }
    // Ids of the audio tracks that were last known, which are still listed while the media loads.
    val listedAudioTrackIds = remember { mutableListOf<String?>() }
    var subtitleSelectionJob by remember { mutableStateOf<Job?>(null) }
    var addonSubtitleToReattach by remember { mutableStateOf<Pair<String, List<CuesWithTiming>>?>(null) }
    val isInPip = rememberIsInPictureInPicture()
    // Player size outside PiP, so PiP subtitles keep the full-screen size relative to the video.
    var playerSizeOutsidePip by remember { mutableStateOf(IntSize.Zero) }
    val pipVideoHeightPx by rememberUpdatedState(
        if (isInPip) displayedVideoHeightPx(playerSizeOutsidePip, exoPlayer.videoSize) ?: 0f else null,
    )

    val sidecarController = remember(exoPlayer, coroutineScope) {
        SidecarSubtitleController(
            scope = coroutineScope,
            getPlayer = { exoPlayer },
            getSubtitleDelayMs = { latestSubtitleDelayMs.value },
            getAudioDelayUs = audioDelayUs::get,
            presentCues = { cues -> subtitlePresenter.present(cues, sidecarControllerRef?.subtitleMimeType != MimeTypes.TEXT_SSA) },
            shouldStripSdh = { currentSubtitleStyle.stripSdh },
        ).also { sidecarControllerRef = it }
    }

    LaunchedEffect(sidecarController) {
        val subtitle = attachedSidecarSubtitle ?: return@LaunchedEffect
        if (sidecarController.isSidecarActive()) return@LaunchedEffect
        // fork:player:sidecar-restore - a rebuild that kept the loaded cues puts them back itself; loading again would undo their sync.
        if (addonSubtitleToReattach != null) return@LaunchedEffect
        val restored = sidecarController.startSidecarAddonSubtitle(
            url = subtitle.url,
            headers = subtitle.headers,
            useLibass = subtitle.useLibass,
        )
        if (restored) {
            exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                .buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                .build()
        }
    }

    val autoSyncCoordinator = rememberAutoSyncCoordinator( // AutoSync hook
        scope = coroutineScope,
        player = exoPlayer,
        sidecar = sidecarController,
        playerSourceKey = playerSourceKey,
        sourceUrl = sourceUrl,
        sourceHeaders = sanitizedSourceHeaders,
        externalSubtitles = externalSubtitles,
        useLibass = useLibass || useLibmpvAss,
        preferredSubtitleLanguage = playerSettings.preferredSubtitleLanguage,
        onMimeTypeSelected = { selectedExternalSubtitleMimeType = it },
        onSubtitleDelayChanged = { subtitleDelayMs = it },
    )

    fun syncPlayerViewKeepScreenOn() {
        playerViewRef?.keepScreenOn = exoPlayer.shouldKeepPlayerScreenOn()
    }

    fun preserveAudioSelectionForReload(reason: String) {
        // Without tracks yet, a selection still waiting from the previous reload is the one to keep.
        val selection = exoPlayer.captureSelectedTrack(C.TRACK_TYPE_AUDIO) ?: return
        pendingAudioTrackSelection.clear()
        pendingAudioTrackSelection.add(selection)
        Log.d(TAG, "$reason: preserving audio track index=${selection.index} id=${selection.id}")
    }

    LaunchedEffect(exoPlayer, animeEnhancementStatus, discSnapshotVersion) {
        dispatchExoPlayerSnapshot()
    }

    fun playDiscTitle(startPositionMs: Long, reason: String) {
        val mediaItem = attachedAddonSubtitleConfig?.let { config ->
            resolvedMediaItem.buildUpon().setSubtitleConfigurations(listOf(config)).build()
        } ?: resolvedMediaItem
        InAppLogger.info(
            "ExoPlayer/Android",
            "Blu-ray $reason title=${bluraySession?.activeIndex} startPositionMs=$startPositionMs",
        )
        exoPlayer.setPlaybackMediaItem(mediaItem, startPositionMs)
        exoPlayer.prepare()
        exoPlayer.playWhenReady = true
        discSnapshotVersion += 1
    }

    fun returnToDiscFeature(reason: String): Boolean {
        val resumeMs = bluraySession?.returnToFeature() ?: return false
        playDiscTitle(resumeMs, reason)
        return true
    }

    val liveSettings by rememberAnimeToggles()
    val shaderSteps by PlaybackShaderGuard.steps.collectAsState()
    val requestedShaders = liveSettings.shaderLoad(animeContent, enhance = false)
    LaunchedEffect(requestedShaders) { PlaybackShaderGuard.observe(requestedShaders) }
    val shaders = requestedShaders.steppedDown(shaderSteps)
    LaunchedEffect(exoPlayer, shaders) {
        val upscale = shaders.animeUpscale
        val sharpen = shaders.animeLineSharpen
        if (playerSettings.tunnelingEnabled) return@LaunchedEffect
        if (exoVideoEffects.matches(upscale, sharpen)) return@LaunchedEffect
        if (!exoVideoEffects.pipelineConfigured && !upscale && !sharpen) {
            exoVideoEffects.update(
                pipelineConfigured = false,
                animeBuilt = false,
                upscaleEnabled = false,
                lineSharpenEnabled = false,
            )
            return@LaunchedEffect
        }
        delay(ANIME_EFFECTS_REBUILD_DEBOUNCE_MS)
        InAppLogger.info("ExoPlayer/Android", "anime effects changed, rebuilding player upscale=$upscale lineSharpen=$sharpen")
        preserveAudioSelectionForReload("animeEffectsRebuild")
        val selectedSubtitle = exoPlayer.currentTracks.selectedTextTrackOrdinal()
        if (selectedSubtitle >= 0) {
            pendingSubtitleTrackIndex.clear()
            pendingSubtitleTrackIndex.add(selectedSubtitle)
        }
        if (useLibass && (upscale || sharpen) && !videoEffectsNeeded &&
            exoPlayer.currentTracks.hasSelectedAssWithoutDolbyVision()
        ) {
            videoEffectsNeeded = true
        }
        fallbackStartPositionMs = exoPlayer.currentPosition.coerceAtLeast(0L)
        animeRebuildGeneration += 1
    }

    val firstFrameRendered = remember(exoPlayer) { AtomicBoolean(false) }

    fun preserveSubtitleSelectionForNewPlayer() {
        addonSubtitleToReattach =
            (sidecarController.activeSidecarSubtitleKey ?: sidecarController.activeLibassExternalSubtitleKey)
                ?.let { it to sidecarController.sidecarTimedCues }
        if (exoPlayer.currentTracks.groups.none { it.type == C.TRACK_TYPE_TEXT }) return
        val selectedIndex = if (C.TRACK_TYPE_TEXT in exoPlayer.trackSelectionParameters.disabledTrackTypes) {
            -1
        } else {
            exoPlayer.captureSelectedTrack(C.TRACK_TYPE_TEXT)?.index ?: -1
        }
        pendingSubtitleTrackIndex.clear()
        pendingSubtitleTrackIndex.add(selectedIndex)
    }

    DisposableEffect(exoPlayer) {
        // Source and disc probes finish on another thread; once this player is gone their result is stale.
        var playerDisposed = false
        PlayerPictureInPictureManager.registerPausePlaybackCallback {
            exoPlayer.pause()
        }

        fun reportPlayerError(error: PlaybackException) {
            if (
                playerSettings.decoderPriority == DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON &&
                effectiveDecoderPriority != DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER &&
                error.isDecoderFailure()
            ) {
                Log.w(
                    TAG,
                    "Decoder failure (${error.errorCodeName}); retrying with app decoders",
                    error,
                )
                InAppLogger.warn(
                    "ExoPlayer/Android",
                    "Decoder failure ${error.errorCodeName}; retrying with preferred app decoders. " +
                        "cause=${error.cause?.let(InAppLogger::throwableSummary) ?: InAppLogger.throwableSummary(error)}",
                )
                preserveAudioSelectionForReload("decoder fallback")
                fallbackStartPositionMs = exoPlayer.currentPosition.coerceAtLeast(0L)
                decoderPriorityOverride = DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER
                preserveSubtitleSelectionForNewPlayer()
                latestOnError.value(null)
                return
            }
            InAppLogger.error(
                "ExoPlayer/Android",
                "Playback error code=${error.errorCodeName} message=${error.localizedMessage ?: error.message ?: "unknown"} " +
                    "cause=${error.cause?.let(InAppLogger::throwableSummary) ?: "none"}",
            )
            latestOnError.value(runBlocking { error.toDisplayMessage() })
        }

        val localSource = isLocalPlaybackSource(sourceUrl)
        val localSeekTimer = LocalSeekTimer("ExoPlayer", listOf("firstFrame", "ready"), SystemClock::elapsedRealtime)
        fun markLocalSeek(milestone: String) {
            if (!localSource) return
            localSeekTimer.mark(milestone, sourceScheme(sourceUrl))?.let { InAppLogger.info("ExoPlayer/Android", it) }
        }

        val listener = object : Player.Listener {
            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                if (localSource && reason == Player.DISCONTINUITY_REASON_SEEK) {
                    localSeekTimer.begin(oldPosition.positionMs, newPosition.positionMs)
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                localSeekTimer.cancel()
                syncPlayerViewKeepScreenOn()
                InAppLogger.error(
                    "ExoPlayer/Android",
                    "onPlayerError code=${error.errorCodeName} recoverableProbe=${!probeAttempted} " +
                        "message=${error.localizedMessage ?: error.message ?: "unknown"}",
                )
                Log.e(
                    PLAYER_DIAGNOSTIC_TAG,
                    "error attempt=${playbackDiagnostics.attempt} " +
                        "elapsedMs=${diagnosticElapsedSince(playbackDiagnostics.prepareStartedAtMs)} " +
                        "code=${error.errorCodeName} cause=${error.cause?.javaClass?.simpleName ?: "none"} " +
                        "positionMs=${exoPlayer.currentPosition.coerceAtLeast(0L)} " +
                        "bufferedMs=${exoPlayer.bufferedPosition.coerceAtLeast(0L)} " +
                        "durationMs=${exoPlayer.duration.coerceAtLeast(0L)} " +
                        "message=${diagnosticPlayerMessage(error.message)} " +
                        "causeChain=${diagnosticThrowableChain(error)}",
                    error,
                )

                if (liveEdgeRejoin?.tryRejoin(error, exoPlayer) == true) {
                    InAppLogger.warn("ExoPlayer/Android", "Live stream fell behind its window; rejoining the live edge")
                    latestOnError.value(null)
                    return
                }

                if (bluraySession?.isExtraPlaying == true) {
                    InAppLogger.warn(
                        "ExoPlayer/Android",
                        "Blu-ray extra failed code=${error.errorCodeName}; returning to the feature",
                    )
                    if (returnToDiscFeature("extra failed")) {
                        latestOnError.value(null)
                        Toast.makeText(
                            context,
                            runBlocking { getString(Res.string.player_disc_title_failed) },
                            Toast.LENGTH_SHORT,
                        ).show()
                        return
                    }
                }

                val positionMs = exoPlayer.currentPosition.coerceAtLeast(0L)
                val durationMs = exoPlayer.duration.coerceAtLeast(0L)
                // A platform Dolby decoder that fails to start or decode: remember it and rebuild once,
                // now with the platform Dolby decoders hidden so ffmpeg takes over from this position.
                val decoderInit = error.cause as? androidx.media3.exoplayer.mediacodec.MediaCodecRenderer.DecoderInitializationException
                val failingDecoder = decoderInit?.codecInfo?.name ?: initializedAudioDecoderName
                if (!PlatformDolbyDecoderPolicy.alreadyFailed() &&
                    isPlatformDolbyDecoderFailure(
                        errorCodeIsDecoderFailure = error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
                            error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED,
                        decoderName = failingDecoder,
                        mimeType = decoderInit?.mimeType,
                    )
                ) {
                    PlatformDolbyDecoderPolicy.markFailed()
                    InAppLogger.warn(
                        "ExoPlayer/Audio",
                        "platform Dolby decoder $failingDecoder failed (${error.errorCodeName}); reopening with ffmpeg at ${positionMs}ms",
                    )
                    preserveAudioSelectionForReload("dolbyDecoderFallback")
                    fallbackStartPositionMs = positionMs
                    animeRebuildGeneration += 1
                    latestOnError.value(null)
                    return
                }
                if (!playerDisposed && NetworkRetry.sourceRendered && NetworkRetry.isNetworkPlaybackError(error, sourceUrl)) {
                    val attempt = reconnectAttempt
                    reconnectAttempt = attempt + 1
                    reconnectPending = true
                    stallSession.onNetworkFailure(positionMs, durationMs)
                    InAppLogger.warn(
                        "ExoPlayer/Android",
                        "network error code=${error.errorCodeName}; reconnecting at ${positionMs}ms attempt=$attempt " +
                            "online=${PlaybackNetworkState.isOnline()}",
                    )
                    coroutineScope.launch {
                        PlaybackNetworkState.online.first { it }
                        delay(NetworkRetry.reconnectDelayMs(attempt))
                        if (playerDisposed) return@launch
                        preserveAudioSelectionForReload("network reconnect")
                        playbackResumeGeneration = stallSession.resumeGeneration
                        latestOnError.value(null)
                    }
                    return
                }
                if (
                    stallSession.onFailure(
                        failure = error.toPlaybackSourceFailure(),
                        positionMs = positionMs,
                        durationMs = durationMs,
                    )
                ) {
                    val resumeMs = stallSession.prepareStartPositionMs()
                    Log.w(TAG, "Playback stalled at ${resumeMs}ms. Reopening at that position.")
                    Log.i(
                        PLAYER_DIAGNOSTIC_TAG,
                        "stall resume positionMs=$resumeMs durationMs=$durationMs",
                    )
                    preserveAudioSelectionForReload("stall resume")
                    playbackResumeGeneration = stallSession.resumeGeneration
                    latestOnError.value(null)
                    return
                }

                val isSourceError = error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW ||
                        error.errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED ||
                        // A playlist address that serves a video file fails to parse as a playlist.
                        error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED ||
                        error.cause?.toString()?.contains("UnrecognizedInputFormatException") == true ||
                        // A channel link often names no format (or the wrong one): the probe reads what the server sends.
                        (liveStream && error.errorCode in LIVE_PROBE_ERROR_CODES)

                val discSession = bluraySession
                val isContainerError = error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
                    error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ||
                    error.errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED ||
                    error.cause?.toString()?.contains("UnrecognizedInputFormatException") == true
                if (discSession != null && discSession.canProbeAfterFailure && isContainerError && exoPlayer.duration == C.TIME_UNSET) {
                    val resumeMs = stallSession.prepareStartPositionMs(fallbackStartPositionMs) ?: positionMs
                    coroutineScope.launch {
                        val recovered = discSession.probeAfterFailure() != null
                        if (playerDisposed) return@launch
                        if (recovered) {
                            InAppLogger.warn(
                                "ExoPlayer/Android",
                                "Source error recovered by Blu-ray probe url=${InAppLogger.redactUrl(sourceUrl)}",
                            )
                            latestOnError.value(null)
                            playDiscTitle(resumeMs, "probe")
                            return@launch
                        }
                        handleSourceError(error, isSourceError)
                    }
                    return
                }

                handleSourceError(error, isSourceError)
            }

            private fun handleSourceError(error: PlaybackException, isSourceError: Boolean) {
                if (isSourceError && !stallSession.probeAttempted) {
                    stallSession.markMimeProbe()
                    coroutineScope.launch {
                        val probedMime = withContext(Dispatchers.IO) {
                            probeMimeType(sourceUrl, sanitizedSourceHeaders)
                        }
                        if (playerDisposed) return@launch
                        if (probedMime != null && probedMime != resolvedMediaItem.localConfiguration?.mimeType) {
                            Log.d(TAG, "Playback failed with source error. Probed MIME type: $probedMime. Retrying...")
                            InAppLogger.warn(
                                "ExoPlayer/Android",
                                "Source error recovered by MIME probe mime=$probedMime url=${InAppLogger.redactUrl(sourceUrl)}",
                            )
                            resolvedMediaItem = resolvedMediaItem.buildUpon()
                                .setMimeType(probedMime)
                                .build()
                            latestOnError.value(null)
                            return@launch
                        }
                        reportPlayerError(error)
                    }
                    return
                }

                reportPlayerError(error)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                // The start position is for the next player.
                if (isBeingReplaced) return
                val stateName = when (playbackState) {
                    Player.STATE_IDLE -> "IDLE"
                    Player.STATE_BUFFERING -> "BUFFERING"
                    Player.STATE_READY -> "READY"
                    Player.STATE_ENDED -> "ENDED"
                    else -> "UNKNOWN($playbackState)"
                }
                Log.d(TAG, "onPlaybackStateChanged: $stateName")
                InAppLogger.debug("ExoPlayer/Android", "state=$stateName playWhenReady=${exoPlayer.playWhenReady}")
                if (playbackState == Player.STATE_READY) UsenetPlayback.markStartup(sourceUrl, "player_ready")
                if (playbackState == Player.STATE_READY) markLocalSeek("ready")
                Log.i(
                    PLAYER_DIAGNOSTIC_TAG,
                    "state=$stateName attempt=${playbackDiagnostics.attempt} " +
                        "elapsedMs=${diagnosticElapsedSince(playbackDiagnostics.prepareStartedAtMs)} " +
                        "positionMs=${exoPlayer.currentPosition.coerceAtLeast(0L)} " +
                        "bufferedMs=${exoPlayer.bufferedPosition.coerceAtLeast(0L)} " +
                        "durationMs=${exoPlayer.duration.coerceAtLeast(0L)} " +
                        "playWhenReady=${exoPlayer.playWhenReady} " +
                        "terminalError=${exoPlayer.playerError?.errorCodeName ?: "none"}",
                )
                if (playbackState == Player.STATE_READY && fractionResume.isHolding) {
                    val awaitsVideoFrame = fractionResume.seekIssued &&
                        exoPlayer.currentTracks.containsType(C.TRACK_TYPE_VIDEO)
                    if (!awaitsVideoFrame) releaseFractionResumeHold()
                }
                if (playbackState == Player.STATE_ENDED && bluraySession?.isExtraPlaying == true &&
                    returnToDiscFeature("extra ended")
                ) {
                    syncPlayerViewKeepScreenOn()
                    return
                }
                if (playbackState == Player.STATE_READY) {
                    fallbackStartPositionMs = null
                    reconnectAttempt = 0
                    reconnectPending = false
                    stallSession.onReady()
                    latestOnError.value(null)
                    exoPlayer.logCurrentTracks("STATE_READY")
                    exoPlayer.logSelectedPlaybackDetails("STATE_READY")
                }
                syncPlayerViewKeepScreenOn()
                dispatchExoPlayerSnapshot()
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (playWhenReady) audioFocus.request()
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                InAppLogger.debug("ExoPlayer/Android", "isPlaying=$isPlaying")
                Log.i(
                    PLAYER_DIAGNOSTIC_TAG,
                    "isPlaying=$isPlaying attempt=${playbackDiagnostics.attempt} " +
                        "elapsedMs=${diagnosticElapsedSince(playbackDiagnostics.prepareStartedAtMs)} " +
                        "positionMs=${exoPlayer.currentPosition.coerceAtLeast(0L)}",
                )
                syncPlayerViewKeepScreenOn()
                dispatchExoPlayerSnapshot()
            }

            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                val fraction = fractionResume.fraction ?: return
                if (fractionResume.seekIssued) return
                val durationMs = exoPlayer.duration
                if (durationMs <= 0L) return
                if (exoPlayer.isCurrentMediaItemSeekable) {
                    fractionResume.seekIssued = true
                    exoPlayer.seekTo((durationMs.toDouble() * fraction.toDouble()).toLong())
                } else {
                    releaseFractionResumeHold()
                }
            }

            override fun onRenderedFirstFrame() {
                markLocalSeek("firstFrame")
                // An in-buffer seek never leaves READY, so there is no later transition to wait for.
                if (exoPlayer.playbackState == Player.STATE_READY) markLocalSeek("ready")
                firstFrameRendered.set(true)
                NetworkRetry.sourceRendered = true
                if (fractionResume.seekIssued) releaseFractionResumeHold()
                InAppLogger.info(
                    "ExoPlayer/Android",
                    "firstFrame attempt=${playbackDiagnostics.attempt} " +
                        "elapsedMs=${diagnosticElapsedSince(playbackDiagnostics.prepareStartedAtMs)} " +
                        "positionMs=${exoPlayer.currentPosition.coerceAtLeast(0L)}",
                )
                Log.i(
                    PLAYER_DIAGNOSTIC_TAG,
                    "firstFrame attempt=${playbackDiagnostics.attempt} " +
                        "elapsedMs=${diagnosticElapsedSince(playbackDiagnostics.prepareStartedAtMs)} " +
                        "positionMs=${exoPlayer.currentPosition.coerceAtLeast(0L)}",
                )
                // The frame is on screen: a Usenet release's startup ends here, before it reports playing.
                UsenetPlayback.onFirstFrame(sourceUrl)
            }

            override fun onPlaybackParametersChanged(playbackParameters: androidx.media3.common.PlaybackParameters) {
                InAppLogger.debug(
                    "ExoPlayer/Android",
                    "playbackSpeed=${playbackParameters.speed} pitch=${playbackParameters.pitch}",
                )
                dispatchExoPlayerSnapshot()
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                InAppLogger.info("ExoPlayer/Android", "videoSize=${videoSize.toLogSummary()}")
                dispatchExoPlayerSnapshot() // fork:player:snapshot-args
                if (videoSize.width > 0 && videoSize.height > 0) {
                    // Include anamorphic pixel width so fitted subtitle geometry follows
                    // the display aspect ratio reported by Media3.
                    videoAspectRatio = (
                        videoSize.width.toFloat() * videoSize.pixelWidthHeightRatio
                    ) / videoSize.height.toFloat()
                }
                if (exoVideoEffects.pipelineConfigured) {
                    val sourceFormat = exoPlayer.videoFormat
                    if (sourceFormat != null && sourceFormat.width > 0 && sourceFormat.height > 0) {
                        exoPlayer.getAssHandlerCompat()?.setVideoSize(sourceFormat.width, sourceFormat.height)
                    }
                }
                dispatchExoPlayerSnapshot()
                playerViewRef?.post {
                    playerViewRef?.syncLibassOverlayGeometry()
                }
            }

            private var isBeingReplaced = false

            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                // The pending selections are for the next player.
                if (isBeingReplaced) return
                Log.d(TAG, "onTracksChanged: ${tracks.groups.size} groups total")
                val selectedTextTrackKey = selectedTextTrackKey(tracks)
                if (selectedTextTrackKey != lastSelectedTextTrackKey) {
                    lastSelectedTextTrackKey = selectedTextTrackKey
                    builtInRtlSession.reset()
                }
                InAppLogger.info("ExoPlayer/Android", "tracksChanged groups=${tracks.groups.size}")
                if (!tracks.isEmpty) UsenetPlayback.markStartup(sourceUrl, "tracks_known")
                exoPlayer.logCurrentTracks("onTracksChanged")
                exoPlayer.logSelectedPlaybackDetails("onTracksChanged")
                val audioGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
                if (audioGroups.isNotEmpty()) {
                    listedAudioTrackIds.clear()
                    audioGroups.mapTo(listedAudioTrackIds) { it.mediaTrackGroup.getFormat(0).id }
                }
                pendingAudioTrackSelection.firstOrNull()?.let { selection ->
                    if (tracks.groups.any { it.type == C.TRACK_TYPE_AUDIO }) {
                        pendingAudioTrackSelection.clear()
                        val restored = exoPlayer.restoreTrackSelection(selection)
                        Log.d(TAG, "onTracksChanged: restored pending audio selection=$restored")
                    }
                }
                if (
                    sidecarController.isSidecarActive() ||
                    sidecarController.activeLibassExternalSubtitleKey != null
                ) {
                    // An add-on subtitle attached in the meantime replaces it.
                    pendingSubtitleTrackIndex.clear()
                }
                if (pendingSubtitleTrackIndex.isNotEmpty() && tracks.groups.isNotEmpty()) {
                    val idx = pendingSubtitleTrackIndex.removeAt(0)
                    Log.d(TAG, "onTracksChanged: applying pending subtitle selection index=$idx")
                    exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                        .buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, idx < 0)
                        .build()
                    if (idx >= 0) {
                        exoPlayer.selectTrackByIndex(C.TRACK_TYPE_TEXT, idx)
                    }
                }
                // Trigger player rebuild with video effects when ASS track becomes selected
                // and render mode is VIDEO_EFFECT.
                if (!videoEffectsNeeded && useLibass && exoVideoEffects.libassRenderMode(libassRenderMode) != "OVERLAY") {
                    val hasSelectedAss = tracks.groups.any { group ->
                        group.isSelected && group.type == C.TRACK_TYPE_TEXT &&
                            (0 until group.length).any { i ->
                                group.isTrackSelected(i) && group.getTrackFormat(i).isAssSubtitleFormat()
                            }
                    }
                    val hasDvVideo = tracks.groups.any { group ->
                        group.isSelected && group.type == C.TRACK_TYPE_VIDEO &&
                            (0 until group.length).any { i ->
                                group.getTrackFormat(i).sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION
                            }
                    }
                    if (hasSelectedAss && !hasDvVideo) {
                        Log.d(TAG, "onTracksChanged: ASS track selected, triggering video effect rebuild")
                        // Save current subtitle selection to restore after rebuild.
                        // Find the selected text track index in the current tracks.
                        var selectedSubIdx = -1
                        var textIdx = 0
                        for (group in tracks.groups) {
                            if (group.type != C.TRACK_TYPE_TEXT) continue
                            for (i in 0 until group.length) {
                                if (group.isTrackSelected(i)) {
                                    selectedSubIdx = textIdx
                                }
                                textIdx++
                            }
                        }
                        if (selectedSubIdx >= 0) {
                            pendingSubtitleTrackIndex.clear()
                            pendingSubtitleTrackIndex.add(selectedSubIdx)
                        }
                        preserveAudioSelectionForReload("assVideoEffects")
                        fallbackStartPositionMs = exoPlayer.currentPosition.coerceAtLeast(0L)
                        isBeingReplaced = true
                        videoEffectsNeeded = true
                    }
                }
                dispatchExoPlayerSnapshot()
            }
        }

        val analyticsListener = object : AnalyticsListener {
            private var lastBandwidthLogUptimeMs = 0L

            override fun onVideoDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long,
            ) {
                initializedVideoDecoderName = decoderName
                InAppLogger.info(
                    "ExoPlayer/Android",
                    "videoDecoder=$decoderName acceleration=${decoderName.decoderAccelerationHint()} initMs=$initializationDurationMs",
                )
                dispatchExoPlayerSnapshot()
            }

            override fun onAudioDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long,
            ) {
                initializedAudioDecoderName = decoderName
                InAppLogger.info(
                    "ExoPlayer/Android",
                    "audioDecoder=$decoderName acceleration=${decoderName.decoderAccelerationHint()} initMs=$initializationDurationMs",
                )
                dispatchExoPlayerSnapshot()
            }

            // Silent stretches leave no error line: an underrun or a format change is the only trace.
            override fun onAudioUnderrun(
                eventTime: AnalyticsListener.EventTime,
                bufferSize: Int,
                bufferSizeMs: Long,
                elapsedSinceLastFeedMs: Long,
            ) {
                InAppLogger.warn(
                    "ExoPlayer/Audio",
                    "underrun pos=${eventTime.currentPlaybackPositionMs}ms bufferSize=$bufferSize " +
                        "bufferMs=$bufferSizeMs sinceLastFeedMs=$elapsedSinceLastFeedMs",
                )
            }

            override fun onAudioSinkError(eventTime: AnalyticsListener.EventTime, audioSinkError: Exception) {
                InAppLogger.error(
                    "ExoPlayer/Audio",
                    "sinkError pos=${eventTime.currentPlaybackPositionMs}ms ${InAppLogger.throwableSummary(audioSinkError)}",
                )
            }

            override fun onAudioCodecError(eventTime: AnalyticsListener.EventTime, audioCodecError: Exception) {
                InAppLogger.error(
                    "ExoPlayer/Audio",
                    "codecError pos=${eventTime.currentPlaybackPositionMs}ms ${InAppLogger.throwableSummary(audioCodecError)}",
                )
            }

            override fun onAudioInputFormatChanged(
                eventTime: AnalyticsListener.EventTime,
                format: Format,
                decoderReuseEvaluation: androidx.media3.exoplayer.DecoderReuseEvaluation?,
            ) {
                InAppLogger.info(
                    "ExoPlayer/Audio",
                    "inputFormat pos=${eventTime.currentPlaybackPositionMs}ms mime=${format.sampleMimeType} " +
                        "channels=${format.channelCount} sampleRate=${format.sampleRate} bitrate=${format.bitrate}",
                )
            }

            override fun onAudioEnabled(
                eventTime: AnalyticsListener.EventTime,
                decoderCounters: androidx.media3.exoplayer.DecoderCounters,
            ) {
                InAppLogger.info("ExoPlayer/Audio", "enabled pos=${eventTime.currentPlaybackPositionMs}ms")
            }

            override fun onAudioDisabled(
                eventTime: AnalyticsListener.EventTime,
                decoderCounters: androidx.media3.exoplayer.DecoderCounters,
            ) {
                InAppLogger.info(
                    "ExoPlayer/Audio",
                    "disabled pos=${eventTime.currentPlaybackPositionMs}ms " +
                        "droppedBuffers=${decoderCounters.droppedBufferCount} skippedBuffers=${decoderCounters.skippedOutputBufferCount}",
                )
            }

            override fun onAudioPositionAdvancing(eventTime: AnalyticsListener.EventTime, playoutStartSystemTimeMs: Long) {
                InAppLogger.info("ExoPlayer/Audio", "positionAdvancing pos=${eventTime.currentPlaybackPositionMs}ms")
            }

            override fun onVolumeChanged(eventTime: AnalyticsListener.EventTime, volume: Float) {
                InAppLogger.info("ExoPlayer/Audio", "volume=$volume pos=${eventTime.currentPlaybackPositionMs}ms")
            }

            override fun onSkipSilenceEnabledChanged(eventTime: AnalyticsListener.EventTime, skipSilenceEnabled: Boolean) {
                InAppLogger.info("ExoPlayer/Audio", "skipSilence=$skipSilenceEnabled pos=${eventTime.currentPlaybackPositionMs}ms")
            }

            override fun onPlaybackSuppressionReasonChanged(eventTime: AnalyticsListener.EventTime, playbackSuppressionReason: Int) {
                InAppLogger.info(
                    "ExoPlayer/Audio",
                    "suppressionReason=$playbackSuppressionReason pos=${eventTime.currentPlaybackPositionMs}ms",
                )
            }

            override fun onAudioAttributesChanged(
                eventTime: AnalyticsListener.EventTime,
                audioAttributes: androidx.media3.common.AudioAttributes,
            ) {
                InAppLogger.info(
                    "ExoPlayer/Audio",
                    "attributes usage=${audioAttributes.usage} contentType=${audioAttributes.contentType}",
                )
            }

            override fun onLoadError(
                eventTime: AnalyticsListener.EventTime,
                loadEventInfo: LoadEventInfo,
                mediaLoadData: MediaLoadData,
                error: IOException,
                wasCanceled: Boolean,
            ) {
                InAppLogger.warn(
                    "Network/Playback",
                    "loadError url=${InAppLogger.redactUrl(loadEventInfo.uri.toString())} " +
                        "type=${mediaLoadData.dataType} trackType=${mediaLoadData.trackType} canceled=$wasCanceled " +
                        "error=${InAppLogger.throwableSummary(error)}",
                )
            }

            override fun onBandwidthEstimate(
                eventTime: AnalyticsListener.EventTime,
                totalLoadTimeMs: Int,
                totalBytesLoaded: Long,
                bitrateEstimate: Long,
            ) {
                val now = SystemClock.uptimeMillis()
                if (now - lastBandwidthLogUptimeMs < 5_000L) return
                lastBandwidthLogUptimeMs = now
                InAppLogger.debug(
                    "Network/Playback",
                    "bandwidth bitrate=${bitrateEstimate.formatBitrate()} " +
                        "totalBytes=${totalBytesLoaded.formatBytes()} loadTimeMs=$totalLoadTimeMs",
                )
            }
        }

        exoPlayer.addListener(listener)
        exoPlayer.addAnalyticsListener(analyticsListener)
        val networkSource = NetworkRetry.isNetworkSource(sourceUrl)
        var holdingNetwork = false
        var onlineHoldJob: Job? = null
        fun syncNetworkHold() {
            val state = exoPlayer.playbackState
            val want = NetworkRetry.wantsNetworkHold(
                networkSource = networkSource,
                playWhenReady = exoPlayer.playWhenReady,
                playing = state == Player.STATE_READY || state == Player.STATE_BUFFERING,
                hasError = exoPlayer.playerError != null,
                reconnecting = reconnectPending,
                online = PlaybackNetworkState.isOnline(),
            )
            if (want == holdingNetwork) return
            holdingNetwork = want
            if (want) NetworkHold.acquire("player") else NetworkHold.release("player")
        }
        val networkHoldListener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) = syncNetworkHold()
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = syncNetworkHold()
            override fun onPlayerError(error: PlaybackException) = syncNetworkHold()
        }
        if (networkSource) {
            PlaybackNetworkState.acquire(context)
            exoPlayer.addListener(networkHoldListener)
            syncNetworkHold()
            // Offline the locks are let go; they are taken again when the network returns (ConnectivityManager callback).
            onlineHoldJob = coroutineScope.launch { PlaybackNetworkState.online.collect { syncNetworkHold() } }
        }
        val usenetStartupListener = object : AnalyticsListener {
            override fun onVideoDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long,
            ) {
                UsenetPlayback.markStartup(sourceUrl, "decoder_ready")
                UsenetPlayback.markStartupValue(sourceUrl, "decoder_init_duration", initializationDurationMs)
            }
        }
        exoPlayer.addAnalyticsListener(usenetStartupListener)
        onDispose {
            playerDisposed = true
            PlayerPictureInPictureManager.registerPausePlaybackCallback(null)
            exoPlayer.removeListener(listener)
            if (networkSource) {
                exoPlayer.removeListener(networkHoldListener)
                onlineHoldJob?.cancel()
                if (holdingNetwork) NetworkHold.release("player")
                PlaybackNetworkState.release()
            }
            exoPlayer.removeAnalyticsListener(analyticsListener)
            exoPlayer.removeAnalyticsListener(usenetStartupListener)
            playerViewRef?.keepScreenOn = false
            subtitleSelectionJob?.cancel()
            sidecarController.stopSidecarAddonSubtitle(clearView = true)
        }
    }

    // A black screen with sound raises no PlaybackException, so neither the decoder retry nor the
    // engine switch would run. When a visible, playing video shows no frame for a while, treat it as
    // a decoder failure: once retry with app decoders (and the DV7 mapping for a profile 7 track),
    // then fail the way a decoder error does.
    LaunchedEffect(exoPlayer) {
        var stalledMs = 0L
        // The retry rebuilds the player and starts this again, so "once" means one retry, one failure.
        while (!firstFrameRendered.get() && !firstFrameWatchdogDone) {
            delay(FIRST_FRAME_POLL_MS)
            val videoFormat = exoPlayer.currentTracks.groups
                .firstOrNull { it.type == C.TRACK_TYPE_VIDEO && it.isSelected }
                ?.let { group -> (0 until group.length).firstOrNull { group.isTrackSelected(it) }?.let(group::getTrackFormat) }
            val surfaceAttached = playerViewRef?.let { view ->
                view.player === exoPlayer && view.videoSurfaceView?.isAttachedToWindow == true
            } == true
            val waiting = exoPlayer.playbackState == Player.STATE_READY &&
                exoPlayer.playWhenReady &&
                videoFormat != null &&
                surfaceAttached &&
                lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            stalledMs = if (waiting) stalledMs + FIRST_FRAME_POLL_MS else 0L
            if (stalledMs < FIRST_FRAME_TIMEOUT_MS) continue

            val isDv7 = videoFormat?.codecs?.let { it.startsWith("dvhe.07") || it.startsWith("dvh1.07") } == true
            val canPreferAppDecoders = effectiveDecoderPriority != DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER
            val canMapDv7 = isDv7 && !effectiveMapDv7ToHevc
            InAppLogger.warn(
                "ExoPlayer/Android",
                "No video frame ${FIRST_FRAME_TIMEOUT_MS}ms after playback became ready " +
                    "codecs=${videoFormat?.codecs} dv7=$isDv7 decoderPriority=${effectiveDecoderPriority.decoderPriorityName()}",
            )
            if (canPreferAppDecoders || canMapDv7) {
                InAppLogger.warn(
                    "ExoPlayer/Android",
                    "Retrying with preferred app decoders" + if (canMapDv7) " and DV7 mapped to HEVC" else "",
                )
                preserveAudioSelectionForReload(if (canMapDv7) "decoder fallback dv7" else "decoder fallback")
                fallbackStartPositionMs = exoPlayer.currentPosition.coerceAtLeast(0L)
                decoderPriorityOverride = DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER
                if (canMapDv7) mapDv7Override = true
                latestOnError.value(null)
            } else {
                firstFrameWatchdogDone = true
                val error = PlaybackException(
                    "No video frame was shown",
                    null,
                    PlaybackException.ERROR_CODE_DECODING_FAILED,
                )
                InAppLogger.error(
                    "ExoPlayer/Android",
                    "Black screen after the decoder retry; reporting a playback failure",
                )
                latestOnError.value(error.toDisplayMessage())
            }
            break
        }
    }

    DisposableEffect(exoPlayer, lifecycleOwner) {
        val activity = context.findActivity()
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    InAppLogger.debug(
                        "ExoPlayer/Android",
                        "lifecycle ON_START restorePlayWhenReady=${latestPlayWhenReady.value}",
                    )
                    exoPlayer.playWhenReady = latestPlayWhenReady.value && !fractionResume.isHolding
                }
                Lifecycle.Event.ON_STOP -> {
                    val isInPictureInPicture =
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && activity?.isInPictureInPictureMode == true
                    val isFinishing = activity?.isFinishing == true
                    InAppLogger.debug(
                        "ExoPlayer/Android",
                        "lifecycle ON_STOP pip=$isInPictureInPicture finishing=$isFinishing positionMs=${exoPlayer.currentPosition.coerceAtLeast(0L)}",
                    )
                    if (!isInPictureInPicture || isFinishing) {
                        exoPlayer.pause()
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            InAppLogger.info(
                "ExoPlayer/Android",
                "release positionMs=${exoPlayer.currentPosition.coerceAtLeast(0L)} durationMs=${exoPlayer.duration.coerceAtLeast(0L)}",
            )
            playerViewRef?.releaseLibassOverlay()
            exoPlayer.release()
        }
    }

    DisposableEffect(aiostreamsAss) {
        onDispose { aiostreamsAss?.release() }
    }

    DisposableEffect(exoPlayer, aiostreamsAss) {
        aiostreamsAss?.bind(exoPlayer)
        onDispose { aiostreamsAss?.unbind(exoPlayer) }
    }

    LaunchedEffect(aiostreamsAss, subtitleDelayMs) {
        aiostreamsAss?.setSubtitleDelayMs(subtitleDelayMs)
    }

    LaunchedEffect(exoPlayer, playWhenReady) {
        exoPlayer.playWhenReady = latestPlayWhenReady.value && !fractionResume.isHolding
        syncPlayerViewKeepScreenOn()
        dispatchExoPlayerSnapshot()
    }

    LaunchedEffect(exoPlayer) {
        onControllerReady(
            autoSyncCoordinator.wrap(object : PlayerEngineController { // AutoSync hook
                override val playbackEngine = AndroidPlaybackEngine.ExoPlayer

                private var lastAppliedVolume: Float? = null

                override fun networkSpeedBytesPerSecond(): Long? =
                    networkSpeedSampler.sample(networkBytesRead.get(), SystemClock.elapsedRealtime())

                private val audioTrackCache = AudioTrackCache()
                override fun play() {
                    InAppLogger.debug("ExoPlayer/Android", "control play positionMs=${exoPlayer.currentPosition.coerceAtLeast(0L)}")
                    exoPlayer.playWhenReady = true
                    exoPlayer.play()
                }

                // Fork: ExoPlayer chapters come from PlayerChapterReader (MKV + MP4) through the
                // playback snapshot, gated by the upstream "Show Chapters" toggle; see the probe
                // in ExoPlayerSurface. Upstream's MatroskaChapterLoader is not used.

                override fun pause() {
                    InAppLogger.debug("ExoPlayer/Android", "control pause positionMs=${exoPlayer.currentPosition.coerceAtLeast(0L)}")
                    exoPlayer.pause()
                }

                override fun releaseForExit() {
                    if (exoPlayer.isPlaying || exoPlayer.playWhenReady) {
                        InAppLogger.info("ExoPlayer/Android", "releaseForExit pause positionMs=${exoPlayer.currentPosition.coerceAtLeast(0L)}")
                    }
                    exoPlayer.playWhenReady = false
                    exoPlayer.pause()
                }

                override fun seekTo(positionMs: Long) {
                    val targetMs = positionMs.coerceAtLeast(0L)
                    InAppLogger.info(
                        "ExoPlayer/Android",
                        "control seekTo fromMs=${exoPlayer.currentPosition.coerceAtLeast(0L)} targetMs=$targetMs",
                    )
                    exoPlayer.seekTo(targetMs)
                }

                override fun seekBy(offsetMs: Long) {
                    val currentMs = exoPlayer.currentPosition.coerceAtLeast(0L)
                    val targetMs = (currentMs + offsetMs).coerceAtLeast(0L)
                    InAppLogger.info("ExoPlayer/Android", "control seekBy offsetMs=$offsetMs fromMs=$currentMs targetMs=$targetMs")
                    exoPlayer.seekTo(targetMs)
                }

                override fun retry() {
                    InAppLogger.info("ExoPlayer/Android", "control retry positionMs=${exoPlayer.currentPosition.coerceAtLeast(0L)}")
                    exoPlayer.prepare()
                    exoPlayer.playWhenReady = true
                }

                override fun setPlaybackSpeed(speed: Float) {
                    InAppLogger.info("ExoPlayer/Android", "control speed=$speed")
                    exoPlayer.setPlaybackSpeed(speed)
                }

                override fun setVideoZoom(scale: Float) {
                    val playerView = playerViewRef ?: return
                    val target = playerView
                        .findViewById<View>(androidx.media3.ui.R.id.exo_content_frame)
                        ?: playerView.videoSurfaceView
                        ?: return
                    target.scaleX = scale
                    target.scaleY = scale
                    playerView.syncLibassOverlayGeometry()
                }

                override fun updateNowPlayingMetadata(info: PlayerNowPlayingInfo) {
                    nowPlayingController.updateMetadata(info)
                }

                override fun clearNowPlayingInfo() {
                    nowPlayingController.clear()
                }

                override fun currentPlayerVolume(): PlayerAudioLevel {
                    val current = volumeBoostAudioProcessor.level.coerceIn(0f, 2f)
                    return PlayerAudioLevel(
                        fraction = current,
                        isMuted = current <= 0.001f,
                    )
                }

                override fun setPlayerVolume(level: Float): PlayerAudioLevel {
                    val target = level.coerceIn(0f, 2f)
                    if (target != lastAppliedVolume) {
                        lastAppliedVolume = target
                        exoPlayer.volume = 1f
                        volumeBoostAudioProcessor.level = target
                    }
                    return PlayerAudioLevel(
                        fraction = target,
                        isMuted = target <= 0.001f,
                    )
                }

                override fun getAudioTracks(): List<AudioTrack> =
                    audioTrackCache.tracks(exoPlayer, context)

                override fun selectDiscTitle(index: Int) {
                    val session = bluraySession ?: return
                    val startMs = session.select(index, exoPlayer.currentPosition) ?: return
                    playDiscTitle(startMs, "select")
                }

                override fun loadDiscTitleDetails() {
                    val session = bluraySession ?: return
                    if (!session.hasTitles) return
                    coroutineScope.launch {
                        session.loadLanguages { discSnapshotVersion += 1 }
                    }
                }

                override suspend fun getMediaInfo(): PlayerMediaInfo {
                    val video = exoPlayer.videoFormat
                    val audio = exoPlayer.audioFormat
                    return PlayerMediaInfo(
                        videoCodec = exoVideoCodec(video),
                        videoWidth = video?.width?.takeIf { it > 0 },
                        videoHeight = video?.height?.takeIf { it > 0 },
                        videoFrameRate = video?.frameRate?.takeIf { it > 0f },
                        videoBitrate = video?.bitrate?.takeIf { it > 0 },
                        audioCodec = CustomDefaultTrackNameProvider.formatNameFromMime(audio?.sampleMimeType),
                        audioChannels = audio?.channelCount?.takeIf { it > 0 },
                        audioSampleRate = audio?.sampleRate?.takeIf { it > 0 },
                        audioProfiles = exoAudioProfiles(audio),
                        hdr = video?.hdrFormats().orEmpty(),
                        bitDepth = video?.exoBitDepth(),
                    )
                }

                override suspend fun forkMediaInfoRaw() = // fork:player:media-info
                    com.nuvio.app.features.fork.ForkExoMediaInfo.read(exoPlayer, initializedVideoDecoderName)

                override fun getSubtitleTracks(): List<SubtitleTrack> {
                    val tracks = exoPlayer.extractSubtitleTracks(context)
                    InAppLogger.debug(
                        "ExoPlayer/Android",
                        "getSubtitleTracks count=${tracks.size} selected=${tracks.firstOrNull { it.isSelected }?.index ?: -1}",
                    )
                    Log.d(TAG, "getSubtitleTracks: found ${tracks.size} tracks")
                    tracks.forEach { t ->
                        Log.d(TAG, "  track idx=${t.index} id=${t.id} label='${t.label}' lang=${t.language} selected=${t.isSelected}")
                    }
                    return tracks
                }

                override fun selectAudioTrack(index: Int) {
                    InAppLogger.info("ExoPlayer/Android", "select audio track index=$index")
                    if (exoPlayer.currentTracks.groups.none { it.type == C.TRACK_TYPE_AUDIO }) {
                        // The media is still loading: select it once its tracks are known.
                        pendingAudioTrackSelection.clear()
                        val uniqueId = listedAudioTrackIds.getOrNull(index)
                            ?.takeIf { id -> listedAudioTrackIds.count { it == id } == 1 }
                        pendingAudioTrackSelection.add(TrackSelectionSnapshot(C.TRACK_TYPE_AUDIO, index, uniqueId))
                        return
                    }
                    exoPlayer.selectTrackByIndex(C.TRACK_TYPE_AUDIO, index)
                }

                override fun applyAudioLanguagePreferences(languages: List<String>) {
                    // Only called without a chosen track, so an automatic one must not outlive its languages.
                    pendingAudioTrackSelection.clear()
                    exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                        .buildUpon()
                        .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                        .setPreferredAudioLanguages(*languages.toTypedArray())
                        .build()
                }

                override fun selectSubtitleTrack(index: Int) {
                    InAppLogger.info("ExoPlayer/Android", "select subtitle track index=$index")
                    Log.d(TAG, "selectSubtitleTrack: index=$index")
                    attachedSidecarSubtitle = null
                    if (exoPlayer.currentTracks.isEmpty || pendingSubtitleTrackIndex.isNotEmpty()) {
                        // The media is still loading: select it once its tracks are known.
                        pendingSubtitleTrackIndex.clear()
                        pendingSubtitleTrackIndex.add(index)
                    }
                    builtInRtlSession.reset()
                    sidecarController.stopSidecarAddonSubtitle(clearView = true)
                    aiostreamsAss?.clearExternal()
                    if (index < 0) {
                        Log.d(TAG, "selectSubtitleTrack: disabling text tracks")
                        exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                            .buildUpon()
                            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                            .build()
                        return
                    }
                    exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                        .buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                        .build()
                    exoPlayer.selectTrackByIndex(C.TRACK_TYPE_TEXT, index)
                    Log.d(TAG, "selectSubtitleTrack: after selection, textDisabled=${exoPlayer.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)}")
                    exoPlayer.logCurrentTracks("after selectSubtitleTrack")
                }

                override fun setSubtitleUri(url: String) {
                    Log.d(TAG, "setSubtitleUri: url=${url.redactedForLogs()}")
                    InAppLogger.info("ExoPlayer/Android", "set external subtitle url=${InAppLogger.redactUrl(url)}")
                    pendingSubtitleTrackIndex.clear()
                    builtInRtlSession.reset()
                    subtitleSelectionJob?.cancel()
                    attachedSidecarSubtitle = null
                    if (aiostreamsAss != null && PlayerSubtitleUtils.mimeTypeFromUrl(url) == MimeTypes.TEXT_SSA) {
                        sidecarController.stopSidecarAddonSubtitle(clearView = true)
                        val headers = externalSubtitles.firstOrNull { it.url == url }?.headers.orEmpty()
                        subtitleSelectionJob = coroutineScope.launch {
                            if (aiostreamsAss.showExternal(url, headers)) {
                                exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                                    .buildUpon()
                                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                                    .build()
                            } else {
                                InAppLogger.warn("ExoPlayer/Android", "libmpv ASS could not load url=${InAppLogger.redactUrl(url)}")
                            }
                        }
                        return
                    }
                    val canRenderExternalTrack = canRenderLibassExternalTrack(
                        libassRenderMode = latestLibassRenderMode.value,
                        tunnelingEnabled = latestTunnelingEnabled.value,
                        hasActiveAssVideoEffect = videoEffectsNeeded,
                    )
                    if (sidecarController.canAttachAddonSubtitleViaLibass(url, useLibass, canRenderExternalTrack)) {
                        Log.d(TAG, "setSubtitleUri: using libass external track for url=${url.redactedForLogs()}")
                        sidecarController.stopSidecarAddonSubtitle(clearView = true)
                        val headers = externalSubtitles.firstOrNull { it.url == url }?.headers.orEmpty()
                        if (sidecarController.startLibassAddonSubtitle(url = url, headers = headers)) {
                            attachedAddonSubtitleConfig = null
                            exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                                .buildUpon()
                                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                                .build()
                            return
                        }
                    }
                    if (sidecarController.canAttachAddonSubtitleViaSidecar(url, useLibass)) {
                        Log.d(TAG, "setSubtitleUri: using buffer-preserving sidecar for url=${url.redactedForLogs()}")
                        val matchedExternal = externalSubtitles.firstOrNull { it.url == url }
                        val headers = matchedExternal?.headers.orEmpty()
                        val attached = sidecarController.startSidecarAddonSubtitle(
                            url = url,
                            headers = headers,
                            useLibass = useLibass,
                            languageHint = matchedExternal?.language,
                        )
                        if (attached) {
                            attachedAddonSubtitleConfig = null
                            attachedSidecarSubtitle = AttachedSidecarSubtitle(url, headers, useLibass)
                            exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                                .buildUpon()
                                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                                .build()
                            return
                        }
                    }
                    subtitleSelectionJob = coroutineScope.launch {
                        val currentPosition = exoPlayer.currentPosition
                        val wasPlaying = exoPlayer.playWhenReady
                        val currentMediaItem = exoPlayer.currentMediaItem ?: run {
                            Log.e(TAG, "setSubtitleUri: currentMediaItem is null, aborting")
                            InAppLogger.warn("ExoPlayer/Android", "set external subtitle aborted: currentMediaItem is null")
                            return@launch
                        }
                        preserveAudioSelectionForReload("setSubtitleUri")
                        val resolvedMime = PlayerSubtitleUtils.mimeTypeFromUrl(url)
                        selectedExternalSubtitleMimeType = resolvedMime
                        InAppLogger.info(
                            "ExoPlayer/Android",
                            "external subtitle resolved mime=$resolvedMime positionMs=$currentPosition wasPlaying=$wasPlaying",
                        )
                        Log.d(TAG, "setSubtitleUri: currentPosition=$currentPosition, wasPlaying=$wasPlaying")
                        val subtitleConfig = MediaItem.SubtitleConfiguration.Builder(markedSubtitleUri(url))
                            .setId(addonSubtitleTrackId(url))
                            .setMimeType(resolvedMime)
                            .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                            .setRoleFlags(C.ROLE_FLAG_SUBTITLE)
                            .build()
                        Log.d(
                            TAG,
                            "setSubtitleUri: subtitleConfig built, uri=${url.redactedForLogs()}, mime=${subtitleConfig.mimeType}, selectionFlags=${subtitleConfig.selectionFlags}"
                        )
                        attachedAddonSubtitleConfig = subtitleConfig
                        val newMediaItem = currentMediaItem.buildUpon()
                            .setSubtitleConfigurations(listOf(subtitleConfig))
                            .build()
                        Log.d(TAG, "setSubtitleUri: newMediaItem subtitleConfigs count=${newMediaItem.localConfiguration?.subtitleConfigurations?.size}")
                        exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                            .buildUpon()
                            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                            // The role only counts without a preferred language, which this track can't match.
                            .setPreferredTextLanguage(null)
                            .setPreferredTextRoleFlags(C.ROLE_FLAG_SUBTITLE)
                            .build()
                        Log.d(TAG, "setSubtitleUri: track params set before prepare, textDisabled=${exoPlayer.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)}")
                        exoPlayer.setPlaybackMediaItem(newMediaItem, currentPosition)
                        exoPlayer.prepare()
                        exoPlayer.playWhenReady = wasPlaying
                        Log.d(TAG, "setSubtitleUri: prepare() called, waiting for STATE_READY")
                    }
                }

                override fun clearExternalSubtitle() {
                    Log.d(TAG, "clearExternalSubtitle called")
                    InAppLogger.info("ExoPlayer/Android", "clear external subtitle")
                    builtInRtlSession.reset()
                    subtitleSelectionJob?.cancel()
                    attachedSidecarSubtitle = null
                    sidecarController.stopSidecarAddonSubtitle(clearView = true)
                    aiostreamsAss?.clearExternal()
                    selectedExternalSubtitleMimeType = null
                    attachedAddonSubtitleConfig = null
                    val currentPosition = exoPlayer.currentPosition
                    val wasPlaying = exoPlayer.playWhenReady
                    val currentMediaItem = exoPlayer.currentMediaItem ?: run {
                        InAppLogger.warn("ExoPlayer/Android", "clear external subtitle aborted: currentMediaItem is null")
                        return
                    }
                    if (currentMediaItem.localConfiguration?.subtitleConfigurations?.isNotEmpty() == true) {
                        preserveAudioSelectionForReload("clearExternalSubtitle")
                        val newMediaItem = currentMediaItem.buildUpon()
                            .setSubtitleConfigurations(emptyList())
                            .build()
                        exoPlayer.setPlaybackMediaItem(newMediaItem, currentPosition)
                        exoPlayer.prepare()
                        exoPlayer.playWhenReady = wasPlaying
                    } else {
                        selectSubtitleTrack(-1)
                    }
                    Log.d(TAG, "clearExternalSubtitle: done, position=$currentPosition")
                }

                override fun clearExternalSubtitleAndSelect(trackIndex: Int) {
                    Log.d(TAG, "clearExternalSubtitleAndSelect: trackIndex=$trackIndex")
                    InAppLogger.info("ExoPlayer/Android", "clear external subtitle and select builtInIndex=$trackIndex")
                    builtInRtlSession.reset()
                    subtitleSelectionJob?.cancel()
                    attachedSidecarSubtitle = null
                    sidecarController.stopSidecarAddonSubtitle(clearView = true)
                    aiostreamsAss?.clearExternal()
                    selectedExternalSubtitleMimeType = null
                    attachedAddonSubtitleConfig = null
                    val currentPosition = exoPlayer.currentPosition
                    val wasPlaying = exoPlayer.playWhenReady
                    val currentMediaItem = exoPlayer.currentMediaItem ?: run {
                        InAppLogger.warn("ExoPlayer/Android", "clear external subtitle/select aborted: currentMediaItem is null")
                        return
                    }
                    if (currentMediaItem.localConfiguration?.subtitleConfigurations?.isNotEmpty() == true) {
                        pendingSubtitleTrackIndex.clear()
                        pendingSubtitleTrackIndex.add(trackIndex)
                        preserveAudioSelectionForReload("clearExternalSubtitleAndSelect")
                        val newMediaItem = currentMediaItem.buildUpon()
                            .setSubtitleConfigurations(emptyList())
                            .build()
                        exoPlayer.setPlaybackMediaItem(newMediaItem, currentPosition)
                        exoPlayer.prepare()
                        exoPlayer.playWhenReady = wasPlaying
                    } else {
                        pendingSubtitleTrackIndex.clear()
                        selectSubtitleTrack(trackIndex)
                    }
                    Log.d(TAG, "clearExternalSubtitleAndSelect: done, pending=$trackIndex position=$currentPosition")
                }

                override fun applySubtitleStyle(style: SubtitleStyleState) {
                    InAppLogger.debug(
                        "ExoPlayer/Android",
                        "apply subtitle style font=${style.fontSizeSp} bold=${style.bold} outline=${style.outlineEnabled}:${style.outlineWidth} bottom=${style.bottomOffset}",
                    )
                    currentSubtitleStyle = style
                    exoPlayer.getAssHandlerCompat()?.applyAssFontScaleCompat(style.assScale.toFloat())
                    playerViewRef?.subtitleView?.setCues(subtitlePresenter.refresh())
                    playerViewRef?.applySubtitleStyle(style, pipVideoHeightPx, latestControlsVisible.value)
                }

                override fun applySubtitlePreferences(
                    preferredLanguage: String,
                    secondaryPreferredLanguage: String?,
                    useForcedSubtitles: Boolean,
                    autoSelectionApplied: Boolean,
                    hasActiveSubtitle: Boolean,
                    useCustomSubtitles: Boolean,
                ) {
                    exoPlayer.applySubtitleTrackPreferences(
                        preferredLanguage = preferredLanguage,
                        useForcedSubtitles = useForcedSubtitles,
                        autoSelectionApplied = autoSelectionApplied,
                        hasActiveSubtitle = hasActiveSubtitle,
                        useCustomSubtitles = useCustomSubtitles,
                    )
                }

                override fun setSubtitleDelayMs(delayMs: Int) {
                    val targetMs = delayMs.coerceIn(SUBTITLE_DELAY_MIN_MS, SUBTITLE_DELAY_MAX_MS)
                    InAppLogger.info("ExoPlayer/Android", "set subtitle delay ms=$targetMs")
                    subtitleDelayMs = targetMs
                    exoPlayer.getAssHandlerCompat()?.let {
                        it.subtitleDelayUs = subtitleDelayMs.toLong() * 1000L
                    }
                }

                override val rendersAssNatively: Boolean
                    get() = exoPlayer.getAssHandlerCompat() != null

                override val supportsAudioDelay = true

                override fun setAudioDelayMs(delayMs: Int) {
                    val delayUs = delayMs.coerceIn(AUDIO_DELAY_MIN_MS, AUDIO_DELAY_MAX_MS).toLong() * 1000L
                    audioDelayUs.set(delayUs)
                    exoPlayer.getAssHandlerCompat()?.audioDelayUs = delayUs
                }

                override val supportsAudioAmplification = true

                override fun setAudioAmplificationDb(db: Int) {
                    audioAmplificationDb.set(db.coerceIn(AUDIO_AMPLIFICATION_MIN_DB, AUDIO_AMPLIFICATION_MAX_DB))
                }

                override fun isCenterMixActive(): Boolean =
                    ffmpegAudioRenderer.get()?.isCenterMixActive() == true

                override fun setCenterMixLevelDb(db: Int) {
                    val clamped = db.coerceIn(CENTER_MIX_LEVEL_MIN_DB, CENTER_MIX_LEVEL_MAX_DB)
                    centerMixLevelDb.set(clamped)
                    ffmpegAudioRenderer.get()?.setCenterMixLevelDb(clamped)
                }

                override val supportsNightMode = true

                override fun setNightMode(mode: NightMode) {
                    nightMode.set(mode)
                }

                override val supportsHdrToggle: Boolean
                    get() = SdrToneMapVideoRenderer.isSupported && !playerSettings.tunnelingEnabled

                init {
                    if (!SdrToneMapVideoRenderer.isSupported) {
                        InAppLogger.info(
                            "Player/HDR",
                            "exo HDR switch hidden: the SDR transfer request needs API ${Build.VERSION_CODES.TIRAMISU}, " +
                                "this device is API ${Build.VERSION.SDK_INT}",
                        )
                    }
                }

                override fun setHdrEnabled(enabled: Boolean) {
                    if (hdrOutputEnabled.getAndSet(enabled) == enabled) return
                    InAppLogger.info(
                        "Player/HDR",
                        "exo hdr=${if (enabled) "on" else "off"}: rebuilding the player at ${exoPlayer.currentPosition}ms to reconfigure the decoder",
                    )
                    preserveAudioSelectionForReload("hdrToggle")
                    val selectedSubtitle = exoPlayer.currentTracks.selectedTextTrackOrdinal()
                    if (selectedSubtitle >= 0) {
                        pendingSubtitleTrackIndex.clear()
                        pendingSubtitleTrackIndex.add(selectedSubtitle)
                    }
                    fallbackStartPositionMs = exoPlayer.currentPosition.coerceAtLeast(0L)
                    animeRebuildGeneration += 1
                }

                override fun hdrDiagnostics(): String? = exoPlayer.videoFormat?.hdrDiagnosticsLine(
                    hdrOutput = if (hdrOutputEnabled.get()) "native" else "sdr-requested",
                )
            }.also { controller ->
                addonSubtitleToReattach?.let { (url, cues) ->
                    // Loaded cues may have been synced, so they are kept instead of loaded again.
                    if (sidecarController.startPreparedSidecarSubtitle(url, cues)) {
                        exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                            .buildUpon()
                            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                            .build()
                    } else {
                        controller.setSubtitleUri(url)
                    }
                }
                addonSubtitleToReattach = null
            }),
        )
    }

    LaunchedEffect(exoPlayer) {
        while (isActive) {
            dispatchExoPlayerSnapshot()
            delay(250L)
        }
    }

    Box(modifier = modifier) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { viewContext ->
                PlayerView(viewContext).apply {
                    useController = useNativeController
                    layoutParams = android.view.ViewGroup.LayoutParams(MATCH_PARENT, MATCH_PARENT)
                    player = exoPlayer
                    keepScreenOn = exoPlayer.shouldKeepPlayerScreenOn()
                    this.resizeMode = resizeMode.toExoResizeMode()
                    setShutterBackgroundColor(android.graphics.Color.BLACK)
                    playerViewRef = this
                    sidecarController.bindSubtitleView(this.subtitleView)
                    subtitleView?.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
                        val inPip = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                            context.findActivity()?.isInPictureInPictureMode == true
                        val size = IntSize(
                            view.width - view.paddingLeft - view.paddingRight,
                            view.height - view.paddingTop - view.paddingBottom,
                        )
                        if (!inPip && size.width > 0 && size.height > 0) playerSizeOutsidePip = size
                    }
                    syncLibassOverlay(
                        player = exoPlayer,
                        enabled = useLibass,
                        renderMode = exoVideoEffects.libassRenderMode(libassRenderMode),
                        tunnelingEnabled = playerSettings.tunnelingEnabled,
                    )
                    aiostreamsAss?.attach(this)
                    aiostreamsAss?.setStyle(currentSubtitleStyle)
                    aiostreamsAss?.setControlsVisible(controlsVisible)
                    subtitleView?.let { sv ->
                        sv.setOnApplyWindowInsetsListener { _, insets ->
                            applySubtitleHorizontalSafePadding(insets)
                            insets
                        }
                    }
                    if (subtitleStyleGuard.shouldApply(this, currentSubtitleStyle, pipVideoHeightPx)) {
                        applySubtitleStyle(currentSubtitleStyle, pipVideoHeightPx, controlsVisible)
                    }
                    updateSubtitleBottomPaddingForControls(currentSubtitleStyle, controlsVisible)
                }
            },
            update = { playerView ->
                playerView.player = exoPlayer
                playerView.useController = useNativeController
                val resizeChanged = playerView.resizeMode != resizeMode.toExoResizeMode()
                playerView.resizeMode = resizeMode.toExoResizeMode()
                playerViewRef = playerView
                if (resizeChanged && !sidecarController.isSidecarActive()) {
                    cueNormalizingOutputRef.get()?.reapplyCurrentCues()
                }
                sidecarController.bindSubtitleView(playerView.subtitleView)
                syncPlayerViewKeepScreenOn()
                playerView.syncLibassOverlay(
                    player = exoPlayer,
                    enabled = useLibass,
                    renderMode = exoVideoEffects.libassRenderMode(libassRenderMode),
                    tunnelingEnabled = playerSettings.tunnelingEnabled,
                )
                aiostreamsAss?.attach(playerView)
                aiostreamsAss?.setStyle(currentSubtitleStyle)
                aiostreamsAss?.setControlsVisible(controlsVisible)
                if (subtitleStyleGuard.shouldApply(playerView, currentSubtitleStyle, pipVideoHeightPx)) {
                    playerView.applySubtitleStyle(currentSubtitleStyle, pipVideoHeightPx, controlsVisible)
                }
                playerView.updateSubtitleBottomPaddingForControls(currentSubtitleStyle, controlsVisible)
            },
        )
        StyledSubtitleOverlay(
            subtitlePresenter.cues,
            currentSubtitleStyle,
            videoAspectRatio = videoAspectRatio,
            videoResizeMode = resizeMode,
            controlsVisible = controlsVisible,
        )
    }
}

@Composable
private fun LibmpvPlayerSurface(
    sourceUrl: String,
    sourceAudioUrl: String?,
    sourceHeaders: Map<String, String>,
    clearKeys: String?,
    externalSubtitles: List<com.nuvio.app.features.streams.StreamSubtitle>,
    modifier: Modifier,
    playWhenReady: Boolean,
    resizeMode: PlayerResizeMode,
    videoOutput: AndroidLibmpvVideoOutput,
    hardwareDecodingEnabled: Boolean,
    yuv420pEnabled: Boolean,
    animeUpscaleEnabled: Boolean,
    animeLineSharpenEnabled: Boolean,
    videoEnhanceMode: VideoEnhanceMode,
    animeContent: Boolean,
    preferredSubtitleLanguage: String?,
    controlsVisible: Boolean,
    startPositionMs: Long,
    startFraction: Float?,
    onControllerReady: (PlayerEngineController) -> Unit,
    onSnapshot: (PlayerPlaybackSnapshot) -> Unit,
    onError: (String?) -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestOnSnapshot = rememberUpdatedState(onSnapshot)
    val latestOnError = rememberUpdatedState(onError)
    val latestPlayWhenReady = rememberUpdatedState(playWhenReady)
    val coroutineScope = rememberCoroutineScope()
    val playbackDiagnostics = remember { PlaybackDiagnostics() }
    val sanitizedSourceHeaders = remember(sourceHeaders) {
        sanitizePlaybackHeaders(sourceHeaders)
    }
    var playerViewRef by remember { mutableStateOf<NuvioLibmpvView?>(null) }
    val autoSyncCoordinator = rememberLibmpvAutoSyncCoordinator( // AutoSync hook
        scope = coroutineScope,
        sourceUrl = sourceUrl,
        sourceHeaders = sanitizedSourceHeaders,
        externalSubtitles = externalSubtitles,
        preferredSubtitleLanguage = preferredSubtitleLanguage,
        getMpvHost = { playerViewRef },
        onSubtitleDelayChanged = { delayMs -> playerViewRef?.setSubtitleDelayMs(delayMs) },
    )
    val nowPlayingController = remember(context, playerViewRef) {
        playerViewRef?.let { view ->
            AndroidPlayerNowPlayingController(
                context = context,
                controls = AndroidPlayerNowPlayingController.PlaybackControls(
                    play = { view.setPaused(false) },
                    pause = { view.setPaused(true) },
                    seekTo = { positionMs -> view.seekToMs(positionMs) },
                    seekBy = { offsetMs -> view.seekByMs(offsetMs) },
                ),
            )
        }
    }

    DisposableEffect(nowPlayingController) {
        onDispose { nowPlayingController?.release() }
    }

    val mpvPaused = remember { AtomicBoolean(true) }
    val isForeground = remember { AtomicBoolean(true) }
    val latestSourceUrl = rememberUpdatedState(sourceUrl)
    val errorLog = remember(playerViewRef) { MpvErrorLog() }
    val startupErrorReported = remember(playerViewRef) { AtomicBoolean(false) }
    val audioFocus = remember(context) {
        PlayerAudioFocus(
            context = context,
            playWhenReady = { !mpvPaused.get() },
            pause = { playerViewRef?.setPaused(true) },
            resume = { playerViewRef?.setPaused(false) },
        )
    }

    DisposableEffect(audioFocus) {
        onDispose { audioFocus.abandon() }
    }

    DisposableEffect(lifecycleOwner, nowPlayingController) {
        val activity = context.findActivity()
        val observer = LifecycleEventObserver { _, event ->
            val view = playerViewRef ?: return@LifecycleEventObserver
            when (event) {
                Lifecycle.Event.ON_START -> {
                    isForeground.set(true)
                    view.setPaused(!latestPlayWhenReady.value)
                }
                Lifecycle.Event.ON_STOP -> {
                    isForeground.set(false)
                    val isInPictureInPicture =
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && activity?.isInPictureInPictureMode == true
                    val isFinishing = activity?.isFinishing == true
                    if (!isInPictureInPicture || isFinishing) {
                        view.setPaused(true)
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    DisposableEffect(playerViewRef, nowPlayingController) {
        val view = playerViewRef ?: return@DisposableEffect onDispose {}
        fun dispatchSnapshot(updateKeepScreenOn: Boolean = false) {
            coroutineScope.launch(Dispatchers.Main.immediate) {
                val snapshot = view.snapshot()
                latestOnSnapshot.value(snapshot)
                nowPlayingController?.syncPlayback(snapshot)
                if (updateKeepScreenOn) {
                    view.keepScreenOn = snapshot.isPlaying || snapshot.isLoading
                }
            }
        }
        val timePosGate = MinIntervalGate(250L)
        val observer = object : MPV.EventObserver {
            override fun eventProperty(property: String) {
                if (property == "sub-text" || property == "sid") view.updateStyledSubtitle()
            }
            override fun eventProperty(property: String, value: Long) {
                if (property == "sid") view.updateStyledSubtitle()
                if (property == "cache-buffering-state") {
                    dispatchSnapshot(updateKeepScreenOn = true)
                }
            }
            override fun eventProperty(property: String, value: Boolean) {
                if (property == "eof-reached" && value) {
                    Log.w(
                        PLAYER_DIAGNOSTIC_TAG,
                        "mpv_property=eof-reached value=true attempt=${playbackDiagnostics.attempt} " +
                            "elapsedMs=${diagnosticElapsedSince(playbackDiagnostics.prepareStartedAtMs)}",
                    )
                }
                if (property == "pause") {
                    mpvPaused.set(value)
                    if (!value) coroutineScope.launch(Dispatchers.Main.immediate) { audioFocus.request() }
                }
                if (property == "eof-reached" || property == "pause" || property == "paused-for-cache" || property == "seeking") {
                    dispatchSnapshot(updateKeepScreenOn = true)
                }
            }
            override fun eventProperty(property: String, value: String) {
                if (property == "video-codec" || property == "audio-codec" || property == "hwdec-current") {
                    InAppLogger.info("MPV/Android", "$property=$value")
                }
                if (property == "sub-text" || property == "sid") view.updateStyledSubtitle()
            }
            override fun eventProperty(property: String, value: Double) {
                // time-pos fires per frame; the 250 ms poll loop already covers it, so it is thinned out here.
                if (property == "time-pos") {
                    if (timePosGate.tryPass(SystemClock.elapsedRealtime())) dispatchSnapshot()
                } else if (property == "duration" || property == "speed") {
                    dispatchSnapshot()
                }
            }
            override fun eventProperty(property: String, value: MPVNode) {
                when (property) {
                    "track-list" -> {
                        InAppLogger.info("MPV/Android", "track-list updated")
                        view.invalidateMediaInfo()
                        view.refreshTracks(context)
                        view.updateStyledSubtitle()
                        dispatchSnapshot()
                    }
                    "video-params" -> InAppLogger.info("MPV/Android", "videoParams=${value.toMpvNodeSummary()}")
                    "audio-params" -> InAppLogger.info("MPV/Android", "audioParams=${value.toMpvNodeSummary()}")
                }
            }
            override fun event(eventId: Int, data: MPVNode) {
                when (eventId) {
                    MPV.mpvEvent.MPV_EVENT_START_FILE -> {
                        view.onFileStarted()
                        errorLog.clear()
                        startupErrorReported.set(false)
                        Log.i(
                            PLAYER_DIAGNOSTIC_TAG,
                            "mpv_event=START_FILE attempt=${playbackDiagnostics.attempt} " +
                                "elapsedMs=${diagnosticElapsedSince(playbackDiagnostics.prepareStartedAtMs)}",
                        )
                        coroutineScope.launch(Dispatchers.Main.immediate) {
                            latestOnError.value(null)
                            val snapshot = PlayerPlaybackSnapshot()
                            latestOnSnapshot.value(snapshot)
                            nowPlayingController?.syncPlayback(snapshot)
                        }
                    }
                    MPV.mpvEvent.MPV_EVENT_FILE_LOADED,
                    MPV.mpvEvent.MPV_EVENT_PLAYBACK_RESTART -> {
                        if (eventId == MPV.mpvEvent.MPV_EVENT_PLAYBACK_RESTART) view.onPlaybackRestart()
                        if (eventId == MPV.mpvEvent.MPV_EVENT_FILE_LOADED) {
                            view.onFileLoaded()
                            view.attachStartupSubtitles()
                        }
                        coroutineScope.launch(Dispatchers.Main.immediate) {
                            InAppLogger.info(
                                "MPV/Android",
                                "event=$eventId playback ready ${view.playbackDiagnosticsForLogs()}",
                            )
                            latestOnError.value(null)
                            val snapshot = view.snapshot()
                            Log.i(
                                PLAYER_DIAGNOSTIC_TAG,
                                "mpv_event=${if (eventId == MPV.mpvEvent.MPV_EVENT_FILE_LOADED) "FILE_LOADED" else "PLAYBACK_RESTART"} " +
                                    "attempt=${playbackDiagnostics.attempt} " +
                                    "elapsedMs=${diagnosticElapsedSince(playbackDiagnostics.prepareStartedAtMs)} " +
                                    "positionMs=${snapshot.positionMs} bufferedMs=${snapshot.bufferedPositionMs} " +
                                    "durationMs=${snapshot.durationMs}",
                            )
                            latestOnSnapshot.value(snapshot)
                            nowPlayingController?.syncPlayback(snapshot)
                        }
                    }
                    MPV.mpvEvent.MPV_EVENT_END_FILE -> {
                        val endReason = data.nodeString("reason")
                        val fileError = data.nodeString("file_error")
                        val endFileJson = data.toJson()
                        val capturedLogLine = errorLog.logLine()
                        coroutineScope.launch(Dispatchers.Main.immediate) {
                            val snapshot = view.snapshot()
                            Log.w(
                                PLAYER_DIAGNOSTIC_TAG,
                                "mpv_event=END_FILE attempt=${playbackDiagnostics.attempt} " +
                                    "elapsedMs=${diagnosticElapsedSince(playbackDiagnostics.prepareStartedAtMs)} " +
                                    "positionMs=${snapshot.positionMs} bufferedMs=${snapshot.bufferedPositionMs} " +
                                    "durationMs=${snapshot.durationMs} eof=${snapshot.isEnded} " +
                                    "data=${diagnosticPlayerMessage(endFileJson)}",
                            )
                            InAppLogger.info(
                                "MPV/Android",
                                "event=end-file reason=${endReason ?: "none"} error=${fileError ?: "none"}" +
                                    (capturedLogLine?.let { " last=$it" } ?: ""),
                            )
                            if (endReason.equals("error", ignoreCase = true)) {
                                val logLine = capturedLogLine ?: errorLog.logLine()
                                val httpCode = mpvHttpStatusCode(logLine)
                                if (view.tryRetryWithFallbackUserAgent(
                                        httpStatus = httpCode,
                                        playWhenReady = latestPlayWhenReady.value,
                                        resumePositionMs = snapshot.positionMs,
                                    )
                                ) {
                                    startupErrorReported.set(false)
                                    return@launch
                                }
                                if (!startupErrorReported.compareAndSet(false, true)) {
                                    return@launch
                                }
                                latestOnSnapshot.value(snapshot)
                                nowPlayingController?.syncPlayback(snapshot)
                                view.keepScreenOn = snapshot.isPlaying || snapshot.isLoading
                                Log.e(
                                    PLAYER_DIAGNOSTIC_TAG,
                                    "mpv_error attempt=${playbackDiagnostics.attempt} " +
                                        "fileError=${diagnosticPlayerMessage(fileError)}",
                                )
                                val codecContext = if (httpCode == null) {
                                    runCatching { mpvCodecContextLine(view.mpv, logLine.orEmpty()) }.getOrNull()
                                } else {
                                    null
                                }
                                latestOnError.value(
                                    mpvErrorMessage(
                                        fileError = fileError,
                                        logLine = logLine,
                                        codecContext = codecContext,
                                        fallback = getString(Res.string.player_unable_to_play_stream),
                                        httpExplanation = httpCode?.let { httpStatusExplanationText(it) }.orEmpty(),
                                        statusExplanation = if (httpCode == null) {
                                            mpvNonHttpExplanationText(fileError, logLine)
                                        } else {
                                            ""
                                        },
                                    ),
                                )
                            } else {
                                latestOnSnapshot.value(snapshot)
                                nowPlayingController?.syncPlayback(snapshot)
                                view.keepScreenOn = snapshot.isPlaying || snapshot.isLoading
                                // A file ending far before its duration (server cut, segment
                                // failure) is a failure, not an end: surface it so the normal
                                // error path (credential refresh, Exo failover) can run.
                                // Genuine ends (within 10s of duration) are untouched.
                                if (snapshot.isEnded && snapshot.durationMs > 0L &&
                                    snapshot.positionMs < snapshot.durationMs - 10_000L
                                ) {
                                    latestOnError.value("Playback ended before the end of the video")
                                }
                            }
                        }
                    }
                }
            }
        }
        val mpvLogWindowStart = AtomicLong(0L)
        val mpvLogWindowCount = AtomicInteger(0)
        val logObserver = object : MPV.LogObserver {
            override fun logMessage(prefix: String, level: Int, text: String) {
                val safeText = redactMpvLogText(text)
                if (prefix == "af" || prefix == "lavfi" || prefix.startsWith("af/") || text.contains("acompressor")) {
                    InAppLogger.warn("Player/NightMode", "mpv $prefix: ${safeText.trim()}")
                }
                if (level <= MPV.mpvLogLevel.MPV_LOG_LEVEL_WARN) {
                    val now = SystemClock.elapsedRealtime()
                    // At most 5 lines per second so a noisy stream cannot flood the in-app log.
                    if (now - mpvLogWindowStart.get() > 1000L) {
                        mpvLogWindowStart.set(now)
                        mpvLogWindowCount.set(0)
                    }
                    if (mpvLogWindowCount.incrementAndGet() <= 5) {
                        InAppLogger.warn("MPV/Android", "mpv [${prefix.trim()}] ${safeText.trim().take(300)}")
                    }
                }
                Log.w(
                    PLAYER_DIAGNOSTIC_TAG,
                    "mpv_log level=$level prefix=${diagnosticPlayerMessage(prefix)} " +
                        "message=${diagnosticPlayerMessage(safeText)}",
                )
                errorLog.onLog(prefix, level, text)
            }
        }
        view.mpv.addObserver(observer)
        view.mpv.addLogObserver(logObserver)
        onDispose {
            view.mpv.removeObserver(observer)
            view.mpv.removeLogObserver(logObserver)
        }
    }

    DisposableEffect(playerViewRef) {
        val view = playerViewRef ?: return@DisposableEffect onDispose {}
        PlayerPictureInPictureManager.registerPausePlaybackCallback {
            view.setPaused(true)
        }
        onDispose {
            PlayerPictureInPictureManager.registerPausePlaybackCallback(null)
            view.keepScreenOn = false
        }
    }

    LaunchedEffect(playerViewRef, sourceUrl, sourceAudioUrl, sanitizedSourceHeaders, clearKeys, externalSubtitles) {
        val view = playerViewRef ?: return@LaunchedEffect
        startupErrorReported.set(false)
        playbackDiagnostics.attempt += 1
        playbackDiagnostics.prepareStartedAtMs = SystemClock.elapsedRealtime()
        Log.i(
            PLAYER_DIAGNOSTIC_TAG,
            "mpv_prepare_begin attempt=${playbackDiagnostics.attempt} " +
                "source=${diagnosticPlaybackSource(sourceUrl)} audioSource=${!sourceAudioUrl.isNullOrBlank()}",
        )
        val snapshot = PlayerPlaybackSnapshot()
        latestOnSnapshot.value(snapshot)
        nowPlayingController?.syncPlayback(snapshot)
        view.loadSource(
            sourceUrl = sourceUrl,
            sourceAudioUrl = sourceAudioUrl,
            requestHeaders = sanitizedSourceHeaders,
            clearKeys = clearKeys,
            externalSubtitles = externalSubtitles,
            playWhenReady = latestPlayWhenReady.value,
            startPositionMs = startPositionMs,
            startFraction = startFraction,
        )
    }

    val liveAnimeSettings by rememberAnimeToggles()
    val shaderSteps by PlaybackShaderGuard.steps.collectAsState()
    val requestedShaders = liveAnimeSettings.shaderLoad(animeContent, enhance = true)
    LaunchedEffect(requestedShaders) { PlaybackShaderGuard.observe(requestedShaders) }
    val shaders = requestedShaders.steppedDown(shaderSteps)
    LaunchedEffect(playerViewRef, shaders) {
        val view = playerViewRef ?: return@LaunchedEffect
        val paths = AnimeShaders.mpvShaderPaths(
            context = context,
            upscaleEnabled = shaders.animeUpscale,
            lineSharpenEnabled = shaders.animeLineSharpen,
            enhanceMode = shaders.enhanceMode,
        )
        view.setAnimeShaderPaths(paths)
    }

    LaunchedEffect(playerViewRef, playWhenReady) {
        val view = playerViewRef ?: return@LaunchedEffect
        view.setPaused(!latestPlayWhenReady.value)
        val snapshot = view.snapshot()
        view.keepScreenOn = snapshot.isPlaying || snapshot.isLoading
        latestOnSnapshot.value(snapshot)
        nowPlayingController?.syncPlayback(snapshot)
    }

    LaunchedEffect(playerViewRef, resizeMode) {
        playerViewRef?.applyResizeMode(resizeMode)
    }

    LaunchedEffect(playerViewRef, controlsVisible) {
        playerViewRef?.setControlsVisible(controlsVisible)
    }

    LaunchedEffect(playerViewRef) {
        val view = playerViewRef ?: return@LaunchedEffect
        PlayerSettingsRepository.uiState
            .map { it.effectiveNightMode }
            .distinctUntilChanged()
            .collect { view.applyNightMode(it) }
    }

    LaunchedEffect(playerViewRef, sourceUrl, sourceAudioUrl, sanitizedSourceHeaders, externalSubtitles) {
        val view = playerViewRef ?: return@LaunchedEffect
        onControllerReady(
            autoSyncCoordinator.wrap( // AutoSync hook
                view.controller(context, nowPlayingController) {
                    startupErrorReported.set(false)
                },
                view::replaceExternalSubtitle,
            ),
        )
    }

    LaunchedEffect(playerViewRef) {
        val view = playerViewRef ?: return@LaunchedEffect
        // Mid-playback stall watchdog (MpvStartupWatchdogPolicy covers a file that
        // never loaded, so this only runs once the file is loaded). Libmpv has no
        // network timeout, so a server that
        // stops sending (but keeps the connection open) leaves the player in
        // paused-for-cache / loading forever with no error. If loading with
        // play requested and neither position nor buffered position moves
        // for 30s, report it as an error once, so the normal error path
        // (failover to Exo when enabled, otherwise a visible error with
        // retry) runs instead of an infinite buffering screen. Progress
        // resets the timer; a reported stall is not re-reported until
        // progress resumes.
        var lastProgressPositionMs = -1L
        var lastProgressBufferedMs = -1L
        var stallSinceMs = 0L
        var stallReported = false
        var wasOnline = true
        val dataMeter = MpvStallWatchdogPolicy.DataMeter()
        var meterStartMs = 0L
        // The Wi-Fi and wake locks that keep battery saving from cutting a network stream, held only while it plays.
        var holdingNetwork = false
        PlaybackNetworkState.acquire(context)
        try {
        while (isActive) {
            val snapshot = view.snapshot()
            val wantHold = view.isNetworkSource() && latestPlayWhenReady.value && !snapshot.isEnded &&
                PlaybackNetworkState.isOnline()
            if (wantHold != holdingNetwork) {
                holdingNetwork = wantHold
                if (wantHold) NetworkHold.acquire("player") else NetworkHold.release("player")
            }
            latestOnSnapshot.value(snapshot)
            nowPlayingController?.syncPlayback(snapshot)
            view.keepScreenOn = snapshot.isPlaying || snapshot.isLoading
            val nowMs = SystemClock.elapsedRealtime()
            val onlineNow = PlaybackNetworkState.isOnline()
            if (onlineNow && !wasOnline && snapshot.isLoading && view.isFileLoaded() &&
                latestPlayWhenReady.value && view.reconnectsForever()
            ) {
                // The network came back while the stream was waiting: reopen it now, not after the next stall limit.
                InAppLogger.info("MPV/Android", "network back; reloading at positionMs=${snapshot.positionMs}")
                view.reloadAtPositionWhenOnline(snapshot.positionMs, true, this)
                stallSinceMs = nowMs
            }
            wasOnline = onlineNow
            if (snapshot.isLoading && !snapshot.isEnded && view.isFileLoaded() && latestPlayWhenReady.value) {
                val stallUrl = latestSourceUrl.value
                val stallLimitMs = MpvStallWatchdogPolicy.limitMs(
                    loopbackSource = isLoopbackPlaybackSource(stallUrl),
                    growingFileSource = GrowingLocalFiles.forUrl(stallUrl) != null,
                )
                // The new data has to come within one default window (30 s), so a slow trickle never adds up to progress.
                if (nowMs - meterStartMs >= MpvStallWatchdogPolicy.DEFAULT_LIMIT_MS) {
                    dataMeter.reset()
                    meterStartMs = nowMs
                }
                dataMeter.add(view.cacheSpeedBytesPerSecond, STALL_POLL_MS)
                if (MpvStallWatchdogPolicy.isMakingProgress(
                        positionChanged = snapshot.positionMs != lastProgressPositionMs,
                        bufferChanged = snapshot.bufferedPositionMs != lastProgressBufferedMs,
                        newDataBytes = dataMeter.newDataBytes,
                    )
                ) {
                    dataMeter.reset()
                    lastProgressPositionMs = snapshot.positionMs
                    lastProgressBufferedMs = snapshot.bufferedPositionMs
                    stallSinceMs = nowMs
                    stallReported = false
                } else if (stallSinceMs == 0L) {
                    stallSinceMs = nowMs
                } else if (!stallReported && nowMs - stallSinceMs >= stallLimitMs &&
                    mpvStallAction(view.reconnectsForever()) == MpvStallAction.ReloadAtPosition
                ) {
                    // A network source is never given up on: reopen it at this position once the network is back.
                    InAppLogger.warn(
                        "MPV/Android",
                        "stall watchdog: no progress for ${stallLimitMs / 1000}s on a network source; " +
                            "reloading at positionMs=${snapshot.positionMs} online=${PlaybackNetworkState.isOnline()}",
                    )
                    view.reloadAtPositionWhenOnline(snapshot.positionMs, latestPlayWhenReady.value, this)
                    stallSinceMs = nowMs
                    meterStartMs = nowMs
                    dataMeter.reset()
                } else if (!stallReported && nowMs - stallSinceMs >= stallLimitMs) {
                    stallReported = true
                    InAppLogger.warn(
                        "MPV/Android",
                        "stall watchdog: no position/buffer progress for ${stallLimitMs / 1000}s " +
                            "positionMs=${snapshot.positionMs} bufferedMs=${snapshot.bufferedPositionMs}",
                    )
                    latestOnError.value("Playback stalled while buffering")
                }
            } else {
                lastProgressPositionMs = snapshot.positionMs
                lastProgressBufferedMs = snapshot.bufferedPositionMs
                stallSinceMs = 0L
                stallReported = false
                dataMeter.reset()
            }
            delay(STALL_POLL_MS)
        }
        } finally {
            if (holdingNetwork) NetworkHold.release("player")
            PlaybackNetworkState.release()
        }
    }

    LaunchedEffect(playerViewRef) {
        val view = playerViewRef ?: return@LaunchedEffect
        var trackedAttemptId = view.currentStartupAttemptId()
        var counters = MpvStartupWatchdogPolicy.Counters()
        var lastCacheSec = 0.0
        while (isActive) {
            delay(MpvStartupWatchdogPolicy.POLL_INTERVAL_MS)
            val attemptId = view.currentStartupAttemptId()
            if (attemptId != trackedAttemptId) {
                trackedAttemptId = attemptId
                counters = MpvStartupWatchdogPolicy.Counters()
                lastCacheSec = 0.0
            }
            val currentUrl = latestSourceUrl.value
            val enabled = !view.isFileLoaded() &&
                !startupErrorReported.get() &&
                latestPlayWhenReady.value &&
                isForeground.get() &&
                currentUrl.isNotBlank()
            val waitingForSurface = !view.isSurfaceReady()
            var idleActive = false
            var cacheProgressing = false
            if (enabled && !waitingForSurface) {
                idleActive = view.isIdleActiveNow()
                if (!idleActive) {
                    val cacheSec = view.demuxerCacheDurationSecNow()
                    cacheProgressing = MpvStartupWatchdogPolicy.cacheIsProgressing(lastCacheSec, cacheSec)
                    if (cacheSec > lastCacheSec) {
                        lastCacheSec = cacheSec
                    }
                }
            }
            val limits = MpvStartupWatchdogPolicy.limitsFor(
                url = currentUrl,
                usenetSession = isLoopbackPlaybackSource(currentUrl),
            )
            val step = MpvStartupWatchdogPolicy.step(
                MpvStartupWatchdogPolicy.Input(
                    enabled = enabled,
                    waitingForSurface = waitingForSurface,
                    idleActive = idleActive,
                    cacheProgressing = cacheProgressing,
                    counters = counters,
                    limits = limits,
                ),
            )
            counters = step.counters
            if (step.action != MpvStartupWatchdogPolicy.Action.Continue &&
                startupErrorReported.compareAndSet(false, true)
            ) {
                Log.e(
                    PLAYER_DIAGNOSTIC_TAG,
                    "mpv_startup_watchdog action=${step.action} attempt=${playbackDiagnostics.attempt} " +
                        "elapsedMs=${diagnosticElapsedSince(playbackDiagnostics.prepareStartedAtMs)}",
                )
                view.abortStartupLoad()
                val logLine = errorLog.logLine()
                val httpCode = mpvHttpStatusCode(logLine)
                val message = when (step.action) {
                    MpvStartupWatchdogPolicy.Action.SurfaceTimeout ->
                        getString(Res.string.player_error_mpv_unavailable)
                    MpvStartupWatchdogPolicy.Action.IdleError -> mpvErrorMessage(
                        fileError = "loading failed",
                        logLine = logLine,
                        codecContext = null,
                        fallback = getString(Res.string.player_unable_to_play_stream),
                        httpExplanation = httpCode?.let { httpStatusExplanationText(it) }.orEmpty(),
                        statusExplanation = if (httpCode == null) {
                            mpvNonHttpExplanationText("loading failed", logLine)
                        } else {
                            ""
                        },
                    )
                    MpvStartupWatchdogPolicy.Action.StallTimeout,
                    MpvStartupWatchdogPolicy.Action.AbsoluteTimeout,
                    -> {
                        val timeoutTicks = if (step.action == MpvStartupWatchdogPolicy.Action.StallTimeout) {
                            limits.stallTicks
                        } else {
                            limits.absoluteTicks
                        }
                        val timeoutSec = ((timeoutTicks * MpvStartupWatchdogPolicy.POLL_INTERVAL_MS) / 1000L)
                            .toInt()
                            .coerceAtLeast(1)
                        val timeoutText = getString(Res.string.player_error_source_startup_timeout, timeoutSec)
                        if (logLine.isNullOrBlank()) {
                            timeoutText
                        } else {
                            mpvErrorMessage(
                                fileError = "loading failed",
                                logLine = logLine,
                                codecContext = null,
                                fallback = timeoutText,
                                httpExplanation = httpCode?.let { httpStatusExplanationText(it) }.orEmpty(),
                                statusExplanation = if (httpCode == null) timeoutText else "",
                            )
                        }
                    }
                    MpvStartupWatchdogPolicy.Action.Continue -> ""
                }
                if (message.isNotBlank()) {
                    latestOnError.value(message)
                }
            }
        }
    }

    Box(modifier = modifier) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { viewContext ->
                NuvioLibmpvView(
                    context = viewContext,
                    videoOutput = videoOutput,
                    hardwareDecodingEnabled = hardwareDecodingEnabled,
                    yuv420pEnabled = yuv420pEnabled,
                    animeShaderPaths = AnimeShaders.mpvShaderPaths(
                        context = viewContext,
                        upscaleEnabled = animeUpscaleEnabled,
                        lineSharpenEnabled = animeLineSharpenEnabled,
                        enhanceMode = videoEnhanceMode,
                    ),
                ).apply {
                    layoutParams = android.view.ViewGroup.LayoutParams(MATCH_PARENT, MATCH_PARENT)
                    keepScreenOn = false
                    runCatching {
                        Utils.copyAssets(viewContext)
                        initialize(viewContext.filesDir.path, viewContext.cacheDir.path)
                    }.onFailure { error ->
                        Log.e(TAG, "Failed to initialize libmpv", error)
                        InAppLogger.error("MPV/Android", "Failed to initialize libmpv: ${error.localizedMessage ?: error::class.simpleName.orEmpty()}")
                        latestOnError.value(error.localizedMessage ?: "libmpv unavailable")
                    }
                    setControlsVisible(controlsVisible)
                    playerViewRef = this
                }
            },
            update = { view ->
                playerViewRef = view
                view.applyResizeMode(resizeMode)
                view.setControlsVisible(controlsVisible)
            },
            onRelease = { view ->
                if (playerViewRef === view) playerViewRef = null
                view.releaseMpv()
            },
        )
        playerViewRef?.let { view ->
            StyledSubtitleOverlay(
                view.subtitleCues,
                view.subtitleStyle,
                videoAspectRatio = view.subtitleVideoAspectRatio,
                videoResizeMode = resizeMode,
                controlsVisible = controlsVisible,
            )
        }
    }
}

private tailrec fun Context.findActivity(): Activity? =
    when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }

private class NuvioLibmpvView(
    context: Context,
    private val videoOutput: AndroidLibmpvVideoOutput,
    private val hardwareDecodingEnabled: Boolean,
    private val yuv420pEnabled: Boolean,
    private val animeShaderPaths: List<String>,
) : MpvSurfaceView(context, videoOutput.mpvValue), MpvAudioSyncHost {
    @Volatile
    private var activeAnimeShaderPaths = animeShaderPaths

    fun setAnimeShaderPaths(paths: List<String>) {
        if (paths == activeAnimeShaderPaths) return
        activeAnimeShaderPaths = paths
        InAppLogger.info(
            "MPV/Android",
            "anime shaders updated live: ${paths.joinToString(",") { it.substringAfterLast('/') }.ifEmpty { "none" }}",
        )
        executeMpv {
            mpv.setPropertyString("glsl-shaders", paths.joinToString(":"))
        }
    }
    private var currentSourceUrl: String? = null
    private var currentSourceAudioUrl: String? = null
    private var originalRequestHeaders: Map<String, String> = emptyMap()
    private var currentRequestHeaders: Map<String, String> = emptyMap()
    private var fallbackUserAgentRetried: Boolean = false
    private var startedWithCachedFallbackUa: Boolean = false
    private var currentClearKeys: String? = null
    private var currentExternalSubtitles: List<com.nuvio.app.features.streams.StreamSubtitle> = emptyList()
    private val subtitleFetchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val subtitleRequestId = AtomicInteger()
    private val downloadedSubtitleFiles = ConcurrentHashMap<String, String>()
    @Volatile
    private var latestSnapshot = PlayerPlaybackSnapshot()

    val subtitleVideoAspectRatio: Float
        get() = latestSnapshot.let { snapshot ->
            if (snapshot.videoWidth > 0 && snapshot.videoHeight > 0) {
                snapshot.videoWidth.toFloat() / snapshot.videoHeight.toFloat()
            } else {
                0f
            }
        }

    @Volatile
    private var libmpvVolumeLevel = 1f
    /** mpv has opened the current file and read its tracks. */
    @Volatile
    private var fileLoaded = false
    private val startupAttemptId = AtomicInteger(0)
    @Volatile
    private var latestAudioTracks: List<LibmpvTrack> = emptyList()
    @Volatile
    private var latestSubtitleTracks: List<LibmpvTrack> = emptyList()

    var subtitleCues by mutableStateOf(StyledSubtitleCues())
        private set
    var subtitleStyle by mutableStateOf(SubtitleStyleState.DEFAULT)
        private set
    private var appliedSubtitleStyle = SubtitleStyleState.DEFAULT
    private var styledSubtitleVisible = false
    private var appliedAssOverride: String? = null
    private var appliedAssScale = 1.0
    private var appliedAssBold: Boolean? = null
    private var appliedSubPos: Int? = null
    private var appliedResizeMode = PlayerResizeMode.Fit
    private var appliedVideoZoomScale = 1f
    private var appliedAssForceMargins: Boolean? = null
    @Volatile
    private var controlsOverlayVisible = false

    fun setControlsVisible(visible: Boolean) {
        if (controlsOverlayVisible == visible) return
        controlsOverlayVisible = visible
        executeMpv {
            applyMpvSubPosLocked(appliedAssOverride, visible)
        }
    }

    private fun applyAssForceMarginsLocked() {
        val forceMargins = resolveMpvAssForceMargins(appliedResizeMode, appliedVideoZoomScale)
        if (appliedAssForceMargins != forceMargins) {
            mpv.setPropertyString("sub-ass-force-margins", if (forceMargins) "yes" else "no")
            appliedAssForceMargins = forceMargins
        }
    }

    private fun applyMpvSubPosLocked(
        assOverride: String? = appliedAssOverride,
        controlsOpen: Boolean = controlsOverlayVisible,
    ) {
        val subPos = resolveMpvSubPos(appliedSubtitleStyle, assOverride, controlsOpen)
        if (appliedSubPos != subPos) {
            mpv.setPropertyInt("sub-pos", subPos)
            appliedSubPos = subPos
        }
    }

    fun updateStyledSubtitle() {
        executeMpv {
            val codec = mpv.getPropertyString("current-tracks/sub/codec").orEmpty()
            val style = appliedSubtitleStyle
            val assOverride = SubtitleRendering.assOverride(codec, style.appearance.customizeAss, style.assScale)
            if (appliedAssOverride != assOverride) {
                mpv.setPropertyString("sub-ass-override", assOverride)
                appliedAssOverride = assOverride
            }
            val scale = if (assOverride == "scale") style.assScale else 1.0
            if (appliedAssScale != scale) {
                mpv.setPropertyDouble("sub-scale", scale)
                appliedAssScale = scale
            }
            applyMpvSubPosLocked(assOverride, controlsOverlayVisible)
            val assBold = style.bold.takeIf { assOverride == "force" }
            if (appliedAssBold != assBold) {
                if (assBold == null) {
                    mpv.command("change-list", "sub-ass-style-overrides", "clr", "")
                } else {
                    mpv.command("change-list", "sub-ass-style-overrides", "set", if (assBold) "Bold=1" else "Bold=0")
                }
                appliedAssBold = assBold
            }
            val styled = style.requiresComposeStyledOverlay && SubtitleRendering.supportsTextOverlay(codec)
            if (styled != styledSubtitleVisible) {
                mpv.setPropertyBoolean("sub-visibility", !styled)
                styledSubtitleVisible = styled
            }
            val text = if (styled) {
                mpv.getPropertyString("sub-text/ass") ?: mpv.getPropertyString("sub-text").orEmpty()
            } else {
                ""
            }
            val cues = parseMpvSubtitleText(text)
            post {
                if (!released.get()) {
                    subtitleCues = cues
                    subtitleStyle = style
                }
            }
        }
    }

    override fun initOptions() {
        InAppLogger.info(
            "MPV/Android",
            "Initializing libmpv vo=${videoOutput.mpvValue} hwdec=${if (hardwareDecodingEnabled) "auto" else "no"} yuv420p=$yuv420pEnabled " +
                "animeShaders=${animeShaderPaths.joinToString(",") { it.substringAfterLast('/') }.ifEmpty { "none" }}",
        )
        mpv.command("apply-profile", "fast")
        mpv.setOptionString("hwdec", if (hardwareDecodingEnabled) "auto" else "no")
        if (yuv420pEnabled) {
            mpv.setOptionString("vf", "format=yuv420p")
        }
        mpv.setOptionString("msg-level", "all=warn")
        mpv.setOptionString("user-agent", PlayerPlaybackNetworking.DEFAULT_USER_AGENT)
        // Android has no youtube-dl, so mpv's fallback to it can only fail and bury the real error.
        mpv.setOptionString("ytdl", "no").logIfMpvError("ytdl")
        mpv.setOptionString("tls-verify", "yes")
        mpv.setOptionString("tls-ca-file", "${context.filesDir.path}/cacert.pem")
        mpv.setOptionString("demuxer-lavf-o", MpvBaseDemuxerLavfOptions).logIfMpvError("demuxer-lavf-o")
        mpv.setOptionString("cache", "yes").logIfMpvError("cache")
        mpv.setOptionString("cache-secs", "120").logIfMpvError("cache-secs")
        mpv.setOptionString("demuxer-readahead-secs", "120").logIfMpvError("demuxer-readahead-secs")
        mpv.setOptionString("demuxer-max-bytes", "${libmpvCacheBytes()}").logIfMpvError("demuxer-max-bytes")
        mpv.setOptionString("demuxer-max-back-bytes", "${LIBMPV_BACK_BYTES}").logIfMpvError("demuxer-max-back-bytes")
        // Room above 100% for the player's amplification (+10 dB is about 316%).
        mpv.setOptionString("volume-max", "$LIBMPV_MAX_VOLUME_PERCENT").logIfMpvError("volume-max")
        mpv.setOptionString("vd-lavc-film-grain", "cpu")
        mpv.setOptionString("sub-use-margins", "yes").logIfMpvError("sub-use-margins")
        mpv.setOptionString("sub-ass-force-margins", "no").logIfMpvError("sub-ass-force-margins")
        mpv.setOptionString("sub-margin-y", "24").logIfMpvError("sub-margin-y")
        mpv.setOptionString("sub-margin-x", "24").logIfMpvError("sub-margin-x")
        if (animeShaderPaths.isNotEmpty()) {
            mpv.setOptionString("glsl-shaders", animeShaderPaths.joinToString(":")).logIfMpvError("glsl-shaders")
        }
        mpv.setOptionString("sub-ass-override", "no")
        mpv.setPropertyBoolean("keep-open", true)
        mpv.setPropertyBoolean("input-default-bindings", true)
        mpv.setPropertyBoolean("audio-fallback-to-null", true)
    }

    override fun observeProperties() {
        val props = mapOf(
            "pause" to MPV.mpvFormat.MPV_FORMAT_FLAG,
            "paused-for-cache" to MPV.mpvFormat.MPV_FORMAT_FLAG,
            "core-idle" to MPV.mpvFormat.MPV_FORMAT_FLAG,
            "eof-reached" to MPV.mpvFormat.MPV_FORMAT_FLAG,
            "seeking" to MPV.mpvFormat.MPV_FORMAT_FLAG,
            "cache-buffering-state" to MPV.mpvFormat.MPV_FORMAT_INT64,
            "duration" to MPV.mpvFormat.MPV_FORMAT_DOUBLE,
            "time-pos" to MPV.mpvFormat.MPV_FORMAT_DOUBLE,
            "demuxer-cache-time" to MPV.mpvFormat.MPV_FORMAT_DOUBLE,
            "speed" to MPV.mpvFormat.MPV_FORMAT_DOUBLE,
            "video-params/w" to MPV.mpvFormat.MPV_FORMAT_INT64,
            "video-params/h" to MPV.mpvFormat.MPV_FORMAT_INT64,
            "video-out-params/w" to MPV.mpvFormat.MPV_FORMAT_INT64,
            "video-out-params/h" to MPV.mpvFormat.MPV_FORMAT_INT64,
            "track-list" to MPV.mpvFormat.MPV_FORMAT_NODE,
            "video-codec" to MPV.mpvFormat.MPV_FORMAT_STRING,
            "audio-codec" to MPV.mpvFormat.MPV_FORMAT_STRING,
            "hwdec-current" to MPV.mpvFormat.MPV_FORMAT_STRING,
            "video-params" to MPV.mpvFormat.MPV_FORMAT_NODE,
            "audio-params" to MPV.mpvFormat.MPV_FORMAT_NODE,
            "sid" to MPV.mpvFormat.MPV_FORMAT_INT64,
            "sub-text" to MPV.mpvFormat.MPV_FORMAT_STRING,
        )
        props.forEach { (name, format) -> mpv.observeProperty(name, format) }
    }

    suspend fun loadSource(
        sourceUrl: String,
        sourceAudioUrl: String?,
        requestHeaders: Map<String, String>,
        clearKeys: String?,
        externalSubtitles: List<com.nuvio.app.features.streams.StreamSubtitle>,
        playWhenReady: Boolean,
        startPositionMs: Long = 0L,
        startFraction: Float? = null,
    ) {
        surfaceReady.await()
        withContext(mpvDispatcher) {
            if (!released.get()) {
                val sameSource =
                    currentSourceUrl == sourceUrl &&
                        currentSourceAudioUrl == sourceAudioUrl &&
                        originalRequestHeaders == requestHeaders &&
                        currentClearKeys == clearKeys &&
                        currentExternalSubtitles == externalSubtitles
                if (!sameSource) sourceRendered = false
                currentSourceUrl = sourceUrl
                currentSourceAudioUrl = sourceAudioUrl
                originalRequestHeaders = requestHeaders
                currentClearKeys = clearKeys
                currentExternalSubtitles = externalSubtitles
                if (!sameSource) {
                    InAppLogger.info(
                        "MPV/Android",
                        "loadfile url=${InAppLogger.redactUrl(sourceUrl)} audio=${!sourceAudioUrl.isNullOrBlank()} subtitles=${externalSubtitles.size} playWhenReady=$playWhenReady",
                    )
                    val effectiveHeaders = PlayerPlaybackNetworking.resolvePlaybackHeadersForUrl(sourceUrl, requestHeaders)
                    currentRequestHeaders = effectiveHeaders
                    startedWithCachedFallbackUa = effectiveHeaders != requestHeaders
                    fallbackUserAgentRetried = false
                    initialStartPositionMs = startPositionMs
                    initialStartFraction = startFraction
                    loadCurrentSourceNow(playWhenReady = playWhenReady, useInitialStart = true)
                } else {
                    applyRequestHeadersNow(currentRequestHeaders)
                    setPausedNow(!playWhenReady)
                }
            }
        }
    }

    suspend fun tryRetryWithFallbackUserAgent(
        httpStatus: Int?,
        playWhenReady: Boolean,
        resumePositionMs: Long = 0L,
    ): Boolean {
        if (released.get()) return false
        return withContext(mpvDispatcher) {
            if (released.get()) return@withContext false
            val sourceUrl = currentSourceUrl ?: return@withContext false
            if (startedWithCachedFallbackUa && httpStatus in PlayerPlaybackNetworking.UA_REJECTION_CODES) {
                PlayerPlaybackNetworking.forgetFallbackUserAgentHost(sourceUrl)
                startedWithCachedFallbackUa = false
                fallbackUserAgentRetried = true
                currentRequestHeaders = originalRequestHeaders
                Log.w(PLAYER_DIAGNOSTIC_TAG, "mpv_ua_cache_evict httpStatus=$httpStatus")
                loadCurrentSourceNow(playWhenReady = playWhenReady, resumePositionMs = resumePositionMs, useInitialStart = true)
                return@withContext true
            }
            if (!PlayerPlaybackNetworking.shouldRetryWithFallbackUserAgent(
                    httpStatus = httpStatus,
                    headers = currentRequestHeaders,
                    alreadyRetried = fallbackUserAgentRetried,
                )
            ) {
                return@withContext false
            }
            fallbackUserAgentRetried = true
            currentRequestHeaders = PlayerPlaybackNetworking.withFallbackUserAgent(currentRequestHeaders)
            Log.w(PLAYER_DIAGNOSTIC_TAG, "mpv_ua_fallback_retry httpStatus=$httpStatus")
            loadCurrentSourceNow(playWhenReady = playWhenReady, resumePositionMs = resumePositionMs, useInitialStart = true)
            true
        }
    }

    private var initialStartPositionMs = 0L
    private var initialStartFraction: Float? = null

    private fun loadCurrentSourceNow(
        playWhenReady: Boolean,
        resumePositionMs: Long = 0L,
        useInitialStart: Boolean = false,
    ) {
        val sourceUrl = currentSourceUrl ?: return
        startupAttemptId.incrementAndGet()
        applyRequestHeadersNow(currentRequestHeaders)
        applyDrmNow(sourceUrl)
        // Global like the headers, so it is set again (or cleared) before every file.
        mpv.setPropertyString("demuxer-lavf-o", currentClearKeys?.let(::clearKeyLavfOptions).orEmpty())
        // Same rule as the OkHttp and Exo paths: only local hosts, or every host when the user allows it.
        val skipTlsVerify = PlaybackTrustPolicy.mayBeUntrustedUrl(sourceUrl, currentSourceAudioUrl)
        mpv.setPropertyString("tls-verify", if (skipTlsVerify) "no" else "yes")
        // ffmpeg's http reconnect only after this source played; before that a dead source fails as in 3.9.0.
        mpv.setPropertyString(
            "stream-lavf-o",
            if (sourceRendered && sourceKind(currentSourceUrl) == SourceKind.Remote) MpvNetworkOptions.streamLavfOptions else "",
        )
        setPausedNow(!playWhenReady)
        mpv.setPropertyString("aid", "auto")
        fileLoaded = false
        // The loopback server holds a read until the download catches up; libmpv would give up after
        // its default 60 s and the player would stop instead of buffering (per-file option).
        val timeoutOption = if (GrowingLocalFiles.forUrl(sourceUrl) != null) {
            "network-timeout=$GROWING_FILE_NETWORK_TIMEOUT_SECONDS"
        } else {
            MpvNetworkOptions.networkTimeoutSeconds(sourceUrl, isLoopbackPlaybackSource(sourceUrl))
                ?.let { "network-timeout=$it" }
        }
        val useInitial = useInitialStart && resumePositionMs <= 0L
        val startPositionMs = if (useInitial) initialStartPositionMs else resumePositionMs
        val startFraction = initialStartFraction.takeIf { useInitial }
        val startOption = when {
            startPositionMs > 0L -> String.format(Locale.US, "start=+%.3f", startPositionMs / 1000.0)
            startFraction != null -> String.format(Locale.US, "start=%.4f%%", startFraction * 100f)
            else -> null
        }
        val fileOptions = listOfNotNull(startOption, timeoutOption).joinToString(",")
        val source = sourceUrl.toMpvSource()
        if (fileOptions.isNotEmpty()) {
            commandOwningFd(source) { mpv.command("loadfile", source, "replace", "-1", fileOptions) }
        } else {
            commandOwningFd(source) { mpv.command("loadfile", source, "replace") }
        }
        currentSourceAudioUrl?.takeIf { it.isNotBlank() }?.let { sourceAudioUrl ->
            val audioSource = sourceAudioUrl.toMpvSource()
            commandOwningFd(audioSource) { mpv.command("audio-add", audioSource, "auto") }
        }
        setPausedNow(!playWhenReady)
    }

    private fun applyDrmNow(sourceUrl: String) {
        val drm = PlaybackDrmRegistry.forUrl(sourceUrl)
        if (drm.isUnsupportedByMpv()) {
            InAppLogger.warn("MPV/Android", "drm=${drm?.logDescription} needs ExoPlayer; libmpv only decrypts ClearKey keys from the playlist")
        }
        mpv.setPropertyString("demuxer-lavf-o", drm.mpvDemuxerLavfOptions())
    }

    fun currentStartupAttemptId(): Int = startupAttemptId.get()

    fun isSurfaceReady(): Boolean = surfaceReady.isCompleted

    fun isFileLoaded(): Boolean = fileLoaded

    fun isIdleActiveNow(): Boolean =
        if (released.get()) false else runCatching { mpv.getPropertyBoolean("idle-active") }.getOrNull() == true

    fun demuxerCacheDurationSecNow(): Double =
        if (released.get()) 0.0 else runCatching { mpv.getPropertyDouble("demuxer-cache-duration") ?: 0.0 }.getOrDefault(0.0)

    /** Sizes the back buffer to [DEFAULT_BACK_BUFFER_SECONDS] of this file; the fixed [LIBMPV_BACK_BYTES] stays when that is less or the size is unknown. */
    private fun applyBackBuffer() {
        val bytes = mpvBackBufferBytes(
            fileSizeBytes = runCatching { mpv.getPropertyDouble("file-size") }.getOrNull() ?: 0.0,
            durationSec = runCatching { mpv.getPropertyDouble("duration") }.getOrNull() ?: 0.0,
            floorBytes = LIBMPV_BACK_BYTES.toLong(),
            capBytes = libmpvCacheBytes() / 2L,
        ) ?: return
        mpv.setPropertyString("demuxer-max-back-bytes", "$bytes")
        InAppLogger.info("MPV/Android", "back buffer $bytes bytes ($DEFAULT_BACK_BUFFER_SECONDS s at the average bitrate, was $LIBMPV_BACK_BYTES)")
    }

    fun abortStartupLoad() {
        executeMpv { mpv.command("stop") }
    }

    fun onFileStarted() {
        fileLoaded = false
        invalidateMediaInfo()
        startupAttemptId.incrementAndGet()
    }

    fun onFileLoaded() {
        fileLoaded = true
        reconnecting = false
        invalidateMediaInfo()
        executeMpv {
            applyBackBuffer()
            val sourceUrl = currentSourceUrl
            if (sourceUrl != null &&
                fallbackUserAgentRetried &&
                !PlayerPlaybackNetworking.isBrowserUserAgent(
                    PlayerPlaybackNetworking.effectiveUserAgent(currentRequestHeaders),
                )
            ) {
                PlayerPlaybackNetworking.rememberFallbackUserAgentHost(sourceUrl)
            }
        }
    }

    fun attachStartupSubtitles() {
        val attach = { index: Int, subtitle: com.nuvio.app.features.streams.StreamSubtitle ->
            executeMpv {
                val flag = if (index == 0) "auto" else "cached"
                val source = subtitle.url.toMpvSource()
                commandOwningFd(source) {
                    mpv.command("sub-add", source, flag, subtitle.name ?: subtitle.language, subtitle.language)
                }
            }
        }
        currentExternalSubtitles.forEachIndexed { index, subtitle ->
            if (!MpvSubtitleDownloader.needsLocalCopy(subtitle.url, subtitle.headers)) {
                attach(index, subtitle)
            } else {
                subtitleFetchScope.launch {
                    prefetchSubtitle(subtitle)
                    if (!released.get()) attach(index, subtitle)
                }
            }
        }
    }

    /**
     * Downloads a subtitle that needs its own request headers, which libmpv's sub-add cannot send, and
     * remembers the local file so [toMpvSource] maps the URL to it. Null leaves the URL to mpv as before.
     */
    private suspend fun prefetchSubtitle(subtitle: com.nuvio.app.features.streams.StreamSubtitle): String? {
        val headers = subtitle.headers
        if (!MpvSubtitleDownloader.needsLocalCopy(subtitle.url, headers) || headers == null) return null
        downloadedSubtitleFiles[subtitle.url]?.takeIf { File(it).isFile }?.let { return it }
        val file = MpvSubtitleDownloader.download(context, subtitle.url, headers) ?: return null
        downloadedSubtitleFiles[subtitle.url] = file.absolutePath
        return file.absolutePath
    }

    /** Opens a content:// URI (SAF downloads) for mpv, which cannot read that scheme itself. mpv owns the fd and closes it with its stream (fdclose://). */
    private fun openContentFd(uri: String): String? {
        val pfd = runCatching { context.contentResolver.openFileDescriptor(Uri.parse(uri), "r") }
            .onFailure { InAppLogger.warn("MPV/Android", "content open failed uri=${InAppLogger.redactUrl(uri)} error=${InAppLogger.throwableSummary(it)}") }
            .getOrNull() ?: return null
        val fd = pfd.detachFd()
        InAppLogger.info("MPV/Android", "content uri opened as fdclose://$fd uri=${InAppLogger.redactUrl(uri)}")
        return "fdclose://$fd"
    }

    /** Runs an mpv command that takes [source]; if it fails before mpv took over a fdclose:// descriptor, closes that descriptor here. */
    private inline fun commandOwningFd(source: String, command: () -> Unit) {
        try {
            command()
        } catch (t: Throwable) {
            source.removePrefix("fdclose://").takeIf { source.startsWith("fdclose://") }?.toIntOrNull()?.let { fd ->
                runCatching { ParcelFileDescriptor.adoptFd(fd).close() }
                InAppLogger.warn("MPV/Android", "mpv rejected fdclose://$fd, closed it error=${InAppLogger.throwableSummary(t)}")
            }
            throw t
        }
    }

    private fun String.toMpvSource(openFd: Boolean = true): String {
        downloadedSubtitleFiles[this]?.let { return it }
        // A download still running is played through a loopback server that waits at the end of the downloaded part.
        GrowingLocalFiles.mpvSource(this)?.let { return it }
        if (startsWith("content:", ignoreCase = true)) {
            return if (openFd) openContentFd(this) ?: this else this
        }
        return if (!startsWith("file:", ignoreCase = true)) {
            this
        } else {
            runCatching { File(URI(this)).absolutePath }.getOrDefault(this)
        }
    }

    fun setPaused(paused: Boolean) {
        executeMpv { setPausedNow(paused) }
    }

    private val localSeekTimer = LocalSeekTimer("libmpv", listOf("restart"), SystemClock::elapsedRealtime)

    private fun beginLocalSeekTiming(toMs: Long) {
        val source = currentSourceUrl ?: return
        if (!isLocalPlaybackSource(source)) return
        localSeekTimer.begin(latestSnapshot.positionMs, toMs)
    }

    /** mpv's playback-restart event: the seek is done and output resumed. Logs how long a local seek took. */
    @Volatile
    private var reconnecting = false
    private val reloadPending = java.util.concurrent.atomic.AtomicBoolean(false)

    fun isNetworkSource(): Boolean = NetworkRetry.isNetworkSource(currentSourceUrl)

    /** Set at the first playback-restart of the current source; the unlimited reconnect applies only after it. */
    @Volatile
    var sourceRendered = false

    fun reconnectsForever(): Boolean = mpvReconnectsForever(isNetworkSource(), sourceRendered)

    /**
     * The source stopped moving on the network: wait until the device is online, then open it again
     * at [positionMs]. One reload waits at a time; a returning network is used at once.
     */
    fun reloadAtPositionWhenOnline(positionMs: Long, playWhenReady: Boolean, scope: CoroutineScope) {
        if (released.get() || !reloadPending.compareAndSet(false, true)) return
        reconnecting = true
        scope.launch {
            try {
                PlaybackNetworkState.online.first { it }
                if (released.get()) return@launch
                InAppLogger.info("MPV/Android", "network reload at positionMs=$positionMs")
                executeMpv { loadCurrentSourceNow(playWhenReady = playWhenReady, resumePositionMs = positionMs) }
            } finally {
                reloadPending.set(false)
            }
        }
    }

    fun onPlaybackRestart() {
        reconnecting = false
        sourceRendered = true
        val source = currentSourceUrl ?: return
        if (!isLocalPlaybackSource(source)) return
        localSeekTimer.mark("restart", sourceScheme(source))?.let { InAppLogger.info("MPV/Android", it) }
    }

    fun seekToMs(positionMs: Long) {
        beginLocalSeekTiming(positionMs.coerceAtLeast(0L))
        executeMpv {
            mpv.command("seek", (positionMs.coerceAtLeast(0L) / 1000.0).toString(), "absolute")
        }
    }

    /** mpv lists the chapters of the loaded file itself. */
    suspend fun readChapters(): List<PlayerChapter> {
        if (released.get()) return emptyList()
        return runCatching {
            withContext(mpvDispatcher) {
                if (released.get()) return@withContext emptyList()
                val count = mpv.getPropertyInt("chapter-list/count") ?: 0
                (0 until count).mapNotNull { i ->
                    val seconds = mpv.getPropertyDouble("chapter-list/$i/time") ?: return@mapNotNull null
                    PlayerChapter(
                        startMs = (seconds * 1000.0).toLong(),
                        title = mpv.getPropertyString("chapter-list/$i/title")?.trim()?.takeIf { it.isNotBlank() },
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    suspend fun snapshot(): PlayerPlaybackSnapshot {
        if (released.get()) return latestSnapshot
        return withContext(mpvDispatcher) {
            if (released.get()) {
                latestSnapshot
            } else {
                runCatching { readSnapshotNow() }
                    .onSuccess { latestSnapshot = it }
                    .getOrDefault(latestSnapshot)
            }
        }
    }

    suspend fun mediaInfo(): PlayerMediaInfo {
        if (released.get()) return PlayerMediaInfo()
        return withContext(mpvDispatcher) {
            if (released.get()) {
                PlayerMediaInfo()
            } else {
                runCatching { mpvMediaInfo(mpv::getPropertyString) }.getOrDefault(PlayerMediaInfo())
            }
        }
    }

    @Volatile
    var cacheSpeedBytesPerSecond: Long? = null
        private set

    private var cachedChapters: List<PlayerChapter> = emptyList()
    private var cachedChaptersKey: String? = null

    private fun readSnapshotNow(): PlayerPlaybackSnapshot {
        val paused = mpv.getPropertyBoolean("pause") ?: true
        val pausedForCache = mpv.getPropertyBoolean("paused-for-cache") ?: false
        val idle = mpv.getPropertyBoolean("core-idle") ?: false
        // Read in this order: a seek that finds no data goes from seeking straight to EOF.
        val seeking = mpv.getPropertyBoolean("seeking") ?: false
        val seekable = mpv.getPropertyBoolean("seekable") ?: true
        val ended = mpv.getPropertyBoolean("eof-reached") ?: false
        val cacheBufferingState = mpv.getPropertyInt("cache-buffering-state")
        cacheSpeedBytesPerSecond = mpv.getPropertyInt("cache-speed")
            ?.takeIf { it >= 0 }
            ?.toLong()
        val durationMs = mpv.getPropertyDouble("duration").toMillis()
        val positionMs = mpv.getPropertyDouble("time-pos")
            ?.let { timePos ->
                mpvPlaybackPositionSec(
                    timePosSec = timePos,
                    audioPtsSec = mpv.getPropertyDouble("audio-pts"),
                    seeking = seeking,
                    audioDelaySec = mpv.getPropertyDouble("audio-delay") ?: 0.0,
                )
            }
            .toMillis()
        val cachePositionMs = mpv.getPropertyDouble("demuxer-cache-time").toMillis()
        val isCacheBuffering = cacheBufferingState != null && cacheBufferingState in 0 until 100
        val isLoading = pausedForCache ||
            (!ended && (seeking || (!paused && (isCacheBuffering || (idle && durationMs <= 0L)))))
        val videoWidth = mpv.getPropertyInt("video-out-params/dw")
            ?: mpv.getPropertyInt("video-params/dw")
            ?: 0
        val videoHeight = mpv.getPropertyInt("video-out-params/dh")
            ?: mpv.getPropertyInt("video-params/dh")
            ?: 0
        return PlayerPlaybackSnapshot(
            isLoading = isLoading,
            isReconnecting = reconnectsForever() &&
                (reconnecting || (isLoading && !PlaybackNetworkState.isOnline())),
            isOpening = !fileLoaded,
            isPlaying = !paused && !isLoading && !idle && !ended,
            isEnded = ended,
            seekable = seekable,
            durationMs = durationMs,
            positionMs = positionMs,
            bufferedPositionMs = maxOf(positionMs, cachePositionMs),
            playbackSpeed = (mpv.getPropertyDouble("speed") ?: 1.0).toFloat(),
            videoWidth = videoWidth,
            videoHeight = videoHeight,
            mediaInfoJson = mediaInfoJsonThrottled(),
            chapters = chaptersFor(durationMs),
            animeEnhancement = AnimeShaders.mpvStatus(
                context = context,
                shaderPaths = activeAnimeShaderPaths,
                videoWidth = mpv.getPropertyInt("video-params/w") ?: 0,
                videoHeight = mpv.getPropertyInt("video-params/h") ?: 0,
                outputWidth = mpv.getPropertyInt("osd-width") ?: width,
                outputHeight = mpv.getPropertyInt("osd-height") ?: height,
            ),
        )
    }

    private fun chaptersFor(durationMs: Long): List<PlayerChapter> {
        if (durationMs <= 0L) return emptyList()
        val key = "$currentSourceUrl|$durationMs"
        if (key != cachedChaptersKey) {
            cachedChaptersKey = key
            cachedChapters = runCatching { PlayerChapters.normalize(mpvChapters(mpv::getPropertyString)) }.getOrDefault(emptyList())
        }
        return cachedChapters
    }


    private val mediaInfoGate = MinIntervalGate(2_000L)
    @Volatile
    private var cachedMediaInfoJson: String? = null

    fun invalidateMediaInfo() {
        mediaInfoGate.reset()
    }

    /** The track list and codec facts change rarely; rebuilding them on every snapshot is wasted work. */
    private fun mediaInfoJsonThrottled(): String {
        val cached = cachedMediaInfoJson
        if (cached != null && !mediaInfoGate.tryPass(SystemClock.elapsedRealtime())) return cached
        return buildLibmpvMediaInfoJson().also { cachedMediaInfoJson = it }
    }

    private fun buildLibmpvMediaInfoJson(): String {
        return try {
            val nodes = mpv.getPropertyNode("track-list")?.asArray()?.toList().orEmpty()
            var videoCodec = mpv.getPropertyString("video-codec").orEmpty()
            var videoDecoder = ""
            var dvProfile = ""
            var codecProfile = ""
            val filename = currentSourceUrl?.substringBefore('?')?.substringAfterLast('/').orEmpty()
            val gamma = mpv.getPropertyString("video-params/gamma").orEmpty()
            val primaries = mpv.getPropertyString("video-params/primaries").orEmpty()
            val colorLevels = mpv.getPropertyString("video-params/colorlevels").orEmpty()
            val pixelFormat = mpv.getPropertyString("video-out-params/pixelformat").orEmpty()
            val videoWidth = mpv.getPropertyInt("video-params/w") ?: 0
            val videoHeight = mpv.getPropertyInt("video-params/h") ?: 0
            val fps = mpv.getPropertyDouble("container-fps") ?: 0.0
            val hwdecCurrent = mpv.getPropertyString("hwdec-current").orEmpty()
            var hdrFormat = ""

            for (node in nodes) {
                if (node.nodeString("type") == "video" && node.nodeBoolean("selected") != false) {
                    videoCodec = node.nodeString("codec") ?: videoCodec
                    videoDecoder = node.nodeString("decoder-desc").orEmpty()
                    dvProfile = node.nodeString("dolby-vision-profile")
                        ?: node.nodeString("dv_profile")
                        ?: ""
                    codecProfile = node.nodeString("codec-profile").orEmpty()
                    val dvLower = dvProfile.lowercase()
                    val isDolbyVision = dvProfile.isNotBlank() &&
                        dvLower != "none" &&
                        dvLower != "unknown" &&
                        dvLower != "0" &&
                        dvLower != "false"
                    if (
                        isDolbyVision ||
                        videoCodec.contains("dovi", ignoreCase = true) ||
                        videoCodec.contains("dvhe", ignoreCase = true) ||
                        videoCodec.contains("dvh1", ignoreCase = true) ||
                        videoDecoder.contains("dovi", ignoreCase = true) ||
                        codecProfile.contains("dovi", ignoreCase = true)
                    ) {
                        hdrFormat = "dolby_vision"
                    }
                    break
                }
            }

            if (hdrFormat.isEmpty()) {
                hdrFormat = when {
                    gamma.equals("hlg", ignoreCase = true) -> "hlg"
                    gamma.equals("pq", ignoreCase = true) -> "hdr"
                    primaries.equals("bt.2020", ignoreCase = true) ||
                        primaries.equals("bt.2020nc", ignoreCase = true) -> "hdr"
                    gamma.equals("sdr", ignoreCase = true) -> "sdr"
                    else -> ""
                }
            }

            var audioCodec = mpv.getPropertyString("audio-codec").orEmpty()
            var audioDecoder = ""
            var audioChannels = ""
            var audioSampleRate = ""
            var audioLang = ""
            for (node in nodes) {
                if (node.nodeString("type") == "audio" && node.nodeBoolean("selected") == true) {
                    audioCodec = node.nodeString("codec") ?: audioCodec
                    audioDecoder = node.nodeString("decoder-desc").orEmpty()
                    val channelCount = node.nodeInt("demux-channel-count") ?: 0
                    audioChannels = if (channelCount > 0) channelCount.toString() else ""
                    val sampleRate = node.nodeInt("demux-samplerate") ?: 0
                    audioSampleRate = if (sampleRate > 0) sampleRate.toString() else ""
                    audioLang = node.nodeString("lang").orEmpty()
                    break
                }
            }

            val videoBitrate = mpv.getPropertyDouble("video-bitrate") ?: 0.0
            val audioBitrate = mpv.getPropertyDouble("audio-bitrate") ?: 0.0
            val videoBitrateKbps = if (videoBitrate.isFinite() && videoBitrate > 0) (videoBitrate / 1000.0).toInt() else 0
            val audioBitrateKbps = if (audioBitrate.isFinite() && audioBitrate > 0) (audioBitrate / 1000.0).toInt() else 0

            buildString {
                append('{')
                appendJsonString("engine", "libmpv")
                append(',')
                appendJsonString("filename", filename)
                append(',')
                appendJsonString("videoCodec", videoCodec)
                append(',')
                appendJsonString("videoDecoder", videoDecoder)
                append(',')
                appendJsonString("dvProfile", dvProfile)
                append(',')
                appendJsonString("codecProfile", codecProfile)
                append(',')
                appendJsonString("hdrFormat", hdrFormat)
                append(',')
                appendJsonString("gamma", gamma)
                append(',')
                appendJsonString("primaries", primaries)
                append(',')
                appendJsonString("colorLevels", colorLevels)
                append(',')
                appendJsonString("pixelFormat", pixelFormat)
                append(',')
                append("\"videoWidth\":").append(videoWidth).append(',')
                append("\"videoHeight\":").append(videoHeight).append(',')
                append("\"fps\":").append(if (fps.isFinite()) fps else 0.0).append(',')
                appendJsonString("hwdecCurrent", hwdecCurrent)
                append(',')
                appendJsonString("audioCodec", audioCodec)
                append(',')
                appendJsonString("audioDecoder", audioDecoder)
                append(',')
                appendJsonString("audioChannels", audioChannels)
                append(',')
                appendJsonString("audioSampleRate", audioSampleRate)
                append(',')
                appendJsonString("audioLang", audioLang)
                append(',')
                append("\"videoBitrateKbps\":").append(videoBitrateKbps).append(',')
                append("\"audioBitrateKbps\":").append(audioBitrateKbps)
                append('}')
            }
        } catch (error: Throwable) {
            InAppLogger.warn("MPV/Android", "Failed to build playback info: ${InAppLogger.throwableSummary(error)}")
            "{}"
        }
    }

    suspend fun playbackDiagnosticsForLogs(): String {
        if (released.get()) return "released"
        return withContext(mpvDispatcher) {
            if (released.get()) {
                "released"
            } else {
                runCatching {
                    buildString {
                        append("videoCodec=")
                        append(mpv.getPropertyString("video-codec") ?: "unknown")
                        append(" audioCodec=")
                        append(mpv.getPropertyString("audio-codec") ?: "unknown")
                        append(" hwdec=")
                        append(mpv.getPropertyString("hwdec-current") ?: "unknown")
                        append(" videoParams=")
                        append(mpv.getPropertyNode("video-params")?.toMpvNodeSummary() ?: "unknown")
                        append(" audioParams=")
                        append(mpv.getPropertyNode("audio-params")?.toMpvNodeSummary() ?: "unknown")
                    }
                }.getOrDefault("unavailable")
            }
        }
    }

    private var hdrOutputOffApplied = false

    /**
     * Off tone-maps HDR to SDR with BT.2390 and a measured peak, which keeps shadow detail; on restores
     * mpv's own defaults, so nothing changes for a player that never switched it off.
     */
    fun applyHdrOutput(enabled: Boolean) {
        if (enabled && !hdrOutputOffApplied) return
        executeMpv {
            hdrOutputOffApplied = !enabled
            val values = if (enabled) {
                listOf(
                    "target-colorspace-hint" to "auto",
                    "tone-mapping" to "auto",
                    "hdr-compute-peak" to "auto",
                    "target-prim" to "auto",
                    "target-trc" to "auto",
                )
            } else {
                listOf(
                    "target-colorspace-hint" to "no",
                    "tone-mapping" to "bt.2390",
                    "hdr-compute-peak" to "yes",
                    "target-prim" to "bt.709",
                    "target-trc" to "srgb",
                )
            }
            values.forEach { (name, value) ->
                runCatching { mpv.setPropertyString(name, value) }
                    .onFailure { InAppLogger.warn("Player/HDR", "libmpv rejected $name=$value: ${it.message}") }
            }
            val hint = runCatching { mpv.getPropertyString("target-colorspace-hint") }.getOrNull()
            if (enabled && hint != "auto" && hint != "yes") {
                runCatching { mpv.setPropertyString("target-colorspace-hint", "yes") }
            }
            InAppLogger.info(
                "Player/HDR",
                "libmpv hdr=${if (enabled) "on" else "off"} hint=$hint " +
                    "tone-mapping=${runCatching { mpv.getPropertyString("tone-mapping") }.getOrNull()} " +
                    "target-prim=${runCatching { mpv.getPropertyString("target-prim") }.getOrNull()} " +
                    "target-trc=${runCatching { mpv.getPropertyString("target-trc") }.getOrNull()}",
            )
        }
    }

    fun hdrDiagnostics(): String = buildString {
        fun prop(name: String) = runCatching { mpv.getPropertyString(name) }.getOrNull().orEmpty().ifBlank { "unknown" }
        append("engine=libmpv hdrFormat=").append(buildLibmpvMediaInfoHdr())
        append(" gamma=").append(prop("video-params/gamma"))
        append(" primaries=").append(prop("video-params/primaries"))
        append(" sig-peak=").append(prop("video-params/sig-peak"))
        append(" maxCLL=").append(prop("video-params/max-cll"))
        append(" maxFALL=").append(prop("video-params/max-fall"))
        append(" hdrOutput=").append(if (hdrOutputOffApplied) "tone-mapped-sdr" else "native")
    }

    private fun buildLibmpvMediaInfoHdr(): String =
        runCatching { mpvMediaInfo(mpv::getPropertyString).hdr.joinToString("+") }.getOrNull().orEmpty().ifBlank { "unknown" }

    fun applyNightMode(level: NightMode) {
        val enabled = level != NightMode.OFF
        executeMpv {
            runCatching { mpv.command("af", "remove", PlayerNightMode.MPV_FILTER_LABEL) }
            if (enabled) {
                mpv.command("af", "add", PlayerNightMode.mpvFilter(level))
            }
            val chain = runCatching { mpv.getPropertyString("af") }.getOrNull()
            InAppLogger.info("Player/NightMode", "libmpv night mode ${level.settingValue} af=$chain")
            if (enabled && chain?.contains(PlayerNightMode.MPV_FILTER_LABEL) != true) {
                InAppLogger.warn("Player/NightMode", "libmpv did not keep the night mode filter; acompressor may be missing from its FFmpeg build")
            }
        }
    }

    fun applyResizeMode(resizeMode: PlayerResizeMode) {
        executeMpv {
            appliedResizeMode = resizeMode
            when (resizeMode) {
                PlayerResizeMode.Fit -> {
                    mpv.setPropertyString("keepaspect", "yes")
                    mpv.setPropertyDouble("panscan", 0.0)
                    mpv.setPropertyString("video-aspect-override", "no")
                }
                PlayerResizeMode.Fill -> {
                    mpv.setPropertyString("keepaspect", "no")
                    mpv.setPropertyDouble("panscan", 0.0)
                    mpv.setPropertyString("video-aspect-override", "no")
                }
                PlayerResizeMode.Zoom -> {
                    mpv.setPropertyString("keepaspect", "yes")
                    mpv.setPropertyDouble("panscan", 1.0)
                    mpv.setPropertyString("video-aspect-override", "no")
                }
            }
            applyAssForceMarginsLocked()
        }
    }

    fun seekByMs(offsetMs: Long) {
        beginLocalSeekTiming((latestSnapshot.positionMs + offsetMs).coerceAtLeast(0L))
        executeMpv {
            mpv.command("seek", (offsetMs / 1000.0).toString(), "relative")
        }
    }

    fun controller(
        context: Context,
        nowPlayingController: AndroidPlayerNowPlayingController?,
        onRetry: () -> Unit = {},
    ): PlayerEngineController =
        object : PlayerEngineController {
            override val playbackEngine = AndroidPlaybackEngine.Libmpv

            override fun networkSpeedBytesPerSecond(): Long? = cacheSpeedBytesPerSecond

            private var lastAppliedMpvVolume: Double? = null
            private var audioAmplificationLinearGain = 1.0
            private var lastLoggedAudioTracks: String? = null
            private var lastLoggedSubtitleTracks: String? = null

            // The player volume and the amplification slider both end up in mpv's single "volume"
            // property (a cubic curve), so they are combined here instead of overwriting each other.
            private fun applyMpvVolume() {
                val combinedGain = playerBoostLinearGain(libmpvVolumeLevel).toDouble() * audioAmplificationLinearGain
                val mpvVolume = (100.0 * combinedGain.pow(1.0 / 3.0))
                    .coerceIn(0.0, LIBMPV_MAX_VOLUME_PERCENT.toDouble())
                if (mpvVolume == lastAppliedMpvVolume) return
                lastAppliedMpvVolume = mpvVolume
                executeMpv { mpv.setPropertyDouble("volume", mpvVolume) }
            }

            override fun play() {
                InAppLogger.debug("MPV/Android", "control play positionMs=${latestSnapshot.positionMs}")
                setPaused(false)
            }

            override fun pause() {
                InAppLogger.debug("MPV/Android", "control pause positionMs=${latestSnapshot.positionMs}")
                setPaused(true)
            }

            override fun releaseForExit() {
                InAppLogger.info("MPV/Android", "releaseForExit pause positionMs=${latestSnapshot.positionMs}")
                setPaused(true)
            }

            override fun seekTo(positionMs: Long) {
                val targetMs = positionMs.coerceAtLeast(0L)
                InAppLogger.info("MPV/Android", "control seekTo targetMs=$targetMs")
                this@NuvioLibmpvView.seekToMs(targetMs)
            }

            override fun seekBy(offsetMs: Long) {
                InAppLogger.info("MPV/Android", "control seekBy offsetMs=$offsetMs")
                this@NuvioLibmpvView.seekByMs(offsetMs)
            }

            override suspend fun getChapters(): List<PlayerChapter> = this@NuvioLibmpvView.readChapters()

            override fun retry() {
                InAppLogger.info("MPV/Android", "control retry url=${InAppLogger.redactUrl(currentSourceUrl)}")
                onRetry()
                executeMpv {
                    val sourceUrl = currentSourceUrl
                    if (sourceUrl != null) {
                        val resolved = PlayerPlaybackNetworking.resolvePlaybackHeadersForUrl(
                            sourceUrl,
                            originalRequestHeaders,
                        )
                        currentRequestHeaders = resolved
                        startedWithCachedFallbackUa = resolved != originalRequestHeaders
                        fallbackUserAgentRetried = false
                    }
                    loadCurrentSourceNow(playWhenReady = true)
                }
            }

            override suspend fun getMediaInfo(): PlayerMediaInfo = mediaInfo()

            override suspend fun forkMediaInfoRaw(): com.nuvio.app.features.fork.ForkMediaRaw? = // fork:player:media-info
                if (released.get()) null else withContext(mpvDispatcher) {
                    runCatching { com.nuvio.app.features.fork.forkMpvMediaRaw(mpv::getPropertyString) }.getOrNull()
                }

            override val supportsHdrToggle: Boolean = true

            override fun setHdrEnabled(enabled: Boolean) {
                applyHdrOutput(enabled)
            }

            override fun hdrDiagnostics(): String? = this@NuvioLibmpvView.hdrDiagnostics()

            override fun setPlaybackSpeed(speed: Float) {
                val target = speed.coerceIn(0.25f, 4f)
                InAppLogger.info("MPV/Android", "control speed=$target")
                executeMpv { mpv.setPropertyDouble("speed", target.toDouble()) }
            }

            override fun setVideoZoom(scale: Float) {
                val clampedScale = scale.coerceIn(0.25f, 4f)
                val zoom = kotlin.math.ln(clampedScale.toDouble()) / kotlin.math.ln(2.0)
                executeMpv {
                    appliedVideoZoomScale = clampedScale
                    mpv.setPropertyDouble("video-zoom", zoom)
                    applyAssForceMarginsLocked()
                }
            }

            override fun updateNowPlayingMetadata(info: PlayerNowPlayingInfo) {
                nowPlayingController?.updateMetadata(info)
            }

            override fun clearNowPlayingInfo() {
                nowPlayingController?.clear()
            }

            override fun setMuted(muted: Boolean) {
                InAppLogger.debug("MPV/Android", "control muted=$muted")
                executeMpv { mpv.setPropertyBoolean("mute", muted) }
            }

            override fun currentPlayerVolume(): PlayerAudioLevel = PlayerAudioLevel(
                fraction = libmpvVolumeLevel,
                isMuted = libmpvVolumeLevel <= 0.001f,
            )

            override fun setPlayerVolume(level: Float): PlayerAudioLevel {
                val target = level.coerceIn(0f, 2f)
                libmpvVolumeLevel = target
                applyMpvVolume()
                return PlayerAudioLevel(
                    fraction = target,
                    isMuted = target <= 0.001f,
                )
            }

            override fun getAudioTracks(): List<AudioTrack> {
                val tracks = latestAudioTracks.mapIndexed { index, track ->
                    AudioTrack(
                        index = index,
                        id = track.id.toString(),
                        label = track.label,
                        language = track.language,
                        isSelected = track.isSelected,
                    )
                }
                val tracksLog =
                    "getAudioTracks count=${tracks.size} selected=${tracks.firstOrNull { it.isSelected }?.index ?: -1}"
                if (tracksLog != lastLoggedAudioTracks) {
                    lastLoggedAudioTracks = tracksLog
                    InAppLogger.debug("MPV/Android", tracksLog)
                }
                return tracks
            }

            override fun getSubtitleTracks(): List<SubtitleTrack> {
                val tracks = latestSubtitleTracks.mapIndexed { index, track ->
                    SubtitleTrack(
                        index = index,
                        id = track.id.toString(),
                        label = track.label,
                        language = track.language,
                        isSelected = track.isSelected,
                        isForced = track.isForced,
                        formatBadge = track.formatBadge,
                    )
                }
                val tracksLog =
                    "getSubtitleTracks count=${tracks.size} selected=${tracks.firstOrNull { it.isSelected }?.index ?: -1}"
                if (tracksLog != lastLoggedSubtitleTracks) {
                    lastLoggedSubtitleTracks = tracksLog
                    InAppLogger.debug("MPV/Android", tracksLog)
                }
                return tracks
            }

            override fun selectAudioTrack(index: Int) {
                InAppLogger.info("MPV/Android", "select audio track index=$index")
                if (index < 0) {
                    executeMpv { mpv.setPropertyString("aid", "no") }
                } else {
                    latestAudioTracks.getOrNull(index)?.let { track ->
                        InAppLogger.debug("MPV/Android", "select audio track mpvId=${track.id} label=${track.label}")
                        executeMpv { mpv.setPropertyInt("aid", track.id) }
                    }
                }
            }

            override fun applyAudioLanguagePreferences(languages: List<String>) {
                executeMpv {
                    mpv.setPropertyString("alang", languages.joinToString(","))
                    mpv.getPropertyString("aid")?.takeIf { it.toIntOrNull() != null }?.let { currentId ->
                        mpv.setPropertyString("aid", currentId)
                    }
                    mpv.setPropertyString("aid", "auto")
                }
            }

            override fun selectSubtitleTrack(index: Int) {
                InAppLogger.info("MPV/Android", "select subtitle track index=$index")
                subtitleRequestId.incrementAndGet()
                if (index < 0) {
                    executeMpv { mpv.setPropertyString("sid", "no") }
                } else {
                    latestSubtitleTracks.getOrNull(index)?.let { track ->
                        InAppLogger.debug("MPV/Android", "select subtitle track mpvId=${track.id} label=${track.label}")
                        executeMpv { mpv.setPropertyInt("sid", track.id) }
                    }
                }
            }

            override fun setSubtitleUri(url: String) {
                InAppLogger.info("MPV/Android", "set external subtitle url=${InAppLogger.redactUrl(url)}")
                val subtitle = currentExternalSubtitles.firstOrNull { it.url == url }
                val requestId = subtitleRequestId.incrementAndGet()
                if (subtitle != null && MpvSubtitleDownloader.needsLocalCopy(subtitle.url, subtitle.headers)) {
                    subtitleFetchScope.launch {
                        val source = prefetchSubtitle(subtitle) ?: url
                        if (requestId == subtitleRequestId.get() && !released.get()) {
                            executeMpv { mpv.command("sub-add", source, "select") }
                        }
                    }
                } else {
                    executeMpv { mpv.command("sub-add", url, "select") }
                }
            }

            override fun clearExternalSubtitle() {
                InAppLogger.info("MPV/Android", "clear external subtitle")
                subtitleRequestId.incrementAndGet()
                executeMpv { mpv.setPropertyString("sid", "no") }
            }

            override fun clearExternalSubtitleAndSelect(trackIndex: Int) {
                InAppLogger.info("MPV/Android", "clear external subtitle and select builtInIndex=$trackIndex")
                selectSubtitleTrack(trackIndex)
            }

            override fun applySubtitlePreferences(
                preferredLanguage: String,
                secondaryPreferredLanguage: String?,
                useForcedSubtitles: Boolean,
                autoSelectionApplied: Boolean,
                hasActiveSubtitle: Boolean,
                useCustomSubtitles: Boolean,
            ) {
                if ((hasActiveSubtitle || useCustomSubtitles) && autoSelectionApplied) {
                    return
                }
                val languages = listOfNotNull(
                    preferredLanguage.takeIf { language ->
                        language.isNotBlank() &&
                            !language.equals(SubtitleLanguageOption.NONE, ignoreCase = true) &&
                            !language.equals(SubtitleLanguageOption.FORCED, ignoreCase = true)
                    },
                    secondaryPreferredLanguage?.takeIf { language ->
                        language.isNotBlank() &&
                            !language.equals(SubtitleLanguageOption.NONE, ignoreCase = true) &&
                            !language.equals(SubtitleLanguageOption.FORCED, ignoreCase = true)
                    },
                )
                executeMpv {
                    if (languages.isEmpty()) {
                        mpv.setPropertyString("sid", "no")
                    } else {
                        mpv.setPropertyString("slang", languages.joinToString(","))
                    }
                }
            }

            override fun applySubtitleStyle(style: SubtitleStyleState) {
                InAppLogger.debug(
                    "MPV/Android",
                    "apply subtitle style font=${style.fontSizeSp} bold=${style.bold} outline=${style.outlineEnabled}:${style.outlineWidth} bottom=${style.bottomOffset}",
                )
                executeMpv {
                    appliedSubtitleStyle = style
                    mpv.setPropertyString("sub-color", style.textColor.toMpvColor())
                    mpv.setPropertyString("sub-back-color", style.backgroundColor.toMpvColor())
                    val nativeOutlineColor = style.outlineColor.copy(
                        alpha = style.outlineColor.alpha * style.textColor.alpha *
                            subtitleOutlineBlurOpacity(style.mpvNativeOutlineBlurLevel),
                    )
                    mpv.setPropertyString("sub-outline-color", nativeOutlineColor.toMpvColor())
                    mpv.setPropertyString("sub-border-color", nativeOutlineColor.toMpvColor())
                    mpv.setPropertyString("sub-border-style", style.toMpvSubtitleBorderStyle())
                    mpv.setPropertyString("sub-bold", if (style.bold) "yes" else "no")
                    mpv.setPropertyInt("sub-font-size", style.toMpvSubtitleFontSize())
                    mpv.setPropertyInt("sub-outline-size", style.toMpvSubtitleOutlineSize())
                    mpv.setPropertyInt("sub-border-size", style.toMpvSubtitleOutlineSize())
                    // Boost low blur levels so they soften the border instead of only thickening it.
                    mpv.setPropertyString("sub-blur", style.mpvNativeOutlineBlurAmount.toString())
                    mpv.setPropertyBoolean("sub-filter-sdh", style.stripSdh)
                    mpv.setPropertyBoolean("sub-filter-sdh-harder", style.stripSdh)
                    updateStyledSubtitle()
                }
            }

            override fun setSubtitleDelayMs(delayMs: Int) {
                val targetMs = delayMs.coerceIn(SUBTITLE_DELAY_MIN_MS, SUBTITLE_DELAY_MAX_MS)
                InAppLogger.info("MPV/Android", "set subtitle delay ms=$targetMs")
                executeMpv {
                    mpv.setPropertyDouble("sub-delay", targetMs / 1000.0)
                }
            }

            override val supportsAssStyleCustomization = true

            override val rendersAssNatively = true

            override val supportsAudioDelay = true

            override fun setAudioDelayMs(delayMs: Int) {
                executeMpv {
                    mpv.setPropertyDouble(
                        "audio-delay",
                        delayMs.coerceIn(AUDIO_DELAY_MIN_MS, AUDIO_DELAY_MAX_MS) / 1000.0,
                    )
                }
            }

            override val supportsAudioAmplification = true

            override fun setAudioAmplificationDb(db: Int) {
                audioAmplificationLinearGain = audioAmplificationGain(db)
                applyMpvVolume()
            }
        }

    /**
     * Loads the local subtitle file at [path] in place of the external track loaded from
     * [replacedUrl], under that track's label and language. Earlier AutoSync copies are dropped too.
     */
    fun replaceExternalSubtitle(replacedUrl: String, path: String) {
        executeMpv {
            fun externalSubtitleTracks() = mpv.getPropertyNode("track-list")?.asArray()?.toList().orEmpty()
                .filter { node -> node.nodeString("type") == "sub" && node.nodeBoolean("external") == true }

            val replacedSource = replacedUrl.toMpvSource(openFd = false)
            val earlierCopyPrefix = "${path.substringBeforeLast('/')}/$LIBMPV_AUTOSYNC_FILE_PREFIX"
            val replaced = externalSubtitleTracks()
                .lastOrNull { node -> node.nodeString("external-filename") == replacedSource }
            val title = replaced?.let { node ->
                node.nodeString("title") ?: node.nodeString("external-filename")?.substringAfterLast('/')
            }
            val language = replaced?.nodeString("lang")
            when {
                title != null && language != null -> mpv.command("sub-add", path, "cached", title, language)
                title != null -> mpv.command("sub-add", path, "cached", title)
                else -> mpv.command("sub-add", path, "cached")
            }
            externalSubtitleTracks()
                .filter { node ->
                    val filename = node.nodeString("external-filename") ?: return@filter false
                    filename != path &&
                        (filename == replacedSource || filename.startsWith(earlierCopyPrefix))
                }
                .mapNotNull { node -> node.nodeInt("id") }
                .forEach { id -> mpv.command("sub-remove", id.toString()) }
        }
    }

    override fun currentPlaybackSnapshot(): PlayerPlaybackSnapshot = latestSnapshot

    override fun selectedAudioLanguage(): String? =
        latestAudioTracks.firstOrNull { it.isSelected }?.language

    fun setSubtitleDelayMs(delayMs: Int) {
        executeMpv {
            mpv.setPropertyDouble(
                "sub-delay",
                delayMs.coerceIn(SUBTITLE_DELAY_MIN_MS, SUBTITLE_DELAY_MAX_MS) / 1000.0,
            )
        }
    }

    /**
     * Adds [path] (a retimed copy of a subtitle) as a new external track and selects it, then
     * removes [replaceTrackId], an earlier copy, so repeated retiming doesn't pile up tracks.
     * Returns the new track's id, or null when it could not be added.
     */
    override suspend fun replaceAudioSyncSubtitle(
        replacedUrl: String?,
        path: String,
        title: String?,
        language: String?,
        replaceTrackId: Int?,
    ): Int? {
        if (released.get() || path.isBlank()) return null
        return withContext(mpvDispatcher) {
            if (released.get()) return@withContext null
            runCatching {
                fun externalSubtitleTracks() = mpv.getPropertyNode("track-list")?.asArray()?.toList().orEmpty()
                    .filter { node -> node.nodeString("type") == "sub" && node.nodeBoolean("external") == true }

                val wasPaused = mpv.getPropertyBoolean("pause") ?: false
                val replacedSource = replacedUrl?.toMpvSource(openFd = false)
                val replaced = replacedSource?.let { source ->
                    externalSubtitleTracks()
                        .lastOrNull { node -> node.nodeString("external-filename") == source }
                }
                val safeTitle = title?.takeIf { it.isNotBlank() }
                    ?: replaced?.let { node ->
                        node.nodeString("title") ?: node.nodeString("external-filename")?.substringAfterLast('/')
                    }
                val safeLanguage = language?.takeIf { it.isNotBlank() } ?: replaced?.nodeString("lang")
                when {
                    safeTitle != null && safeLanguage != null ->
                        mpv.command("sub-add", path, "select", safeTitle, safeLanguage)
                    safeTitle != null -> mpv.command("sub-add", path, "select", safeTitle)
                    else -> mpv.command("sub-add", path, "select")
                }
                mpv.setPropertyBoolean("sub-visibility", !styledSubtitleVisible)
                val added = mpv.getPropertyString("sid")?.toIntOrNull()
                if (replaceTrackId != null && replaceTrackId != added) {
                    runCatching { mpv.command("sub-remove", replaceTrackId.toString()) }
                }
                // Drop the original URL track so libmpv's track-list doesn't show a duplicate entry.
                if (replacedSource != null) {
                    externalSubtitleTracks()
                        .filter { node ->
                            val id = node.nodeInt("id") ?: return@filter false
                            val filename = node.nodeString("external-filename") ?: return@filter false
                            id != added && filename == replacedSource
                        }
                        .mapNotNull { node -> node.nodeInt("id") }
                        .forEach { id -> runCatching { mpv.command("sub-remove", id.toString()) } }
                }
                if (!wasPaused) mpv.setPropertyBoolean("pause", false)
                latestAudioTracks = extractLibmpvTracks(context, type = "audio")
                latestSubtitleTracks = extractLibmpvTracks(context, type = "sub")
                updateStyledSubtitle()
                added
            }.getOrElse {
                Log.w(TAG, "Failed to replace audio-synced external subtitle: ${it.message}")
                null
            }
        }
    }

    override suspend fun restoreOriginalAudioSyncSubtitle(
        trackId: Int,
        originalUrl: String?,
        title: String?,
        language: String?,
    ) {
        if (released.get()) return
        withContext(mpvDispatcher) {
            if (released.get()) return@withContext
            runCatching {
                if (originalUrl != null && mpv.getPropertyString("sid")?.toIntOrNull() == trackId) {
                    val safeTitle = title?.takeIf { it.isNotBlank() }
                    val safeLanguage = language?.takeIf { it.isNotBlank() }
                    val source = originalUrl.toMpvSource()
                    commandOwningFd(source) {
                        when {
                            safeTitle != null && safeLanguage != null ->
                                mpv.command("sub-add", source, "select", safeTitle, safeLanguage)
                            safeTitle != null -> mpv.command("sub-add", source, "select", safeTitle)
                            else -> mpv.command("sub-add", source, "select")
                        }
                    }
                    mpv.setPropertyBoolean("sub-visibility", !styledSubtitleVisible)
                }
                mpv.command("sub-remove", trackId.toString())
                latestAudioTracks = extractLibmpvTracks(context, type = "audio")
                latestSubtitleTracks = extractLibmpvTracks(context, type = "sub")
                updateStyledSubtitle()
            }.onFailure {
                Log.w(TAG, "Failed to restore original external subtitle: ${it.message}")
            }
        }
    }

    fun refreshTracks(context: Context) {
        executeMpv {
            latestAudioTracks = extractLibmpvTracks(context, type = "audio")
            latestSubtitleTracks = extractLibmpvTracks(context, type = "sub")
        }
    }

    private fun setPausedNow(paused: Boolean) {
        runCatching { mpv.setPropertyBoolean("pause", paused) }
    }

    private fun applyRequestHeadersNow(headers: Map<String, String>) {
        val (userAgent, otherHeaders) = extractMpvUserAgentAndHeaders(headers)
        InAppLogger.debug("MPV/Android", "Applying User-Agent header")
        mpv.setPropertyString("user-agent", userAgent)
        val serialized = otherHeaders.entries
            .sortedWith(compareBy({ it.key.lowercase(Locale.ROOT) }, { it.value }))
            .joinToString(",") { (key, value) ->
                "$key: $value"
                    .replace("\\", "\\\\")
                    .replace(",", "\\,")
            }
        if (headers.isNotEmpty()) {
            InAppLogger.debug(
                "MPV/Android",
                "Applying request header keys=${InAppLogger.headerKeys(headers)}",
            )
        }
        mpv.setPropertyString("http-header-fields", serialized)
    }

    private fun extractLibmpvTracks(context: Context, type: String): List<LibmpvTrack> {
        val nodes = mpv.getPropertyNode("track-list")?.asArray()?.toList().orEmpty()
        return nodes
            .filter { node -> node.nodeString("type") == type }
            .mapIndexedNotNull { index, node ->
                val id = node.nodeInt("id") ?: return@mapIndexedNotNull null
                val codec = node.nodeString("codec")
                val isSubtitle = type == "sub"
                val rawLabel = node.nodeString("title")
                    ?: node.nodeString("external-filename")?.substringAfterLast('/')
                    ?: codec.takeUnless { isSubtitle }
                val language = node.nodeString("lang") ?: normalizeLanguageCode(rawLabel)
                val languageLabel = language.takeIf { isSubtitle }?.let(::languageLabelResForCode)
                val label = rawLabel?.takeIf { it.isNotBlank() }
                    ?: languageLabel?.let { runBlocking { getString(it) } }
                    ?: runBlocking { getString(Res.string.compose_player_track_number, index + 1) }
                LibmpvTrack(
                    id = id,
                    label = label,
                    language = language,
                    isSelected = node.nodeBoolean("selected") ?: false,
                    isForced = inferForcedSubtitleTrack(
                        label = label,
                        language = language,
                        trackId = id.toString(),
                        hasForcedSelectionFlag = node.nodeBoolean("forced") ?: false,
                    ),
                    formatBadge = if (isSubtitle) subtitleFormatBadgeForCodec(codec) else null,
                )
            }
    }
}

private data class LibmpvTrack(
    val id: Int,
    val label: String,
    val language: String?,
    val isSelected: Boolean,
    val isForced: Boolean,
    val formatBadge: SubtitleFormatBadge?,
)


private fun ExoPlayer.logSelectedPlaybackDetails(context: String) {
    val selectedVideo = selectedFormatFor(C.TRACK_TYPE_VIDEO)
    val selectedAudio = selectedFormatFor(C.TRACK_TYPE_AUDIO)
    val selectedText = selectedFormatFor(C.TRACK_TYPE_TEXT)

    InAppLogger.info(
        "ExoPlayer/Android",
        "selectedTracks context=$context " +
            "video=${selectedVideo?.toTrackLogSummary(C.TRACK_TYPE_VIDEO) ?: "none"} " +
            "audio=${selectedAudio?.toTrackLogSummary(C.TRACK_TYPE_AUDIO) ?: "none"} " +
            "subtitle=${selectedText?.toTrackLogSummary(C.TRACK_TYPE_TEXT) ?: "none"}",
    )
}

private fun ExoPlayer.selectedFormatFor(trackType: Int): Format? =
    currentTracks.groups.firstOrNull { group ->
        group.type == trackType && group.isSelected && group.mediaTrackGroup.length > 0
    }?.mediaTrackGroup?.getFormat(0)

private fun Format.toTrackLogSummary(trackType: Int): String =
    buildString {
        append("mime=")
        append(sampleMimeType ?: "unknown")
        append(" codec=")
        append(codecs ?: "unknown")
        if (!id.isNullOrBlank()) append(" id=$id")
        if (!label.isNullOrBlank()) append(" label=$label")
        if (!language.isNullOrBlank()) append(" lang=$language")
        when (trackType) {
            C.TRACK_TYPE_VIDEO -> {
                append(" resolution=")
                append(if (width > 0 && height > 0) "${width}x$height" else "unknown")
                if (frameRate > 0f) append(" fps=${frameRate.formatOneDecimal()}")
                if (bitrate > 0) append(" bitrate=${bitrate.toLong().formatBitrate()}")
                append(" dynamicRange=${dynamicRangeSummary()}")
            }
            C.TRACK_TYPE_AUDIO -> {
                if (channelCount > 0) append(" channels=$channelCount")
                if (sampleRate > 0) append(" sampleRate=${sampleRate}Hz")
                if (bitrate > 0) append(" bitrate=${bitrate.toLong().formatBitrate()}")
            }
        }
    }

private fun Format.dynamicRangeSummary(): String {
    val codecString = codecs.orEmpty().lowercase()
    if (sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION || codecString.contains("dvhe") || codecString.contains("dvh1")) {
        return "DolbyVision"
    }
    val info = colorInfo ?: return "unknown"
    return when (info.colorTransfer) {
        C.COLOR_TRANSFER_ST2084 -> {
            if (codecString.contains("hdr10+")) "HDR10+" else "HDR10/PQ"
        }
        C.COLOR_TRANSFER_HLG -> "HLG"
        C.COLOR_TRANSFER_SDR -> "SDR"
        else -> "transfer=${info.colorTransfer} space=${info.colorSpace} range=${info.colorRange}"
    }
}

private fun VideoSize.toLogSummary(): String =
    buildString {
        append(width)
        append('x')
        append(height)
        if (unappliedRotationDegrees != 0) append(" rotation=$unappliedRotationDegrees")
        if (pixelWidthHeightRatio != 1f) append(" pixelRatio=${pixelWidthHeightRatio.formatOneDecimal()}")
    }

private fun Int.decoderPriorityName(): String =
    when (this) {
        DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF -> "OFF"
        DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON -> "ON"
        DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER -> "PREFER"
        else -> toString()
    }

private fun String.decoderAccelerationHint(): String {
    val value = lowercase()
    return when {
        value.contains("omx.google") || value.contains("c2.android") || value.contains("ffmpeg") || value.contains("software") -> "software"
        value.contains("omx.") || value.contains("c2.") || value.contains("mediacodec") -> "hardware"
        else -> "unknown"
    }
}

private fun Long.formatBitrate(): String =
    when {
        this <= 0L -> "unknown"
        this >= 1_000_000L -> "${(this / 1_000_000.0).formatOneDecimal()}Mbps"
        this >= 1_000L -> "${(this / 1_000.0).formatOneDecimal()}Kbps"
        else -> "${this}bps"
    }

private fun Long.formatBytes(): String =
    when {
        this >= 1024L * 1024L -> "${(this / (1024.0 * 1024.0)).formatOneDecimal()}MiB"
        this >= 1024L -> "${(this / 1024.0).formatOneDecimal()}KiB"
        else -> "${this}B"
    }

private fun Float.formatOneDecimal(): String =
    ((this * 10f).toInt() / 10f).toString()

private fun Double.formatOneDecimal(): String =
    ((this * 10.0).toInt() / 10.0).toString()

private fun MPVNode.toMpvNodeSummary(): String =
    runCatching { toString() }
        .getOrElse { "<unavailable>" }
        .let { if (it.length <= 240) it else it.take(240) + "…" }

/**
 * Splits `User-Agent` out of [headers] so libmpv receives it via its dedicated `user-agent`
 * property (defaulting to [PlayerPlaybackNetworking.DEFAULT_USER_AGENT]) and never duplicates it
 * inside `http-header-fields`.
 */
internal fun extractMpvUserAgentAndHeaders(
    headers: Map<String, String>,
): Pair<String, Map<String, String>> {
    var userAgent: String? = null
    val otherHeaders = LinkedHashMap<String, String>(headers.size)
    headers.forEach { (rawKey, rawValue) ->
        val key = rawKey.trim()
        val value = rawValue.trim()
        if (key.isEmpty() || value.isEmpty()) return@forEach
        if (key.equals("User-Agent", ignoreCase = true)) {
            userAgent = value
        } else {
            otherHeaders[key] = value
        }
    }
    return (userAgent ?: PlayerPlaybackNetworking.DEFAULT_USER_AGENT) to otherHeaders
}

private const val LIBMPV_MAX_VOLUME_PERCENT = 400
private const val GROWING_FILE_NETWORK_TIMEOUT_SECONDS = 600

private const val LIBMPV_BACK_BYTES = 64 * 1024 * 1024

private fun libmpvCacheBytes(): Int =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
        playbackBufferBudget(
            totalRamBytes = PlaybackMemoryInfo.deviceMemoryMb() * 1024L * 1024L,
            heapMaxBytes = Runtime.getRuntime().maxMemory(),
            platform = PlaybackBufferPlatform.Android,
        ).offHeapBytes.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    } else {
        32 * 1024 * 1024
    }

private fun Int.logIfMpvError(option: String) {
    if (this < 0) {
        Log.w(TAG, "libmpv option failed: $option status=$this")
        InAppLogger.warn("MPV/Android", "libmpv option failed: $option status=$this")
    }
}

private val MPV_LOG_URL_REGEX = Regex("https?://\\S+")

private fun redactMpvLogText(text: String): String =
    text.replace(MPV_LOG_URL_REGEX) { match -> InAppLogger.redactUrl(match.value) }

private fun Double?.toMillis(): Long =
    this?.takeIf { it.isFinite() && it > 0.0 }?.let { (it * 1000.0).toLong() } ?: 0L

private fun MPVNode.nodeString(key: String): String? =
    runCatching { this[key]?.asString() }.getOrNull()?.takeIf { it.isNotBlank() }

private fun MPVNode.nodeInt(key: String): Int? =
    runCatching { this[key]?.asInt()?.toInt() }.getOrNull()

private fun MPVNode.nodeBoolean(key: String): Boolean? =
    runCatching { this[key]?.asBoolean() }.getOrNull()

private fun androidx.compose.ui.graphics.Color.toMpvColor(): String {
    val argb = toArgb()
    val alpha = (argb ushr 24) and 0xff
    val red = (argb shr 16) and 0xff
    val green = (argb shr 8) and 0xff
    val blue = argb and 0xff
    return "#%02X%02X%02X%02X".format(alpha, red, green, blue)
}

private fun androidx.compose.ui.graphics.Color.alphaByte(): Int =
    (toArgb() ushr 24) and 0xff

private fun SubtitleStyleState.toMpvSubtitleOutlineSize(): Int =
    if (!outlineEnabled) 0 else (outlineWidth * MPV_SUBTITLE_OUTLINE_SIZE_SCALE).toInt().coerceAtLeast(1)

private fun SubtitleStyleState.toMpvSubtitleBorderStyle(): String =
    if (outlineEnabled) {
        "outline-and-shadow"
    } else if (backgroundColor.alphaByte() > 0) {
        "opaque-box"
    } else {
        "outline-and-shadow"
    }

private const val MPV_SUBTITLE_OUTLINE_SIZE_SCALE = 1.5

private class ExoMediaInfoCache {
    private var tracks: androidx.media3.common.Tracks? = null
    private var mediaItem: MediaItem? = null
    private var videoFormat: androidx.media3.common.Format? = null
    private var audioFormat: androidx.media3.common.Format? = null
    private var videoDecoder: String? = null
    private var audioDecoder: String? = null
    private var json: String? = null

    fun get(player: ExoPlayer, videoDecoder: String?, audioDecoder: String?): String {
        val currentTracks = player.currentTracks
        val currentMediaItem = player.currentMediaItem
        val currentVideoFormat = player.videoFormat
        val currentAudioFormat = player.audioFormat
        val cached = json
        if (
            cached != null &&
            currentTracks === tracks &&
            currentMediaItem === mediaItem &&
            currentVideoFormat === videoFormat &&
            currentAudioFormat === audioFormat &&
            videoDecoder == this.videoDecoder &&
            audioDecoder == this.audioDecoder
        ) {
            return cached
        }
        val built = player.buildExoPlayerMediaInfoJson(videoDecoder, audioDecoder)
        tracks = currentTracks
        mediaItem = currentMediaItem
        videoFormat = currentVideoFormat
        audioFormat = currentAudioFormat
        this.videoDecoder = videoDecoder
        this.audioDecoder = audioDecoder
        json = built
        return built
    }
}

private data class AnimeToggles(
    val androidAnimeUpscaleEnabled: Boolean,
    val androidAnimeLineSharpenEnabled: Boolean,
    val videoEnhanceMode: VideoEnhanceMode,
)

/** The shader work these settings ask for; ExoPlayer cannot run Video enhance, so it passes [enhance] false. */
private fun AnimeToggles.shaderLoad(animeContent: Boolean, enhance: Boolean) = ShaderLoad(
    animeUpscale = animeContent && androidAnimeUpscaleEnabled,
    animeLineSharpen = animeContent && androidAnimeLineSharpenEnabled,
    enhanceMode = if (enhance) videoEnhanceMode else VideoEnhanceMode.Off,
)

private fun PlayerSettingsUiState.animeToggles() = AnimeToggles(
    androidAnimeUpscaleEnabled = androidAnimeUpscaleEnabled,
    androidAnimeLineSharpenEnabled = androidAnimeLineSharpenEnabled,
    videoEnhanceMode = videoEnhanceMode,
)

@Composable
private fun rememberAnimeToggles(): androidx.compose.runtime.State<AnimeToggles> {
    val toggles = remember {
        PlayerSettingsRepository.uiState
            .map { it.animeToggles() }
            .distinctUntilChanged()
    }
    return toggles.collectAsState(initial = PlayerSettingsRepository.uiState.value.animeToggles())
}

private const val ANIME_EFFECTS_REBUILD_DEBOUNCE_MS = 700L

private class ExoVideoEffectsHolder {
    @Volatile
    var pipelineConfigured = false
        private set
    @Volatile
    var animeBuilt = false
        private set
    @Volatile
    private var upscaleEnabled = false
    @Volatile
    private var lineSharpenEnabled = false

    fun update(
        pipelineConfigured: Boolean,
        animeBuilt: Boolean,
        upscaleEnabled: Boolean,
        lineSharpenEnabled: Boolean,
    ) {
        this.pipelineConfigured = pipelineConfigured
        this.animeBuilt = animeBuilt
        this.upscaleEnabled = upscaleEnabled
        this.lineSharpenEnabled = lineSharpenEnabled
    }

    fun matches(upscaleEnabled: Boolean, lineSharpenEnabled: Boolean): Boolean =
        this.upscaleEnabled == upscaleEnabled && this.lineSharpenEnabled == lineSharpenEnabled

    fun libassRenderMode(configuredMode: String): String =
        if (animeBuilt) "VIDEO_EFFECT" else configuredMode
}

private fun androidx.media3.common.Tracks.hasSelectedAssWithoutDolbyVision(): Boolean {
    val hasSelectedAss = groups.any { group ->
        group.isSelected && group.type == C.TRACK_TYPE_TEXT &&
            (0 until group.length).any { i ->
                group.isTrackSelected(i) && group.getTrackFormat(i).isAssSubtitleFormat()
            }
    }
    val hasDvVideo = groups.any { group ->
        group.isSelected && group.type == C.TRACK_TYPE_VIDEO &&
            (0 until group.length).any { i ->
                group.getTrackFormat(i).sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION
            }
    }
    return hasSelectedAss && !hasDvVideo
}

private fun androidx.media3.common.Tracks.selectedTextTrackOrdinal(): Int {
    var ordinal = 0
    var selected = -1
    for (group in groups) {
        if (group.type != C.TRACK_TYPE_TEXT) continue
        for (i in 0 until group.length) {
            if (group.isTrackSelected(i)) selected = ordinal
            ordinal++
        }
    }
    return selected
}

private fun ExoPlayer.snapshot(
    videoDecoder: String?,
    audioDecoder: String?,
    chapters: List<PlayerChapter> = emptyList(),
    mediaInfoCache: ExoMediaInfoCache? = null,
): PlayerPlaybackSnapshot {
    val (videoWidth, videoHeight) = videoDimensions()
    val isLoading = playbackState == Player.STATE_IDLE || playbackState == Player.STATE_BUFFERING
    return PlayerPlaybackSnapshot(
        isLoading = isLoading,
        // Tracks are known once the source is opened and its container read.
        isOpening = isLoading && currentTracks.isEmpty,
        isPlaying = isPlaying,
        isEnded = playbackState == Player.STATE_ENDED,
        seekable = isCurrentMediaItemSeekable,
        isLive = isCurrentMediaItemLive,
        durationMs = duration.coerceAtLeast(0L),
        positionMs = currentPosition.coerceAtLeast(0L),
        bufferedPositionMs = bufferedPosition.coerceAtLeast(0L),
        playbackSpeed = playbackParameters.speed,
        videoWidth = videoWidth,
        videoHeight = videoHeight,
        mediaInfoJson = mediaInfoCache?.get(this, videoDecoder, audioDecoder)
            ?: buildExoPlayerMediaInfoJson(videoDecoder, audioDecoder),
        chapters = chapters,
    )
}

private fun ExoPlayer.videoDimensions(): Pair<Int, Int> {
    val format = videoFormat ?: return videoSize.width to videoSize.height
    val hasCrop = format.decodedWidth != Format.NO_VALUE &&
        format.decodedHeight != Format.NO_VALUE &&
        (format.decodedWidth > format.width || format.decodedHeight > format.height)
    val baseWidth = if (hasCrop) format.width else (format.width.takeIf { it > 0 } ?: videoSize.width)
    val baseHeight = if (hasCrop) format.height else (format.height.takeIf { it > 0 } ?: videoSize.height)
    val ratio = format.pixelWidthHeightRatio
    return if (ratio != 1f) (baseWidth * ratio).roundToInt() to baseHeight else baseWidth to baseHeight
}


private fun ExoPlayer.buildExoPlayerMediaInfoJson(videoDecoder: String?, audioDecoder: String?): String {
    return try {
        val videoFormat = selectedPlaybackInfoFormat(C.TRACK_TYPE_VIDEO)
        val audioFormat = selectedPlaybackInfoFormat(C.TRACK_TYPE_AUDIO)
        val filename = currentMediaItem
            ?.localConfiguration
            ?.uri
            ?.toString()
            ?.substringBefore('?')
            ?.substringAfterLast('/')
            .orEmpty()

        buildString {
            append('{')
            appendJsonString("engine", "ExoPlayer")
            append(',')
            appendJsonString("filename", filename)
            append(',')

            if (videoFormat != null) {
                val videoCodec = videoFormat.codecs ?: videoFormat.sampleMimeType.orEmpty()
                appendJsonString("videoCodec", videoCodec)
                append(',')
                append("\"videoWidth\":").append(videoFormat.width.coerceAtLeast(0)).append(',')
                append("\"videoHeight\":").append(videoFormat.height.coerceAtLeast(0)).append(',')
                append("\"fps\":").append(if (videoFormat.frameRate > 0f) videoFormat.frameRate else 0f).append(',')
                append("\"videoBitrateKbps\":").append(if (videoFormat.bitrate > 0) videoFormat.bitrate / 1000 else 0).append(',')
                appendJsonString("videoDecoder", videoDecoder.orEmpty())
                append(',')
                appendJsonString("hwdecCurrent", videoDecoder?.decoderAccelerationHint().orEmpty())
                append(',')
                appendJsonString("hdrFormat", videoFormat.hdrFormatForPlaybackInfo())
                append(',')
                appendJsonString("dvProfile", videoFormat.dolbyVisionProfileForPlaybackInfo())
                append(',')
                appendJsonString("codecProfile", videoFormat.sampleMimeType.orEmpty())
                append(',')
                appendJsonString("gamma", videoFormat.transferFunctionForPlaybackInfo())
                append(',')
                appendJsonString("primaries", videoFormat.colorPrimariesForPlaybackInfo())
                append(',')
                appendJsonString("pixelFormat", "")
                append(',')
            } else {
                appendJsonString("videoCodec", "")
                append(',')
                append("\"videoWidth\":0,\"videoHeight\":0,\"fps\":0,\"videoBitrateKbps\":0,")
                appendJsonString("videoDecoder", "")
                append(',')
                appendJsonString("hwdecCurrent", "")
                append(',')
                appendJsonString("hdrFormat", "")
                append(',')
                appendJsonString("dvProfile", "")
                append(',')
                appendJsonString("codecProfile", "")
                append(',')
                appendJsonString("gamma", "")
                append(',')
                appendJsonString("primaries", "")
                append(',')
                appendJsonString("pixelFormat", "")
                append(',')
            }

            if (audioFormat != null) {
                val audioCodec = audioFormat.codecs ?: audioFormat.sampleMimeType.orEmpty()
                appendJsonString("audioCodec", audioCodec)
                append(',')
                appendJsonString("audioDecoder", audioDecoder.orEmpty())
                append(',')
                appendJsonString("audioChannels", audioFormat.channelCount.takeIf { it > 0 }?.toString().orEmpty())
                append(',')
                appendJsonString("audioSampleRate", audioFormat.sampleRate.takeIf { it > 0 }?.toString().orEmpty())
                append(',')
                appendJsonString("audioLang", audioFormat.language.orEmpty())
                append(',')
                append("\"audioBitrateKbps\":").append(if (audioFormat.bitrate > 0) audioFormat.bitrate / 1000 else 0)
            } else {
                appendJsonString("audioCodec", "")
                append(',')
                appendJsonString("audioDecoder", "")
                append(',')
                appendJsonString("audioChannels", "")
                append(',')
                appendJsonString("audioSampleRate", "")
                append(',')
                appendJsonString("audioLang", "")
                append(',')
                append("\"audioBitrateKbps\":0")
            }
            append('}')
        }
    } catch (error: Throwable) {
        InAppLogger.warn("ExoPlayer/Android", "Failed to build playback info: ${InAppLogger.throwableSummary(error)}")
        "{}"
    }
}

private fun ExoPlayer.selectedPlaybackInfoFormat(trackType: Int): Format? {
    for (group in currentTracks.groups) {
        if (group.type != trackType || !group.isSelected) continue
        for (index in 0 until group.length) {
            if (group.isTrackSelected(index)) {
                return group.mediaTrackGroup.getFormat(index)
            }
        }
    }
    return null
}

private fun Format.hdrFormatForPlaybackInfo(): String {
    val codecString = codecs.orEmpty().lowercase()
    if (sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION || codecString.contains("dvhe") || codecString.contains("dvh1")) {
        return "dolby_vision"
    }
    val info = colorInfo ?: return ""
    return when (info.colorTransfer) {
        C.COLOR_TRANSFER_ST2084 -> if (codecString.contains("hdr10+")) "hdr10_plus" else "hdr"
        C.COLOR_TRANSFER_HLG -> "hlg"
        C.COLOR_TRANSFER_SDR -> "sdr"
        else -> ""
    }
}

private fun Format.dolbyVisionProfileForPlaybackInfo(): String {
    val codecString = codecs.orEmpty().lowercase()
    val prefix = when {
        codecString.contains("dvhe") -> "dvhe"
        codecString.contains("dvh1") -> "dvh1"
        else -> return ""
    }
    val profile = codecString.substringAfter("$prefix.", missingDelimiterValue = "")
        .substringBefore('.')
        .takeIf { it.isNotBlank() }
    return profile?.toIntOrNull()?.let { "Profile $it" } ?: profile.orEmpty()
}

private fun Format.transferFunctionForPlaybackInfo(): String =
    when (colorInfo?.colorTransfer) {
        C.COLOR_TRANSFER_ST2084 -> "pq"
        C.COLOR_TRANSFER_HLG -> "hlg"
        C.COLOR_TRANSFER_SDR -> "sdr"
        else -> ""
    }

private fun Format.colorPrimariesForPlaybackInfo(): String =
    when (colorInfo?.colorSpace) {
        C.COLOR_SPACE_BT2020 -> "bt.2020"
        C.COLOR_SPACE_BT709 -> "bt.709"
        C.COLOR_SPACE_BT601 -> "bt.601"
        else -> ""
    }

private fun StringBuilder.appendJsonString(key: String, value: String) {
    append('"').append(key).append("\":\"").append(value.escapeJson()).append('"')
}

private fun String.escapeJson(): String =
    replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace("\n", "\\n")
        .replace("\r", "\\r")
        .replace("\t", "\\t")

private fun ExoPlayer.shouldKeepPlayerScreenOn(): Boolean =
    playerError == null &&
        playWhenReady &&
        playbackState in setOf(Player.STATE_BUFFERING, Player.STATE_READY)

private data class TrackSelectionSnapshot(
    val trackType: Int,
    val index: Int,
    val id: String?,
    val language: String? = null,
    val label: String? = null,
    val sampleMimeType: String? = null,
    val codecs: String? = null,
    val channelCount: Int = Format.NO_VALUE,
    val roleFlags: Int = 0,
)

private fun ExoPlayer.captureSelectedTrack(trackType: Int): TrackSelectionSnapshot? {
    // A track that was just requested isn't selected in currentTracks yet.
    val requested = currentTracks.groups.firstOrNull {
        it.type == trackType && it.mediaTrackGroup in trackSelectionParameters.overrides
    }
    var idx = 0
    for (group in currentTracks.groups) {
        if (group.type != trackType) continue
        if (group == requested || requested == null && group.isSelected) {
            val format = group.mediaTrackGroup.getFormat(0)
            return TrackSelectionSnapshot(
                trackType = trackType,
                index = idx,
                id = format.id,
                language = format.language,
                label = format.label,
                sampleMimeType = format.sampleMimeType,
                codecs = format.codecs,
                channelCount = format.channelCount,
                roleFlags = format.roleFlags,
            )
        }
        idx++
    }
    return null
}

private fun ExoPlayer.restoreTrackSelection(selection: TrackSelectionSnapshot): Boolean {
    // Several tracks can match, so the one at the same position goes first.
    fun selectMatch(description: String, matches: (Format) -> Boolean): Boolean =
        selectTrackByPredicate(selection.trackType, "index=${selection.index} $description") { idx, format ->
            idx == selection.index && matches(format)
        } || selectTrackByPredicate(selection.trackType, description) { _, format -> matches(format) }

    selection.id?.takeIf { it.isNotBlank() }?.let { id ->
        val restored = selectMatch("id=$id") { format -> format.id == id }
        if (restored) {
            return true
        }
    }

    selection.label?.takeIf { it.isNotBlank() }?.let { label ->
        val restored = selectMatch("label=$label") { format ->
            format.label.equals(label, ignoreCase = true) &&
                (selection.language.isNullOrBlank() ||
                    format.language.equals(selection.language, ignoreCase = true))
        }
        if (restored) {
            return true
        }
    }

    val technicalMatchIndexes = mutableListOf<Int>()
    var idx = 0
    for (group in currentTracks.groups) {
        if (group.type != selection.trackType) continue
        val format = group.mediaTrackGroup.getFormat(0)
        if (
            !selection.language.isNullOrBlank() &&
            format.language.equals(selection.language, ignoreCase = true) &&
            format.sampleMimeType == selection.sampleMimeType &&
            format.codecs == selection.codecs &&
            format.channelCount == selection.channelCount &&
            format.roleFlags == selection.roleFlags
        ) {
            technicalMatchIndexes.add(idx)
        }
        idx++
    }
    if (technicalMatchIndexes.size == 1) {
        return selectTrackByIndex(selection.trackType, technicalMatchIndexes.first())
    }

    return selectTrackByIndex(selection.trackType, selection.index)
}

private val LIVE_PROBE_ERROR_CODES = setOf(
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
    PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
    PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
)

private fun PlaybackException.isDecoderFailure(): Boolean =
    errorCode in setOf(
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED,
    )

private fun PlayerResizeMode.toExoResizeMode(): Int =
    when (this) {
        PlayerResizeMode.Fit -> AspectRatioFrameLayout.RESIZE_MODE_FIT
        PlayerResizeMode.Fill -> AspectRatioFrameLayout.RESIZE_MODE_FILL
        PlayerResizeMode.Zoom -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
    }

private fun PlayerView.syncLibassOverlay(
    player: ExoPlayer,
    enabled: Boolean,
    renderMode: String = "VIDEO_EFFECT",
    tunnelingEnabled: Boolean = false,
) {
    // Atlas pipeline always draws through AssSubtitleSurfaceView in the top-level overlay container.
    val containerId = R.id.libass_overlay_container_gl
    val overlayContainer = findViewById<android.widget.FrameLayout>(containerId) ?: return
    // Overlay is needed only in OVERLAY render mode or tunneled playback.
    // VIDEO_EFFECT draws subtitles directly onto each video frame - no overlay needed.
    val needsOverlay = enabled && (renderMode == "OVERLAY" || tunnelingEnabled)
    val boundPlayer = getTag(R.id.libass_overlay_bound_player) as? ExoPlayer
    val hasOverlayChild = overlayContainer.hasAssOverlayChild()

    if (!needsOverlay) {
        if (hasOverlayChild) {
            overlayContainer.removeAssOverlayChildren()
        }
        if (boundPlayer != null) {
            boundPlayer.getAssHandlerCompat()?.videoFrameCallback = null
            setTag(R.id.libass_overlay_bound_player, null)
        }
        return
    }

    val assHandler = player.getAssHandlerCompat() ?: return
    if (boundPlayer === player && hasOverlayChild) {
        return
    }

    overlayContainer.removeAssOverlayChildren()
    val assSubtitleView = AssSubtitleSurfaceView(overlayContainer.context, assHandler)
    // Wire video frame callback to drive subtitle rendering.
    // The primary path (VideoFrameMetadataListener) provides vsync-pinned timing.
    // When it doesn't fire (tunneled playback), AssPositionRenderer in the
    // RenderersFactory provides position-based fallback on every render loop.
    assHandler.videoFrameCallback = { presentationTimeUs, releaseTimeNs ->
        assSubtitleView.requestRender(presentationTimeUs, releaseTimeNs)
    }
    overlayContainer.addView(
        assSubtitleView,
        android.widget.FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)
    )
    setTag(R.id.libass_overlay_bound_player, player)
    ensureLibassOverlayLayoutSync()
    post { syncLibassOverlayGeometry() }
}

private fun PlayerView.ensureLibassOverlayLayoutSync() {
    if (getTag(R.id.libass_overlay_layout_listener) != null) return
    val listener = View.OnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
        if (left != oldLeft || top != oldTop || right != oldRight || bottom != oldBottom) {
            syncLibassOverlayGeometry()
        }
    }
    findViewById<AspectRatioFrameLayout>(androidx.media3.ui.R.id.exo_content_frame)?.addOnLayoutChangeListener(listener)
    findViewById<android.widget.FrameLayout>(R.id.libass_overlay_container_gl)?.addOnLayoutChangeListener(listener)
    setTag(R.id.libass_overlay_layout_listener, listener)
}
private fun android.widget.FrameLayout.hasAssOverlayChild(): Boolean {
    for (index in 0 until childCount) {
        if (getChildAt(index) is AssSubtitleSurfaceView) {
            return true
        }
    }
    return false
}

private fun android.widget.FrameLayout.removeAssOverlayChildren() {
    for (index in childCount - 1 downTo 0) {
        if (getChildAt(index) is AssSubtitleSurfaceView) {
            removeViewAt(index)
        }
    }
}

private fun PlayerView.releaseLibassOverlay() {
    findViewById<android.widget.FrameLayout>(R.id.libass_overlay_container_gl)
        ?.removeAssOverlayChildren()
    setTag(R.id.libass_overlay_bound_player, null)
}

private const val PIP_FALLBACK_SUBTITLE_SCALE = 0.4f

/** Height of a fitted video inside [viewSize], or null if either size is unknown. */
private fun displayedVideoHeightPx(viewSize: IntSize, videoSize: VideoSize): Float? {
    if (viewSize.width <= 0 || viewSize.height <= 0 || videoSize.width <= 0 || videoSize.height <= 0) return null
    val videoAspect = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
    return minOf(viewSize.height.toFloat(), viewSize.width / videoAspect)
}

/**
 * Remembers the last subtitle style applied to a [PlayerView] so the style is not set again on
 * every snapshot.
 */
private class SubtitleStyleGuard {
    private var view: PlayerView? = null
    private var style: SubtitleStyleState? = null
    private var pipVideoHeightPx: Float? = null

    fun shouldApply(view: PlayerView, style: SubtitleStyleState, pipVideoHeightPx: Float?): Boolean {
        if (this.view === view && this.style == style && this.pipVideoHeightPx == pipVideoHeightPx) {
            return false
        }
        this.view = view
        this.style = style
        this.pipVideoHeightPx = pipVideoHeightPx
        return true
    }
}

/**
 * [pipVideoHeightPx] is null outside PiP. In PiP it is the video height outside PiP (0 if unknown),
 * so subtitles shrink and grow with the video exactly as it is shown full screen.
 */

private fun transformedChildBoundsInParent(child: View): android.graphics.RectF? {
    if (child.width <= 0 || child.height <= 0) return null
    return android.graphics.RectF(0f, 0f, child.width.toFloat(), child.height.toFloat()).also { bounds ->
        child.matrix.mapRect(bounds)
        bounds.offset(child.left.toFloat(), child.top.toFloat())
    }
}

private data class LibassOverlayMargins(
    val top: Int,
    val bottom: Int,
    val left: Int,
    val right: Int
)

private fun libassOverlayMargins(
    overlayWidth: Int,
    overlayHeight: Int,
    videoBounds: android.graphics.RectF
): LibassOverlayMargins? {
    if (
        overlayWidth <= 0 || overlayHeight <= 0 ||
        !videoBounds.left.isFinite() || !videoBounds.top.isFinite() ||
        !videoBounds.right.isFinite() || !videoBounds.bottom.isFinite() ||
        videoBounds.width() <= 0f || videoBounds.height() <= 0f
    ) {
        return null
    }
    return LibassOverlayMargins(
        top = videoBounds.top.roundToInt().coerceAtLeast(0),
        bottom = (overlayHeight - videoBounds.bottom).roundToInt().coerceAtLeast(0),
        left = videoBounds.left.roundToInt().coerceAtLeast(0),
        right = (overlayWidth - videoBounds.right).roundToInt().coerceAtLeast(0),
    )
}

/**
 * Computes the distance from the libass overlay frame to the visible video rectangle
 * using the actual transformed bounds of exo_content_frame, then applies them to
 * AssHandler. Only runs when the overlay SurfaceView exists (OVERLAY render mode).
 */
private fun PlayerView.syncLibassOverlayGeometry() {
    val overlay = findViewById<android.widget.FrameLayout>(R.id.libass_overlay_container_gl)
    val assOverlayView = overlay?.findAssOverlayChild()
    val contentFrame = findViewById<AspectRatioFrameLayout>(androidx.media3.ui.R.id.exo_content_frame)
    val exoPlayer = player as? ExoPlayer
    val assHandler = exoPlayer?.getAssHandlerCompat()

    if (assOverlayView == null || assHandler == null || contentFrame == null) return

    val overlayWidth = overlay.width
    val overlayHeight = overlay.height
    val videoBounds = transformedChildBoundsInParent(contentFrame) ?: return
    val margins = libassOverlayMargins(overlayWidth, overlayHeight, videoBounds) ?: return

    assHandler.setMargins(margins.top, margins.bottom, margins.left, margins.right)
    assHandler.setUseMargins(false)
    assOverlayView.invalidateSubtitles()
}

private fun android.widget.FrameLayout.findAssOverlayChild(): AssSubtitleSurfaceView? {
    for (index in 0 until childCount) {
        val child = getChildAt(index)
        if (child is AssSubtitleSurfaceView) {
            return child
        }
    }
    return null
}

private fun PlayerView.applySubtitleHorizontalSafePadding(insets: android.view.WindowInsets? = null) {
    val sv = subtitleView ?: return
    val inPip = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
        context.findActivity()?.isInPictureInPictureMode == true
    val safeHorizontalPx = if (inPip) {
        0
    } else {
        val density = resources.displayMetrics.density
        val minHorizontalSafePx = (16f * density).roundToInt()
        val cutout = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            insets?.displayCutout ?: rootWindowInsets?.displayCutout
        } else {
            null
        }
        val cutoutLeftPx = cutout?.safeInsetLeft ?: 0
        val cutoutRightPx = cutout?.safeInsetRight ?: 0
        maxOf(minHorizontalSafePx, cutoutLeftPx, cutoutRightPx)
    }
    if (sv.paddingLeft != safeHorizontalPx || sv.paddingRight != safeHorizontalPx) {
        sv.setPadding(safeHorizontalPx, sv.paddingTop, safeHorizontalPx, sv.paddingBottom)
    }
}

private const val SUBTITLE_CONTROLS_ELEVATION_DP = 108f

private fun PlayerView.resolveSubtitleBottomPaddingFraction(
    style: SubtitleStyleState,
    controlsVisible: Boolean,
): Float {
    val inPip = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
        context.findActivity()?.isInPictureInPictureMode == true
    val baseBottomPaddingFraction = SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION * 2f / 3f
    val offsetFraction = (style.bottomOffset / 1000f).coerceIn(0f, 0.2f)
    val referenceHeightPx = (subtitleView?.height?.takeIf { it > 0 }
        ?: height.takeIf { it > 0 }
        ?: resources.displayMetrics.heightPixels).toFloat()
    val controlsLiftFraction = if (controlsVisible && !inPip && referenceHeightPx > 0f) {
        (SUBTITLE_CONTROLS_ELEVATION_DP * resources.displayMetrics.density / referenceHeightPx).coerceIn(0f, 0.30f)
    } else {
        0f
    }
    return (baseBottomPaddingFraction + offsetFraction + controlsLiftFraction).coerceIn(0f, 0.45f)
}

private fun PlayerView.updateSubtitleBottomPaddingForControls(
    style: SubtitleStyleState,
    controlsVisible: Boolean,
) {
    val sv = subtitleView ?: return
    val targetFraction = resolveSubtitleBottomPaddingFraction(style, controlsVisible)
    val lastFraction = sv.getTag(R.id.subtitle_controls_lift_tag) as? Float
    if (lastFraction == null || abs(lastFraction - targetFraction) > 0.0005f) {
        sv.setTag(R.id.subtitle_controls_lift_tag, targetFraction)
        sv.setBottomPaddingFraction(targetFraction)
    }
}

/**
 * [pipVideoHeightPx] is null outside PiP. In PiP it is the video height outside PiP (0 if unknown),
 * so subtitles shrink and grow with the video exactly as it is shown full screen.
 */
private fun PlayerView.applySubtitleStyle(
    style: SubtitleStyleState,
    pipVideoHeightPx: Float? = null,
    controlsVisible: Boolean = false,
) {
    (player as? ExoPlayer)?.getAssHandlerCompat()?.applyAssFontScaleCompat(style.assScale.toFloat())
    findViewById<android.widget.FrameLayout>(R.id.libass_overlay_container_gl)
        ?.findAssOverlayChild()
        ?.invalidateSubtitles()
    applySubtitleHorizontalSafePadding()
    subtitleView?.apply {
        val bottomPaddingFraction = resolveSubtitleBottomPaddingFraction(style, controlsVisible)

        setApplyEmbeddedStyles(false)
        setApplyEmbeddedFontSizes(false)
        setTag(R.id.subtitle_controls_lift_tag, bottomPaddingFraction)
        setBottomPaddingFraction(bottomPaddingFraction)
        setStyle(
            CaptionStyleCompat(
                style.textColor.toArgb(),
                style.backgroundColor.toArgb(),
                android.graphics.Color.TRANSPARENT,
                if (style.outlineEnabled) CaptionStyleCompat.EDGE_TYPE_OUTLINE else CaptionStyleCompat.EDGE_TYPE_NONE,
                style.outlineColor.toArgb(),
                if (style.bold) android.graphics.Typeface.DEFAULT_BOLD else android.graphics.Typeface.DEFAULT,
            )
        )
        val fontSizeSp = style.fontSizeSp.toFloat()
        when {
            pipVideoHeightPx == null -> setFixedTextSize(TypedValue.COMPLEX_UNIT_SP, fontSizeSp)
            // The PiP window matches the video, so a fraction of its height follows window resizes.
            pipVideoHeightPx > 0f -> setFractionalTextSize(
                TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, fontSizeSp, resources.displayMetrics) /
                    pipVideoHeightPx,
            )
            // Full-screen size unknown: fall back to a fixed PiP scale.
            else -> setFixedTextSize(TypedValue.COMPLEX_UNIT_SP, fontSizeSp * PIP_FALLBACK_SUBTITLE_SCALE)
        }
    }
}

/**
 * A downloaded file is read from disk, so it needs a much smaller buffer than a stream.
 * `content:` URIs that do not come from a download provider point at local files too.
 */
private fun MediaItem.isLocalFileSource(): Boolean {
    val uri = localConfiguration?.uri ?: return false
    return when (uri.scheme?.lowercase()) {
        "file" -> true
        "content" -> !uri.authority.orEmpty().contains("downloads", ignoreCase = true)
        else -> false
    }
}

/**
 * Cheap fingerprint of the player's audio groups and their selection. The full track list is
 * only rebuilt when this signature changes, so the runtime tick does not allocate a new list.
 */
private fun ExoPlayer.audioTrackSignature(): String {
    val signature = StringBuilder()
    for (group in currentTracks.groups) {
        if (group.type != C.TRACK_TYPE_AUDIO) continue
        signature.append(group.length).append(':')
            .append(group.isSelected).append(':')
        val trackCount = group.mediaTrackGroup.length
        if (trackCount > 0) {
            val format = group.mediaTrackGroup.getFormat(0)
            signature.append(format.id).append(':').append(format.language)
        }
        signature.append(';')
    }
    return signature.toString()
}

/** Caches the audio track list and rebuilds it only when the track signature changes. */
private class AudioTrackCache {
    private var signature: String? = null
    private var tracks: List<AudioTrack> = emptyList()

    fun tracks(player: ExoPlayer, context: Context): List<AudioTrack> {
        val currentSignature = player.audioTrackSignature()
        if (currentSignature != signature) {
            signature = currentSignature
            tracks = player.extractAudioTracks(context)
        }
        return tracks
    }
}

private fun ExoPlayer.extractAudioTracks(context: Context): List<AudioTrack> {
    val tracks = mutableListOf<AudioTrack>()
    val trackNameProvider = CustomDefaultTrackNameProvider(context.resources)
    var idx = 0
    for (group in currentTracks.groups) {
        if (group.type != C.TRACK_TYPE_AUDIO) continue
        val format = group.mediaTrackGroup.getFormat(0)
        val label = trackNameProvider.getTrackName(format).takeIf { it.isNotBlank() }
            ?: runBlocking { getString(Res.string.compose_player_track_number, idx + 1) }
        tracks.add(
            AudioTrack(
                index = idx,
                id = format.id ?: idx.toString(),
                label = label,
                language = format.language,
                isSelected = group.isSelected,
            )
        )
        idx++
    }
    return tracks
}

private fun ExoPlayer.applySubtitleTrackPreferences(
    preferredLanguage: String,
    useForcedSubtitles: Boolean,
    autoSelectionApplied: Boolean,
    hasActiveSubtitle: Boolean,
    useCustomSubtitles: Boolean,
) {
    if ((hasActiveSubtitle || useCustomSubtitles) && autoSelectionApplied) {
        return
    }

    val builder = trackSelectionParameters.buildUpon()
    val resolvedPreferred = exoPreferredTextLanguage(preferredLanguage)

    if (resolvedPreferred == null) {
        builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
        builder.setPreferredTextLanguage(null)
    } else {
        val userDisabledSubtitles = autoSelectionApplied && !hasActiveSubtitle
        val shouldSuppressExoAutoSelect = useForcedSubtitles && !autoSelectionApplied
        if (!userDisabledSubtitles && !shouldSuppressExoAutoSelect) {
            builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
        }
        if (!shouldSuppressExoAutoSelect) {
            builder.setPreferredTextLanguage(resolvedPreferred)
        }
    }

    val currentFlags = trackSelectionParameters.ignoredTextSelectionFlags
    val newFlags = if (!useForcedSubtitles) {
        currentFlags or C.SELECTION_FLAG_FORCED
    } else {
        currentFlags and C.SELECTION_FLAG_FORCED.inv()
    }
    builder.setIgnoredTextSelectionFlags(newFlags)
    trackSelectionParameters = builder.build()
}

private fun exoPreferredTextLanguage(preferredLanguage: String): String? {
    val normalized = normalizeLanguageCode(preferredLanguage) ?: return null
    return when (normalized) {
        SubtitleLanguageOption.NONE,
        SubtitleLanguageOption.FORCED,
        -> null
        SubtitleLanguageOption.DEVICE ->
            DeviceLanguagePreferences.preferredLanguageCodes().firstOrNull()
        else -> normalized
    }
}

private fun ExoPlayer.extractSubtitleTracks(context: Context): List<SubtitleTrack> {
    val tracks = mutableListOf<SubtitleTrack>()
    val trackNameProvider = CustomDefaultTrackNameProvider(context.resources)
    var idx = 0
    for (group in currentTracks.groups) {
        if (group.type != C.TRACK_TYPE_TEXT) continue
        val format = group.mediaTrackGroup.getFormat(0)
        val hasForcedSelectionFlag = (format.selectionFlags and C.SELECTION_FLAG_FORCED) != 0
        tracks.add(
            SubtitleTrack(
                index = idx,
                id = format.id ?: idx.toString(),
                label = trackNameProvider.getSubtitleTrackName(format),
                language = format.language,
                isSelected = group.isSelected,
                isForced = inferForcedSubtitleTrack(
                    label = format.label,
                    language = format.language,
                    trackId = format.id,
                    hasForcedSelectionFlag = hasForcedSelectionFlag,
                ),
                formatBadge = format.subtitleFormatBadge(),
            )
        )
        idx++
    }
    return tracks
}

private fun Format.subtitleFormatBadge(): SubtitleFormatBadge? {
    if (isAssSubtitleFormat()) return SubtitleFormatBadge.ASS
    val mimeTypes = listOfNotNull(sampleMimeType) +
        codecs?.split(',')?.map { it.trim().lowercase() }.orEmpty()
    return when {
        MimeTypes.APPLICATION_PGS in mimeTypes -> SubtitleFormatBadge.PGS
        MimeTypes.APPLICATION_VOBSUB in mimeTypes -> SubtitleFormatBadge.VOBSUB
        MimeTypes.APPLICATION_DVBSUBS in mimeTypes -> SubtitleFormatBadge.DVB
        else -> null
    }
}

private fun ExoPlayer.selectTrackByIndex(trackType: Int, targetIndex: Int): Boolean {
    return selectTrackByPredicate(trackType, "index=$targetIndex") { idx, _ ->
        idx == targetIndex
    }
}

private fun ExoPlayer.selectTrackByPredicate(
    trackType: Int,
    targetDescription: String,
    predicate: (index: Int, format: Format) -> Boolean,
): Boolean {
    val typeName = if (trackType == C.TRACK_TYPE_AUDIO) "AUDIO" else "TEXT"
    Log.d(TAG, "selectTrack: type=$typeName target=$targetDescription")
    var idx = 0
    for (group in currentTracks.groups) {
        if (group.type != trackType) continue
        val format = group.mediaTrackGroup.getFormat(0)
        if (!predicate(idx, format)) {
            idx++
            continue
        }
        Log.d(TAG, "selectTrack: found group at idx=$idx, format.id=${format.id}, lang=${format.language}, label=${format.label}")
        trackSelectionParameters = trackSelectionParameters
            .buildUpon()
            .setOverrideForType(
                TrackSelectionOverride(group.mediaTrackGroup, listOf(0))
            )
            .build()
        Log.d(TAG, "selectTrack: override applied")
        return true
    }
    Log.w(TAG, "selectTrack: no group found for type=$typeName target=$targetDescription (total groups scanned=$idx)")
    return false
}

private val lastInAppTrackDump = java.util.WeakHashMap<ExoPlayer, String>()

private fun ExoPlayer.logCurrentTracks(context: String) {
    Log.d(TAG, "--- logCurrentTracks ($context) ---")
    val textDisabled = trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)
    Log.d(TAG, "  textDisabled=$textDisabled")

    val groupLines = mutableListOf<Pair<Boolean, String>>()
    for (group in currentTracks.groups) {
        val typeName = when (group.type) {
            C.TRACK_TYPE_AUDIO -> "AUDIO"
            C.TRACK_TYPE_TEXT -> "TEXT"
            C.TRACK_TYPE_VIDEO -> "VIDEO"
            else -> "OTHER(${group.type})"
        }
        if (group.mediaTrackGroup.length <= 0) continue
        val format = group.mediaTrackGroup.getFormat(0)
        val message = "group type=$typeName selected=${group.isSelected} supported=${group.isSupported} " +
            format.toTrackLogSummary(group.type)
        Log.d(TAG, "  $message")
        if (group.type == C.TRACK_TYPE_VIDEO || group.type == C.TRACK_TYPE_AUDIO || group.type == C.TRACK_TYPE_TEXT) {
            groupLines += group.isSelected to message
        }
    }
    Log.d(TAG, "--- end logCurrentTracks ---")

    val dump = "textDisabled=$textDisabled\n" + groupLines.joinToString("\n") { it.second }
    val unchanged = synchronized(lastInAppTrackDump) {
        (lastInAppTrackDump[this] == dump).also { if (!it) lastInAppTrackDump[this] = dump }
    }
    if (unchanged) {
        InAppLogger.debug("ExoPlayer/Android", "tracks context=$context unchanged")
        return
    }
    InAppLogger.debug("ExoPlayer/Android", "tracks context=$context textDisabled=$textDisabled groups=${currentTracks.groups.size}")
    for ((selected, message) in groupLines) {
        if (selected) {
            InAppLogger.info("ExoPlayer/Android", message)
        } else {
            InAppLogger.debug("ExoPlayer/Android", message)
        }
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
internal fun playerBoostLinearGain(level: Float): Float {
    val clamped = level.coerceIn(0f, 2f)
    if (clamped <= 1f) return clamped
    return 10f.pow((clamped - 1f) * PLAYER_MAX_BOOST_DB / 20f)
}

private const val PLAYER_MAX_BOOST_DB = 12f

private class PlayerOutputAudioProcessor(
    private val stereoDownmixEnabled: Boolean,
) : BaseAudioProcessor() {
    @Volatile
    var level: Float = 1f
        set(value) {
            field = value.coerceIn(0f, 2f)
        }

    private var downmix = false
    private var limiterGain = 1f
    private var releaseCoefficient = 0f
    private val frame = FloatArray(MAX_CHANNELS)

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) return AudioProcessor.AudioFormat.NOT_SET
        val channels = inputAudioFormat.channelCount
        if (channels <= 0 || channels > MAX_CHANNELS) return AudioProcessor.AudioFormat.NOT_SET
        downmix = stereoDownmixEnabled && (channels == 6 || channels == 8)
        releaseCoefficient = 1f - exp(-1f / (LIMITER_RELEASE_SECONDS * inputAudioFormat.sampleRate))
        return if (downmix) {
            AudioProcessor.AudioFormat(inputAudioFormat.sampleRate, 2, C.ENCODING_PCM_16BIT)
        } else {
            inputAudioFormat
        }
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val inputChannels = inputAudioFormat.channelCount
        val outputChannels = outputAudioFormat.channelCount
        val input = inputBuffer.order(ByteOrder.nativeOrder())
        val frames = input.remaining() / (2 * inputChannels)
        val output = replaceOutputBuffer(frames * outputChannels * 2).order(ByteOrder.nativeOrder())
        val gain = playerBoostLinearGain(level)

        if (!downmix && gain == 1f && limiterGain >= 1f) {
            val bytes = frames * inputChannels * 2
            val slice = input.duplicate()
            slice.limit(slice.position() + bytes)
            output.put(slice)
        } else {
            repeat(frames) {
                if (downmix) {
                    readFrame(input, inputChannels)
                    downmixToStereo(inputChannels)
                } else {
                    readFrame(input, inputChannels)
                }
                val frameGain = gain
                var peak = 0f
                for (channel in 0 until outputChannels) {
                    val boosted = frame[channel] * frameGain
                    frame[channel] = boosted
                    val magnitude = abs(boosted)
                    if (magnitude > peak) peak = magnitude
                }
                if (peak * limiterGain > LIMITER_CEILING) {
                    limiterGain = LIMITER_CEILING / peak
                } else {
                    limiterGain += (1f - limiterGain) * releaseCoefficient
                    if (limiterGain > 0.9999f) limiterGain = 1f
                }
                for (channel in 0 until outputChannels) {
                    val sample = (frame[channel] * limiterGain * Short.MAX_VALUE)
                        .roundToInt()
                        .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                    output.putShort(sample.toShort())
                }
            }
        }

        input.position(input.limit())
        output.flip()
    }

    private fun readFrame(input: ByteBuffer, channels: Int) {
        for (channel in 0 until channels) {
            frame[channel] = input.short / SHORT_SCALE
        }
    }

    private fun downmixToStereo(channels: Int) {
        val frontLeft = frame[0]
        val frontRight = frame[1]
        val center = frame[2]
        var surroundLeft = frame[4]
        var surroundRight = frame[5]
        if (channels == 8) {
            surroundLeft += frame[6]
            surroundRight += frame[7]
        }
        frame[0] = DOWNMIX_SCALE * (frontLeft + center + SURROUND_COEFFICIENT * surroundLeft)
        frame[1] = DOWNMIX_SCALE * (frontRight + center + SURROUND_COEFFICIENT * surroundRight)
    }

    override fun onFlush() {
        limiterGain = 1f
    }

    override fun onReset() {
        limiterGain = 1f
        downmix = false
    }

    private companion object {
        const val MAX_CHANNELS = 24
        const val SHORT_SCALE = 32768f
        const val LIMITER_CEILING = 0.94f
        const val LIMITER_RELEASE_SECONDS = 0.15f
        const val SURROUND_COEFFICIENT = 0.707f
        const val DOWNMIX_SCALE = 0.8f
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
private class PcmOnlyAudioSink(sink: AudioSink) : ForwardingAudioSink(sink) {
    override fun supportsFormat(format: Format): Boolean =
        getFormatSupport(format) != AudioSink.SINK_FORMAT_UNSUPPORTED

    override fun getFormatSupport(format: Format): Int {
        if (format.sampleMimeType != MimeTypes.AUDIO_RAW) return AudioSink.SINK_FORMAT_UNSUPPORTED
        return super.getFormatSupport(format)
    }
}

internal fun resolveMpvSubPos(
    style: SubtitleStyleState,
    assOverride: String?,
    controlsOpen: Boolean,
): Int {
    val basePos = if (assOverride == "scale") {
        100
    } else {
        (100 - style.bottomOffset / 10).coerceIn(0, 100)
    }
    val lift = if (controlsOpen) 18 else 0
    return (basePos - lift).coerceIn(15, 100)
}

internal fun resolveMpvAssForceMargins(
    resizeMode: PlayerResizeMode,
    videoZoomScale: Float,
): Boolean = resizeMode == PlayerResizeMode.Zoom || videoZoomScale > 1.001f

internal data class NormalizedVideoBounds(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    fun width(): Float = right - left
    fun height(): Float = bottom - top
    fun toRectF(): RectF = RectF(left, top, right, bottom)
}

internal fun computeFitVideoBoundsFraction(
    viewWidth: Float,
    viewHeight: Float,
    aspectRatio: Float,
    resizeMode: PlayerResizeMode = PlayerResizeMode.Fit,
): NormalizedVideoBounds? {
    if (viewWidth <= 0f || viewHeight <= 0f) return null
    if (resizeMode == PlayerResizeMode.Fill || resizeMode == PlayerResizeMode.Zoom) {
        if (resizeMode == PlayerResizeMode.Zoom && aspectRatio > 0f) {
            val parentRatio = viewWidth / viewHeight
            if (parentRatio > aspectRatio) {
                val aspectScale = (aspectRatio / parentRatio).coerceIn(0.5f, 1f)
                val left = (1f - aspectScale) / 2f
                return NormalizedVideoBounds(left, 0f, left + aspectScale, 1f)
            }
        }
        return NormalizedVideoBounds(0f, 0f, 1f, 1f)
    }
    if (aspectRatio <= 0f) return null
    val parentRatio = viewWidth / viewHeight
    return if (parentRatio > aspectRatio) {
        val fitW = viewHeight * aspectRatio
        val leftPx = (viewWidth - fitW) / 2f
        NormalizedVideoBounds(leftPx / viewWidth, 0f, (leftPx + fitW) / viewWidth, 1f)
    } else {
        val fitH = viewWidth / aspectRatio
        val topPx = (viewHeight - fitH) / 2f
        NormalizedVideoBounds(0f, topPx / viewHeight, 1f, (topPx + fitH) / viewHeight)
    }
}

private fun PlayerView.videoBoundsFraction(aspectRatio: Float): RectF? {
    val subtitleView = this.subtitleView ?: return null
    val viewWidth = (subtitleView.width - subtitleView.paddingLeft - subtitleView.paddingRight).toFloat()
    val viewHeight = (subtitleView.height - subtitleView.paddingTop - subtitleView.paddingBottom).toFloat()
    if (viewWidth <= 0f || viewHeight <= 0f) return null

    if (resizeMode == AspectRatioFrameLayout.RESIZE_MODE_ZOOM) {
        return computeFitVideoBoundsFraction(viewWidth, viewHeight, aspectRatio, PlayerResizeMode.Zoom)?.toRectF()
    }
    if (resizeMode == AspectRatioFrameLayout.RESIZE_MODE_FILL) {
        return RectF(0f, 0f, 1f, 1f)
    }

    if (aspectRatio > 0f) {
        return computeFitVideoBoundsFraction(viewWidth, viewHeight, aspectRatio, PlayerResizeMode.Fit)?.toRectF()
    }

    val contentFrame = getTag(androidx.media3.ui.R.id.exo_content_frame) as? AspectRatioFrameLayout
        ?: findViewById<AspectRatioFrameLayout>(androidx.media3.ui.R.id.exo_content_frame)
            ?.also { setTag(androidx.media3.ui.R.id.exo_content_frame, it) }
        ?: return null
    val frameWidth = contentFrame.width.toFloat()
    val frameHeight = contentFrame.height.toFloat()
    if (frameWidth <= 0f || frameHeight <= 0f) return null
    if (frameWidth > viewWidth || frameHeight > viewHeight) {
        return RectF(0f, 0f, 1f, 1f)
    }
    val left = ((contentFrame.x - subtitleView.paddingLeft) / viewWidth).coerceIn(0f, 1f)
    val top = ((contentFrame.y - subtitleView.paddingTop) / viewHeight).coerceIn(0f, 1f)
    return RectF(
        left,
        top,
        (left + frameWidth / viewWidth).coerceIn(left, 1f),
        (top + frameHeight / viewHeight).coerceIn(top, 1f),
    )
}

/**
 * Layout the app's FFmpeg audio decoder mixes surround audio down to. [normalize] lowers the mix
 * so it cannot clip, at the cost of overall volume.
 */
private data class FfmpegAudioDownmix(
    val channels: AudioOutputChannels,
    val normalize: Boolean,
)

@androidx.annotation.OptIn(UnstableApi::class)
private class SubtitleOffsetRenderersFactory(
    context: Context,
    private val subtitleDelayUsProvider: () -> Long,
    private val audioDelayUsProvider: () -> Long,
    private val audioAmplificationDbProvider: () -> Int,
    private val nightModeProvider: () -> NightMode,
    private val hdrOutputProvider: () -> Boolean,
    private val audioDownmix: FfmpegAudioDownmix?,
    private val preferAppAudioDecoder: Boolean,
    private val centerMixLevelDbProvider: () -> Int,
    private val onFfmpegAudioRenderer: (FfmpegAudioRenderer?) -> Unit,
    private val shouldNormalizeCuePositionProvider: () -> Boolean,
    private val shouldStripSdhProvider: () -> Boolean,
    private val volumeBoostAudioProcessor: PlayerOutputAudioProcessor,
    private val audioPassthroughEnabled: Boolean,
    private val rtlSession: PlayerSubtitleRtlFix.Session,
    private val presentCues: (List<Cue>) -> List<Cue>,
    private val videoBoundsFractionProvider: () -> RectF?,
    private val onTextOutputCreated: (CueNormalizingTextOutput) -> Unit = {},
) : DefaultRenderersFactory(context) {
    /**
     * Software E-AC-3 (ffmpeg) plus 4K video can starve the audio thread for a moment. media3 1.8.0's
     * DefaultAudioTrackBufferSizeProvider sizes a PCM AudioTrack at 4x the platform minimum clamped to
     * 250..750 ms (MIN/MAX_PCM_BUFFER_DURATION_US, DefaultAudioTrackBufferSizeProvider.java:42,45,48,
     * getPcmBufferSizeInBytes). Raising the clamp to 750..1500 ms gives about three times the headroom
     * (about 144 KB of 48 kHz 16-bit stereo) at the cost of roughly half a second more audio latency
     * after a start or seek, which the player clock absorbs. Passthrough keeps the media3 defaults.
     */
    private fun pcmAudioTrackBufferSizeProvider() = DefaultAudioTrackBufferSizeProvider.Builder()
        .setMinPcmBufferDurationUs(750_000)
        .setMaxPcmBufferDurationUs(1_500_000)
        .build()

    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean,
    ): AudioSink {
        val sink = DefaultAudioSink.Builder(context)
            .setEnableFloatOutput(false)
            .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
            .setAudioTrackBufferSizeProvider(pcmAudioTrackBufferSizeProvider())
            .setAudioProcessors(
                arrayOf(
                    GainAudioProcessor(audioAmplificationDbProvider),
                    NightModeAudioProcessor(nightModeProvider),
                    volumeBoostAudioProcessor,
                ),
            )
            .build()
        return AudioSyncTaps.wrapAudioSink(if (audioPassthroughEnabled) sink else PcmOnlyAudioSink(sink))
    }

    override fun buildVideoRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        eventHandler: Handler,
        eventListener: VideoRendererEventListener,
        allowedVideoJoiningTimeMs: Long,
        out: ArrayList<Renderer>,
    ) {
        super.buildVideoRenderers(
            context,
            extensionRendererMode,
            mediaCodecSelector,
            enableDecoderFallback,
            eventHandler,
            eventListener,
            allowedVideoJoiningTimeMs,
            out,
        )
        // HDR on keeps the stock renderer untouched; the wrapper is only needed to request SDR.
        if (SdrToneMapVideoRenderer.isSupported && !hdrOutputProvider()) {
            for (index in out.indices) {
                // Only the stock hardware renderer; the software one is a different class.
                if (out[index].javaClass != MediaCodecVideoRenderer::class.java) continue
                out[index] = SdrToneMapVideoRenderer(
                    MediaCodecVideoRenderer.Builder(context)
                        .setCodecAdapterFactory(getCodecAdapterFactory())
                        .setMediaCodecSelector(mediaCodecSelector)
                        .setAllowedJoiningTimeMs(allowedVideoJoiningTimeMs)
                        .setEnableDecoderFallback(enableDecoderFallback)
                        .setEventHandler(eventHandler)
                        .setEventListener(eventListener)
                        .setMaxDroppedFramesToNotify(MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY),
                    hdrOutputProvider,
                )
            }
        }
        if (extensionRendererMode == EXTENSION_RENDERER_MODE_OFF) return
        out.add(
            SoftwareVideoRenderer(
                allowedVideoJoiningTimeMs,
                eventHandler,
                eventListener,
                MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY,
            ),
        )
    }

    override fun buildAudioRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        audioSink: AudioSink,
        eventHandler: Handler,
        eventListener: AudioRendererEventListener,
        out: ArrayList<Renderer>,
    ) {
        val startIndex = out.size
        super.buildAudioRenderers(
            context,
            if (preferAppAudioDecoder) DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER else extensionRendererMode,
            DolbyFreeMediaCodecSelector(mediaCodecSelector),
            enableDecoderFallback,
            audioSink,
            eventHandler,
            eventListener,
            out,
        )
        val ffmpegRenderer = out.subList(startIndex, out.size).filterIsInstance<FfmpegAudioRenderer>().firstOrNull()
        ffmpegRenderer?.run {
            if (audioDownmix != null) {
                setAudioOutputChannels(audioDownmix.channels.ffmpegLayoutName, audioDownmix.channels.channelCount)
                setDownmixNormalizationEnabled(audioDownmix.normalize)
            } else {
                setAudioOutputChannels(null, 0)
                setDownmixNormalizationEnabled(false)
            }
            setCenterMixLevelDb(centerMixLevelDbProvider())
        }
        onFfmpegAudioRenderer(ffmpegRenderer)
    }

    override fun buildTextRenderers(
        context: Context,
        output: TextOutput,
        outputLooper: android.os.Looper,
        extensionRendererMode: Int,
        out: ArrayList<Renderer>,
    ) {
        val normalizingOutput = CueNormalizingTextOutput(
            delegate = output,
            shouldNormalizeCuePositionProvider = shouldNormalizeCuePositionProvider,
            shouldStripSdhProvider = shouldStripSdhProvider,
            rtlSession = rtlSession,
            presentCues = presentCues,
            videoBoundsFractionProvider = videoBoundsFractionProvider,
        ).also(onTextOutputCreated)
        val startIndex = out.size
        super.buildTextRenderers(context, normalizingOutput, outputLooper, extensionRendererMode, out)
        for (index in startIndex until out.size) {
            out[index] = SubtitleOffsetRenderer(
                baseRenderer = out[index],
                subtitleDelayUsProvider = subtitleDelayUsProvider,
                audioDelayUsProvider = audioDelayUsProvider,
            )
        }
    }
}

/**
 * Hides the platform Dolby decoders (e.g. `c2.dolby.eac3.decoder.eac3`) from the MediaCodec audio
 * renderer where [PlatformDolbyDecoderPolicy] says they crash, so the bundled ffmpeg extension renderer
 * handles AC-3/E-AC-3 (including E-AC-3 JOC) from the very first prepare attempt. Elsewhere the platform
 * decoder is offered first and ffmpeg stays behind it.
 */
@androidx.annotation.OptIn(UnstableApi::class)
private class DolbyFreeMediaCodecSelector(
    private val delegate: MediaCodecSelector,
    private val hidePlatformDecoders: () -> Boolean = PlatformDolbyDecoderPolicy::hidePlatformDecoders,
) : MediaCodecSelector {
    override fun getDecoderInfos(
        mimeType: String,
        requiresSecureDecoder: Boolean,
        requiresTunnelingDecoder: Boolean,
    ): List<MediaCodecInfo> {
        val decoderInfos = delegate.getDecoderInfos(
            mimeType,
            requiresSecureDecoder,
            requiresTunnelingDecoder,
        )
        val hide = hidePlatformDecoders()
        return decoderInfos.filterNot { isHiddenPlatformDolbyDecoder(mimeType, it.name, hide) }
    }
}

private fun selectedTextTrackKey(tracks: androidx.media3.common.Tracks): String? {
    var textIdx = 0
    for (group in tracks.groups) {
        if (group.type != C.TRACK_TYPE_TEXT) continue
        for (i in 0 until group.length) {
            if (group.isTrackSelected(i)) {
                val format = group.getTrackFormat(i)
                return "$textIdx:${format.id.orEmpty()}:${format.language.orEmpty()}:${format.label.orEmpty()}:${format.sampleMimeType.orEmpty()}"
            }
            textIdx++
        }
    }
    return null
}

private class CueNormalizingTextOutput(
    private val delegate: TextOutput,
    private val shouldNormalizeCuePositionProvider: () -> Boolean,
    private val shouldStripSdhProvider: () -> Boolean,
    private val rtlSession: PlayerSubtitleRtlFix.Session,
    private val presentCues: (List<Cue>) -> List<Cue>,
    private val videoBoundsFractionProvider: () -> RectF?,
) : TextOutput {
    private var lastRawCueGroup: CueGroup? = null

    fun reapplyCurrentCues() {
        val current = lastRawCueGroup ?: return
        if (current.cues.none { it.bitmap != null }) return
        val processed = current.cues.mapNotNull(::processCue)
        delegate.onCues(CueGroup(presentCues(processed), current.presentationTimeUs))
    }

    override fun onCues(cueGroup: CueGroup) {
        lastRawCueGroup = cueGroup
        val processed = cueGroup.cues.mapNotNull(::processCue)
        delegate.onCues(CueGroup(presentCues(processed), cueGroup.presentationTimeUs))
    }

    @Deprecated("Uses the deprecated Media3 callback for text outputs.")
    override fun onCues(cues: List<Cue>) {
        lastRawCueGroup = CueGroup(cues, 0L)
        delegate.onCues(presentCues(cues.mapNotNull(::processCue)))
    }

    private fun processCue(cue: Cue): Cue? {
        var processed = cue
        if (shouldStripSdhProvider()) {
            val text = processed.text?.toString() ?: return processed
            val filtered = SubtitleSdhFilter.filter(text) ?: return null
            if (filtered != text) {
                processed = processed.buildUpon().setText(filtered).build()
            }
        }
        processed = rtlSession.fixCue(processed)
        if (shouldNormalizeCuePositionProvider()) {
            processed = normalizeCuePosition(processed)
        }
        if (processed.bitmap != null) {
            val bounds = videoBoundsFractionProvider()
            if (bounds != null && bounds.width() > 0f && bounds.height() > 0f) {
                processed = remapBitmapCueToVideoBounds(processed, bounds)
            }
        }
        return processed
    }

    private fun remapBitmapCueToVideoBounds(cue: Cue, bounds: RectF): Cue {
        val builder = cue.buildUpon()
        if (cue.position != Cue.DIMEN_UNSET) {
            builder.setPosition((bounds.left + cue.position * bounds.width()).coerceIn(0.02f, 0.98f))
        }
        if (cue.size != Cue.DIMEN_UNSET) {
            builder.setSize((cue.size * bounds.width()).coerceIn(0.001f, 0.96f))
        }
        if (cue.lineType == Cue.LINE_TYPE_FRACTION && cue.line != Cue.DIMEN_UNSET) {
            builder.setLine((bounds.top + cue.line * bounds.height()).coerceIn(0.02f, 0.96f), Cue.LINE_TYPE_FRACTION)
        }
        if (cue.bitmapHeight != Cue.DIMEN_UNSET) {
            builder.setBitmapHeight((cue.bitmapHeight * bounds.height()).coerceIn(0.001f, 0.92f))
        }
        return builder.build()
    }

    private fun normalizeCuePosition(cue: Cue): Cue {
        if (cue.bitmap != null || cue.verticalType != Cue.TYPE_UNSET || cue.line == Cue.DIMEN_UNSET) {
            return cue
        }
        return cue.buildUpon()
            .setLine(Cue.DIMEN_UNSET, Cue.TYPE_UNSET)
            .setLineAnchor(Cue.TYPE_UNSET)
            .build()
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
private class SubtitleOffsetRenderer(
    baseRenderer: Renderer,
    private val subtitleDelayUsProvider: () -> Long,
    private val audioDelayUsProvider: () -> Long,
) : ForwardingRenderer(baseRenderer) {
    override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
        // The audio delay moves video ahead of the audio clock; subtitles follow the video.
        val adjustedPositionUs = (positionUs + audioDelayUsProvider() - subtitleDelayUsProvider()).coerceAtLeast(0L)
        super.render(adjustedPositionUs, elapsedRealtimeUs)
    }
}

private fun diagnosticElapsedSince(startedAtMs: Long): Long =
    if (startedAtMs <= 0L) -1L else (SystemClock.elapsedRealtime() - startedAtMs).coerceAtLeast(0L)

private fun diagnosticPlaybackSource(value: String): String = runCatching {
    val uri = Uri.parse(value)
    val host = uri.host.orEmpty()
    val isLoopback = host == "127.0.0.1" || host == "localhost" || host == "::1"
    "scheme=${uri.scheme ?: "none"},host=${host.ifBlank { "none" }},port=${uri.port},loopback=$isLoopback"
}.getOrDefault("unparseable")

private fun isLoopbackPlaybackSource(value: String): Boolean = runCatching {
    when (Uri.parse(value).host.orEmpty().lowercase()) {
        "127.0.0.1", "localhost", "::1" -> true
        else -> false
    }
}.getOrDefault(false)

private fun diagnosticPlayerMessage(value: String?): String =
    value?.replace('\n', ' ')?.replace('\r', ' ')?.take(160) ?: "none"

private fun diagnosticThrowableChain(value: Throwable): String =
    generateSequence(value) { it.cause }
        .take(6)
        .joinToString(" -> ") { error ->
            "${error.javaClass.simpleName}:${diagnosticPlayerMessage(error.message)}"
        }
        .let(::diagnosticPlayerMessage)

internal class SubtitleRequestHeaderDataSourceFactory(
    private val upstreamFactory: DataSource.Factory,
    private val externalSubtitles: List<com.nuvio.app.features.streams.StreamSubtitle>,
) : DataSource.Factory {
    override fun createDataSource(): DataSource =
        SubtitleRequestHeaderDataSource(
            upstream = upstreamFactory.createDataSource(),
            externalSubtitles = externalSubtitles,
        )
}

internal class SubtitleRequestHeaderDataSource(
    private val upstream: DataSource,
    private val externalSubtitles: List<com.nuvio.app.features.streams.StreamSubtitle>,
) : DataSource {
    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val url = dataSpec.uri.toString()
        val subtitle = externalSubtitles.find { it.url == url }
        val headers = subtitle?.headers
        
        return if (headers.isNullOrEmpty()) {
            upstream.open(dataSpec)
        } else {
            val mergedHeaders = dataSpec.httpRequestHeaders.toMutableMap()
            headers.forEach { (key, value) ->
                mergedHeaders[key] = value
            }
            upstream.open(dataSpec.buildUpon().setHttpRequestHeaders(mergedHeaders).build())
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        upstream.read(buffer, offset, length)

    override fun getUri(): Uri? = upstream.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() {
        upstream.close()
    }
}

private fun exoVideoCodec(video: Format?): String? {
    if (video == null) return null
    val mime = video.sampleMimeType
    // For Dolby Vision the mime is always video/dolby-vision regardless of the base codec.
    // Resolve the actual base codec from the codecs string prefix.
    if (mime == MimeTypes.VIDEO_DOLBY_VISION) {
        val c = video.codecs.orEmpty().lowercase()
        return when {
            c.startsWith("dvhe") || c.startsWith("dvh1") -> "HEVC"
            c.startsWith("dvav") || c.startsWith("dva1") -> "AVC"
            c.startsWith("dav1") -> "AV1"
            else -> "HEVC" // safe default for unknown DV profiles
        }
    }
    return CustomDefaultTrackNameProvider.resolveCodecName(mime, video.codecs)
}

/** Format colour tags as ExoPlayer read them: transfer, primaries (colour space) and the static HDR metadata size. */
private fun Format.hdrDiagnosticsLine(hdrOutput: String): String {
    val info = colorInfo
    val rawTransfer = info?.colorTransfer
    val transfer = when (rawTransfer) {
        C.COLOR_TRANSFER_ST2084 -> "ST2084"
        C.COLOR_TRANSFER_HLG -> "HLG"
        C.COLOR_TRANSFER_SDR -> "SDR"
        null -> "unknown"
        else -> rawTransfer.toString()
    }
    val rawSpace = info?.colorSpace
    val primaries = when (rawSpace) {
        C.COLOR_SPACE_BT2020 -> "bt2020"
        C.COLOR_SPACE_BT709 -> "bt709"
        C.COLOR_SPACE_BT601 -> "bt601"
        null -> "unknown"
        else -> rawSpace.toString()
    }
    // ExoPlayer keeps MaxCLL and the mastering peak only as the raw HDR static info blob; not decoded here.
    val staticInfo = info?.hdrStaticInfo?.let { "${it.size}B" } ?: "none"
    return "engine=exoplayer hdrFormat=${hdrFormats().joinToString("+").ifBlank { "none" }} mime=$sampleMimeType " +
        "transfer=$transfer primaries=$primaries maxCLL=unavailable(hdrStaticInfo=$staticInfo) hdrOutput=$hdrOutput " +
        "api=${Build.VERSION.SDK_INT}"
}

private fun Format.hdrFormats(): List<String> = buildList {
    val lowerCodecs = codecs.orEmpty().lowercase()
    if (sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION
        || lowerCodecs.contains("dvhe") || lowerCodecs.contains("dvh1")
        || lowerCodecs.contains("dvav")
        || lowerCodecs.contains("dav1") || lowerCodecs.contains("dva1")
    ) {
        add("DV")
    }
    when (colorInfo?.colorTransfer) {
        C.COLOR_TRANSFER_ST2084 -> add("HDR10")
        C.COLOR_TRANSFER_HLG -> add("HLG")
    }
}

private val DTS_HD_MA_LABEL = Regex("""\b(ma|master audio)\b""")

private fun exoAudioProfiles(audio: Format?): List<String> {
    if (audio == null) return emptyList()
    val mime = audio.sampleMimeType.orEmpty().lowercase()
    val codecs = audio.codecs.orEmpty().lowercase()
    val label = audio.label.orEmpty().lowercase()
    val combined = "$codecs $label"
    return buildList {
        if (combined.contains("atmos")) add("Atmos")
        if (combined.contains("dts:x") || combined.contains("dtsx")
            || mime == MimeTypes.AUDIO_DTS_X) add("DTS:X")
        val isDtsHd = combined.contains("dts-hd") || combined.contains("dtshd")
            || codecs.startsWith("dtsh") || codecs.startsWith("dtsl")
        if (codecs.startsWith("dtsl") || (isDtsHd && DTS_HD_MA_LABEL.containsMatchIn(combined))) add("DTS-HD MA")
        else if (isDtsHd) add("DTS-HD")
    }
}

private fun Format.exoBitDepth(): Int? {
    colorInfo?.lumaBitdepth?.takeIf { it > 0 }?.let { return it }
    val c = codecs.orEmpty().lowercase()
    return when {
        c.startsWith("hev1.2.") || c.startsWith("hvc1.2.") -> 10
        c.contains("dvhe") || c.contains("dvh1") -> 10 // DV profile 5/7/8: 10-bit HEVC
        c.startsWith("dav1") -> 10 // DV profile 10: 10-bit AV1
        // dvav/dva1 (DV profile 9) is 8-bit AVC — no fallback needed
        else -> null
    }
}

/**
 * Asks the decoder for SDR output when the player's HDR switch is off, so the device tone-maps the HDR
 * stream itself. The request is a hint: the decoder may ignore it, so the output format is logged.
 */
@androidx.annotation.OptIn(UnstableApi::class)
private class SdrToneMapVideoRenderer(
    builder: MediaCodecVideoRenderer.Builder,
    private val hdrOutputProvider: () -> Boolean,
) : MediaCodecVideoRenderer(builder) {
    private var requestedSdr = false

    /**
     * The Dolby Vision decoder may ignore the SDR request. With HDR off, a DV track whose base layer
     * is plain HEVC/AVC (profile 8 / 9) is decoded by that base-layer decoder instead; media3 does
     * this itself only when the display lacks DV (MediaCodecVideoRenderer.getDecoderInfos, 1.8.0).
     * The selector only sees the MIME type, so the swap happens here where the Format is known.
     * HDR-off tracks are restricted to hardware decoders; with none available the stock list is kept.
     */
    override fun getDecoderInfos(
        mediaCodecSelector: MediaCodecSelector,
        format: Format,
        requiresSecureDecoder: Boolean,
    ): List<MediaCodecInfo> {
        val infos = super.getDecoderInfos(mediaCodecSelector, format, requiresSecureDecoder)
        if (hdrOutputProvider() || !format.isHdrVideo()) return infos
        var candidates = infos
        if (format.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION) {
            val base = MediaCodecUtil.getAlternativeDecoderInfos(
                mediaCodecSelector,
                format,
                requiresSecureDecoder,
                /* requiresTunnelingDecoder = */ false,
            )
            if (base.isNotEmpty()) candidates = MediaCodecUtil.getDecoderInfosSortedByFormatSupport(base, format)
        }
        // HDR off never uses a software decoder: MediaCodecInfo.hardwareAccelerated / softwareOnly
        // (media3 1.8.0, set in MediaCodecUtil.getDecoderInfo). Decoder fallback only walks this list.
        val hardware = candidates.filter { it.hardwareAccelerated && !it.softwareOnly }
        if (hardware.isEmpty()) {
            InAppLogger.warn(
                "Player/HDR",
                "exo hdr=off: no hardware decoder for mime=${format.sampleMimeType}; keeping the stock decoder " +
                    "list, HDR stays on (${infos.firstOrNull()?.name} hw=${infos.firstOrNull()?.hardwareAccelerated})",
            )
            return infos
        }
        InAppLogger.info(
            "Player/HDR",
            "exo hdr=off: decoder ${hardware.first().name} mime=${hardware.first().mimeType} hw=true " +
                "(stock first=${infos.firstOrNull()?.name})",
        )
        return hardware
    }

    override fun getMediaFormat(
        format: Format,
        codecMimeType: String,
        codecMaxValues: CodecMaxValues,
        codecOperatingRate: Float,
        deviceNeedsNoPostProcessWorkaround: Boolean,
        tunnelingAudioSessionId: Int,
    ): MediaFormat {
        val mediaFormat = super.getMediaFormat(
            format,
            codecMimeType,
            codecMaxValues,
            codecOperatingRate,
            deviceNeedsNoPostProcessWorkaround,
            tunnelingAudioSessionId,
        )
        requestedSdr = false
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !hdrOutputProvider() &&
            tunnelingAudioSessionId == C.AUDIO_SESSION_ID_UNSET &&
            format.isHdrVideo()
        ) {
            mediaFormat.setInteger(MediaFormat.KEY_COLOR_TRANSFER_REQUEST, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
            requestedSdr = true
            InAppLogger.info(
                "Player/HDR",
                "exo requested SDR transfer from decoder mime=$codecMimeType sourceTransfer=${format.colorInfo?.colorTransfer}",
            )
        }
        return mediaFormat
    }

    override fun onOutputFormatChanged(format: Format, mediaFormat: MediaFormat?) {
        super.onOutputFormatChanged(format, mediaFormat)
        if (!requestedSdr || mediaFormat == null) return
        val transfer = if (mediaFormat.containsKey(MediaFormat.KEY_COLOR_TRANSFER)) {
            mediaFormat.getInteger(MediaFormat.KEY_COLOR_TRANSFER)
        } else {
            null
        }
        if (transfer == MediaFormat.COLOR_TRANSFER_SDR_VIDEO) {
            InAppLogger.info("Player/HDR", "exo decoder accepted the SDR request: output transfer=SDR_VIDEO")
        } else {
            InAppLogger.warn(
                "Player/HDR",
                "exo decoder refused the SDR request: output transfer=${transfer ?: "unset"} (still HDR); " +
                    "this device does not tone-map in the decoder",
            )
        }
    }

    companion object {
        val isSupported: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

        private fun Format.isHdrVideo(): Boolean =
            sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION ||
                colorInfo?.colorTransfer == C.COLOR_TRANSFER_ST2084 ||
                colorInfo?.colorTransfer == C.COLOR_TRANSFER_HLG
    }
}

private const val STALL_POLL_MS = 250L
