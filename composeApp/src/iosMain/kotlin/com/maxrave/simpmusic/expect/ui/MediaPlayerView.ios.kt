package com.maxrave.simpmusic.expect.ui

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitView
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.maxrave.data.mediaservice.ios.IosAvMediaPlayer
import com.maxrave.domain.data.model.metadata.Lyrics
import com.maxrave.domain.data.model.streams.TimeLine
import com.maxrave.domain.data.player.AppOnScreen
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.delay
import org.koin.compose.koinInject
import platform.AVFoundation.AVLayerVideoGravityResizeAspect
import platform.AVFoundation.AVLayerVideoGravityResizeAspectFill
import platform.AVFoundation.AVPlayer
import platform.AVFoundation.AVPlayerItem
import platform.AVFoundation.AVPlayerLayer
import platform.AVFoundation.AVPlayerLooper
import platform.AVFoundation.AVQueuePlayer
import platform.AVFoundation.pause
import platform.AVFoundation.play
import platform.AVFoundation.setMuted
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSURL
import platform.QuartzCore.CATransaction
import platform.UIKit.UIColor
import platform.UIKit.UIView

private val RICH_SYNC_TIMESTAMP_REGEX = Regex("""<\d{2}:\d{2}\.\d{2,3}>\s*""")

/**
 * Plain [UIView] hosting an [AVPlayerLayer] that always tracks the view bounds, so Compose
 * resizes (rotation, mini-player <-> full screen) re-layout the video without animation glitches.
 */
@OptIn(ExperimentalForeignApi::class)
private class AvPlayerHostView : UIView(frame = CGRectMake(0.0, 0.0, 0.0, 0.0)) {
    val playerLayer: AVPlayerLayer = AVPlayerLayer()

    init {
        backgroundColor = UIColor.blackColor
        clipsToBounds = true
        playerLayer.videoGravity = AVLayerVideoGravityResizeAspect
        layer.addSublayer(playerLayer)
    }

    override fun layoutSubviews() {
        super.layoutSubviews()
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        playerLayer.frame = bounds
        CATransaction.commit()
    }
}

/**
 * Renders [player] through an [AVPlayerLayer]. [onReadyForDisplay] fires once per attached player
 * as soon as the layer has decoded its first frame (`AVPlayerLayer.readyForDisplay`).
 */
@OptIn(ExperimentalForeignApi::class)
@Composable
private fun AvPlayerLayerView(
    player: AVPlayer?,
    cropToBounds: Boolean,
    modifier: Modifier = Modifier,
    onReadyForDisplay: () -> Unit = {},
) {
    val hostView = remember { AvPlayerHostView() }
    val currentOnReady by rememberUpdatedState(onReadyForDisplay)

    LaunchedEffect(player) {
        if (player == null) return@LaunchedEffect
        while (!hostView.playerLayer.readyForDisplay) {
            delay(50)
        }
        currentOnReady()
    }

    UIKitView(
        factory = { hostView },
        modifier = modifier,
        update = { view ->
            if (view.playerLayer.player !== player) {
                view.playerLayer.player = player
            }
            view.playerLayer.videoGravity =
                if (cropToBounds) AVLayerVideoGravityResizeAspectFill else AVLayerVideoGravityResizeAspect
        },
        onRelease = { view ->
            view.playerLayer.player = null
        },
        properties =
            UIKitInteropProperties(
                isInteractive = false,
                isNativeAccessibilityEnabled = false,
            ),
    )
}

/**
 * Standalone muted, looping video (artist / track canvas, motion artwork). Uses its own
 * [AVQueuePlayer] + [AVPlayerLooper] so it never touches the main playback engine or audio.
 */
@OptIn(ExperimentalForeignApi::class)
@Composable
actual fun MediaPlayerView(
    url: String,
    modifier: Modifier,
    cropToBounds: Boolean,
    onFirstFrame: () -> Unit,
) {
    val holder =
        remember(url) {
            val nsUrl = NSURL.URLWithString(url)
            if (nsUrl == null) {
                null
            } else {
                val queuePlayer = AVQueuePlayer()
                queuePlayer.setMuted(true)
                val item = AVPlayerItem(uRL = nsUrl)
                val looper = AVPlayerLooper.playerLooperWithPlayer(queuePlayer, templateItem = item)
                queuePlayer to looper
            }
        }

    DisposableEffect(holder) {
        onDispose {
            holder?.let { (queuePlayer, looper) ->
                looper.disableLooping()
                queuePlayer.pause()
                queuePlayer.removeAllItems()
            }
        }
    }

    // Do not decode frames while the app is in the background / nothing is on screen.
    LaunchedEffect(holder) {
        val queuePlayer = holder?.first ?: return@LaunchedEffect
        AppOnScreen.onScreen.collect { onScreen ->
            if (onScreen) queuePlayer.play() else queuePlayer.pause()
        }
    }

    Box(modifier.graphicsLayer { clip = true }.background(Color.Black)) {
        AvPlayerLayerView(
            player = holder?.first,
            cropToBounds = cropToBounds,
            modifier = Modifier.fillMaxSize(),
            onReadyForDisplay = onFirstFrame,
        )
    }
}

@Composable
private fun rememberIosAvMediaPlayer(mediaPlayerHandler: MediaPlayerHandler = koinInject()): IosAvMediaPlayer? =
    remember(mediaPlayerHandler) { mediaPlayerHandler.player as? IosAvMediaPlayer }

