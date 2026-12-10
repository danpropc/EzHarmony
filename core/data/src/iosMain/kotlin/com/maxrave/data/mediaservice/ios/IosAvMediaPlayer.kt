package com.maxrave.data.mediaservice.ios

import com.maxrave.common.MERGING_DATA_TYPE
import com.maxrave.data.db.documentDirectory
import com.maxrave.domain.data.player.AudioOutput
import com.maxrave.domain.data.player.AudioOutputKind
import com.maxrave.domain.data.player.GenericMediaItem
import com.maxrave.domain.data.player.GenericPlaybackParameters
import com.maxrave.domain.data.player.LiveStreamRegistry
import com.maxrave.domain.data.player.PlayerConstants
import com.maxrave.domain.data.player.PlayerError
import com.maxrave.domain.extension.isVideo
import com.maxrave.domain.extension.now
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.mediaservice.player.MediaPlayerInterface
import com.maxrave.domain.mediaservice.player.MediaPlayerListener
import com.maxrave.domain.repository.StreamRepository
import com.maxrave.logger.Logger
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.lastOrNull
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.Path.Companion.toPath
import okio.SYSTEM
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionPortAirPlay
import platform.AVFAudio.AVAudioSessionPortBluetoothA2DP
import platform.AVFAudio.AVAudioSessionPortBluetoothHFP
import platform.AVFAudio.AVAudioSessionPortBluetoothLE
import platform.AVFAudio.AVAudioSessionPortBuiltInSpeaker
import platform.AVFAudio.AVAudioSessionPortCarAudio
import platform.AVFAudio.AVAudioSessionPortDescription
import platform.AVFAudio.AVAudioSessionPortHDMI
import platform.AVFAudio.AVAudioSessionPortHeadphones
import platform.AVFAudio.AVAudioSessionPortUSBAudio
import platform.AVFAudio.currentRoute
import platform.AVFoundation.AVAudioTimePitchAlgorithmSpectral
import platform.AVFoundation.AVPlayer
import platform.AVFoundation.AVPlayerActionAtItemEndAdvance
import platform.AVFoundation.AVPlayerActionAtItemEndNone
import platform.AVFoundation.AVPlayerItem
import platform.AVFoundation.AVPlayerItemDidPlayToEndTimeNotification
import platform.AVFoundation.AVPlayerItemErrorLogEvent
import platform.AVFoundation.AVPlayerItemFailedToPlayToEndTimeNotification
import platform.AVFoundation.AVPlayerItemNewErrorLogEntryNotification
import platform.AVFoundation.AVPlayerItemPlaybackStalledNotification
import platform.AVFoundation.AVPlayerItemStatusFailed
import platform.AVFoundation.AVPlayerItemStatusReadyToPlay
import platform.AVFoundation.AVPlayerStatusFailed
import platform.AVFoundation.AVPlayerTimeControlStatusPaused
import platform.AVFoundation.AVPlayerTimeControlStatusPlaying
import platform.AVFoundation.AVPlayerTimeControlStatusWaitingToPlayAtSpecifiedRate
import platform.AVFoundation.AVQueuePlayer
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.AVURLAssetPreferPreciseDurationAndTimingKey
import platform.AVFoundation.CMTimeRangeValue
import platform.AVFoundation.actionAtItemEnd
import platform.AVFoundation.addPeriodicTimeObserverForInterval
import platform.AVFoundation.automaticallyWaitsToMinimizeStalling
import platform.AVFoundation.currentItem
import platform.AVFoundation.currentTime
import platform.AVFoundation.defaultRate
import platform.AVFoundation.duration
import platform.AVFoundation.errorLog
import platform.AVFoundation.loadedTimeRanges
import platform.AVFoundation.muted
import platform.AVFoundation.pause
import platform.AVFoundation.play
import platform.AVFoundation.playImmediatelyAtRate
import platform.AVFoundation.presentationSize
import platform.AVFoundation.rate
import platform.AVFoundation.reasonForWaitingToPlay
import platform.AVFoundation.removeTimeObserver
import platform.AVFoundation.seekToTime
import platform.AVFoundation.setAudioTimePitchAlgorithm
import platform.AVFoundation.timeControlStatus
import platform.AVFoundation.volume
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.CMTimeMake
import platform.CoreMedia.CMTimeRangeGetEnd
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSURL
import platform.Foundation.NSValue
import platform.darwin.NSObjectProtocol
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import kotlin.concurrent.Volatile
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.random.Random

private const val TAG = "IosAvMediaPlayer"
private const val SEEK_STEP_MS = 5_000L
private const val PREVIOUS_RESTART_THRESHOLD_MS = 3_000L
private const val DEFAULT_AUTO_CROSSFADE_MS = 5_000
private const val CROSSFADE_TICK_MS = 50L
private val RANGE_QUERY_REGEX = Regex("([?&])range=[^&]*(&?)")

/**
 * Native iOS implementation of [MediaPlayerInterface] powered by [AVQueuePlayer] and [AVPlayer].
 *
 * Architecture:
 * - Two [AVQueuePlayer] decks (`deckA` and `deckB`):
 *   1. **Gapless queue transitions**: while crossfade is disabled (or suppressed inside an album /
 *      Listen Together), the pre-resolved next [AVPlayerItem] is queued directly onto [activeDeck]
 *      via `insertItem(nextItem, afterItem = currentItem)` so Apple's [AVQueuePlayer] advances
 *      gaplessly at the sample level.
 *   2. **Equal-power crossfade**: when crossfade is enabled and playback enters the final
 *      `crossfadeDurationMs` window of the current track, [standbyDeck] starts the next track at
 *      `volume = 0f` and ramps up (`sin`) while [activeDeck] ramps down (`cos`), then swaps decks.
 * - Exposes [activeAvPlayer] (`StateFlow<AVPlayer>`) so `MediaPlayerView.ios.kt` can attach an
 *   `AVPlayerLayer` directly to whichever deck is currently active.
 */
