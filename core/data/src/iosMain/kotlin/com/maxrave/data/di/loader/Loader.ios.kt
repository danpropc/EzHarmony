package com.maxrave.data.di.loader

import com.maxrave.common.Config.SERVICE_SCOPE
import com.maxrave.data.mediaservice.ios.IosAvMediaPlayer
import com.maxrave.domain.mediaservice.handler.DownloadHandler
import com.maxrave.domain.mediaservice.player.MediaPlayerInterface
import com.maxrave.domain.repository.CacheRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.koin.core.context.loadKoinModules
import org.koin.core.qualifier.named
import org.koin.dsl.module

private val iosMediaModule =
    module {
        single<CoroutineScope>(qualifier = named(SERVICE_SCOPE)) {
            // Single writer on the main queue: AVFoundation (AVQueuePlayer, MPNowPlayingInfoCenter,
            // MPRemoteCommandCenter) expects its state to be mutated from the main thread, and the
            // player's crossfade/queue state machine assumes one writer (same as the desktop
            // single-thread player dispatcher). Heavy work is offloaded to Dispatchers.IO.
            CoroutineScope(Dispatchers.Main + SupervisorJob())
        }
        single {
            IosAvMediaPlayer(
                coroutineScope = get(named(SERVICE_SCOPE)),
                dataStoreManager = get(),
                streamRepository = get(),
            )
        }
        single<MediaPlayerInterface> { get<IosAvMediaPlayer>() }
        single<CacheRepository> {
            object : CacheRepository {
                override suspend fun getCacheSize(cacheName: String): Long = 0L

                override fun clearCache(cacheName: String) {}

                override suspend fun getAllCacheKeys(cacheName: String): List<String> = emptyList()

                override suspend fun getFullyCachedSongIds(): List<String> = emptyList()

                override suspend fun removeCachedSong(videoId: String) {}
            }
        }
        single<DownloadHandler> {
            object : DownloadHandler {
                override val downloads: StateFlow<Map<String, Pair<DownloadHandler.Download?, DownloadHandler.Download?>>> =
                    MutableStateFlow(emptyMap())
                override val downloadTask: StateFlow<Map<String, Int>> = MutableStateFlow(emptyMap())

                override suspend fun downloadTrack(
                    videoId: String,
                    title: String,
                    thumbnail: String,
                ) {}

                override fun removeDownload(videoId: String) {}

                override fun removeAllDownloads() {}
            }
        }
    }

actual fun loadMediaService() {
    loadKoinModules(iosMediaModule)
}

actual fun loadLoginSyncModule() {
}
