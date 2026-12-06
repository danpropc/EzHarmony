package com.maxrave.kotlinytmusicscraper.extractor

import com.maxrave.kotlinytmusicscraper.cipher.FaradayCipherEngine
import com.maxrave.kotlinytmusicscraper.cipher.InnerTubeLogLevel
import com.maxrave.kotlinytmusicscraper.cipher.InnerTubeLogger
import com.maxrave.kotlinytmusicscraper.models.Context
import com.maxrave.kotlinytmusicscraper.models.SongItem
import com.maxrave.kotlinytmusicscraper.models.YouTubeClient
import com.maxrave.kotlinytmusicscraper.models.YouTubeLocale
import com.maxrave.kotlinytmusicscraper.models.body.PlayerBody
import com.maxrave.kotlinytmusicscraper.models.response.DownloadProgress
import com.maxrave.kotlinytmusicscraper.models.response.PlayerResponse
import com.maxrave.kotlinytmusicscraper.utils.parseCookieString
import com.maxrave.kotlinytmusicscraper.utils.sha1
import com.maxrave.ktorext.getEngine
import com.maxrave.logger.Logger
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.URLBuilder
import io.ktor.http.contentType
import io.ktor.http.parseQueryString
import io.ktor.serialization.kotlinx.json.json
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.convert
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import platform.Foundation.NSThread
import kotlin.concurrent.Volatile
import kotlin.coroutines.CoroutineContext
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

private const val TAG = "ExtractorIos"
private const val JS_THREAD_STACK_BYTES: ULong = 33_554_432uL
private const val VISITOR_DATA_TTL_MS = 30L * 60L * 1000L

/**
 * Dedicated single-thread dispatcher backed by an [NSThread] with a 32 MB stack.
 *
 * YouTube's `n`-transform recurses far deeper than the default 512 KB secondary pthread stack on
 * iOS, and QuickJS executes it directly on the native C stack. Running all [FaradayCipherEngine]
 * operations on this single 32 MB thread guarantees both thread affinity and stack headroom.
 */
@OptIn(ExperimentalForeignApi::class)
private object LargeStackJsDispatcher : CoroutineDispatcher() {
    private val queue = Channel<Runnable>(Channel.UNLIMITED)

    init {
        val thread =
            NSThread {
                runBlocking {
                    for (task in queue) {
                        runCatching { task.run() }
                            .onFailure { Logger.e(TAG, "QuickJS task failed: ${it.message}") }
                    }
                }
            }
        thread.name = "SimpMusic-QuickJs"
        thread.stackSize = JS_THREAD_STACK_BYTES.convert()
        thread.start()
    }

    override fun dispatch(
        context: CoroutineContext,
        block: Runnable,
    ) {
        queue.trySend(block)
    }
}

private val IOS_PLAYER_CLIENT =
    YouTubeClient(
        clientName = "IOS",
        clientVersion = "20.10.4",
        deviceMake = "Apple",
        deviceModel = "iPhone16,2",
        userAgent = "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
        api_key = YouTubeClient.IOS.api_key,
        osName = "iPhone",
        osVersion = "18.3.2.22D82",
        timeZone = "UTC",
        utcOffsetMinutes = 0,
        xClientName = 5,
    )

private val ANDROID_VR_CLIENT =
    YouTubeClient(
        clientName = "ANDROID_VR",
        clientVersion = "1.62.27",
        deviceMake = "Oculus",
        deviceModel = "Quest 3",
        userAgent = "com.google.android.apps.youtube.vr.oculus/1.62.27 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
        api_key = YouTubeClient.ANDROID.api_key,
        osName = "Android",
        osVersion = "12L",
        xClientName = 28,
    )

