package com.maxrave.data.mediaservice.ios

import com.maxrave.ktorext.getEngine
import com.maxrave.logger.Logger
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.readRawBytes
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionCategoryPlayback
import platform.AVFAudio.AVAudioSessionInterruptionNotification
import platform.AVFAudio.AVAudioSessionInterruptionOptionKey
import platform.AVFAudio.AVAudioSessionInterruptionOptionShouldResume
import platform.AVFAudio.AVAudioSessionInterruptionTypeBegan
import platform.AVFAudio.AVAudioSessionInterruptionTypeEnded
import platform.AVFAudio.AVAudioSessionInterruptionTypeKey
import platform.AVFAudio.AVAudioSessionModeDefault
import platform.AVFAudio.AVAudioSessionRouteChangeNotification
import platform.AVFAudio.AVAudioSessionRouteChangeReasonKey
import platform.AVFAudio.AVAudioSessionRouteChangeReasonOldDeviceUnavailable
import platform.AVFAudio.setActive
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNumber
import platform.Foundation.NSOperationQueue
import platform.Foundation.dataWithBytes
import platform.MediaPlayer.MPChangePlaybackPositionCommandEvent
import platform.MediaPlayer.MPMediaItemArtwork
import platform.MediaPlayer.MPMediaItemPropertyAlbumTitle
import platform.MediaPlayer.MPMediaItemPropertyArtist
import platform.MediaPlayer.MPMediaItemPropertyArtwork
import platform.MediaPlayer.MPMediaItemPropertyPlaybackDuration
import platform.MediaPlayer.MPMediaItemPropertyTitle
import platform.MediaPlayer.MPNowPlayingInfoCenter
import platform.MediaPlayer.MPNowPlayingInfoPropertyDefaultPlaybackRate
import platform.MediaPlayer.MPNowPlayingInfoPropertyElapsedPlaybackTime
import platform.MediaPlayer.MPNowPlayingInfoPropertyPlaybackQueueCount
import platform.MediaPlayer.MPNowPlayingInfoPropertyPlaybackQueueIndex
import platform.MediaPlayer.MPNowPlayingInfoPropertyPlaybackRate
import platform.MediaPlayer.MPNowPlayingPlaybackStatePaused
import platform.MediaPlayer.MPNowPlayingPlaybackStatePlaying
import platform.MediaPlayer.MPNowPlayingPlaybackStateStopped
import platform.MediaPlayer.MPRemoteCommand
import platform.MediaPlayer.MPRemoteCommandCenter
import platform.MediaPlayer.MPRemoteCommandHandlerStatusCommandFailed
import platform.MediaPlayer.MPRemoteCommandHandlerStatusSuccess
import platform.UIKit.UIImage
import platform.darwin.NSObjectProtocol
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import kotlin.concurrent.Volatile

private const val TAG = "IosMediaSession"
private const val MAX_ARTWORK_CACHE = 16

data class IosNowPlayingInfo(
    val title: String,
    val artist: String,
    val album: String = "",
    val durationSeconds: Double = 0.0,
    val elapsedTimeSeconds: Double = 0.0,
    val playbackRate: Double = 1.0,
    val defaultRate: Double = 1.0,
    val artworkUrl: String? = null,
    val queueIndex: Int = 0,
    val queueCount: Int = 0,
)

interface IosRemoteCommandListener {
    fun onPlay()

    fun onPause()

    fun onTogglePlayPause()

    fun onStop()

    fun onNextTrack()

    fun onPreviousTrack()

    fun onSeekForward()

    fun onSeekBackward()

    fun onChangePlaybackPosition(positionSeconds: Double)

    fun onAudioInterruptionBegan() {}

    fun onAudioInterruptionEnded(shouldResume: Boolean) {}

    fun onAudioRouteOldDeviceUnavailable() {}
}

