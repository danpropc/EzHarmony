package com.maxrave.kotlinytmusicscraper

import com.maxrave.kotlinytmusicscraper.models.YouTubeClient
import com.maxrave.kotlinytmusicscraper.models.YouTubeLocale
import com.maxrave.kotlinytmusicscraper.models.response.PlayerResponse
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StreamResolutionRegressionTest {
    @OptIn(ExperimentalSerializationApi::class)
    private val lenientJson =
        Json {
            ignoreUnknownKeys = true
            explicitNulls = false
            encodeDefaults = true
        }

    @Test
    fun blankVisitorDataNormalizesToNullInContext() {
        val ctxEmpty = YouTubeClient.WEB_REMIX.toContext(YouTubeLocale("VN", "vi"), "")
        val ctxSpaces = YouTubeClient.WEB_REMIX.toContext(YouTubeLocale("VN", "vi"), "   ")
        assertNull(ctxEmpty.client.visitorData)
        assertNull(ctxSpaces.client.visitorData)

        val serialized = lenientJson.encodeToString(ctxEmpty)
        assertTrue(!serialized.contains("\"visitorData\":\"\""), "Blank visitorData must not be serialized as empty string")
    }

    @Test
    fun playerResponseDeserializesWhenAudioConfigOrFormatsAreMissing() {
        val raw =
            """
            {
              "responseContext": {},
              "playabilityStatus": { "status": "OK" },
              "playerConfig": { "mediaCommonConfig": {} },
              "streamingData": {
                "hlsManifestUrl": "https://manifest.googlevideo.com/api/manifest/hls_variant/test.m3u8"
              }
            }
            """.trimIndent()
        val parsed = lenientJson.decodeFromString<PlayerResponse>(raw)
        assertNull(parsed.playerConfig?.audioConfig)
        assertTrue(parsed.streamingData?.adaptiveFormats?.isEmpty() == true)
        assertNotNull(parsed.streamingData?.hlsManifestUrl)
    }

    @Test
    fun liveVisitorDataParsesNestedSwJsData() =
        runBlocking {
            val yt = YouTube()
            val visitor = yt.visitorData()
            assertNotNull(visitor, "visitorData() must extract a valid visitor ID from nested sw.js_data or visitor_id")
            assertTrue(visitor.startsWith("Cg"), "Expected base64 protobuf visitorData starting with Cg, got: $visitor")
        }
}
