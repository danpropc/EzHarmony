package com.maxrave.simpmusic.ui.screen.player.content.applemusic

import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.simpmusic.Platform
import com.maxrave.simpmusic.expect.ui.DeviceVolumeController
import com.maxrave.simpmusic.expect.ui.isLyricsBlurSupported
import com.maxrave.simpmusic.getPlatform
import com.maxrave.simpmusic.ui.component.AppleMusicLyricPaddingX
import com.maxrave.simpmusic.ui.component.LyricsOffsetFloatingControl
import com.maxrave.simpmusic.ui.component.LyricsPromoLine
import com.maxrave.simpmusic.ui.component.LyricsView
import com.maxrave.simpmusic.ui.component.hasTiming
import com.maxrave.simpmusic.ui.component.lyrics.ShareLyricsSheet
import com.maxrave.simpmusic.ui.component.lyrics.toShareLyricsLines
import com.maxrave.simpmusic.ui.icon.AvTimer
import com.maxrave.simpmusic.ui.icon.LyricsSparkles
import com.maxrave.simpmusic.ui.icon.OpenInFull
import com.maxrave.simpmusic.ui.icon.Share
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.icon.ThumbsUpDown
import com.maxrave.simpmusic.ui.screen.player.content.NowPlayingContentActions
import com.maxrave.simpmusic.ui.screen.player.content.NowPlayingContentState
import com.maxrave.simpmusic.ui.screen.player.content.canVote
import com.maxrave.simpmusic.viewModel.LyricsProvider
import com.maxrave.simpmusic.viewModel.NowPlayingScreenData
import com.maxrave.simpmusic.viewModel.UIEvent
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.ai_translated
import simpmusic.composeapp.generated.resources.line_synced
import simpmusic.composeapp.generated.resources.lyrics_provider_betterlyrics
import simpmusic.composeapp.generated.resources.lyrics_provider_lrc
import simpmusic.composeapp.generated.resources.lyrics_provider_simpmusic
import simpmusic.composeapp.generated.resources.lyrics_provider_youtube
import simpmusic.composeapp.generated.resources.offline_mode
import simpmusic.composeapp.generated.resources.rich_synced
import simpmusic.composeapp.generated.resources.spotify_lyrics_provider
import simpmusic.composeapp.generated.resources.unsynced

/**
 * The LYRICS body: compact header, the app's own [LyricsView] — the SAME renderer the other
 * styles' lyrics card embeds (owner's rule: reuse the existing component, never rebuild it) —
 * two floating action buttons, the sync-type and provider caption lines, and the shared bottom cluster.
 * The top-level composable falls back to MAIN when lyrics disappear mid-session.
 */