/**
 * Owns iOS system audio integration:
 * 1. [AVAudioSession] configured with `.playback` category + `.default` mode so audio continues
 *    uninterrupted when the screen locks or the app moves to the background, plus phone-call/Siri
 *    interruption recovery and AirPods/headphone unplug auto-pause.
 * 2. [MPNowPlayingInfoCenter] metadata, live elapsed time/rate, playback state, and Lock Screen /
 *    Dynamic Island / Control Center album cover artwork fetched via `ktor-client-darwin`.
 * 3. [MPRemoteCommandCenter] transport & scrubbing controls (Lock Screen, Control Center, AirPods,
 *    CarPlay / Bluetooth headsets).
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
class IosMediaSessionManager private constructor() {
    companion object {
        val shared: IosMediaSessionManager by lazy { IosMediaSessionManager() }
    }

    @Volatile
    private var initialized = false

    @Volatile
    private var listener: IosRemoteCommandListener? = null

    @Volatile
    private var currentArtworkUrl: String? = null

    private var currentArtwork: MPMediaItemArtwork? = null
    private val artworkCache = LinkedHashMap<String, MPMediaItemArtwork>()

    private val commandTokens = mutableListOf<Pair<MPRemoteCommand, Any>>()
    private val notificationObservers = mutableListOf<NSObjectProtocol>()

    private val artworkHttpClient by lazy { HttpClient(getEngine()) }

    private fun runOnMain(block: () -> Unit) {
        dispatch_async(dispatch_get_main_queue()) { block() }
    }

    /**
     * Configures [AVAudioSession] `.playback` and registers remote commands & audio notifications.
     * Safe to call repeatedly.
     */
    fun initialize(): Boolean {
        configurePlaybackAudioSession(activate = false)
        if (initialized) return true
        initialized = true
        registerAudioSessionNotifications()
        runOnMain { registerRemoteCommands() }
        Logger.i(TAG, "Initialized AVAudioSession(.playback), MPNowPlayingInfoCenter & MPRemoteCommandCenter")
        return true
    }

    /**
     * Ensures [AVAudioSession] has `.playback` category and activates it right before playback starts.
     */
    fun ensureAudioSessionActive(): Boolean = configurePlaybackAudioSession(activate = true)

    private fun configurePlaybackAudioSession(activate: Boolean): Boolean =
        memScoped {
            val session = AVAudioSession.sharedInstance()
            val categoryErr = alloc<ObjCObjectVar<NSError?>>()
            val catOk =
                session.setCategory(
                    category = AVAudioSessionCategoryPlayback,
                    mode = AVAudioSessionModeDefault,
                    options = 0uL,
                    error = categoryErr.ptr,
                )
            if (!catOk) {
                Logger.w(TAG, "AVAudioSession.setCategory(.playback) failed: ${categoryErr.value?.localizedDescription}")
            }
            if (!activate) return@memScoped catOk
            val activeErr = alloc<ObjCObjectVar<NSError?>>()
            val activeOk = session.setActive(true, error = activeErr.ptr)
            if (!activeOk) {
                Logger.w(TAG, "AVAudioSession.setActive(true) failed: ${activeErr.value?.localizedDescription}")
            }
            catOk && activeOk
        }

    fun setRemoteCommandListener(remoteListener: IosRemoteCommandListener?) {
        listener = remoteListener
    }

    private fun registerAudioSessionNotifications() {
        val center = NSNotificationCenter.defaultCenter
        val session = AVAudioSession.sharedInstance()

        AVAudioSessionInterruptionNotification?.let { name ->
            val obs =
                center.addObserverForName(
                    name = name,
                    `object` = session,
                    queue = NSOperationQueue.mainQueue,
                ) { notification ->
                    val info = notification?.userInfo ?: return@addObserverForName
                    val typeNum = AVAudioSessionInterruptionTypeKey?.let { info[it] as? NSNumber } ?: return@addObserverForName
                    when (typeNum.unsignedLongValue) {
                        AVAudioSessionInterruptionTypeBegan -> {
                            Logger.i(TAG, "Audio session interruption began")
                            listener?.onAudioInterruptionBegan()
                        }

                        AVAudioSessionInterruptionTypeEnded -> {
                            val opts =
                                AVAudioSessionInterruptionOptionKey
                                    ?.let { (info[it] as? NSNumber)?.unsignedLongValue } ?: 0uL
                            val shouldResume = (opts and AVAudioSessionInterruptionOptionShouldResume) != 0uL
                            Logger.i(TAG, "Audio session interruption ended (shouldResume=$shouldResume)")
                            if (shouldResume) ensureAudioSessionActive()
                            listener?.onAudioInterruptionEnded(shouldResume)
                        }
                    }
                }
            notificationObservers.add(obs)
        }

        AVAudioSessionRouteChangeNotification?.let { name ->
            val obs =
                center.addObserverForName(
                    name = name,
                    `object` = session,
                    queue = NSOperationQueue.mainQueue,
                ) { notification ->
                    val info = notification?.userInfo ?: return@addObserverForName
                    val reason =
                        AVAudioSessionRouteChangeReasonKey
                            ?.let { (info[it] as? NSNumber)?.unsignedLongValue } ?: return@addObserverForName
                    if (reason == AVAudioSessionRouteChangeReasonOldDeviceUnavailable) {
                        Logger.i(TAG, "Audio output device disconnected — pausing playback")
                        listener?.onAudioRouteOldDeviceUnavailable()
                    }
                }
            notificationObservers.add(obs)
        }
    }

    private fun registerRemoteCommands() {
        clearCommandTargets()
        val cc = MPRemoteCommandCenter.sharedCommandCenter()

        // Disable podcast skip-interval buttons so Lock Screen / Dynamic Island always renders
        // Previous Track (|<<) and Next Track (>>|) buttons alongside Play/Pause.
        cc.skipForwardCommand.enabled = false
        cc.skipBackwardCommand.enabled = false

        bindCommand(cc.playCommand, enabled = true) {
            listener?.onPlay()
        }
        bindCommand(cc.pauseCommand, enabled = true) {
            listener?.onPause()
        }
        bindCommand(cc.togglePlayPauseCommand, enabled = true) {
            listener?.onTogglePlayPause()
        }
        bindCommand(cc.stopCommand, enabled = true) {
            listener?.onStop()
        }
        bindCommand(cc.nextTrackCommand, enabled = true) {
            listener?.onNextTrack()
        }
        bindCommand(cc.previousTrackCommand, enabled = true) {
            listener?.onPreviousTrack()
        }

        cc.changePlaybackPositionCommand.enabled = true
        val seekToken =
            cc.changePlaybackPositionCommand.addTargetWithHandler { event ->
                val posEvent = event as? MPChangePlaybackPositionCommandEvent
                val l = listener
                if (posEvent != null && l != null) {
                    l.onChangePlaybackPosition(posEvent.positionTime)
                    MPRemoteCommandHandlerStatusSuccess
                } else {
                    MPRemoteCommandHandlerStatusCommandFailed
                }
            }
        commandTokens.add(cc.changePlaybackPositionCommand to seekToken)
    }

    private fun bindCommand(
        command: MPRemoteCommand,
        enabled: Boolean,
        action: () -> Unit,
    ) {
        command.enabled = enabled
        val token =
            command.addTargetWithHandler {
                val l = listener
                if (l != null) {
                    action()
                    MPRemoteCommandHandlerStatusSuccess
                } else {
                    MPRemoteCommandHandlerStatusCommandFailed
                }
            }
        commandTokens.add(command to token)
    }

    fun updateNowPlayingInfo(info: IosNowPlayingInfo) {
        val wantedArtworkUrl = info.artworkUrl?.takeIf { it.isNotBlank() }
        runOnMain {
            if (wantedArtworkUrl != currentArtworkUrl) {
                currentArtworkUrl = wantedArtworkUrl
                currentArtwork = wantedArtworkUrl?.let { artworkCache[it] }
            }
            val map = HashMap<Any?, Any?>()
            map[MPMediaItemPropertyTitle] = info.title
            map[MPMediaItemPropertyArtist] = info.artist
            if (info.album.isNotEmpty()) {
                map[MPMediaItemPropertyAlbumTitle] = info.album
            }
            if (info.durationSeconds > 0.0 && info.durationSeconds.isFinite()) {
                map[MPMediaItemPropertyPlaybackDuration] = info.durationSeconds
            }
            map[MPNowPlayingInfoPropertyElapsedPlaybackTime] = info.elapsedTimeSeconds.coerceAtLeast(0.0)
            map[MPNowPlayingInfoPropertyPlaybackRate] = info.playbackRate
            map[MPNowPlayingInfoPropertyDefaultPlaybackRate] = info.defaultRate
            if (info.queueCount > 0) {
                map[MPNowPlayingInfoPropertyPlaybackQueueIndex] = info.queueIndex
                map[MPNowPlayingInfoPropertyPlaybackQueueCount] = info.queueCount
            }
            currentArtwork?.let { map[MPMediaItemPropertyArtwork] = it }
            MPNowPlayingInfoCenter.defaultCenter().nowPlayingInfo = map
        }
    }

    suspend fun loadAndSetArtwork(artworkUrl: String) {
        if (artworkUrl.isBlank()) return
        val cached =
            run {
                var hit: MPMediaItemArtwork? = null
                // Synchronize cache access via main queue check or lightweight copy
                artworkCache[artworkUrl]?.let { hit = it }
                hit
            }
        if (cached != null) {
            applyArtworkIfMatching(artworkUrl, cached)
            return
        }

        val bytes =
            runCatching {
                artworkHttpClient.get(artworkUrl).readRawBytes()
            }.onFailure {
                Logger.w(TAG, "Failed to download Lock Screen artwork: ${it.message}")
            }.getOrNull() ?: return

        if (bytes.isEmpty()) return

        runOnMain {
            val nsData =
                bytes.usePinned { pinned ->
                    NSData.dataWithBytes(pinned.addressOf(0), bytes.size.toULong())
                }
            val image = UIImage(data = nsData) ?: return@runOnMain
            val artwork = MPMediaItemArtwork(boundsSize = image.size) { image }
            if (artworkCache.size >= MAX_ARTWORK_CACHE) {
                artworkCache.keys.firstOrNull()?.let(artworkCache::remove)
            }
            artworkCache[artworkUrl] = artwork
            if (currentArtworkUrl == artworkUrl) {
                currentArtwork = artwork
                val existing = MPNowPlayingInfoCenter.defaultCenter().nowPlayingInfo
                if (existing != null) {
                    val updated = HashMap<Any?, Any?>(existing)
                    updated[MPMediaItemPropertyArtwork] = artwork
                    MPNowPlayingInfoCenter.defaultCenter().nowPlayingInfo = updated
                }
            }
        }
    }

    private fun applyArtworkIfMatching(
        artworkUrl: String,
        artwork: MPMediaItemArtwork,
    ) {
        runOnMain {
            if (currentArtworkUrl == artworkUrl) {
                currentArtwork = artwork
                val existing = MPNowPlayingInfoCenter.defaultCenter().nowPlayingInfo
                if (existing != null) {
                    val updated = HashMap<Any?, Any?>(existing)
                    updated[MPMediaItemPropertyArtwork] = artwork
                    MPNowPlayingInfoCenter.defaultCenter().nowPlayingInfo = updated
                }
            }
        }
    }

    fun updatePlaybackState(
        isPlaying: Boolean,
        elapsedSeconds: Double? = null,
        playbackRate: Double = 1.0,
    ) {
        runOnMain {
            val center = MPNowPlayingInfoCenter.defaultCenter()
            center.playbackState = if (isPlaying) MPNowPlayingPlaybackStatePlaying else MPNowPlayingPlaybackStatePaused
            val existing = center.nowPlayingInfo
            if (existing != null) {
                val updated = HashMap<Any?, Any?>(existing)
                updated[MPNowPlayingInfoPropertyPlaybackRate] = if (isPlaying) playbackRate else 0.0
                if (elapsedSeconds != null && elapsedSeconds.isFinite()) {
                    updated[MPNowPlayingInfoPropertyElapsedPlaybackTime] = elapsedSeconds.coerceAtLeast(0.0)
                }
                center.nowPlayingInfo = updated
            }
        }
    }

    fun updateCommandsEnabled(
        hasNext: Boolean,
        hasPrevious: Boolean,
        canSeek: Boolean,
    ) {
        runOnMain {
            val cc = MPRemoteCommandCenter.sharedCommandCenter()
            cc.nextTrackCommand.enabled = hasNext
            cc.previousTrackCommand.enabled = hasPrevious
            cc.changePlaybackPositionCommand.enabled = canSeek
        }
    }

    fun updateElapsedTime(
        elapsedSeconds: Double,
        playbackRate: Double,
    ) {
        if (!elapsedSeconds.isFinite()) return
        runOnMain {
            val center = MPNowPlayingInfoCenter.defaultCenter()
            val existing = center.nowPlayingInfo ?: return@runOnMain
            val updated = HashMap<Any?, Any?>(existing)
            updated[MPNowPlayingInfoPropertyElapsedPlaybackTime] = elapsedSeconds.coerceAtLeast(0.0)
            updated[MPNowPlayingInfoPropertyPlaybackRate] = playbackRate
            center.nowPlayingInfo = updated
        }
    }

    fun clearNowPlayingInfo() {
        runOnMain {
            currentArtworkUrl = null
            currentArtwork = null
            val center = MPNowPlayingInfoCenter.defaultCenter()
            center.nowPlayingInfo = null
            center.playbackState = MPNowPlayingPlaybackStateStopped
        }
    }

    private fun clearCommandTargets() {
        commandTokens.forEach { (cmd, token) ->
            cmd.removeTarget(token)
        }
        commandTokens.clear()
    }

    fun release() {
        val nc = NSNotificationCenter.defaultCenter
        notificationObservers.forEach { nc.removeObserver(it) }
        notificationObservers.clear()
        runOnMain {
            clearCommandTargets()
            MPNowPlayingInfoCenter.defaultCenter().nowPlayingInfo = null
            MPNowPlayingInfoCenter.defaultCenter().playbackState = MPNowPlayingPlaybackStateStopped
        }
        listener = null
        initialized = false
    }
}