@Composable
actual fun MediaPlayerViewWithSubtitle(
    modifier: Modifier,
    playerName: String,
    shouldPip: Boolean,
    shouldShowSubtitle: Boolean,
    shouldScaleDownSubtitle: Boolean,
    isInPipMode: Boolean,
    timelineState: TimeLine,
    lyricsData: Lyrics?,
    translatedLyricsData: Lyrics?,
    mainTextStyle: TextStyle,
    translatedTextStyle: TextStyle,
) {
    val mediaPlayerHandler: MediaPlayerHandler = koinInject()
    val avMediaPlayer = rememberIosAvMediaPlayer(mediaPlayerHandler)

    // Subtitles over the video are lyrics like any other, so they take the same audio-delay
    // correction the lyrics sheet does.
    val lyricsOffsetMs by koinInject<DataStoreManager>().lyricsOffsetMs.collectAsState(0)

    val state by mediaPlayerHandler.nowPlayingState.collectAsState()
    val activePlayer = avMediaPlayer?.activeAvPlayer?.collectAsState()?.value
    val aspectRatio = avMediaPlayer?.videoAspectRatio?.collectAsState()?.value

    // Audio-only items (presentationSize == 0) show the artwork instead of a black frame.
    val showArtwork = activePlayer == null || aspectRatio == null
    val artworkUri = state.songEntity?.thumbnails

    var currentLineIndex by rememberSaveable { mutableIntStateOf(-1) }
    var currentTranslatedLineIndex by rememberSaveable { mutableIntStateOf(-1) }

    LaunchedEffect(key1 = timelineState, key2 = lyricsOffsetMs) {
        val lines = lyricsData?.lines ?: return@LaunchedEffect
        val translatedLines = translatedLyricsData?.lines
        val nowMs = timelineState.current - lyricsOffsetMs
        if (nowMs > 0L) {
            lines.indices.forEach { i ->
                val startTimeMs = lines[i].startTimeMs.toLong()
                val endTimeMs = if (i < lines.size - 1) lines[i + 1].startTimeMs.toLong() else startTimeMs + 60000
                if (nowMs in startTimeMs..endTimeMs) currentLineIndex = i
            }
            translatedLines?.indices?.forEach { i ->
                val startTimeMs = translatedLines[i].startTimeMs.toLong()
                val endTimeMs =
                    if (i < translatedLines.size - 1) translatedLines[i + 1].startTimeMs.toLong() else startTimeMs + 60000
                if (nowMs in startTimeMs..endTimeMs) currentTranslatedLineIndex = i
            }
            if (lines.isNotEmpty() && (nowMs in (0..(lines.getOrNull(0)?.startTimeMs ?: "0").toLong()))) {
                currentLineIndex = -1
                currentTranslatedLineIndex = -1
            }
        } else {
            currentLineIndex = -1
            currentTranslatedLineIndex = -1
        }
    }

    Box(
        modifier = modifier.graphicsLayer { clip = true },
        contentAlignment = Alignment.Center,
    ) {
        if (showArtwork) {
            AsyncImage(
                model =
                    ImageRequest
                        .Builder(LocalPlatformContext.current)
                        .data(artworkUri)
                        .diskCachePolicy(CachePolicy.ENABLED)
                        .diskCacheKey(artworkUri)
                        .crossfade(550)
                        .build(),
                contentDescription = null,
                contentScale = ContentScale.FillHeight,
                modifier = Modifier.fillMaxHeight().align(Alignment.Center),
            )
        } else {
            AvPlayerLayerView(
                player = activePlayer,
                cropToBounds = false,
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (lyricsData != null && shouldShowSubtitle) {
            Crossfade(
                currentLineIndex != -1,
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxSize(),
            ) { visible ->
                val lines = lyricsData.lines ?: return@Crossfade
                if (!visible) return@Crossfade
                Box(
                    Modifier
                        .fillMaxWidth()
                        .fillMaxHeight()
                        .padding(bottom = if (shouldScaleDownSubtitle) 10.dp else 40.dp),
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    Box(Modifier.fillMaxWidth(0.7f)) {
                        Column(
                            Modifier.align(Alignment.BottomCenter),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text =
                                    lines
                                        .getOrNull(currentLineIndex)
                                        ?.words
                                        ?.replace(RICH_SYNC_TIMESTAMP_REGEX, "")
                                        ?.trim() ?: return@Crossfade,
                                style =
                                    if (shouldScaleDownSubtitle) {
                                        mainTextStyle.copy(fontSize = mainTextStyle.fontSize * 0.8f)
                                    } else {
                                        mainTextStyle
                                    },
                                color = Color.White,
                                textAlign = TextAlign.Center,
                                modifier =
                                    Modifier
                                        .padding(4.dp)
                                        .background(Color.Black.copy(alpha = 0.5f))
                                        .wrapContentWidth(),
                            )
                            val translateLines = translatedLyricsData?.lines
                            val translated = translateLines?.getOrNull(currentTranslatedLineIndex)?.words
                            if (translated != null) {
                                Text(
                                    text = translated,
                                    style =
                                        if (shouldScaleDownSubtitle) {
                                            translatedTextStyle.copy(fontSize = translatedTextStyle.fontSize * 0.8f)
                                        } else {
                                            translatedTextStyle
                                        },
                                    color = Color.Yellow,
                                    textAlign = TextAlign.Center,
                                    modifier =
                                        Modifier
                                            .background(Color.Black.copy(alpha = 0.5f))
                                            .wrapContentWidth(),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
actual fun rememberVideoAspectRatio(playerName: String): Float? {
    val avMediaPlayer = rememberIosAvMediaPlayer()
    return avMediaPlayer?.videoAspectRatio?.collectAsState()?.value
}