@Composable
internal fun AppleMusicLyricsView(
    state: NowPlayingContentState,
    actions: NowPlayingContentActions,
    typography: AppleMusicTypography,
    viewState: AppleMusicView,
    onSelectView: (AppleMusicView) -> Unit,
    activePillContainer: Color,
    activePillContent: Color,
    deviceVolumeController: DeviceVolumeController?,
    outputName: String?,
    onOpenOutput: () -> Unit,
    modifier: Modifier = Modifier,
    // The SoundCloud style borrows this page without the bottom cluster (owner's call): it has its
    // own transport on its card, so it returns there through a back button in the header instead of
    // the Lyrics pill.
    showBottomCluster: Boolean = true,
    showCompactHeader: Boolean = true,
    ipadSplitMode: Boolean = false,
    onBack: (() -> Unit)? = null,
    dataStoreManager: DataStoreManager = koinInject(),
) {
    val localDensity = LocalDensity.current
    val isIos = getPlatform() == Platform.iOS
    val lyricsData = state.screenData.lyricsData

    // LyricsView applies AppleMusicLyricPaddingX ITSELF, but only on its Apple Music branch — its
    // Classic branch renders LyricsLineItem, which has no horizontal padding of its own.
    val lyricsStyle by dataStoreManager.lyricsStyle.collectAsStateWithLifecycle(DataStoreManager.LYRICS_STYLE_APPLE_MUSIC)
    val rendererOwnsGutter = lyricsStyle == DataStoreManager.LYRICS_STYLE_APPLE_MUSIC && isLyricsBlurSupported()

    // On iOS/iPadOS, keep controls visible while paused (matching Apple Music's paused lyrics screen)
    // and auto-hide only while actively playing so the user can enjoy immersive lyrics.
    var showCluster by rememberSaveable { mutableStateOf(true) }
    var showShareSheet by rememberSaveable { mutableStateOf(false) }
    var showIosLyricsTools by remember { mutableStateOf(false) }
    var interactionTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(showCluster, interactionTick, state.controllerState.isPlaying, ipadSplitMode) {
        if (ipadSplitMode) return@LaunchedEffect
        if (showCluster && (!isIos || state.controllerState.isPlaying)) {
            delay(if (isIos) IOS_CLUSTER_AUTO_HIDE_MS else CLUSTER_AUTO_HIDE_MS)
            if (!showIosLyricsTools) {
                showCluster = false
            }
        }
    }

    // Scrolling the lyrics wakes the controls just like tapping.
    val scrollWakesControls =
        remember {
            object : NestedScrollConnection {
                override fun onPreScroll(
                    available: Offset,
                    source: NestedScrollSource,
                ): Offset {
                    if (available.y != 0f) {
                        showCluster = true
                        interactionTick++
                    }
                    return Offset.Zero
                }
            }
        }

    Column(modifier = modifier.fillMaxSize()) {
        if (!ipadSplitMode) {
            Spacer(
                modifier =
                    Modifier.height(
                        with(localDensity) { WindowInsets.statusBars.getTop(localDensity).toDp() } + if (showCompactHeader) 20.dp else 12.dp,
                    ),
            )
        }
        if (showCompactHeader) {
            AppleMusicCompactHeader(
                state = state,
                actions = actions,
                typography = typography,
                onBack = onBack,
                onArtworkClick =
                    if (isIos && onBack == null) {
                        { onSelectView(AppleMusicView.MAIN) }
                    } else {
                        null
                    },
            )
        }

        Box(
            modifier =
                Modifier
                    .weight(1f)
                    .nestedScroll(scrollWakesControls)
                    .clickable(
                        indication = null,
                        interactionSource = remember { MutableInteractionSource() },
                    ) {
                        if (showIosLyricsTools) {
                            showIosLyricsTools = false
                        } else if (!ipadSplitMode) {
                            showCluster = !showCluster
                            interactionTick++
                        }
                    },
        ) {
            if (lyricsData != null) {
                LyricsView(
                    lyricsData = lyricsData,
                    timeLine = state.timelineFlow,
                    onLineClick = { f ->
                        actions.onUIEvent(UIEvent.UpdateProgress(f))
                    },
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .appleMusicVerticalFadeEdges(
                                topFade = if (ipadSplitMode) 36.dp else 28.dp,
                                bottomFade = if (isIos) 48.dp else 18.dp,
                            ).padding(horizontal = if (rendererOwnsGutter) 0.dp else AppleMusicLyricPaddingX),
                    backgroundColor = Color.Transparent,
                    footerContent = {
                        Column(
                            horizontalAlignment = Alignment.End,
                            modifier = Modifier.fillMaxWidth().padding(top = 20.dp, bottom = if (ipadSplitMode) 56.dp else 8.dp),
                        ) {
                            if (lyricsData.translatedLyrics?.second == LyricsProvider.AI) {
                                Text(
                                    text = stringResource(Res.string.ai_translated),
                                    style = typography.footer,
                                    textAlign = TextAlign.End,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                            Text(
                                text = appleMusicLyricsSyncText(lyricsData),
                                style = typography.footer,
                                textAlign = TextAlign.End,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            val provider = appleMusicLyricsProviderText(lyricsData)
                            if (provider.isNotBlank()) {
                                Text(
                                    text = provider,
                                    style = typography.footer,
                                    textAlign = TextAlign.End,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    },
                )

                if (isIos) {
                    // Authentic Apple Music iOS / iPadOS single frosted circular LyricsSparkles button:
                    // - Top-right on iPad Split View (matching Apple Music iPad)
                    // - Bottom-right just above the scrubber on iPhone (matching Apple Music iPhone)
                    // Tapping expands timing offset, share, vote, and fullscreen tools without cluttering lyrics.
                    val sparkleAlignment = if (ipadSplitMode) Alignment.TopEnd else Alignment.BottomEnd
                    val sparklePadding =
                        if (ipadSplitMode) {
                            Modifier.padding(top = 8.dp, end = 4.dp)
                        } else {
                            Modifier.padding(end = 24.dp, bottom = 14.dp)
                        }
                    androidx.compose.animation.AnimatedVisibility(
                        visible = ipadSplitMode || showCluster,
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier.align(sparkleAlignment).then(sparklePadding),
                    ) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            horizontalAlignment = Alignment.End,
                        ) {
                            if (!ipadSplitMode) {
                                androidx.compose.animation.AnimatedVisibility(
                                    visible = showIosLyricsTools,
                                    enter = fadeIn() + expandVertically(),
                                    exit = fadeOut() + shrinkVertically(),
                                ) {
                                    AppleMusicLyricsToolsStack(
                                        lyricsData = lyricsData,
                                        state = state,
                                        actions = actions,
                                        onInteraction = { interactionTick++ },
                                        onShare = {
                                            showIosLyricsTools = false
                                            showShareSheet = true
                                        },
                                        onFullscreen = {
                                            showIosLyricsTools = false
                                            actions.onShowFullscreenLyrics()
                                        },
                                    )
                                }
                            }
                            AppleMusicGlassCircleButton(
                                icon = SimpIcons.LyricsSparkles,
                                active = showIosLyricsTools,
                                onClick = {
                                    showIosLyricsTools = !showIosLyricsTools
                                    interactionTick++
                                },
                            )
                            if (ipadSplitMode) {
                                androidx.compose.animation.AnimatedVisibility(
                                    visible = showIosLyricsTools,
                                    enter = fadeIn() + expandVertically(),
                                    exit = fadeOut() + shrinkVertically(),
                                ) {
                                    AppleMusicLyricsToolsStack(
                                        lyricsData = lyricsData,
                                        state = state,
                                        actions = actions,
                                        onInteraction = { interactionTick++ },
                                        onShare = {
                                            showIosLyricsTools = false
                                            showShareSheet = true
                                        },
                                        onFullscreen = {
                                            showIosLyricsTools = false
                                            actions.onShowFullscreenLyrics()
                                        },
                                    )
                                }
                            }
                        }
                    }
                } else {
                    // Android / Desktop layout preserved untouched
                    androidx.compose.animation.AnimatedVisibility(
                        visible = showCluster,
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier.align(Alignment.BottomStart),
                    ) {
                        LyricsPromoLine(
                            backdrop = null,
                            height = 38.dp,
                            modifier = Modifier.padding(start = 20.dp, end = 70.dp, bottom = 16.dp),
                        )
                    }
                    androidx.compose.animation.AnimatedVisibility(
                        visible = showCluster,
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier.align(Alignment.BottomEnd),
                    ) {
                        AppleMusicLyricsToolsStack(
                            lyricsData = lyricsData,
                            state = state,
                            actions = actions,
                            onInteraction = { interactionTick++ },
                            onShare = { showShareSheet = true },
                            onFullscreen = { actions.onShowFullscreenLyrics() },
                            modifier = Modifier.padding(end = 20.dp, bottom = 16.dp),
                        )
                    }
                }
            }
        }

        if (showShareSheet && lyricsData != null) {
            ShareLyricsSheet(
                lines = lyricsData.toShareLyricsLines(),
                songTitle = state.screenData.nowPlayingTitle,
                artistName = state.screenData.artistName,
                artwork = state.screenData.bitmap,
                seedColor = state.startColor.value,
                initialLineIndex = state.currentLyricLineIndex,
                onDismiss = { showShareSheet = false },
            )
        }

        if (!showBottomCluster && !ipadSplitMode) {
            Spacer(modifier = Modifier.height(with(localDensity) { WindowInsets.systemBars.getBottom(localDensity).toDp() }))
        }
        androidx.compose.animation.AnimatedVisibility(
            visible = showCluster && showBottomCluster,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            AppleMusicBottomCluster(
                state = state,
                actions = actions,
                typography = typography,
                viewState = viewState,
                onSelectView = onSelectView,
                activePillContainer = activePillContainer,
                activePillContent = activePillContent,
                deviceVolumeController = deviceVolumeController,
                outputName = outputName,
                onOpenOutput = onOpenOutput,
                showQualityBadge = !isIos,
            )
        }
    }
}

@Composable
private fun AppleMusicLyricsToolsStack(
    lyricsData: NowPlayingScreenData.LyricsData,
    state: NowPlayingContentState,
    actions: NowPlayingContentActions,
    onInteraction: () -> Unit,
    onShare: () -> Unit,
    onFullscreen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(10.dp),
        horizontalAlignment = Alignment.End,
    ) {
        if (lyricsData.hasTiming()) {
            LyricsOffsetFloatingControl(
                offsetMs = state.lyricsOffsetMs.toInt(),
                onOffsetChange = actions.onLyricsOffsetChange,
                backdrop = null,
                onInteraction = onInteraction,
            ) { onClick ->
                AppleMusicFloatingCircleButton(icon = SimpIcons.AvTimer, onClick = onClick)
            }
        }
        if (lyricsData.canVote()) {
            AppleMusicFloatingCircleButton(icon = SimpIcons.ThumbsUpDown, onClick = { actions.onShowVoteDialog() })
        }
        AppleMusicFloatingCircleButton(icon = SimpIcons.Share, onClick = onShare)
        AppleMusicFloatingCircleButton(icon = SimpIcons.OpenInFull, onClick = onFullscreen)
    }
}

// Long enough to read a line or two and reach for a control, short enough that the page clears
// itself while you are just listening.
private const val CLUSTER_AUTO_HIDE_MS = 8_000L
private const val IOS_CLUSTER_AUTO_HIDE_MS = 10_000L

@Composable
internal fun AppleMusicGlassCircleButton(
    icon: ImageVector,
    active: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier =
            Modifier
                .appleMusicPressInflate()
                .size(40.dp)
                .clip(CircleShape)
                .background(if (active) Color.White.copy(alpha = 0.82f) else Color.White.copy(alpha = 0.14f))
                .border(
                    width = 0.75.dp,
                    color = Color.White.copy(alpha = if (active) 0.9f else 0.28f),
                    shape = CircleShape,
                ).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = "",
            tint = if (active) Color(0xFF1C1C1E) else Color.White,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
internal fun AppleMusicFloatingCircleButton(
    icon: ImageVector,
    onClick: () -> Unit,
) {
    Box(
        modifier =
            Modifier
                .appleMusicPressInflate()
                .size(38.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.24f))
                .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(imageVector = icon, contentDescription = "", tint = Color.White, modifier = Modifier.size(18.dp))
    }
}

/** The sync-type half of the caption: "Word by word", "Line Synced" or "Unsynced". Its own line. */
@Composable
private fun appleMusicLyricsSyncText(lyricsData: NowPlayingScreenData.LyricsData): String {
    val syncTypeText =
        when (lyricsData.lyrics.syncType) {
            "LINE_SYNCED" -> stringResource(Res.string.line_synced)
            "RICH_SYNCED" -> stringResource(Res.string.rich_synced)
            else -> stringResource(Res.string.unsynced)
        }
    return syncTypeText
}

/** The provider half of the caption. Its own line — see the footer for why. */
@Composable
private fun appleMusicLyricsProviderText(lyricsData: NowPlayingScreenData.LyricsData): String =
    when (lyricsData.lyricsProvider) {
        LyricsProvider.SIMPMUSIC -> stringResource(Res.string.lyrics_provider_simpmusic)
        LyricsProvider.LRCLIB -> stringResource(Res.string.lyrics_provider_lrc)
        LyricsProvider.YOUTUBE -> stringResource(Res.string.lyrics_provider_youtube)
        LyricsProvider.SPOTIFY -> stringResource(Res.string.spotify_lyrics_provider)
        LyricsProvider.OFFLINE -> stringResource(Res.string.offline_mode)
        LyricsProvider.BETTER_LYRICS -> stringResource(Res.string.lyrics_provider_betterlyrics)
        LyricsProvider.AI -> ""
    }