@OptIn(ExperimentalSerializationApi::class, ExperimentalTime::class)
actual class Extractor {
    @Volatile
    private var cookie: String? = null

    @Volatile
    private var cachedVisitorData: String? = null

    @Volatile
    private var cachedVisitorDataAtMs: Long = 0L

    private val json =
        Json {
            ignoreUnknownKeys = true
            isLenient = true
            explicitNulls = false
        }

    private val httpClient by lazy {
        HttpClient(getEngine()) {
            expectSuccess = false
            install(ContentNegotiation) {
                json(json)
            }
        }
    }

    private val bridgedLogger =
        InnerTubeLogger { event ->
            val msg = event.message + event.details.entries.joinToString(prefix = " [", postfix = "]") { "${it.key}=${it.value}" }
            when (event.level) {
                InnerTubeLogLevel.DEBUG -> Logger.d(TAG, msg)
                InnerTubeLogLevel.INFO -> Logger.i(TAG, msg)
                InnerTubeLogLevel.WARN -> Logger.w(TAG, msg)
                InnerTubeLogLevel.ERROR -> Logger.e(TAG, msg)
            }
        }

    private val faradayEngine by lazy {
        FaradayCipherEngine(
            httpClient = HttpClient(getEngine()),
            jsThread = LargeStackJsDispatcher,
            logger = bridgedLogger,
        )
    }

    actual fun init() {
        // Eagerly touch the 32 MB JS dispatcher so the worker thread is ready before first play.
        LargeStackJsDispatcher
    }

    actual fun logIn(cookie: String?) {
        this.cookie = cookie?.takeIf { it.isNotBlank() }
    }

    actual fun newPipePlayer(videoId: String): List<Pair<Int, String>> =
        runBlocking {
            // Tier 1: Direct unencrypted MP4/AAC + HLS streams from native InnerTube clients (no JS needed).
            extractDirectClient(videoId, IOS_PLAYER_CLIENT, "InnerTube · iOS")?.let { return@runBlocking it }
            extractDirectClient(videoId, ANDROID_VR_CLIENT, "InnerTube · AndroidVR")?.let { return@runBlocking it }

            // Tier 2: WEB_REMIX / TVHTML5 deciphered locally via FaradayCipherEngine + QuickJS (supports YT Premium 256k AAC).
            extractCipheredClient(videoId, YouTubeClient.WEB_REMIX, includeLogin = true, label = "InnerTube · WebRemix+Faraday")
                ?.let { return@runBlocking it }
            extractCipheredClient(videoId, YouTubeClient.TVHTML5, includeLogin = false, label = "InnerTube · TVHTML5+Faraday")
                ?.let { return@runBlocking it }

            emptyList()
        }

    actual fun liveHlsUrl(videoId: String): String? =
        runBlocking {
            fetchLiveHls(videoId, IOS_PLAYER_CLIENT, "InnerTube · iOS · live")
                ?: fetchLiveHls(videoId, YouTubeClient.ANDROID, "InnerTube · Android · live")
        }

    private suspend fun getVisitorData(): String? {
        val now = Clock.System.now().toEpochMilliseconds()
        cachedVisitorData?.takeIf { now - cachedVisitorDataAtMs < VISITOR_DATA_TTL_MS }?.let { return it }
        return runCatching {
            val raw = httpClient.get("https://music.youtube.com/sw.js_data").bodyAsText()
            val cleaned = if (raw.startsWith(")]}'")) raw.substringAfter('\n') else raw
            val parsed = json.parseToJsonElement(cleaned).jsonArray
            val visitor =
                parsed[0]
                    .jsonArray[2]
                    .jsonArray
                    .first {
                        (it as? JsonArray)
                            ?.getOrNull(0)
                            ?.jsonPrimitive
                            ?.content
                            ?.startsWith("Cgt") == true
                    }.jsonArray[0]
                    .jsonPrimitive
                    .content
            cachedVisitorData = visitor
            cachedVisitorDataAtMs = now
            visitor
        }.onFailure {
            Logger.w(TAG, "Failed to fetch visitorData: ${it.message}")
        }.getOrNull()
    }

    private suspend fun extractDirectClient(
        videoId: String,
        client: YouTubeClient,
        label: String,
    ): List<Pair<Int, String>>? =
        runCatching {
            val visitor = getVisitorData()
            val response =
                httpClient
                    .post("https://www.youtube.com/youtubei/v1/player") {
                        contentType(ContentType.Application.Json)
                        header(HttpHeaders.UserAgent, client.userAgent)
                        client.xClientName?.let { header("X-YouTube-Client-Name", "$it") }
                        header("X-YouTube-Client-Version", client.clientVersion)
                        visitor?.let { header("X-Goog-Visitor-Id", it) }
                        parameter("prettyPrint", false)
                        setBody(
                            PlayerBody(
                                context = client.toContext(YouTubeLocale(gl = "US", hl = "en"), visitor),
                                videoId = videoId,
                                playlistId = null,
                                cpn = null,
                            ),
                        )
                    }.body<PlayerResponse>()

            if (response.playabilityStatus.status != "OK") {
                Logger.d(TAG, "$label refused $videoId: ${response.playabilityStatus.status} (${response.playabilityStatus.reason})")
                return null
            }

            val pairs = mutableListOf<Pair<Int, String>>()
            val allFormats = response.streamingData?.formats.orEmpty() + response.streamingData?.adaptiveFormats.orEmpty()
            for (fmt in allFormats) {
                val url = fmt.url?.takeIf { it.isNotEmpty() } ?: continue
                pairs.add(fmt.itag to url)
            }
            response.streamingData?.hlsManifestUrl?.takeIf { it.isNotEmpty() }?.let { hls ->
                pairs.add(96 to hls)
            }
            if (!hasUsableIosStream(pairs)) {
                Logger.d(TAG, "$label returned no usable MP4/HLS stream for $videoId (itags=${pairs.map { it.first }})")
                return null
            }
            if (!probeStreamReachable(pairs)) {
                Logger.d(TAG, "$label stream probe failed for $videoId")
                return null
            }
            ExtractSource.record(videoId, label)
            Logger.i(TAG, "Resolved $videoId via $label (itags=${pairs.map { it.first }})")
            pairs
        }.onFailure {
            Logger.w(TAG, "$label extraction error for $videoId: ${it.message}")
        }.getOrNull()

    private suspend fun extractCipheredClient(
        videoId: String,
        client: YouTubeClient,
        includeLogin: Boolean,
        label: String,
    ): List<Pair<Int, String>>? =
        runCatching {
            val info = faradayEngine.playerInfo() ?: return null
            val visitor = getVisitorData()
            val endpoint =
                if (client == YouTubeClient.WEB_REMIX) {
                    "https://music.youtube.com/youtubei/v1/player"
                } else {
                    "https://www.youtube.com/youtubei/v1/player"
                }
            val origin =
                if (client == YouTubeClient.WEB_REMIX) {
                    "https://music.youtube.com"
                } else {
                    "https://www.youtube.com"
                }
            val activeCookie = if (includeLogin) cookie else null
            val response =
                httpClient
                    .post(endpoint) {
                        contentType(ContentType.Application.Json)
                        header(HttpHeaders.UserAgent, client.userAgent)
                        header("Origin", origin)
                        header("Referer", "$origin/")
                        header("X-YouTube-Client-Name", client.xClientName?.toString() ?: if (client == YouTubeClient.WEB_REMIX) "67" else "7")
                        header("X-YouTube-Client-Version", client.clientVersion)
                        visitor?.let { header("X-Goog-Visitor-Id", it) }
                        if (!activeCookie.isNullOrBlank()) {
                            header("Cookie", activeCookie)
                            parseCookieString(activeCookie)["SAPISID"]?.let { sapisid ->
                                val ts = Clock.System.now().epochSeconds
                                val hash = sha1("$ts $sapisid $origin")
                                header(HttpHeaders.Authorization, "SAPISIDHASH ${ts}_$hash")
                            }
                        }
                        parameter("prettyPrint", false)
                        setBody(
                            PlayerBody(
                                context =
                                    client.toContext(YouTubeLocale(gl = "US", hl = "en"), visitor).let { ctx ->
                                        if (client == YouTubeClient.TVHTML5) {
                                            ctx.copy(thirdParty = Context.ThirdParty(embedUrl = "https://www.youtube.com/watch?v=$videoId"))
                                        } else {
                                            ctx
                                        }
                                    },
                                videoId = videoId,
                                playlistId = null,
                                cpn = null,
                                playbackContext =
                                    PlayerBody.PlaybackContext(
                                        contentPlaybackContext =
                                            PlayerBody.PlaybackContext.ContentPlaybackContext(
                                                signatureTimestamp = info.signatureTimestamp,
                                            ),
                                    ),
                            ),
                        )
                    }.body<PlayerResponse>()

            if (response.playabilityStatus.status != "OK") {
                Logger.d(TAG, "$label refused $videoId: ${response.playabilityStatus.status}")
                return null
            }

            val allFormats = response.streamingData?.formats.orEmpty() + response.streamingData?.adaptiveFormats.orEmpty()
            val sigChallenges = mutableListOf<String>()
            val nChallenges = mutableListOf<String>()

            data class PendingFormat(
                val itag: Int,
                val rawUrl: String,
                val sigChallenge: String?,
                val sigParam: String,
                val nChallenge: String?,
            )

            val pending =
                allFormats.mapNotNull { fmt ->
                    val directUrl = fmt.url?.takeIf { it.isNotEmpty() }
                    if (directUrl != null) {
                        val nVal = runCatching { URLBuilder(directUrl).parameters["n"] }.getOrNull()
                        if (nVal != null) nChallenges.add(nVal)
                        PendingFormat(fmt.itag, directUrl, null, "sig", nVal)
                    } else {
                        val cipher = fmt.signatureCipher?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                        val params = parseQueryString(cipher)
                        val baseUrl = params["url"] ?: return@mapNotNull null
                        val s = params["s"]
                        val sp = params["sp"] ?: "sig"
                        if (s != null) sigChallenges.add(s)
                        val nVal = runCatching { URLBuilder(baseUrl).parameters["n"] }.getOrNull()
                        if (nVal != null) nChallenges.add(nVal)
                        PendingFormat(fmt.itag, baseUrl, s, sp, nVal)
                    }
                }

            val decoded = faradayEngine.decode(info.playerId, sigChallenges, nChallenges)
            val pairs = mutableListOf<Pair<Int, String>>()
            for (item in pending) {
                val builder = runCatching { URLBuilder(item.rawUrl) }.getOrNull() ?: continue
                if (item.sigChallenge != null) {
                    val solvedSig = decoded.signatures[item.sigChallenge] ?: continue
                    builder.parameters[item.sigParam] = solvedSig
                }
                if (item.nChallenge != null) {
                    decoded.nParameters[item.nChallenge]?.let { solvedN ->
                        builder.parameters["n"] = solvedN
                    }
                }
                pairs.add(item.itag to builder.buildString())
            }
            response.streamingData?.hlsManifestUrl?.takeIf { it.isNotEmpty() }?.let { hls ->
                pairs.add(96 to hls)
            }

            if (!hasUsableIosStream(pairs)) return null
            if (!probeStreamReachable(pairs)) {
                Logger.w(TAG, "$label URL rejected by CDN for $videoId; invalidating cipher cache")
                faradayEngine.invalidate()
                return null
            }
            ExtractSource.record(videoId, label)
            Logger.i(TAG, "Resolved $videoId via $label (itags=${pairs.map { it.first }})")
            pairs
        }.onFailure {
            Logger.w(TAG, "$label extraction error for $videoId: ${it.message}")
        }.getOrNull()

    private suspend fun fetchLiveHls(
        videoId: String,
        client: YouTubeClient,
        label: String,
    ): String? =
        runCatching {
            val visitor = getVisitorData()
            val response =
                httpClient
                    .post("https://www.youtube.com/youtubei/v1/player") {
                        contentType(ContentType.Application.Json)
                        header(HttpHeaders.UserAgent, client.userAgent)
                        client.xClientName?.let { header("X-YouTube-Client-Name", "$it") }
                        header("X-YouTube-Client-Version", client.clientVersion)
                        visitor?.let { header("X-Goog-Visitor-Id", it) }
                        parameter("prettyPrint", false)
                        setBody(
                            PlayerBody(
                                context = client.toContext(YouTubeLocale(gl = "US", hl = "en"), visitor),
                                videoId = videoId,
                                playlistId = null,
                                cpn = null,
                            ),
                        )
                    }.body<PlayerResponse>()
            response.streamingData
                ?.hlsManifestUrl
                ?.takeIf { it.isNotEmpty() }
                ?.also { ExtractSource.record(videoId, label) }
        }.onFailure {
            Logger.w(TAG, "$label live HLS failed for $videoId: ${it.message}")
        }.getOrNull()

    private fun hasUsableIosStream(pairs: List<Pair<Int, String>>): Boolean {
        val itags = pairs.map { it.first }.toSet()
        // 141 = 256k AAC, 140 = 128k AAC, 139 = 48k HE-AAC, 18/22 = muxed MP4, 96 = HLS
        return itags.any { it == 140 || it == 141 || it == 139 || it == 18 || it == 22 || it == 96 }
    }

    private suspend fun probeStreamReachable(pairs: List<Pair<Int, String>>): Boolean {
        val sample =
            pairs.firstOrNull { it.first == 140 }?.second
                ?: pairs.firstOrNull { it.first == 141 }?.second
                ?: pairs.firstOrNull { it.first == 139 }?.second
                ?: pairs.firstOrNull { it.first == 18 }?.second
                ?: pairs.firstOrNull()?.second
                ?: return false
        if (sample.contains(".m3u8")) return true
        return runCatching {
            val status =
                httpClient
                    .get(sample) {
                        header(HttpHeaders.Range, "bytes=0-0")
                    }.status.value
            status in 200..299
        }.getOrDefault(false)
    }

    actual fun mergeAudioVideoDownload(filePath: String): DownloadProgress = DownloadProgress.failed("Not supported on iOS")

    actual fun saveAudioWithThumbnail(
        filePath: String,
        track: SongItem,
    ): DownloadProgress = DownloadProgress.AUDIO_DONE
}