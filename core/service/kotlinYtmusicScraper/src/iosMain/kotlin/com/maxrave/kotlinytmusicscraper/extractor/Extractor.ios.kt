package com.maxrave.kotlinytmusicscraper.extractor

import com.maxrave.kotlinytmusicscraper.cipher.FaradayCipherEngine
import com.maxrave.kotlinytmusicscraper.cipher.InnerTubeLogLevel
import com.maxrave.kotlinytmusicscraper.cipher.InnerTubeLogger
import com.maxrave.kotlinytmusicscraper.models.SongItem
import com.maxrave.kotlinytmusicscraper.models.YouTubeClient
import com.maxrave.kotlinytmusicscraper.models.response.DownloadProgress
import com.maxrave.kotlinytmusicscraper.utils.parseCookieString
import com.maxrave.kotlinytmusicscraper.utils.sha1
import com.maxrave.ktorext.getEngine
import com.maxrave.logger.Logger
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.HttpRedirect
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.URLBuilder
import io.ktor.http.contentType
import io.ktor.http.encodeURLParameter
import io.ktor.http.parseQueryString
import io.ktor.serialization.kotlinx.json.json
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.convert
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.daysUntil
import kotlinx.datetime.toLocalDateTime
import kotlinx.datetime.todayIn
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import platform.Foundation.NSThread
import kotlin.concurrent.Volatile
import kotlin.coroutines.CoroutineContext
import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

private const val TAG = "ExtractorIos"
private const val NONCE_ALPHABET = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-_"
private const val JS_THREAD_STACK_BYTES: ULong = 33_554_432uL
private const val VISITOR_DATA_TTL_MS = 30L * 60L * 1000L
private const val PIPEPIPE_DECODE_API_URL = "https://api.pipepipe.dev/decoder/decode"
private const val PIPEPIPE_USER_AGENT = "PipePipe/4.9.0"
private const val IFRAME_API_URL = "https://www.youtube.com/iframe_api"
private const val APPLE_CORE_MEDIA_UA =
    "AppleCoreMedia/1.0.0.22D82 (iPhone; U; CPU OS 18_3_2 like Mac OS X; en_us)"

