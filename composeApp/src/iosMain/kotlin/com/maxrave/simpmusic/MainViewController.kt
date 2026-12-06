package com.maxrave.simpmusic

import androidx.compose.ui.window.ComposeUIViewController
import coil3.ImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.compose.LocalPlatformContext
import coil3.compose.preferEndFirstIntrinsicSize
import coil3.compose.setSingletonImageLoaderFactory
import coil3.disk.DiskCache
import coil3.network.ktor3.KtorNetworkFetcherFactory
import coil3.request.CachePolicy
import coil3.request.crossfade
import com.eygraber.uri.Uri
import com.maxrave.common.AppIdentity
import com.maxrave.data.db.documentDirectory
import com.maxrave.data.di.loader.loadAllModules
import com.maxrave.domain.data.model.intent.GenericIntent
import com.maxrave.domain.data.player.AppOnScreen
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.mediaservice.handler.ToastType
import com.maxrave.logger.Logger
import com.maxrave.simpmusic.di.viewModelModule
import com.maxrave.simpmusic.utils.ComposeResUtils
import com.maxrave.simpmusic.utils.NetworkFirstInterceptor
import com.maxrave.simpmusic.utils.VersionManager
import com.maxrave.simpmusic.viewModel.SharedViewModel
import kotlinx.coroutines.runBlocking
import multiplatform.network.cmptoast.showToast
import okio.FileSystem
import org.jetbrains.compose.resources.getString
import org.koin.core.context.loadKoinModules
import org.koin.core.context.startKoin
import org.koin.mp.KoinPlatform.getKoin
import org.simpmusic.discord.configDiscord
import org.simpmusic.lastfm.configLastfm
import platform.Foundation.NSBundle
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationWillEnterForegroundNotification
import platform.UIKit.UIApplicationWillTerminateNotification
import platform.UIKit.UIDevice
import platform.UIKit.UIViewController
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.explicit_content_blocked
import simpmusic.composeapp.generated.resources.time_out_check_internet_connection_or_change_piped_instance_in_settings

private const val TAG = "MainViewController"

private var initialized = false
private val lifecycleObservers = mutableListOf<Any>()

/**
 * Called once from iOSApp.init, before the first view controller exists: the iOS counterpart of
 * DesktopApp's main() and the Android Application class. Safe to call again; later calls do nothing.
 */
fun initIosApp() {
    if (initialized) return
    initialized = true

    Logger.enableFileLogging(documentDirectory() + "/logs")

    // Before Koin: DiscordRepository is created at start and reads which login this build uses.
    configDiscord(BuildKonfig.discordClientId)

    startKoin {
        loadAllModules(
            AppIdentity(
                applicationId = NSBundle.mainBundle.bundleIdentifier ?: "com.maxrave.simpmusic",
                versionName = BuildKonfig.versionName,
                platform = "${UIDevice.currentDevice.systemName} ${UIDevice.currentDevice.systemVersion}",
            ),
        )
        loadKoinModules(viewModelModule)
    }

    VersionManager.initialize()
    configLastfm(BuildKonfig.lastfmApiKey, BuildKonfig.lastfmSecret)

    val mediaPlayerHandler = getKoin().get<MediaPlayerHandler>()
    mediaPlayerHandler.showToast = { type ->
        showToast(
            when (type) {
                ToastType.ExplicitContent -> {
                    runBlocking { getString(Res.string.explicit_content_blocked) }
                }

                is ToastType.PlayerError -> {
                    runBlocking { getString(Res.string.time_out_check_internet_connection_or_change_piped_instance_in_settings, type.error) }
                }

                is ToastType.SponsorBlockSkip -> {
                    runBlocking { ComposeResUtils.getResString(ComposeResUtils.StringType.SPONSOR_BLOCK_SKIP, type.category) }
                }
            },
        )
    }

    val center = NSNotificationCenter.defaultCenter
    lifecycleObservers +=
        center.addObserverForName(
            name = UIApplicationDidEnterBackgroundNotification,
            `object` = null,
            queue = NSOperationQueue.mainQueue,
        ) { _ ->
            AppOnScreen.set(false)
            mediaPlayerHandler.mayBeSaveRecentSong()
            mediaPlayerHandler.mayBeSavePlaybackState()
        }
    lifecycleObservers +=
        center.addObserverForName(
            name = UIApplicationWillEnterForegroundNotification,
            `object` = null,
            queue = NSOperationQueue.mainQueue,
        ) { _ ->
            AppOnScreen.set(true)
        }
    lifecycleObservers +=
        center.addObserverForName(
            name = UIApplicationWillTerminateNotification,
            `object` = null,
            queue = NSOperationQueue.mainQueue,
        ) { _ ->
            mediaPlayerHandler.mayBeSaveRecentSong(runBlocking = true)
            mediaPlayerHandler.mayBeSavePlaybackState()
        }
    Logger.i(TAG, "SimpMusic iOS ${BuildKonfig.versionName} started")
}

/**
 * Hands a URL the app was opened with (onOpenURL in SwiftUI) to SharedViewModel, the same
 * GenericIntent the desktop deep link handler produces.
 */
fun handleIncomingUrl(url: String) {
    if (!initialized) initIosApp()
    val intent =
        runCatching { parseToIntent(url) }
            .onFailure { Logger.w(TAG, "Could not parse incoming URL $url: ${it.message}") }
            .getOrNull() ?: return
    getKoin().get<SharedViewModel>().setIntent(intent)
}

private fun parseToIntent(url: String): GenericIntent {
    val parsed = Uri.parse(url)
    val actualUri =
        when {
            parsed.scheme == "simpmusic" && parsed.host == "open-app" -> {
                parsed.getQueryParameter("url")?.let(Uri::parse)
            }

            // Discord's OAuth redirect: App.kt matches this exact scheme and host.
            parsed.scheme == "simpmusic" && parsed.host == "discord-auth" -> {
                parsed
            }

            parsed.scheme == "simpmusic" && parsed.host != null -> {
                val query = parsed.query?.let { "?$it" } ?: ""
                val pathSuffix = parsed.pathSegments.joinToString("/").let { if (it.isNotEmpty()) "/$it" else "" }
                Uri.parse("https://simpmusic.org/app/${parsed.host}$pathSuffix$query")
            }

            else -> {
                parsed
            }
        }
    return GenericIntent(action = "android.intent.action.VIEW", data = actualUri)
}

private val coilDarwinHttpClient by lazy { com.maxrave.simpmusic.expect.createPlatformHttpClient() }

@OptIn(ExperimentalCoilApi::class)
fun MainViewController(): UIViewController {
    initIosApp()
    return ComposeUIViewController {
        val context = LocalPlatformContext.current
        setSingletonImageLoaderFactory {
            lateinit var imageLoader: ImageLoader
            imageLoader =
                ImageLoader
                    .Builder(context)
                    .components {
                        add(NetworkFirstInterceptor { imageLoader })
                        add(KtorNetworkFetcherFactory(httpClient = { coilDarwinHttpClient }))
                    }.diskCachePolicy(CachePolicy.ENABLED)
                    .networkCachePolicy(CachePolicy.ENABLED)
                    .diskCache(
                        DiskCache
                            .Builder()
                            .directory(FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "image_cache")
                            .maxSizeBytes(512L * 1024 * 1024)
                            .build(),
                    ).crossfade(true)
                    .preferEndFirstIntrinsicSize(true)
                    .build()
            imageLoader
        }
        App()
    }
}