@OptIn(ExperimentalForeignApi::class)
class IosAvMediaPlayer(
    private val coroutineScope: CoroutineScope,
    private val dataStoreManager: DataStoreManager,
    private val streamRepository: StreamRepository,
) : MediaPlayerInterface {
    private data class ResolvedPlayable(
        val url: String,
        val isLocalFile: Boolean,
        val isVideo: Boolean,
        val isLive: Boolean,
    )

    private val deckA: AVQueuePlayer = AVQueuePlayer()
    private val deckB: AVQueuePlayer = AVQueuePlayer()

    @Volatile
    private var activeDeck: AVQueuePlayer = deckA

    @Volatile
    private var standbyDeck: AVQueuePlayer = deckB

    private val _activeAvPlayer = MutableStateFlow<AVPlayer>(deckA)

    /** Live [AVPlayer] currently rendering audio/video, consumed by `MediaPlayerView.ios.kt`. */
    val activeAvPlayer: StateFlow<AVPlayer> = _activeAvPlayer.asStateFlow()

    private val _videoAspectRatio = MutableStateFlow<Float?>(null)
    val videoAspectRatio: StateFlow<Float?> = _videoAspectRatio.asStateFlow()

    private val _audioOutputs = MutableStateFlow<List<AudioOutput>>(emptyList())
    override val audioOutputs: StateFlow<List<AudioOutput>> = _audioOutputs.asStateFlow()

    private val listeners = mutableListOf<MediaPlayerListener>()

    private val playlist = mutableListOf<GenericMediaItem>()
    private val shuffleOrder = mutableListOf<Int>()

    @Volatile
    private var currentOrderPos: Int = 0

    @Volatile
    private var currentActivePlayerItem: AVPlayerItem? = null

    @Volatile
    private var queuedNextPlayerItem: AVPlayerItem? = null

    @Volatile
    private var queuedNextOrderPos: Int = -1

    @Volatile
    private var preResolvedNext: Pair<String, ResolvedPlayable>? = null

    private var loadJob: Job? = null
    private var precacheJob: Job? = null
    private var crossfadeJob: Job? = null
    private var statusMonitorJob: Job? = null

    @Volatile
    private var isCrossfadingNow: Boolean = false

    @Volatile
    private var activeDeckFadeGain: Float = 1f

    @Volatile
    private var standbyDeckFadeGain: Float = 0f

    @Volatile
    private var crossfadeEnabled: Boolean = false

    @Volatile
    private var crossfadeDurationMs: Int = DEFAULT_AUTO_CROSSFADE_MS

    @Volatile
    private var retried403ForMediaId: String? = null

    private var observerTokenA: Any? = null
    private var observerTokenB: Any? = null
    private val notificationObservers = mutableListOf<NSObjectProtocol>()

    // Thread-safe snapshot fields read by UI / handler from any coroutine dispatcher.
    @Volatile
    private var snapshotIsPlaying: Boolean = false

    @Volatile
    private var snapshotPositionMs: Long = 0L

    @Volatile
    private var snapshotDurationMs: Long = 0L

    @Volatile
    private var snapshotBufferedPositionMs: Long = 0L

    @Volatile
    private var snapshotBufferedPercentage: Int = 0

    @Volatile
    private var snapshotPlaybackState: Int = PlayerConstants.STATE_IDLE

    @Volatile
    private var internalShuffleEnabled: Boolean = false

    @Volatile
    private var internalRepeatMode: Int = PlayerConstants.REPEAT_MODE_OFF

    @Volatile
    private var internalPlayWhenReady: Boolean = false

    @Volatile
    private var internalPlaybackParameters: GenericPlaybackParameters = GenericPlaybackParameters.DEFAULT

    @Volatile
    private var internalUserVolume: Float = 1f

    @Volatile
    private var internalSleepFadeFactor: Float = 1f

    @Volatile
    override var crossfadeSuppressed: Boolean = false

    @Volatile
    override var albumTrackIds: Set<String> = emptySet()

    @Volatile
    override var skipSilenceEnabled: Boolean = false

    override val audioSessionId: Int = PlayerConstants.AUDIO_SESSION_ID_UNSET

    init {
        IosMediaSessionManager.shared.initialize()
        runOnMain {
            configureDeck(deckA)
            configureDeck(deckB)
            observerTokenA = installPeriodicObserver(deckA)
            observerTokenB = installPeriodicObserver(deckB)
        }
        installItemNotifications()
        refreshAudioOutputs()

        coroutineScope.launch {
            dataStoreManager.crossfadeEnabled.collect { enabled ->
                crossfadeEnabled = (enabled == DataStoreManager.TRUE)
                syncGaplessQueueMode()
            }
        }
        coroutineScope.launch {
            dataStoreManager.crossfadeDuration.collect { dur ->
                crossfadeDurationMs =
                    if (dur == DataStoreManager.CROSSFADE_DURATION_AUTO || dur <= 0) {
                        DEFAULT_AUTO_CROSSFADE_MS
                    } else {
                        dur.coerceIn(1_000, 15_000)
                    }
            }
        }
    }

    private fun runOnMain(block: () -> Unit) {
        dispatch_async(dispatch_get_main_queue()) { block() }
    }

    private fun configureDeck(deck: AVQueuePlayer) {
        deck.actionAtItemEnd = AVPlayerActionAtItemEndAdvance
        deck.automaticallyWaitsToMinimizeStalling = true
        deck.muted = false
        deck.volume = effectiveActiveVolume()
    }

    private fun startDeckPlayback(deck: AVQueuePlayer) {
        IosMediaSessionManager.shared.ensureAudioSessionActive()
        val speed = internalPlaybackParameters.speed.coerceIn(0.25f, 4.0f)
        deck.muted = false
        deck.volume = effectiveActiveVolume()
        deck.defaultRate = speed
        deck.play()
        if (speed != 1.0f) {
            deck.rate = speed
        }
    }

    @Volatile
    private var lastEndedItem: AVPlayerItem? = null

    private fun sameItem(
        a: AVPlayerItem?,
        b: AVPlayerItem?,
    ): Boolean = a != null && b != null && a == b

    private fun completeGaplessAdvance(
        queuedItem: AVPlayerItem,
        queuedPos: Int,
    ) {
        currentOrderPos = queuedPos
        currentActivePlayerItem = queuedItem
        queuedNextPlayerItem = null
        queuedNextOrderPos = -1
        lastEndedItem = null
        snapshotPositionMs = 0L
        snapshotDurationMs = 0L
        retried403ForMediaId = null
        if (internalPlayWhenReady && activeDeck.timeControlStatus() == AVPlayerTimeControlStatusPaused) {
            startDeckPlayback(activeDeck)
        }
        startStatusMonitor(queuedItem)
        val transitioned = currentMediaItem
        Logger.i(TAG, "AVQueuePlayer gapless advance -> ${transitioned?.mediaId}")
        notifyListeners { onMediaItemTransition(transitioned, PlayerConstants.MEDIA_ITEM_TRANSITION_REASON_AUTO) }
        schedulePrecacheNext()
    }

    /**
     * Monitors the active [AVPlayerItem]'s `status` and [AVPlayer.timeControlStatus] on the main
     * dispatcher independently of `addPeriodicTimeObserverForInterval`.
     *
     * Apple's periodic time observer ONLY fires while playback time is advancing — it never fires
     * when an item fails during initial load (`Unknown -> Failed`) or stalls at `0.0s`. Without
     * this monitor, load failures and broken streams would stay stuck silently with no audio and
     * no error toast.
     */
    private fun startStatusMonitor(expectedItem: AVPlayerItem) {
        statusMonitorJob?.cancel()
        statusMonitorJob =
            coroutineScope.launch {
                var waitingTicks = 0
                while (isActive && sameItem(currentActivePlayerItem, expectedItem)) {
                    val deck = activeDeck
                    val item = deck.currentItem

                    // 1. Detect AVQueuePlayer gapless advance to the pre-queued next item even if
                    //    AVPlayerItemDidPlayToEndTimeNotification arrived before/after the swap.
                    val queued = queuedNextPlayerItem
                    val queuedPos = queuedNextOrderPos
                    if (queued != null && queuedPos in 0 until orderedSize() && sameItem(item, queued)) {
                        completeGaplessAdvance(queued, queuedPos)
                        return@launch
                    }

                    // 2. Detect AVQueuePlayer popping a finished item when no next item was pre-queued.
                    if (item == null && snapshotPositionMs > 500L && internalPlayWhenReady) {
                        onActiveItemEnded(expectedItem)
                        return@launch
                    }

                    if (sameItem(item, expectedItem)) {
                        val activeItem = item!!
                        when (activeItem.status) {
                            AVPlayerItemStatusReadyToPlay -> {
                                val durSec = CMTimeGetSeconds(activeItem.duration)
                                if (durSec.isFinite() && durSec > 0.0) {
                                    snapshotDurationMs = (durSec * 1000.0).roundToLong()
                                }
                                if (snapshotPlaybackState == PlayerConstants.STATE_BUFFERING) {
                                    updatePlaybackState(PlayerConstants.STATE_READY)
                                    notifyListeners { onIsLoadingChanged(false) }
                                }
                                val tc = deck.timeControlStatus()
                                val posSec = CMTimeGetSeconds(activeItem.currentTime())
                                if (durSec.isFinite() && durSec > 1.0 && posSec.isFinite() && posSec >= durSec - 0.25 &&
                                    tc == AVPlayerTimeControlStatusPaused && internalPlayWhenReady
                                ) {
                                    onActiveItemEnded(expectedItem)
                                    return@launch
                                }
                                if (internalPlayWhenReady && tc == AVPlayerTimeControlStatusPaused) {
                                    startDeckPlayback(deck)
                                }
                            }

                            AVPlayerItemStatusFailed -> {
                                val err = activeItem.error
                                val events = activeItem.errorLog()?.events?.filterIsInstance<AVPlayerItemErrorLogEvent>().orEmpty()
                                val logDetail =
                                    events
                                        .takeIf { it.isNotEmpty() }
                                        ?.last()
                                        ?.let { " [${it.errorDomain} ${it.errorStatusCode}: ${it.errorComment}]" }
                                        .orEmpty()
                                val errMsg =
                                    if (err != null) {
                                        "${err.domain}(${err.code}): ${err.localizedDescription}$logDetail"
                                    } else {
                                        "AVPlayerItem failed$logDetail"
                                    }
                                handleCurrentItemFailure(activeItem, errMsg)
                                return@launch
                            }
                        }

                        if (deck.status == AVPlayerStatusFailed) {
                            val err = deck.error
                            val errMsg =
                                if (err != null) {
                                    "AVPlayer ${err.domain}(${err.code}): ${err.localizedDescription}"
                                } else {
                                    "AVPlayer failed"
                                }
                            handleCurrentItemFailure(activeItem, errMsg)
                            return@launch
                        }

                        val tc = deck.timeControlStatus()
                        val nowPlayingFlag = (tc == AVPlayerTimeControlStatusPlaying)
                        if (nowPlayingFlag != snapshotIsPlaying) {
                            snapshotIsPlaying = nowPlayingFlag
                            notifyListeners { onIsPlayingChanged(nowPlayingFlag) }
                        }

                        if (nowPlayingFlag) {
                            waitingTicks = 0
                            if (snapshotPlaybackState != PlayerConstants.STATE_READY) {
                                updatePlaybackState(PlayerConstants.STATE_READY)
                                notifyListeners { onIsLoadingChanged(false) }
                            }
                        } else if (internalPlayWhenReady) {
                            waitingTicks++
                            // 20 seconds without entering Playing while playWhenReady is true ->
                            // trigger automatic fresh extraction / surface a real error instead of hanging.
                            if (waitingTicks >= 100) {
                                val reason = deck.reasonForWaitingToPlay ?: "unknown"
                                handleCurrentItemFailure(
                                    activeItem,
                                    "Playback timed out while waiting (status=${activeItem.status}, reason=$reason)",
                                )
                                return@launch
                            }
                        } else {
                            waitingTicks = 0
                        }
                    }
                    delay(200L)
                }
            }
    }

    private fun effectiveBaseVolume(): Float = (internalUserVolume.coerceIn(0f, 1f) * internalSleepFadeFactor.coerceIn(0f, 1f))

    private fun effectiveActiveVolume(): Float = (effectiveBaseVolume() * activeDeckFadeGain).coerceIn(0f, 1f)

    private fun effectiveStandbyVolume(): Float = (effectiveBaseVolume() * standbyDeckFadeGain).coerceIn(0f, 1f)

    private fun applyDeckVolumes() {
        runOnMain {
            activeDeck.volume = effectiveActiveVolume()
            standbyDeck.volume = effectiveStandbyVolume()
        }
    }

    private fun shouldUseCrossfadeForCurrentTrack(): Boolean {
        if (!crossfadeEnabled || crossfadeSuppressed) return false
        if (internalRepeatMode == PlayerConstants.REPEAT_MODE_ONE) return false
        val currentId = currentMediaItem?.mediaId ?: return false
        val nextIdx = peekNextOrderPos() ?: return false
        val nextId = getOrderedItem(nextIdx)?.mediaId ?: return false
        // Preserve seamless gapless transitions inside an album, matching Android & Desktop.
        if (albumTrackIds.isNotEmpty() && currentId in albumTrackIds && nextId in albumTrackIds) {
            return false
        }
        if (LiveStreamRegistry.isLive(currentId) || LiveStreamRegistry.isLive(nextId)) return false
        return true
    }

    private fun syncGaplessQueueMode() {
        runOnMain {
            val useGaplessQueue = !shouldUseCrossfadeForCurrentTrack() && internalRepeatMode != PlayerConstants.REPEAT_MODE_ONE
            activeDeck.actionAtItemEnd = if (useGaplessQueue) AVPlayerActionAtItemEndAdvance else AVPlayerActionAtItemEndNone
            if (!useGaplessQueue) {
                queuedNextPlayerItem?.let { queued ->
                    runCatching { activeDeck.removeItem(queued) }
                }
                queuedNextPlayerItem = null
                queuedNextOrderPos = -1
            }
        }
    }

    private fun installPeriodicObserver(deck: AVQueuePlayer): Any {
        val interval = CMTimeMake(value = 100L, timescale = 1000)
        return deck.addPeriodicTimeObserverForInterval(
            interval = interval,
            queue = dispatch_get_main_queue(),
        ) { time ->
            if (deck != activeDeck) return@addPeriodicTimeObserverForInterval
            val item = deck.currentItem ?: return@addPeriodicTimeObserverForInterval

            // Detect item status transitions (Ready / Failed)
            when (item.status) {
                AVPlayerItemStatusReadyToPlay -> {
                    if (snapshotPlaybackState == PlayerConstants.STATE_BUFFERING) {
                        updatePlaybackState(PlayerConstants.STATE_READY)
                        notifyListeners { onIsLoadingChanged(false) }
                        if (internalPlayWhenReady && deck.timeControlStatus() != AVPlayerTimeControlStatusPlaying &&
                            deck.timeControlStatus() != AVPlayerTimeControlStatusWaitingToPlayAtSpecifiedRate
                        ) {
                            startDeckPlayback(deck)
                        }
                    }
                }

                AVPlayerItemStatusFailed -> {
                    val errMsg = item.error?.localizedDescription ?: "AVPlayerItem failed"
                    handleCurrentItemFailure(item, errMsg)
                    return@addPeriodicTimeObserverForInterval
                }
            }

            // Update playing / buffering state from AVPlayer.timeControlStatus
            val tcStatus = deck.timeControlStatus()
            val nowPlayingFlag = (tcStatus == AVPlayerTimeControlStatusPlaying)
            if (nowPlayingFlag != snapshotIsPlaying) {
                snapshotIsPlaying = nowPlayingFlag
                notifyListeners { onIsPlayingChanged(nowPlayingFlag) }
            }
            if (tcStatus == AVPlayerTimeControlStatusWaitingToPlayAtSpecifiedRate &&
                snapshotPlaybackState == PlayerConstants.STATE_READY
            ) {
                notifyListeners { onIsLoadingChanged(true) }
            } else if (nowPlayingFlag && snapshotPlaybackState != PlayerConstants.STATE_READY) {
                updatePlaybackState(PlayerConstants.STATE_READY)
                notifyListeners { onIsLoadingChanged(false) }
            }

            // Position & duration
            val posSec = CMTimeGetSeconds(time)
            if (posSec.isFinite() && posSec >= 0.0) {
                snapshotPositionMs = (posSec * 1000.0).roundToLong()
            }
            val durSec = CMTimeGetSeconds(item.duration)
            if (durSec.isFinite() && durSec > 0.0) {
                snapshotDurationMs = (durSec * 1000.0).roundToLong()
            }

            // Video aspect ratio (CGSizeZero for audio-only items)
            val aspect =
                item.presentationSize.useContents {
                    if (width > 0.0 && height > 0.0) (width / height).toFloat() else null
                }
            if (aspect != _videoAspectRatio.value) {
                _videoAspectRatio.value = aspect
            }

            // Buffered position
            val ranges = item.loadedTimeRanges
            val lastRange = ranges.lastOrNull() as? NSValue
            if (lastRange != null) {
                val endSec = CMTimeGetSeconds(CMTimeRangeGetEnd(lastRange.CMTimeRangeValue))
                if (endSec.isFinite() && endSec >= 0.0) {
                    snapshotBufferedPositionMs = (endSec * 1000.0).roundToLong()
                    snapshotBufferedPercentage =
                        if (snapshotDurationMs > 0L) {
                            ((snapshotBufferedPositionMs * 100L) / snapshotDurationMs).toInt().coerceIn(0, 100)
                        } else {
                            0
                        }
                }
            }

            // Trigger crossfade when entering the end-of-track crossfade window
            maybeStartCrossfade()
        }
    }

    private fun installItemNotifications() {
        val nc = NSNotificationCenter.defaultCenter
        AVPlayerItemDidPlayToEndTimeNotification?.let { name ->
            val obs =
                nc.addObserverForName(
                    name = name,
                    `object` = null,
                    queue = NSOperationQueue.mainQueue,
                ) { notification ->
                    val endedItem = notification?.`object` as? AVPlayerItem ?: return@addObserverForName
                    if (sameItem(endedItem, currentActivePlayerItem)) {
                        onActiveItemEnded(endedItem)
                    }
                }
            notificationObservers.add(obs)
        }
        AVPlayerItemFailedToPlayToEndTimeNotification?.let { name ->
            val obs =
                nc.addObserverForName(
                    name = name,
                    `object` = null,
                    queue = NSOperationQueue.mainQueue,
                ) { notification ->
                    val failedItem = notification?.`object` as? AVPlayerItem ?: return@addObserverForName
                    if (sameItem(failedItem, currentActivePlayerItem)) {
                        handleCurrentItemFailure(failedItem, failedItem.error?.localizedDescription ?: "Playback stalled")
                    }
                }
            notificationObservers.add(obs)
        }
        AVPlayerItemPlaybackStalledNotification?.let { name ->
            val obs =
                nc.addObserverForName(
                    name = name,
                    `object` = null,
                    queue = NSOperationQueue.mainQueue,
                ) { notification ->
                    val stalledItem = notification?.`object` as? AVPlayerItem ?: return@addObserverForName
                    if (sameItem(stalledItem, currentActivePlayerItem) && internalPlayWhenReady) {
                        Logger.w(TAG, "AVPlayerItem playback stalled — nudging resume")
                        startDeckPlayback(activeDeck)
                    }
                }
            notificationObservers.add(obs)
        }
        AVPlayerItemNewErrorLogEntryNotification?.let { name ->
            val obs =
                nc.addObserverForName(
                    name = name,
                    `object` = null,
                    queue = NSOperationQueue.mainQueue,
                ) { notification ->
                    val errItem = notification?.`object` as? AVPlayerItem ?: return@addObserverForName
                    if (sameItem(errItem, currentActivePlayerItem)) {
                        val events = errItem.errorLog()?.events?.filterIsInstance<AVPlayerItemErrorLogEvent>().orEmpty()
                        val last = events.takeIf { it.isNotEmpty() }?.last()
                        if (last != null) {
                            Logger.w(TAG, "AVPlayerItem errorLog: ${last.errorDomain}(${last.errorStatusCode}) ${last.errorComment}")
                        }
                    }
                }
            notificationObservers.add(obs)
        }
    }

    private fun onActiveItemEnded(endedItem: AVPlayerItem? = currentActivePlayerItem) {
        // If crossfade is already handing off to standbyDeck, let the crossfade finish the swap.
        if (isCrossfadingNow) return
        if (endedItem != null && sameItem(lastEndedItem, endedItem)) return
        lastEndedItem = endedItem

        // Repeat One: rewind to 0 and replay immediately.
        if (internalRepeatMode == PlayerConstants.REPEAT_MODE_ONE) {
            lastEndedItem = null
            seekTo(0L)
            runOnMain {
                startDeckPlayback(activeDeck)
            }
            val current = currentMediaItem
            notifyListeners { onMediaItemTransition(current, PlayerConstants.MEDIA_ITEM_TRANSITION_REASON_REPEAT) }
            return
        }

        // Did AVQueuePlayer already advance gaplessly to our queuedNextPlayerItem?
        val queuedItem = queuedNextPlayerItem
        val queuedPos = queuedNextOrderPos
        if (queuedItem != null && queuedPos in 0 until orderedSize() && sameItem(activeDeck.currentItem, queuedItem)) {
            completeGaplessAdvance(queuedItem, queuedPos)
            return
        }

        // Otherwise advance to next item in play order (or end queue).
        val nextPos = peekNextOrderPos()
        if (nextPos != null) {
            internalPlayWhenReady = true
            transitionToOrderPos(nextPos, startPositionMs = 0L, reason = PlayerConstants.MEDIA_ITEM_TRANSITION_REASON_AUTO)
        } else {
            snapshotIsPlaying = false
            internalPlayWhenReady = false
            updatePlaybackState(PlayerConstants.STATE_ENDED)
            notifyListeners { onIsPlayingChanged(false) }
        }
    }

    private fun handleCurrentItemFailure(
        failedItem: AVPlayerItem,
        message: String,
    ) {
        if (!sameItem(failedItem, currentActivePlayerItem)) return
        statusMonitorJob?.cancel()
        val media = currentMediaItem
        val mediaId = media?.mediaId
        Logger.e(TAG, "AVPlayerItem error for $mediaId: $message")

        // Automatic 1-shot HTTP 403 / expired stream recovery
        if (mediaId != null && retried403ForMediaId != mediaId) {
            retried403ForMediaId = mediaId
            val resumeMs = snapshotPositionMs
            coroutineScope.launch {
                Logger.w(TAG, "Invalidating cached stream for $mediaId and retrying fresh extraction")
                runCatching { streamRepository.invalidateFormat(mediaId.removePrefix(MERGING_DATA_TYPE.VIDEO)) }
                loadCurrentOrderItem(startPositionMs = resumeMs, notifyTransitionReason = null)
            }
            return
        }

        snapshotIsPlaying = false
        updatePlaybackState(PlayerConstants.STATE_IDLE)
        notifyListeners { onIsLoadingChanged(false) }
        notifyListeners { onIsPlayingChanged(false) }
        notifyListeners {
            onPlayerError(
                PlayerError(
                    errorCode = PlayerConstants.ERROR_CODE_TIMEOUT,
                    errorCodeName = "AVPLAYER_ITEM_FAILED",
                    message = message,
                ),
            )
        }
    }

    // ========== Crossfade Engine ==========

    private fun maybeStartCrossfade() {
        if (isCrossfadingNow || !internalPlayWhenReady || !snapshotIsPlaying) return
        if (!shouldUseCrossfadeForCurrentTrack()) return
        val dur = snapshotDurationMs
        val pos = snapshotPositionMs
        val fadeMs = crossfadeDurationMs.toLong()
        if (dur < fadeMs * 2L || pos <= 0L) return
        val remainingMs = dur - pos
        if (remainingMs !in 250L..fadeMs) return

        val nextPos = peekNextOrderPos() ?: return
        val nextMedia = getOrderedItem(nextPos) ?: return
        isCrossfadingNow = true
        notifyListeners { onCrossfadeStateChanged(true) }

        val actualFadeMs = remainingMs.coerceIn(500L, fadeMs)
        crossfadeJob?.cancel()
        crossfadeJob =
            coroutineScope.launch {
                try {
                    val resolved =
                        preResolvedNext?.takeIf { it.first == nextMedia.mediaId }?.second
                            ?: resolvePlayable(nextMedia)
                    if (resolved == null) {
                        cancelCrossfadeInternal(restoreVolume = true)
                        return@launch
                    }

                    val incomingItem = buildPlayerItem(resolved)
                    val incomingDeck = standbyDeck
                    standbyDeckFadeGain = 0f
                    activeDeckFadeGain = 1f

                    runOnMain {
                        incomingDeck.removeAllItems()
                        incomingDeck.actionAtItemEnd = AVPlayerActionAtItemEndNone
                        incomingDeck.muted = false
                        incomingDeck.volume = 0f
                        incomingDeck.insertItem(incomingItem, afterItem = null)
                        IosMediaSessionManager.shared.ensureAudioSessionActive()
                        val speed = internalPlaybackParameters.speed.coerceIn(0.25f, 4.0f)
                        incomingDeck.defaultRate = speed
                        incomingDeck.play()
                        if (speed != 1.0f) {
                            incomingDeck.rate = speed
                        }
                    }

                    val steps = (actualFadeMs / CROSSFADE_TICK_MS).coerceAtLeast(1L)
                    for (step in 1..steps) {
                        if (!isActive || !isCrossfadingNow) return@launch
                        val progress = (step.toDouble() / steps.toDouble()).coerceIn(0.0, 1.0)
                        // Equal-power cosine/sine curve prevents perceived loudness dip mid-crossfade
                        activeDeckFadeGain = cos(progress * PI * 0.5).toFloat()
                        standbyDeckFadeGain = sin(progress * PI * 0.5).toFloat()
                        applyDeckVolumes()
                        delay(CROSSFADE_TICK_MS)
                    }

                    // Swap decks cleanly
                    val oldDeck = activeDeck
                    activeDeck = incomingDeck
                    standbyDeck = oldDeck
                    activeDeckFadeGain = 1f
                    standbyDeckFadeGain = 0f
                    currentOrderPos = nextPos
                    currentActivePlayerItem = incomingItem
                    queuedNextPlayerItem = null
                    queuedNextOrderPos = -1
                    preResolvedNext = null
                    retried403ForMediaId = null
                    snapshotPositionMs = 0L
                    snapshotDurationMs = 0L
                    _activeAvPlayer.value = activeDeck
                    startStatusMonitor(incomingItem)

                    runOnMain {
                        oldDeck.pause()
                        oldDeck.removeAllItems()
                        oldDeck.volume = 0f
                        activeDeck.volume = effectiveActiveVolume()
                        syncGaplessQueueMode()
                    }

                    isCrossfadingNow = false
                    notifyListeners { onCrossfadeStateChanged(false) }
                    notifyListeners { onMediaItemTransition(nextMedia, PlayerConstants.MEDIA_ITEM_TRANSITION_REASON_AUTO) }
                    schedulePrecacheNext()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    Logger.w(TAG, "Crossfade aborted: ${e.message}")
                    cancelCrossfadeInternal(restoreVolume = true)
                }
            }
    }

    private fun cancelCrossfadeInternal(restoreVolume: Boolean) {
        crossfadeJob?.cancel()
        crossfadeJob = null
        val wasCrossfading = isCrossfadingNow
        isCrossfadingNow = false
        activeDeckFadeGain = 1f
        standbyDeckFadeGain = 0f
        runOnMain {
            standbyDeck.pause()
            standbyDeck.removeAllItems()
            standbyDeck.volume = 0f
            if (restoreVolume) {
                activeDeck.volume = effectiveActiveVolume()
            }
        }
        if (wasCrossfading) {
            notifyListeners { onCrossfadeStateChanged(false) }
        }
    }

    // ========== Queue & Loading ==========

    private fun orderedSize(): Int = if (internalShuffleEnabled && shuffleOrder.isNotEmpty()) shuffleOrder.size else playlist.size

    private fun playlistIndexForOrderPos(orderPos: Int): Int =
        if (internalShuffleEnabled && shuffleOrder.isNotEmpty()) {
            shuffleOrder.getOrElse(orderPos) { orderPos }
        } else {
            orderPos
        }

    private fun getOrderedItem(orderPos: Int): GenericMediaItem? {
        val rawIdx = playlistIndexForOrderPos(orderPos)
        return playlist.getOrNull(rawIdx)
    }

    private fun getOrderedList(): List<GenericMediaItem> =
        if (internalShuffleEnabled && shuffleOrder.isNotEmpty()) {
            shuffleOrder.mapNotNull { playlist.getOrNull(it) }
        } else {
            playlist.toList()
        }

    private fun peekNextOrderPos(): Int? {
        val size = orderedSize()
        if (size == 0) return null
        return when {
            currentOrderPos + 1 < size -> currentOrderPos + 1
            internalRepeatMode == PlayerConstants.REPEAT_MODE_ALL -> 0
            else -> null
        }
    }

    private fun peekPreviousOrderPos(): Int? {
        val size = orderedSize()
        if (size == 0) return null
        return when {
            currentOrderPos - 1 >= 0 -> currentOrderPos - 1
            internalRepeatMode == PlayerConstants.REPEAT_MODE_ALL -> size - 1
            else -> null
        }
    }

    private fun rebuildShuffleOrder(anchorPlaylistIndex: Int? = null) {
        shuffleOrder.clear()
        if (playlist.isEmpty()) return
        val indices = playlist.indices.toMutableList()
        if (anchorPlaylistIndex != null && anchorPlaylistIndex in indices) {
            indices.remove(anchorPlaylistIndex)
            indices.shuffle(Random.Default)
            shuffleOrder.add(anchorPlaylistIndex)
            shuffleOrder.addAll(indices)
            currentOrderPos = 0
        } else {
            indices.shuffle(Random.Default)
            shuffleOrder.addAll(indices)
            currentOrderPos = currentOrderPos.coerceIn(0, (shuffleOrder.size - 1).coerceAtLeast(0))
        }
    }

    private fun transitionToOrderPos(
        targetOrderPos: Int,
        startPositionMs: Long,
        reason: Int,
    ) {
        if (targetOrderPos !in 0 until orderedSize()) return
        cancelCrossfadeInternal(restoreVolume = true)
        currentOrderPos = targetOrderPos
        retried403ForMediaId = null
        loadCurrentOrderItem(startPositionMs = startPositionMs, notifyTransitionReason = reason)
    }

    private fun loadCurrentOrderItem(
        startPositionMs: Long,
        notifyTransitionReason: Int?,
    ) {
        loadJob?.cancel()
        precacheJob?.cancel()
        statusMonitorJob?.cancel()
        currentActivePlayerItem = null
        lastEndedItem = null
        val mediaItem = currentMediaItem
        if (mediaItem == null) {
            stop()
            return
        }

        snapshotPositionMs = startPositionMs.coerceAtLeast(0L)
        snapshotDurationMs = 0L
        snapshotBufferedPositionMs = 0L
        snapshotBufferedPercentage = 0
        updatePlaybackState(PlayerConstants.STATE_BUFFERING)
        notifyListeners { onIsLoadingChanged(true) }
        if (notifyTransitionReason != null) {
            notifyListeners { onMediaItemTransition(mediaItem, notifyTransitionReason) }
        }

        loadJob =
            coroutineScope.launch {
                val resolved =
                    preResolvedNext?.takeIf { it.first == mediaItem.mediaId }?.second
                        ?: resolvePlayable(mediaItem)
                preResolvedNext = null

                if (resolved == null) {
                    Logger.e(TAG, "Failed to resolve stream URL for ${mediaItem.mediaId}")
                    updatePlaybackState(PlayerConstants.STATE_IDLE)
                    notifyListeners { onIsLoadingChanged(false) }
                    notifyListeners {
                        onPlayerError(
                            PlayerError(
                                errorCode = PlayerConstants.ERROR_CODE_TIMEOUT,
                                errorCodeName = "STREAM_RESOLUTION_FAILED",
                                message = "Unable to resolve stream URL for ${mediaItem.mediaId}",
                            ),
                        )
                    }
                    return@launch
                }

                Logger.i(
                    TAG,
                    "Loading AVPlayerItem for ${mediaItem.mediaId} (hls=${resolved.url.contains(".m3u8")}, local=${resolved.isLocalFile}, live=${resolved.isLive})",
                )
                val item = buildPlayerItem(resolved)
                currentActivePlayerItem = item
                queuedNextPlayerItem = null
                queuedNextOrderPos = -1

                runOnMain {
                    activeDeck.pause()
                    activeDeck.removeAllItems()
                    activeDeckFadeGain = 1f
                    activeDeck.muted = false
                    activeDeck.volume = effectiveActiveVolume()
                    activeDeck.defaultRate = internalPlaybackParameters.speed.coerceIn(0.25f, 4.0f)
                    syncGaplessQueueMode()
                    activeDeck.insertItem(item, afterItem = null)
                    _activeAvPlayer.value = activeDeck

                    if (startPositionMs > 0L) {
                        val zero = CMTimeMake(0L, 1000)
                        val target = CMTimeMake(startPositionMs, 1000)
                        activeDeck.seekToTime(target, toleranceBefore = zero, toleranceAfter = zero) { _ ->
                            if (internalPlayWhenReady) {
                                startDeckPlayback(activeDeck)
                            }
                        }
                    } else if (internalPlayWhenReady) {
                        startDeckPlayback(activeDeck)
                    }
                }

                startStatusMonitor(item)
                schedulePrecacheNext()
            }
    }

    private fun schedulePrecacheNext() {
        precacheJob?.cancel()
        val nextPos = peekNextOrderPos() ?: return
        val nextMedia = getOrderedItem(nextPos) ?: return
        precacheJob =
            coroutineScope.launch {
                delay(400L)
                val resolved = resolvePlayable(nextMedia) ?: return@launch
                preResolvedNext = nextMedia.mediaId to resolved

                // If gapless queue mode is active (crossfade disabled), enqueue directly onto AVQueuePlayer!
                if (!shouldUseCrossfadeForCurrentTrack() && internalRepeatMode != PlayerConstants.REPEAT_MODE_ONE) {
                    val nextItem = buildPlayerItem(resolved)
                    runOnMain {
                        val currentItem = activeDeck.currentItem
                        if (sameItem(currentItem, currentActivePlayerItem)) {
                            queuedNextPlayerItem?.let { old -> runCatching { activeDeck.removeItem(old) } }
                            if (activeDeck.canInsertItem(nextItem, afterItem = currentItem)) {
                                activeDeck.insertItem(nextItem, afterItem = currentItem)
                                queuedNextPlayerItem = nextItem
                                queuedNextOrderPos = nextPos
                                Logger.d(TAG, "Queued gapless next item on AVQueuePlayer: ${nextMedia.mediaId}")
                            }
                        }
                    }
                }
            }
    }

    private fun buildPlayerItem(resolved: ResolvedPlayable): AVPlayerItem {
        val nsUrl =
            if (resolved.isLocalFile) {
                NSURL.fileURLWithPath(resolved.url)
            } else {
                val cleaned = sanitizeUrlForAvPlayer(resolved.url)
                NSURL.URLWithString(cleaned)
                    ?: NSURL.URLWithString(
                        cleaned
                            .replace(" ", "%20")
                            .replace("|", "%7C")
                            .replace("[", "%5B")
                            .replace("]", "%5D"),
                    )
                    ?: NSURL.fileURLWithPath(resolved.url)
            }
        val options = mapOf<Any?, Any?>(AVURLAssetPreferPreciseDurationAndTimingKey to resolved.isLocalFile)
        val asset = AVURLAsset.URLAssetWithURL(nsUrl, options = options)
        return AVPlayerItem.playerItemWithAsset(asset).apply {
            setAudioTimePitchAlgorithm(AVAudioTimePitchAlgorithmSpectral)
        }
    }

    /**
     * Strips any `&range=0-...` query parameter before passing a `googlevideo.com` URL to
     * [AVURLAsset], so AVPlayer's own `Range: bytes=...` HTTP requests receive `206 Partial Content`
     * for instant start and byte-accurate seeking.
     */
    private fun sanitizeUrlForAvPlayer(rawUrl: String): String {
        if (rawUrl.contains(".m3u8")) return rawUrl
        return rawUrl
            .replace(RANGE_QUERY_REGEX) { match ->
                val lead = match.groupValues[1]
                val trail = match.groupValues[2]
                when {
                    lead == "?" && trail == "&" -> "?"
                    lead == "&" && trail == "&" -> "&"
                    else -> ""
                }
            }.trimEnd('?', '&')
    }

    private fun isAvFoundationPlayableUrl(url: String): Boolean =
        url.contains(".m3u8") ||
            url.contains("itag=18") ||
            url.contains("itag=22") ||
            url.contains("/itag/18/") ||
            url.contains("/itag/22/")

    private suspend fun resolvePlayable(mediaItem: GenericMediaItem): ResolvedPlayable? =
        withContext(Dispatchers.IO) {
            val rawUri = mediaItem.uri
            val videoId = mediaItem.mediaId.removePrefix(MERGING_DATA_TYPE.VIDEO)

            // 1. Direct HTTP(S) / file URI (e.g. SoundCloud or local file URI)
            if (!rawUri.isNullOrBlank()) {
                when {
                    rawUri.startsWith("file://") -> {
                        return@withContext ResolvedPlayable(
                            url = rawUri.removePrefix("file://"),
                            isLocalFile = true,
                            isVideo = mediaItem.isVideo(),
                            isLive = false,
                        )
                    }

                    rawUri.startsWith("/") && FileSystem.SYSTEM.exists(rawUri.toPath()) -> {
                        return@withContext ResolvedPlayable(
                            url = rawUri,
                            isLocalFile = true,
                            isVideo = mediaItem.isVideo(),
                            isLive = false,
                        )
                    }

                    rawUri.startsWith("http://") || rawUri.startsWith("https://") -> {
                        return@withContext ResolvedPlayable(
                            url = rawUri,
                            isLocalFile = false,
                            isVideo = mediaItem.isVideo(),
                            isLive = rawUri.contains(".m3u8"),
                        )
                    }
                }
            }

            // 2. Local downloaded file under Documents/Downloads
            val downloadsDir = (documentDirectory() + "/Downloads").toPath()
            if (FileSystem.SYSTEM.exists(downloadsDir)) {
                val localMatch =
                    runCatching {
                        FileSystem.SYSTEM.list(downloadsDir).firstOrNull { path ->
                            path.name.contains(videoId) && !path.name.endsWith(".jpg") &&
                                (FileSystem.SYSTEM.metadataOrNull(path)?.size ?: 0L) > 0L
                        }
                    }.getOrNull()
                if (localMatch != null) {
                    return@withContext ResolvedPlayable(
                        url = localMatch.toString(),
                        isLocalFile = true,
                        isVideo = false,
                        isLive = false,
                    )
                }
            }

            val shouldWatchVideo =
                mediaItem.isVideo() &&
                    dataStoreManager.watchVideoInsteadOfPlayingAudio.first() == DataStoreManager.TRUE

            // 3. Live broadcast HLS
            if (LiveStreamRegistry.isLive(videoId)) {
                val liveUrl =
                    streamRepository
                        .getStream(
                            dataStoreManager = dataStoreManager,
                            videoId = videoId,
                            isDownloading = false,
                            isVideo = shouldWatchVideo,
                        ).lastOrNull()
                if (!liveUrl.isNullOrEmpty()) {
                    return@withContext ResolvedPlayable(
                        url = liveUrl,
                        isLocalFile = false,
                        isVideo = shouldWatchVideo,
                        isLive = true,
                    )
                }
            }

            // 4. Cached NewFormatEntity — only reuse AVFoundation-native HLS (.m3u8) or
            // non-fragmented progressive MP4 (itag 18/22), never stale `ftypdash` itag 140/139/141.
            streamRepository.getNewFormat(videoId).lastOrNull()?.let { format ->
                val candidateUrl = if (shouldWatchVideo) format.videoUrl else format.audioUrl
                if (!candidateUrl.isNullOrEmpty() && isAvFoundationPlayableUrl(candidateUrl) && format.expiredTime > now()) {
                    val is403 = streamRepository.is403Url(candidateUrl).firstOrNull() != false
                    if (!is403) {
                        Logger.d(TAG, "Using cached AVFoundation-compatible format for $videoId")
                        return@withContext ResolvedPlayable(
                            url = candidateUrl,
                            isLocalFile = false,
                            isVideo = shouldWatchVideo,
                            isLive = false,
                        )
                    }
                }
            }

            // 5. Fresh stream extraction via StreamRepositoryImpl + Extractor.ios
            val freshUrl =
                streamRepository
                    .getStream(
                        dataStoreManager = dataStoreManager,
                        videoId = videoId,
                        isDownloading = false,
                        isVideo = shouldWatchVideo,
                    ).lastOrNull()

            if (!freshUrl.isNullOrEmpty()) {
                return@withContext ResolvedPlayable(
                    url = freshUrl,
                    isLocalFile = false,
                    isVideo = shouldWatchVideo,
                    isLive = LiveStreamRegistry.isLive(videoId),
                )
            }
            null
        }

    // ========== MediaPlayerInterface Implementation ==========

    override fun play() {
        internalPlayWhenReady = true
        IosMediaSessionManager.shared.ensureAudioSessionActive()
        if (currentActivePlayerItem == null && orderedSize() > 0) {
            if (loadJob?.isActive != true) {
                loadCurrentOrderItem(startPositionMs = snapshotPositionMs, notifyTransitionReason = null)
            }
            return
        }
        if (snapshotPlaybackState == PlayerConstants.STATE_ENDED) {
            seekTo(0L)
        }
        runOnMain {
            startDeckPlayback(activeDeck)
        }
    }

    override fun pause() {
        internalPlayWhenReady = false
        cancelCrossfadeInternal(restoreVolume = true)
        runOnMain {
            activeDeck.pause()
        }
        if (snapshotIsPlaying) {
            snapshotIsPlaying = false
            notifyListeners { onIsPlayingChanged(false) }
        }
    }

    override fun stop() {
        internalPlayWhenReady = false
        loadJob?.cancel()
        precacheJob?.cancel()
        statusMonitorJob?.cancel()
        cancelCrossfadeInternal(restoreVolume = false)
        currentActivePlayerItem = null
        queuedNextPlayerItem = null
        queuedNextOrderPos = -1
        preResolvedNext = null
        snapshotIsPlaying = false
        snapshotPositionMs = 0L
        snapshotDurationMs = 0L
        snapshotBufferedPositionMs = 0L
        snapshotBufferedPercentage = 0
        runOnMain {
            activeDeck.pause()
            activeDeck.removeAllItems()
            standbyDeck.pause()
            standbyDeck.removeAllItems()
        }
        updatePlaybackState(PlayerConstants.STATE_IDLE)
        notifyListeners { onIsPlayingChanged(false) }
    }

    override fun seekTo(positionMs: Long) {
        val clamped =
            if (snapshotDurationMs > 0L) {
                positionMs.coerceIn(0L, snapshotDurationMs)
            } else {
                positionMs.coerceAtLeast(0L)
            }
        cancelCrossfadeInternal(restoreVolume = true)
        snapshotPositionMs = clamped
        runOnMain {
            val zero = CMTimeMake(0L, 1000)
            val target = CMTimeMake(clamped, 1000)
            activeDeck.seekToTime(target, toleranceBefore = zero, toleranceAfter = zero) { _ -> }
        }
        notifyListeners { onSeeked(clamped) }
    }

    override fun seekTo(
        mediaItemIndex: Int,
        positionMs: Long,
    ) {
        if (mediaItemIndex !in 0 until orderedSize()) return
        if (mediaItemIndex == currentOrderPos && currentActivePlayerItem != null) {
            seekTo(positionMs)
        } else {
            transitionToOrderPos(
                targetOrderPos = mediaItemIndex,
                startPositionMs = positionMs.coerceAtLeast(0L),
                reason = PlayerConstants.MEDIA_ITEM_TRANSITION_REASON_SEEK,
            )
        }
    }

    override fun seekBack() {
        seekTo((snapshotPositionMs - SEEK_STEP_MS).coerceAtLeast(0L))
    }

    override fun seekForward() {
        val next = snapshotPositionMs + SEEK_STEP_MS
        seekTo(if (snapshotDurationMs > 0L) next.coerceAtMost(snapshotDurationMs) else next)
    }

    override fun seekToNext() {
        val nextPos = peekNextOrderPos() ?: return
        transitionToOrderPos(nextPos, startPositionMs = 0L, reason = PlayerConstants.MEDIA_ITEM_TRANSITION_REASON_SEEK)
    }

    override fun seekToPrevious() {
        if (snapshotPositionMs > PREVIOUS_RESTART_THRESHOLD_MS) {
            seekTo(0L)
            return
        }
        seekToPreviousMediaItem()
    }

    override fun seekToPreviousMediaItem() {
        val prevPos = peekPreviousOrderPos()
        if (prevPos != null) {
            transitionToOrderPos(prevPos, startPositionMs = 0L, reason = PlayerConstants.MEDIA_ITEM_TRANSITION_REASON_SEEK)
        } else {
            seekTo(0L)
        }
    }

    override fun prepare() {
        if (currentActivePlayerItem == null && loadJob?.isActive != true && orderedSize() > 0) {
            loadCurrentOrderItem(startPositionMs = snapshotPositionMs, notifyTransitionReason = null)
        }
    }

    override fun setMediaItem(mediaItem: GenericMediaItem) {
        cancelCrossfadeInternal(restoreVolume = true)
        playlist.clear()
        playlist.add(mediaItem)
        if (internalShuffleEnabled) {
            rebuildShuffleOrder(anchorPlaylistIndex = 0)
        } else {
            currentOrderPos = 0
        }
        notifyListeners { onTimelineChanged(getOrderedList(), "setMediaItem") }
        loadCurrentOrderItem(
            startPositionMs = 0L,
            notifyTransitionReason = PlayerConstants.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED,
        )
    }

    override fun addMediaItem(mediaItem: GenericMediaItem) {
        val wasEmpty = playlist.isEmpty()
        playlist.add(mediaItem)
        val newRawIdx = playlist.lastIndex
        if (internalShuffleEnabled) {
            if (shuffleOrder.isEmpty()) {
                shuffleOrder.add(newRawIdx)
            } else {
                val insertAt =
                    if (currentOrderPos + 1 <= shuffleOrder.size) {
                        Random.nextInt(currentOrderPos + 1, shuffleOrder.size + 1)
                    } else {
                        shuffleOrder.size
                    }
                shuffleOrder.add(insertAt, newRawIdx)
            }
        }
        notifyListeners { onTimelineChanged(getOrderedList(), "addMediaItem") }
        if (wasEmpty) {
            currentOrderPos = 0
            if (internalPlayWhenReady) {
                loadCurrentOrderItem(
                    startPositionMs = 0L,
                    notifyTransitionReason = PlayerConstants.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED,
                )
            }
        } else {
            schedulePrecacheNext()
        }
    }

    override fun addMediaItem(
        index: Int,
        mediaItem: GenericMediaItem,
    ) {
        val clamped = index.coerceIn(0, playlist.size)
        val wasEmpty = playlist.isEmpty()
        val currentRaw = if (!wasEmpty) playlistIndexForOrderPos(currentOrderPos) else 0
        playlist.add(clamped, mediaItem)
        if (internalShuffleEnabled) {
            for (i in shuffleOrder.indices) {
                if (shuffleOrder[i] >= clamped) shuffleOrder[i] = shuffleOrder[i] + 1
            }
            val insertOrderPos = (currentOrderPos + 1).coerceAtMost(shuffleOrder.size)
            shuffleOrder.add(insertOrderPos, clamped)
        } else if (!wasEmpty && clamped <= currentRaw) {
            currentOrderPos = (currentOrderPos + 1).coerceAtMost(playlist.lastIndex)
        }
        notifyListeners { onTimelineChanged(getOrderedList(), "addMediaItemAtIndex") }
        if (wasEmpty && internalPlayWhenReady) {
            currentOrderPos = 0
            loadCurrentOrderItem(
                startPositionMs = 0L,
                notifyTransitionReason = PlayerConstants.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED,
            )
        } else {
            schedulePrecacheNext()
        }
    }

    override fun removeMediaItem(index: Int) {
        if (index !in 0 until orderedSize()) return
        val removingCurrent = (index == currentOrderPos)
        val rawIndex = playlistIndexForOrderPos(index)
        if (rawIndex !in playlist.indices) return
        playlist.removeAt(rawIndex)

        if (internalShuffleEnabled) {
            shuffleOrder.removeAt(index)
            for (i in shuffleOrder.indices) {
                if (shuffleOrder[i] > rawIndex) shuffleOrder[i] = shuffleOrder[i] - 1
            }
        }

        if (playlist.isEmpty()) {
            currentOrderPos = 0
            stop()
            notifyListeners { onTimelineChanged(emptyList(), "removeMediaItem") }
            return
        }

        if (index < currentOrderPos) {
            currentOrderPos--
        } else if (currentOrderPos >= orderedSize()) {
            currentOrderPos = orderedSize() - 1
        }

        notifyListeners { onTimelineChanged(getOrderedList(), "removeMediaItem") }
        if (removingCurrent) {
            loadCurrentOrderItem(
                startPositionMs = 0L,
                notifyTransitionReason = PlayerConstants.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED,
            )
        } else {
            schedulePrecacheNext()
        }
    }

    override fun removeMediaItems(
        fromIndex: Int,
        toIndex: Int,
        onRemoved: (removedIds: List<String>) -> Unit,
    ) {
        val start = fromIndex.coerceAtLeast(0)
        val end = toIndex.coerceAtMost(orderedSize())
        if (start >= end || currentOrderPos in start until end) {
            onRemoved(emptyList())
            return
        }
        val removedIds = mutableListOf<String>()
        for (pos in (end - 1) downTo start) {
            val rawIdx = playlistIndexForOrderPos(pos)
            val removed = playlist.removeAt(rawIdx)
            removedIds.add(0, removed.mediaId)
            if (internalShuffleEnabled) {
                shuffleOrder.removeAt(pos)
                for (i in shuffleOrder.indices) {
                    if (shuffleOrder[i] > rawIdx) shuffleOrder[i] = shuffleOrder[i] - 1
                }
            }
        }
        if (end <= currentOrderPos) {
            currentOrderPos -= (end - start)
        }
        onRemoved(removedIds)
        notifyListeners { onTimelineChanged(getOrderedList(), "removeMediaItems") }
        schedulePrecacheNext()
    }

    override fun moveMediaItem(
        fromIndex: Int,
        toIndex: Int,
    ) {
        if (fromIndex !in playlist.indices || toIndex !in playlist.indices || fromIndex == toIndex) return
        val currentItemRef = currentMediaItem
        val moved = playlist.removeAt(fromIndex)
        playlist.add(toIndex, moved)
        if (internalShuffleEnabled) {
            val anchor = currentItemRef?.let { playlist.indexOf(it) }?.takeIf { it >= 0 }
            rebuildShuffleOrder(anchorPlaylistIndex = anchor)
        } else if (currentItemRef != null) {
            val newIdx = playlist.indexOf(currentItemRef)
            if (newIdx >= 0) currentOrderPos = newIdx
        }
        notifyListeners { onTimelineChanged(getOrderedList(), "moveMediaItem") }
        schedulePrecacheNext()
    }

    override fun moveShuffledItem(
        fromShuffledIndex: Int,
        toShuffledIndex: Int,
    ) {
        if (!internalShuffleEnabled) return
        if (fromShuffledIndex !in shuffleOrder.indices || toShuffledIndex !in shuffleOrder.indices || fromShuffledIndex == toShuffledIndex) return
        val currentRaw = shuffleOrder.getOrNull(currentOrderPos)
        val moved = shuffleOrder.removeAt(fromShuffledIndex)
        shuffleOrder.add(toShuffledIndex, moved)
        if (currentRaw != null) {
            val updatedPos = shuffleOrder.indexOf(currentRaw)
            if (updatedPos >= 0) currentOrderPos = updatedPos
        }
        notifyListeners { onTimelineChanged(getOrderedList(), "moveShuffledItem") }
        schedulePrecacheNext()
    }

    override fun clearMediaItems() {
        playlist.clear()
        shuffleOrder.clear()
        currentOrderPos = 0
        stop()
        notifyListeners { onTimelineChanged(emptyList(), "clearMediaItems") }
    }

    override fun replaceMediaItem(
        index: Int,
        mediaItem: GenericMediaItem,
    ) {
        val rawIndex = playlistIndexForOrderPos(index)
        if (rawIndex !in playlist.indices) return
        playlist[rawIndex] = mediaItem
        notifyListeners { onTimelineChanged(getOrderedList(), "replaceMediaItem") }
    }

    override fun getMediaItemAt(index: Int): GenericMediaItem? = getOrderedItem(index)

    override fun getCurrentMediaTimeLine(): List<GenericMediaItem> = getOrderedList()

    override fun getUnshuffledIndex(shuffledIndex: Int): Int = playlistIndexForOrderPos(shuffledIndex)

    override val isPlaying: Boolean
        get() = snapshotIsPlaying

    override val currentPosition: Long
        get() = snapshotPositionMs

    override val duration: Long
        get() = snapshotDurationMs

    override val bufferedPosition: Long
        get() = snapshotBufferedPositionMs

    override val bufferedPercentage: Int
        get() = snapshotBufferedPercentage

    override val currentMediaItem: GenericMediaItem?
        get() = getOrderedItem(currentOrderPos)

    override val currentMediaItemIndex: Int
        get() = currentOrderPos

    override val mediaItemCount: Int
        get() = orderedSize()

    override val contentPosition: Long
        get() = snapshotPositionMs

    override val playbackState: Int
        get() = snapshotPlaybackState

    override fun hasNextMediaItem(): Boolean = peekNextOrderPos() != null

    override fun hasPreviousMediaItem(): Boolean = peekPreviousOrderPos() != null

    override var shuffleModeEnabled: Boolean
        get() = internalShuffleEnabled
        set(value) {
            if (internalShuffleEnabled == value) return
            val currentRaw = playlistIndexForOrderPos(currentOrderPos)
            internalShuffleEnabled = value
            if (value) {
                rebuildShuffleOrder(anchorPlaylistIndex = currentRaw.takeIf { it in playlist.indices })
            } else {
                shuffleOrder.clear()
                currentOrderPos = currentRaw.coerceIn(0, (playlist.size - 1).coerceAtLeast(0))
            }
            val ordered = getOrderedList()
            notifyListeners { onShuffleModeEnabledChanged(value, ordered) }
            notifyListeners { onTimelineChanged(ordered, "shuffleChanged") }
            schedulePrecacheNext()
        }

    override var repeatMode: Int
        get() = internalRepeatMode
        set(value) {
            if (internalRepeatMode == value) return
            internalRepeatMode = value
            syncGaplessQueueMode()
            notifyListeners { onRepeatModeChanged(value) }
            schedulePrecacheNext()
        }

    override var playWhenReady: Boolean
        get() = internalPlayWhenReady
        set(value) {
            if (value) play() else pause()
        }

    override var playbackParameters: GenericPlaybackParameters
        get() = internalPlaybackParameters
        set(value) {
            internalPlaybackParameters = value
            val clampedSpeed = value.speed.coerceIn(0.25f, 4.0f)
            runOnMain {
                activeDeck.currentItem?.setAudioTimePitchAlgorithm(AVAudioTimePitchAlgorithmSpectral)
                activeDeck.defaultRate = clampedSpeed
                if (snapshotIsPlaying) {
                    activeDeck.rate = clampedSpeed
                }
            }
        }

    override var volume: Float
        get() = internalUserVolume
        set(value) {
            val clamped = value.coerceIn(0f, 1f)
            internalUserVolume = clamped
            applyDeckVolumes()
            notifyListeners { onVolumeChanged(clamped) }
        }

    override var sleepFadeFactor: Float
        get() = internalSleepFadeFactor
        set(value) {
            internalSleepFadeFactor = value.coerceIn(0f, 1f)
            applyDeckVolumes()
        }

    override fun refreshAudioOutputs() {
        runOnMain {
            val outputs =
                AVAudioSession
                    .sharedInstance()
                    .currentRoute
                    .outputs
                    .filterIsInstance<AVAudioSessionPortDescription>()
                    .map { port ->
                        val kind =
                            when (port.portType) {
                                AVAudioSessionPortBuiltInSpeaker -> AudioOutputKind.DEVICE_SPEAKER
                                AVAudioSessionPortHeadphones -> AudioOutputKind.WIRED
                                AVAudioSessionPortBluetoothA2DP,
                                AVAudioSessionPortBluetoothHFP,
                                AVAudioSessionPortBluetoothLE,
                                -> AudioOutputKind.BLUETOOTH
                                AVAudioSessionPortUSBAudio -> AudioOutputKind.USB
                                AVAudioSessionPortHDMI -> AudioOutputKind.HDMI
                                AVAudioSessionPortAirPlay,
                                AVAudioSessionPortCarAudio,
                                -> AudioOutputKind.OTHER
                                else -> AudioOutputKind.OTHER
                            }
                        AudioOutput(
                            id = port.UID,
                            name = port.portName,
                            kind = kind,
                            isActive = true,
                        )
                    }
            _audioOutputs.value = outputs
        }
    }

    override fun addListener(listener: MediaPlayerListener) {
        if (!listeners.contains(listener)) {
            listeners.add(listener)
        }
    }

    override fun removeListener(listener: MediaPlayerListener) {
        listeners.remove(listener)
    }

    override fun release() {
        stop()
        val nc = NSNotificationCenter.defaultCenter
        notificationObservers.forEach { nc.removeObserver(it) }
        notificationObservers.clear()
        runOnMain {
            observerTokenA?.let { deckA.removeTimeObserver(it) }
            observerTokenB?.let { deckB.removeTimeObserver(it) }
            observerTokenA = null
            observerTokenB = null
        }
        listeners.clear()
    }

    private fun updatePlaybackState(newState: Int) {
        if (snapshotPlaybackState == newState) return
        snapshotPlaybackState = newState
        notifyListeners { onPlaybackStateChanged(newState) }
    }

    private fun notifyListeners(action: MediaPlayerListener.() -> Unit) {
        val snapshot = listeners.toList()
        snapshot.forEach { listener ->
            runCatching { listener.action() }
                .onFailure { Logger.w(TAG, "Listener callback failed: ${it.message}") }
        }
    }
}