private val VISITOR_DATA_REGEX = Regex("^Cg[stuv][A-Za-z0-9_%-]{15,}")
private val INLINE_VISITOR_DATA_REGEX = Regex(""""(Cg[stuv][A-Za-z0-9_%-]{15,})"""")
private val PLAYER_HASH_REGEX = Regex("""player\\?/([a-z0-9]{8})\\?/""")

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

private data class MobileClientSpec(
    val clientName: String,
    val clientVersion: String,
    val clientId: String,
    val userAgent: String,
    val platform: String = "MOBILE",
    val clientScreen: String = "WATCH",
    val deviceMake: String? = null,
    val deviceModel: String? = null,
    val osName: String? = null,
    val osVersion: String? = null,
    val androidSdkVersion: Int? = null,
)

private data class CipherClientSpec(
    val clientName: String,
    val clientVersion: String,
    val clientId: String,
    val userAgent: String,
    val endpoint: String,
    val origin: String,
    val includeLogin: Boolean,
    val includeThirdPartyEmbed: Boolean = false,
    val deviceMake: String? = null,
    val deviceModel: String? = null,
    val osName: String? = null,
    val osVersion: String? = null,
)

// Mirrors PipePipeExtractor (bba8d84453) & BravePipeExtractor (991b158fee) primary mobile clients.
private val VISIONOS_CLIENT =
    MobileClientSpec(
        clientName = "VISIONOS",
        clientVersion = "1.04",
        clientId = "101",
        userAgent = "com.google.visionos.youtube/1.04(RealityDevice17,1; U; CPU visionOS 26_6_0 like Mac OS X; US)",
        deviceMake = "Apple",
        deviceModel = "RealityDevice17,1",
        osName = "visionOS",
        osVersion = "26.6.0.23O770",
    )

private val IOS_MOBILE_CLIENT =
    MobileClientSpec(
        clientName = "IOS",
        clientVersion = "20.10.4",
        clientId = "5",
        userAgent = "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X; US)",
        deviceMake = "Apple",
        deviceModel = "iPhone16,2",
        osName = "iPhone",
        osVersion = "18.3.2.22D82",
    )

private val ANDROID_REEL_CLIENT =
    MobileClientSpec(
        clientName = "ANDROID",
        clientVersion = "21.03.36",
        clientId = "3",
        userAgent = "com.google.android.youtube/21.03.36 (Linux; U; Android 15; US) gzip",
        osName = "Android",
        osVersion = "16",
        androidSdkVersion = 36,
    )

private val ANDROID_VR_MOBILE_CLIENT =
    MobileClientSpec(
        clientName = "ANDROID_VR",
        clientVersion = "1.65.10",
        clientId = "28",
        userAgent = "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
        deviceMake = "Oculus",
        deviceModel = "Quest 3",
        osName = "Android",
        osVersion = "12L",
        androidSdkVersion = 32,
    )

private val ANDROID_LIVE_CLIENT =
    MobileClientSpec(
        clientName = "ANDROID",
        clientVersion = "21.26.364",
        clientId = "3",
        userAgent = "com.google.android.youtube/21.26.364 (Linux; U; Android 11) gzip",
        osName = "Android",
        osVersion = "11",
        androidSdkVersion = 30,
    )

private val TV_SAMSUNG_CLIENT =
    CipherClientSpec(
        clientName = "TVHTML5",
        clientVersion = "5.20260707",
        clientId = "7",
        userAgent = "Mozilla/5.0 (SMART-TV; Linux; Tizen 2.4.0) AppleWebKit/538.1 (KHTML, like Gecko) Version/2.4.0 TV Safari/538.1",
        endpoint = "https://www.youtube.com/youtubei/v1/player",
        origin = "https://www.youtube.com",
        includeLogin = false,
        deviceMake = "Samsung",
        deviceModel = "UKS9800",
        osName = "Tizen",
        osVersion = "2.4.0",
    )

private val TV_SIMPLY_CLIENT =
    CipherClientSpec(
        clientName = "TVHTML5_SIMPLY",
        clientVersion = "1.0",
        clientId = "75",
        userAgent = YouTubeClient.USER_AGENT_WEB,
        endpoint = "https://www.youtube.com/youtubei/v1/player",
        origin = "https://www.youtube.com",
        includeLogin = false,
    )

private val WEB_REMIX_CIPHER_CLIENT =
    CipherClientSpec(
        clientName = "WEB_REMIX",
        clientVersion = YouTubeClient.WEB_REMIX.clientVersion,
        clientId = "67",
        userAgent = YouTubeClient.WEB_REMIX.userAgent,
        endpoint = "https://music.youtube.com/youtubei/v1/player",
        origin = "https://music.youtube.com",
        includeLogin = true,
    )

@OptIn(ExperimentalSerializationApi::class, ExperimentalTime::class)
actual class Extractor {
    @Volatile
    private var cookie: String? = null

    private data class CachedVisitor(
        val value: String,
        val fetchedAtMs: Long,
    )

    private val visitorMutex = Mutex()
    private val clientVisitorCache = HashMap<String, CachedVisitor>()

    private val json =
        Json {
            ignoreUnknownKeys = true
            isLenient = true
            explicitNulls = false
        }

    private val httpClient by lazy {
        HttpClient(getEngine()) {
            expectSuccess = false
            install(HttpRedirect) {
                checkHttpMethod = false
                allowHttpsDowngrade = true
            }
            install(HttpTimeout) {
                requestTimeoutMillis = 12_000L
                connectTimeoutMillis = 8_000L
                socketTimeoutMillis = 12_000L
            }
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
            // Tier 1: Apple-native clients (visionOS / iOS) FIRST — even when signed in — because
            // they return an HLS VOD manifest containing pure ADTS-AAC audio playlists (itag 234/233)
            // that Apple's AVPlayer plays natively. Standalone adaptive MP4s (itag 140/141) use
            // `ftypdash` (sidx + moof/mdat), which AVURLAsset cannot demux directly without HLS.
            extractMobilePlayer(videoId, VISIONOS_CLIENT, "InnerTube · visionOS")?.let { return@runBlocking it }
            extractMobilePlayer(videoId, IOS_MOBILE_CLIENT, "InnerTube · iOS")?.let { return@runBlocking it }

            // Tier 2: Progressive MP4 (itag 18/22, non-fragmented ftypmp42) from mobile/web/TV clients.
            extractAndroidReel(videoId, "InnerTube · AndroidReel")?.let { return@runBlocking it }
            if (!cookie.isNullOrBlank()) {
                extractCipheredClient(videoId, WEB_REMIX_CIPHER_CLIENT, "InnerTube · WebRemix")?.let { return@runBlocking it }
            }
            extractMobilePlayer(videoId, ANDROID_VR_MOBILE_CLIENT, "InnerTube · AndroidVR")?.let { return@runBlocking it }

            // Tier 3: TVHTML5 clients deciphered locally via FaradayCipherEngine (QuickJS) with
            // automatic fallback to api.pipepipe.dev when the local player table is stale.
            extractCipheredClient(videoId, TV_SAMSUNG_CLIENT, "InnerTube · TVSamsung")?.let { return@runBlocking it }
            extractCipheredClient(videoId, TV_SIMPLY_CLIENT, "InnerTube · TVSimply")?.let { return@runBlocking it }

            emptyList()
        }

    actual fun liveHlsUrl(videoId: String): String? =
        runBlocking {
            fetchLiveHls(videoId, ANDROID_LIVE_CLIENT, "InnerTube · Android · live")
                ?: fetchLiveHls(videoId, VISIONOS_CLIENT, "InnerTube · visionOS · live")
                ?: fetchLiveHls(videoId, IOS_MOBILE_CLIENT, "InnerTube · iOS · live")
        }

    private fun randomNonce(length: Int): String =
        buildString(length) {
            repeat(length) {
                append(NONCE_ALPHABET[Random.nextInt(NONCE_ALPHABET.length)])
            }
        }

    private fun buildMobileClientJson(
        spec: MobileClientSpec,
        visitorData: String?,
    ): JsonObject =
        buildJsonObject {
            put("clientName", spec.clientName)
            put("clientVersion", spec.clientVersion)
            put("clientScreen", spec.clientScreen)
            put("platform", spec.platform)
            put("hl", "en")
            put("gl", "US")
            put("utcOffsetMinutes", 0)
            visitorData?.takeIf { it.isNotBlank() }?.let { put("visitorData", it) }
            spec.deviceMake?.let { put("deviceMake", it) }
            spec.deviceModel?.let { put("deviceModel", it) }
            spec.osName?.let { put("osName", it) }
            spec.osVersion?.let { put("osVersion", it) }
            spec.androidSdkVersion?.let { put("androidSdkVersion", it) }
        }

    private fun findVisitorDataInJson(element: JsonElement): String? =
        when (element) {
            is JsonPrimitive -> {
                if (element.isString) {
                    element.contentOrNull?.takeIf { VISITOR_DATA_REGEX.containsMatchIn(it) }
                } else {
                    null
                }
            }

            is JsonArray -> element.firstNotNullOfOrNull(::findVisitorDataInJson)
            is JsonObject -> element.values.firstNotNullOfOrNull(::findVisitorDataInJson)
        }

    private suspend fun invalidateCachedVisitor(cacheKey: String) {
        visitorMutex.withLock {
            clientVisitorCache.remove(cacheKey)
        }
    }

    private suspend fun getMobileVisitorData(spec: MobileClientSpec): String? {
        val now = Clock.System.now().toEpochMilliseconds()
        visitorMutex.withLock {
            clientVisitorCache[spec.clientName]
                ?.takeIf { now - it.fetchedAtMs < VISITOR_DATA_TTL_MS }
                ?.let { return it.value }
        }

        val body =
            buildJsonObject {
                putJsonObject("context") {
                    put("client", buildMobileClientJson(spec, visitorData = null))
                }
            }

        for (host in listOf("https://www.youtube.com", "https://youtubei.googleapis.com")) {
            val fetched =
                runCatching {
                    httpClient
                        .post("$host/youtubei/v1/visitor_id") {
                            contentType(ContentType.Application.Json)
                            header(HttpHeaders.UserAgent, spec.userAgent)
                            header("X-Goog-Api-Format-Version", "2")
                            header("X-YouTube-Client-Name", spec.clientId)
                            header("X-YouTube-Client-Version", spec.clientVersion)
                            parameter("prettyPrint", false)
                            setBody(body)
                        }.body<JsonObject>()["responseContext"]
                        ?.jsonObject
                        ?.get("visitorData")
                        ?.jsonPrimitive
                        ?.contentOrNull
                        ?.takeIf { it.isNotBlank() }
                }.getOrNull()

            if (fetched != null) {
                visitorMutex.withLock {
                    clientVisitorCache[spec.clientName] = CachedVisitor(fetched, now)
                }
                return fetched
            }
        }

        return getWebVisitorData()
    }

    private suspend fun getWebVisitorData(): String? {
        val cacheKey = "WEB_SW"
        val now = Clock.System.now().toEpochMilliseconds()
        visitorMutex.withLock {
            clientVisitorCache[cacheKey]
                ?.takeIf { now - it.fetchedAtMs < VISITOR_DATA_TTL_MS }
                ?.let { return it.value }
        }

        val swFetched =
            runCatching {
                val raw =
                    httpClient
                        .get("https://music.youtube.com/sw.js_data") {
                            header(HttpHeaders.UserAgent, YouTubeClient.USER_AGENT_WEB)
                        }.bodyAsText()
                val cleaned = if (raw.startsWith(")]}'")) raw.substringAfter('\n').trimStart() else raw
                runCatching { findVisitorDataInJson(json.parseToJsonElement(cleaned)) }.getOrNull()
                    ?: INLINE_VISITOR_DATA_REGEX.find(cleaned)?.groupValues?.getOrNull(1)
            }.onFailure {
                Logger.w(TAG, "Failed to parse sw.js_data visitorData: ${it.message}")
            }.getOrNull()

        if (!swFetched.isNullOrBlank()) {
            visitorMutex.withLock {
                clientVisitorCache[cacheKey] = CachedVisitor(swFetched, now)
            }
            return swFetched
        }

        val fallback =
            runCatching {
                val body =
                    buildJsonObject {
                        putJsonObject("context") {
                            putJsonObject("client") {
                                put("clientName", "WEB_REMIX")
                                put("clientVersion", YouTubeClient.WEB_REMIX.clientVersion)
                                put("hl", "en")
                                put("gl", "US")
                            }
                        }
                    }
                httpClient
                    .post("https://www.youtube.com/youtubei/v1/visitor_id") {
                        contentType(ContentType.Application.Json)
                        header(HttpHeaders.UserAgent, YouTubeClient.USER_AGENT_WEB)
                        header("X-Goog-Api-Format-Version", "2")
                        header("X-YouTube-Client-Name", "67")
                        header("X-YouTube-Client-Version", YouTubeClient.WEB_REMIX.clientVersion)
                        parameter("prettyPrint", false)
                        setBody(body)
                    }.body<JsonObject>()["responseContext"]
                    ?.jsonObject
                    ?.get("visitorData")
                    ?.jsonPrimitive
                    ?.contentOrNull
                    ?.takeIf { it.isNotBlank() }
            }.getOrNull()

        if (!fallback.isNullOrBlank()) {
            visitorMutex.withLock {
                clientVisitorCache[cacheKey] = CachedVisitor(fallback, now)
            }
        }
        return fallback
    }

    private fun isValidPlayerResponse(
        responseObj: JsonObject,
        expectedVideoId: String,
        label: String,
    ): Boolean {
        val playability = responseObj["playabilityStatus"]?.jsonObject
        val status = playability?.get("status")?.jsonPrimitive?.contentOrNull
        if (!status.equals("OK", ignoreCase = true)) {
            val reason = playability?.get("reason")?.jsonPrimitive?.contentOrNull
            Logger.d(TAG, "$label refused $expectedVideoId: $status ($reason)")
            return false
        }
        val returnedId =
            responseObj["videoDetails"]
                ?.jsonObject
                ?.get("videoId")
                ?.jsonPrimitive
                ?.contentOrNull
        if (!returnedId.isNullOrBlank() && returnedId != expectedVideoId) {
            Logger.w(TAG, "$label returned replacement videoId=$returnedId for $expectedVideoId")
            return false
        }
        return true
    }

    private fun extractDirectPairsFromStreamingData(
        streamingData: JsonObject?,
        cpn: String?,
    ): List<Pair<Int, String>> {
        if (streamingData == null) return emptyList()
        val pairs = mutableListOf<Pair<Int, String>>()
        val formats = (streamingData["formats"] as? JsonArray).orEmpty()
        val adaptive = (streamingData["adaptiveFormats"] as? JsonArray).orEmpty()
        for (elem in formats + adaptive) {
            val fmt = elem as? JsonObject ?: continue
            val itag = fmt["itag"]?.jsonPrimitive?.intOrNull ?: continue
            val rawUrl = fmt["url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: continue
            val finalUrl =
                if (!cpn.isNullOrBlank() && !rawUrl.contains(".m3u8") && !rawUrl.contains("cpn=")) {
                    val sep = if ('?' in rawUrl) '&' else '?'
                    "$rawUrl${sep}cpn=$cpn"
                } else {
                    rawUrl
                }
            pairs.add(itag to finalUrl)
        }
        streamingData["hlsManifestUrl"]
            ?.jsonPrimitive
            ?.contentOrNull
            ?.takeIf { it.isNotBlank() }
            ?.let { hls ->
                pairs.add(96 to hls)
            }
        return pairs
    }

    private suspend fun extractMobilePlayer(
        videoId: String,
        spec: MobileClientSpec,
        label: String,
    ): List<Pair<Int, String>>? =
        runCatching {
            val visitor = getMobileVisitorData(spec)
            val cpn = randomNonce(16)
            val tParam = randomNonce(12)
            val body =
                buildJsonObject {
                    putJsonObject("context") {
                        put("client", buildMobileClientJson(spec, visitor))
                    }
                    put("videoId", videoId)
                    put("cpn", cpn)
                    put("contentCheckOk", true)
                    put("racyCheckOk", true)
                }

            val responseObj =
                httpClient
                    .post("https://youtubei.googleapis.com/youtubei/v1/player") {
                        contentType(ContentType.Application.Json)
                        header(HttpHeaders.UserAgent, spec.userAgent)
                        header("X-Goog-Api-Format-Version", "2")
                        header("X-YouTube-Client-Name", spec.clientId)
                        header("X-YouTube-Client-Version", spec.clientVersion)
                        visitor?.let { header("X-Goog-Visitor-Id", it) }
                        parameter("prettyPrint", false)
                        parameter("t", tParam)
                        parameter("id", videoId)
                        setBody(body)
                    }.body<JsonObject>()

            if (!isValidPlayerResponse(responseObj, videoId, label)) {
                invalidateCachedVisitor(spec.clientName)
                return null
            }

            val pairs = extractDirectPairsFromStreamingData(responseObj["streamingData"] as? JsonObject, cpn)
            if (!hasUsableIosStream(pairs)) {
                Logger.d(TAG, "$label returned no usable MP4/HLS stream for $videoId (itags=${pairs.map { it.first }})")
                return null
            }
            val verified = filterOrVerifyReachablePairs(pairs)
            if (verified.isEmpty()) {
                Logger.d(TAG, "$label stream probe failed for $videoId")
                return null
            }
            ExtractSource.record(videoId, label)
            Logger.i(TAG, "Resolved $videoId via $label (itags=${verified.map { it.first }})")
            verified
        }.onFailure {
            Logger.w(TAG, "$label extraction error for $videoId: ${it.message}")
        }.getOrNull()

    private suspend fun extractAndroidReel(
        videoId: String,
        label: String,
    ): List<Pair<Int, String>>? =
        runCatching {
            val spec = ANDROID_REEL_CLIENT
            val visitor = getMobileVisitorData(spec)
            val cpn = randomNonce(16)
            val tParam = randomNonce(12)
            val body =
                buildJsonObject {
                    putJsonObject("context") {
                        put("client", buildMobileClientJson(spec, visitor))
                    }
                    putJsonObject("playerRequest") {
                        put("videoId", videoId)
                        put("cpn", cpn)
                        put("contentCheckOk", true)
                        put("racyCheckOk", true)
                    }
                    put("disablePlayerResponse", false)
                }

            val outerObj =
                httpClient
                    .post("https://youtubei.googleapis.com/youtubei/v1/reel/reel_item_watch") {
                        contentType(ContentType.Application.Json)
                        header(HttpHeaders.UserAgent, spec.userAgent)
                        header("X-Goog-Api-Format-Version", "2")
                        header("X-YouTube-Client-Name", spec.clientId)
                        header("X-YouTube-Client-Version", spec.clientVersion)
                        visitor?.let { header("X-Goog-Visitor-Id", it) }
                        parameter("prettyPrint", false)
                        parameter("t", tParam)
                        parameter("id", videoId)
                        parameter("\$fields", "playerResponse")
                        setBody(body)
                    }.body<JsonObject>()

            val playerResp = outerObj["playerResponse"] as? JsonObject ?: return null
            if (!isValidPlayerResponse(playerResp, videoId, label)) {
                invalidateCachedVisitor(spec.clientName)
                return null
            }

            val pairs = extractDirectPairsFromStreamingData(playerResp["streamingData"] as? JsonObject, cpn)
            if (!hasUsableIosStream(pairs)) return null
            val verified = filterOrVerifyReachablePairs(pairs)
            if (verified.isEmpty()) return null

            ExtractSource.record(videoId, label)
            Logger.i(TAG, "Resolved $videoId via $label (itags=${verified.map { it.first }})")
            verified
        }.onFailure {
            Logger.w(TAG, "$label extraction error for $videoId: ${it.message}")
        }.getOrNull()

    private suspend fun resolvePlayerMetadata(): FaradayCipherEngine.PlayerInfo? {
        faradayEngine.playerInfo()?.let { return it }
        // Fallback when YouTube rotates to a brand-new player hash not yet in player_configs.json:
        // read the 8-char hash off iframe_api so remote api.pipepipe.dev decoding can still run.
        return runCatching {
            val iframe =
                httpClient
                    .get(IFRAME_API_URL) {
                        header(HttpHeaders.UserAgent, "okhttp/5.4.0")
                    }.bodyAsText()
            val playerId = PLAYER_HASH_REGEX.find(iframe)?.groupValues?.getOrNull(1) ?: return null
            val today = Clock.System.todayIn(TimeZone.UTC)
            val epoch = Instant.fromEpochSeconds(0).toLocalDateTime(TimeZone.UTC).date
            FaradayCipherEngine.PlayerInfo(playerId = playerId, signatureTimestamp = epoch.daysUntil(today))
        }.getOrNull()
    }

    private suspend fun decodeViaPipePipeApi(
        playerId: String,
        signatures: List<String>,
        nParameters: List<String>,
    ): FaradayCipherEngine.DecodeResult? =
        runCatching {
            val distinctN = nParameters.distinct()
            val distinctSig = signatures.distinct()
            if (distinctN.isEmpty() && distinctSig.isEmpty()) {
                return FaradayCipherEngine.DecodeResult(emptyMap(), emptyMap())
            }
            val url =
                buildString {
                    append(PIPEPIPE_DECODE_API_URL)
                    append("?player=")
                    append(playerId.encodeURLParameter())
                    if (distinctN.isNotEmpty()) {
                        append("&n=")
                        append(distinctN.joinToString(",") { it.encodeURLParameter() })
                    }
                    if (distinctSig.isNotEmpty()) {
                        append("&sig=")
                        append(distinctSig.joinToString(",") { it.encodeURLParameter() })
                    }
                }
            val res =
                httpClient
                    .get(url) {
                        header(HttpHeaders.UserAgent, PIPEPIPE_USER_AGENT)
                    }.body<JsonObject>()
            if (res["type"]?.jsonPrimitive?.contentOrNull != "result") return null
            val responses = res["responses"] as? JsonArray ?: return null

            val solvedN = HashMap<String, String>()
            val solvedSig = HashMap<String, String>()
            var idx = 0
            if (distinctN.isNotEmpty()) {
                val nObj = (responses.getOrNull(idx++) as? JsonObject) ?: return null
                if (nObj["type"]?.jsonPrimitive?.contentOrNull != "result") return null
                val data = nObj["data"] as? JsonObject ?: return null
                for (n in distinctN) {
                    val v = data[n]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotEmpty() } ?: return null
                    solvedN[n] = v
                }
            }
            if (distinctSig.isNotEmpty()) {
                val sObj = (responses.getOrNull(idx) as? JsonObject) ?: return null
                if (sObj["type"]?.jsonPrimitive?.contentOrNull != "result") return null
                val data = sObj["data"] as? JsonObject ?: return null
                for (s in distinctSig) {
                    val v = data[s]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotEmpty() } ?: return null
                    solvedSig[s] = v
                }
            }
            FaradayCipherEngine.DecodeResult(signatures = solvedSig, nParameters = solvedN)
        }.onFailure {
            Logger.w(TAG, "pipepipe.dev remote decode failed: ${it.message}")
        }.getOrNull()

    private suspend fun extractCipheredClient(
        videoId: String,
        spec: CipherClientSpec,
        label: String,
    ): List<Pair<Int, String>>? =
        runCatching {
            val info = resolvePlayerMetadata() ?: return null
            val visitor = getWebVisitorData()
            val cpn = randomNonce(16)
            val activeCookie = if (spec.includeLogin) cookie else null

            val body =
                buildJsonObject {
                    putJsonObject("context") {
                        putJsonObject("client") {
                            put("clientName", spec.clientName)
                            put("clientVersion", spec.clientVersion)
                            put("userAgent", spec.userAgent)
                            put("hl", "en")
                            put("gl", "US")
                            put("timeZone", "UTC")
                            put("utcOffsetMinutes", 0)
                            visitor?.let { put("visitorData", it) }
                            spec.deviceMake?.let { put("deviceMake", it) }
                            spec.deviceModel?.let { put("deviceModel", it) }
                            spec.osName?.let { put("osName", it) }
                            spec.osVersion?.let { put("osVersion", it) }
                        }
                        if (spec.includeThirdPartyEmbed) {
                            putJsonObject("thirdParty") {
                                put("embedUrl", "https://www.youtube.com/watch?v=$videoId")
                            }
                        }
                    }
                    putJsonObject("playbackContext") {
                        putJsonObject("contentPlaybackContext") {
                            put("html5Preference", "HTML5_PREF_WANTS")
                            put("signatureTimestamp", info.signatureTimestamp)
                        }
                    }
                    put("videoId", videoId)
                    put("cpn", cpn)
                    put("contentCheckOk", true)
                    put("racyCheckOk", true)
                }

            val responseObj =
                httpClient
                    .post(spec.endpoint) {
                        contentType(ContentType.Application.Json)
                        header(HttpHeaders.UserAgent, spec.userAgent)
                        header("Origin", spec.origin)
                        header("Referer", "${spec.origin}/")
                        header("X-YouTube-Client-Name", spec.clientId)
                        header("X-YouTube-Client-Version", spec.clientVersion)
                        visitor?.let { header("X-Goog-Visitor-Id", it) }
                        if (!activeCookie.isNullOrBlank()) {
                            header("Cookie", activeCookie)
                            parseCookieString(activeCookie)["SAPISID"]?.let { sapisid ->
                                val ts = Clock.System.now().epochSeconds
                                val hash = sha1("$ts $sapisid ${spec.origin}")
                                header(HttpHeaders.Authorization, "SAPISIDHASH ${ts}_$hash")
                            }
                        }
                        parameter("prettyPrint", false)
                        setBody(body)
                    }.body<JsonObject>()

            if (!isValidPlayerResponse(responseObj, videoId, label)) {
                return null
            }

            val streamingData = responseObj["streamingData"] as? JsonObject ?: return null
            val allFormats =
                (streamingData["formats"] as? JsonArray).orEmpty() +
                    (streamingData["adaptiveFormats"] as? JsonArray).orEmpty()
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
                allFormats.mapNotNull { elem ->
                    val fmt = elem as? JsonObject ?: return@mapNotNull null
                    val itag = fmt["itag"]?.jsonPrimitive?.intOrNull ?: return@mapNotNull null
                    val directUrl = fmt["url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotEmpty() }
                    if (directUrl != null) {
                        val nVal = runCatching { URLBuilder(directUrl).parameters["n"] }.getOrNull()
                        if (nVal != null) nChallenges.add(nVal)
                        PendingFormat(itag, directUrl, null, "sig", nVal)
                    } else {
                        val cipher =
                            (
                                fmt["signatureCipher"]?.jsonPrimitive?.contentOrNull
                                    ?: fmt["cipher"]?.jsonPrimitive?.contentOrNull
                            )?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                        val params = parseQueryString(cipher)
                        val baseUrl = params["url"] ?: return@mapNotNull null
                        val s = params["s"]
                        val sp = params["sp"] ?: "sig"
                        if (s != null) sigChallenges.add(s)
                        val nVal = runCatching { URLBuilder(baseUrl).parameters["n"] }.getOrNull()
                        if (nVal != null) nChallenges.add(nVal)
                        PendingFormat(itag, baseUrl, s, sp, nVal)
                    }
                }

            val hlsManifestUrl = streamingData["hlsManifestUrl"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotEmpty() }

            fun assemblePairs(decoded: FaradayCipherEngine.DecodeResult): List<Pair<Int, String>> {
                val result = mutableListOf<Pair<Int, String>>()
                for (item in pending) {
                    val builder = runCatching { URLBuilder(item.rawUrl) }.getOrNull() ?: continue
                    if (item.sigChallenge != null) {
                        val solvedSig = decoded.signatures[item.sigChallenge] ?: continue
                        builder.parameters[item.sigParam] = solvedSig
                    }
                    if (item.nChallenge != null) {
                        val solvedN = decoded.nParameters[item.nChallenge] ?: continue
                        builder.parameters["n"] = solvedN
                    }
                    if (builder.parameters["cpn"] == null) {
                        builder.parameters["cpn"] = cpn
                    }
                    result.add(item.itag to builder.buildString())
                }
                hlsManifestUrl?.let { result.add(96 to it) }
                return result
            }

            // Sub-tier A: Local QuickJS deciphering via FaradayCipherEngine
            val localDecoded = faradayEngine.decode(info.playerId, sigChallenges, nChallenges)
            val distinctSigs = sigChallenges.distinct()
            val distinctNs = nChallenges.distinct()
            val allSolvedLocally =
                distinctSigs.all { it in localDecoded.signatures } &&
                    distinctNs.all { it in localDecoded.nParameters }
            if (allSolvedLocally) {
                val localPairs = assemblePairs(localDecoded)
                if (hasUsableIosStream(localPairs)) {
                    val verified = filterOrVerifyReachablePairs(localPairs)
                    if (verified.isNotEmpty()) {
                        ExtractSource.record(videoId, "$label · Faraday")
                        Logger.i(TAG, "Resolved $videoId via $label · Faraday (itags=${verified.map { it.first }})")
                        return verified
                    } else {
                        Logger.w(TAG, "$label · Faraday URL rejected by CDN for $videoId; invalidating local cipher cache")
                        faradayEngine.invalidate()
                    }
                }
            }

            // Sub-tier B: Remote api.pipepipe.dev batch decoder fallback (handles brand-new player hashes)
            val remoteDecoded = decodeViaPipePipeApi(info.playerId, distinctSigs, distinctNs) ?: return null
            val remotePairs = assemblePairs(remoteDecoded)
            if (!hasUsableIosStream(remotePairs)) return null
            val verifiedRemote = filterOrVerifyReachablePairs(remotePairs)
            if (verifiedRemote.isEmpty()) return null

            ExtractSource.record(videoId, "$label · pipepipe.dev")
            Logger.i(TAG, "Resolved $videoId via $label · pipepipe.dev (itags=${verifiedRemote.map { it.first }})")
            verifiedRemote
        }.onFailure {
            Logger.w(TAG, "$label extraction error for $videoId: ${it.message}")
        }.getOrNull()

    private suspend fun fetchLiveHls(
        videoId: String,
        spec: MobileClientSpec,
        label: String,
    ): String? =
        runCatching {
            val visitor = getMobileVisitorData(spec)
            val body =
                buildJsonObject {
                    putJsonObject("context") {
                        put("client", buildMobileClientJson(spec, visitor))
                    }
                    put("videoId", videoId)
                    put("contentCheckOk", true)
                    put("racyCheckOk", true)
                }
            val responseObj =
                httpClient
                    .post("https://youtubei.googleapis.com/youtubei/v1/player") {
                        contentType(ContentType.Application.Json)
                        header(HttpHeaders.UserAgent, spec.userAgent)
                        header("X-Goog-Api-Format-Version", "2")
                        header("X-YouTube-Client-Name", spec.clientId)
                        header("X-YouTube-Client-Version", spec.clientVersion)
                        visitor?.let { header("X-Goog-Visitor-Id", it) }
                        parameter("prettyPrint", false)
                        setBody(body)
                    }.body<JsonObject>()
            responseObj["streamingData"]
                ?.jsonObject
                ?.get("hlsManifestUrl")
                ?.jsonPrimitive
                ?.contentOrNull
                ?.takeIf { it.isNotEmpty() }
                ?.also { ExtractSource.record(videoId, label) }
        }.onFailure {
            Logger.w(TAG, "$label live HLS failed for $videoId: ${it.message}")
        }.getOrNull()

    private fun hasUsableIosStream(pairs: List<Pair<Int, String>>): Boolean {
        val itags = pairs.map { it.first }.toSet()
        // Apple AVPlayer natively plays HLS VOD audio/video (235/234/233/96) and non-fragmented
        // progressive MP4 (22/18). Standalone adaptive MP4s (141/140/139) are `ftypdash` fMP4.
        return itags.any { it == 235 || it == 234 || it == 233 || it == 96 || it == 22 || it == 18 }
    }

    private fun parseHlsAudioPlaylists(masterManifestText: String): List<Pair<Int, String>> {
        data class AudioVariant(
            val groupId: Int,
            val uri: String,
            val rank: Int,
        )

        val candidates = mutableListOf<AudioVariant>()
        val uriRegex = Regex("""URI="([^"]+)"""")
        val groupRegex = Regex("""GROUP-ID="(\d+)"""")
        val nameRegex = Regex("""NAME="([^"]+)"""")
        val contentIdRegex = Regex("""YT-EXT-AUDIO-CONTENT-ID="([^"]+)"""")

        for (rawLine in masterManifestText.lineSequence()) {
            val line = rawLine.trim()
            if (!line.startsWith("#EXT-X-MEDIA:") || !line.contains("TYPE=AUDIO")) continue
            val uri = uriRegex.find(line)?.groupValues?.getOrNull(1)?.takeIf { it.startsWith("https://") } ?: continue
            val groupId = groupRegex.find(line)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: continue
            val isDefault = line.contains("DEFAULT=YES")
            val name = nameRegex.find(line)?.groupValues?.getOrNull(1).orEmpty()
            val contentId = contentIdRegex.find(line)?.groupValues?.getOrNull(1).orEmpty()
            val isOriginal =
                name.contains("original", ignoreCase = true) ||
                    contentId.endsWith(".4") ||
                    name.equals("Default", ignoreCase = true)
            val isDubbed = name.contains("dubbed", ignoreCase = true) || contentId.endsWith(".3")
            val rank =
                when {
                    isDefault && !isDubbed -> 0
                    isOriginal -> 1
                    isDefault -> 2
                    !isDubbed -> 3
                    else -> 4
                }
            candidates.add(AudioVariant(groupId = groupId, uri = uri, rank = rank))
        }

        // Keep the single best track per audio GROUP-ID, highest bitrate group first (235 > 234 > 233).
        return candidates
            .groupBy { it.groupId }
            .mapValues { (_, list) -> list.minBy { it.rank } }
            .values
            .sortedByDescending { it.groupId }
            .map { it.groupId to it.uri }
    }

    private suspend fun fetchAndVerifyHlsAudioPairs(masterHlsUrl: String): List<Pair<Int, String>>? =
        runCatching {
            val manifestText =
                httpClient
                    .get(masterHlsUrl) {
                        header(HttpHeaders.UserAgent, APPLE_CORE_MEDIA_UA)
                    }.takeIf { it.status.value in 200..299 }
                    ?.bodyAsText() ?: return null
            if (!manifestText.contains("#EXTM3U")) return null

            val audioPairs = parseHlsAudioPlaylists(manifestText)
            val samplePlaylistUrl =
                audioPairs.firstOrNull()?.second
                    ?: manifestText
                        .lineSequence()
                        .map { it.trim() }
                        .firstOrNull { it.startsWith("https://") }
                    ?: Regex("""URI="(https://[^"]+)"""").find(manifestText)?.groupValues?.getOrNull(1)
                    ?: return emptyList()

            val mediaPlaylistText =
                httpClient
                    .get(samplePlaylistUrl) {
                        header(HttpHeaders.UserAgent, APPLE_CORE_MEDIA_UA)
                    }.takeIf { it.status.value in 200..299 }
                    ?.bodyAsText() ?: return null

            // Verify that an actual audio/media segment is reachable (catches IP/token CDN 403s early).
            val firstSegmentUrl =
                mediaPlaylistText
                    .lineSequence()
                    .map { it.trim() }
                    .firstOrNull { it.startsWith("https://") }
            if (firstSegmentUrl != null) {
                val segOk =
                    httpClient
                        .prepareRequest(firstSegmentUrl) {
                            header(HttpHeaders.UserAgent, APPLE_CORE_MEDIA_UA)
                            header(HttpHeaders.Range, "bytes=0-1")
                        }.execute { it.status.value in 200..299 }
                if (!segOk) return null
            }

            audioPairs
        }.getOrNull()

    private suspend fun probeUrl(url: String): Boolean =
        runCatching {
            if (url.contains(".m3u8")) {
                fetchAndVerifyHlsAudioPairs(url) != null
            } else {
                httpClient
                    .prepareRequest(url) {
                        header(HttpHeaders.UserAgent, APPLE_CORE_MEDIA_UA)
                        header(HttpHeaders.Range, "bytes=0-1")
                    }.execute { response ->
                        response.status.value in 200..299
                    }
            }
        }.getOrDefault(false)

    /**
     * Verifies that an AVFoundation-playable stream actually answers 200/206 to `AppleCoreMedia`:
     * 1. Native HLS VOD audio-only media playlists (`234`/`233`/`235`) parsed from `hlsManifestUrl`
     *    plus the Master HLS playlist (`96`) for video mode.
     * 2. Progressive non-fragmented MP4 (`22`/`18`, `ftypmp42`) when HLS is absent.
     * Standalone adaptive `ftypdash` formats (`140`/`139`/`141`) are never accepted alone here, so
     * extraction keeps trying fallback tiers until an AVPlayer-compatible stream is found.
     */
    private suspend fun filterOrVerifyReachablePairs(pairs: List<Pair<Int, String>>): List<Pair<Int, String>> {
        val hlsPair = pairs.firstOrNull { it.first == 96 || it.second.contains(".m3u8") }
        if (hlsPair != null) {
            val hlsAudioPairs = fetchAndVerifyHlsAudioPairs(hlsPair.second)
            if (hlsAudioPairs != null) {
                // Prepend verified audio-only HLS VOD playlists (235/234/233) ahead of master HLS (96)
                // and remaining metadata pairs.
                return hlsAudioPairs + listOf(hlsPair) + pairs.filterNot { it === hlsPair }
            }
        }
        val progressivePair =
            pairs.firstOrNull { it.first == 22 }
                ?: pairs.firstOrNull { it.first == 18 }
        if (progressivePair != null && probeUrl(progressivePair.second)) {
            return pairs
        }
        return emptyList()
    }

    actual fun mergeAudioVideoDownload(filePath: String): DownloadProgress = DownloadProgress.failed("Not supported on iOS")

    actual fun saveAudioWithThumbnail(
        filePath: String,
        track: SongItem,
    ): DownloadProgress = DownloadProgress.AUDIO_DONE
}