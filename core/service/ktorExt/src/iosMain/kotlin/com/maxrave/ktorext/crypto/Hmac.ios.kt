package com.maxrave.ktorext.crypto

import okio.ByteString.Companion.encodeUtf8
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

@OptIn(ExperimentalTime::class)
actual class Hmac actual constructor(
    private val algorithm: String,
    secretKey: String,
) {
    private val tokenTtl: Long = 300_000L
    private val keyByteString = secretKey.encodeUtf8()

    actual fun getMacTimestampPair(uri: String): Pair<String, String> {
        val timestamp = Clock.System.now().toEpochMilliseconds().toString()
        val data = "$timestamp$uri"
        val hmac = generateHmac(data)
        return hmac to timestamp
    }

    actual fun generateHmac(data: String): String {
        val input = data.encodeUtf8()
        val digest =
            when (algorithm.uppercase()) {
                "HMACSHA1", "HMAC-SHA1" -> input.hmacSha1(keyByteString)
                "HMACSHA512", "HMAC-SHA512" -> input.hmacSha512(keyByteString)
                else -> input.hmacSha256(keyByteString)
            }
        return digest.base64()
    }

    actual fun validateHmac(
        data: String,
        hmac: String,
    ): Boolean = generateHmac(data) == hmac

    actual fun isValidTimestamp(timestamp: String): Boolean {
        val requestTime = timestamp.toLongOrNull() ?: return false
        val currentTime = Clock.System.now().toEpochMilliseconds()
        return (currentTime - requestTime) < tokenTtl
    }
}