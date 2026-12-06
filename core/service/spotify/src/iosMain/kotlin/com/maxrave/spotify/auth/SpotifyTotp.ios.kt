package com.maxrave.spotify.auth

import okio.ByteString.Companion.toByteString

private const val BASE32_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

actual fun generateTotp(
    secret: String,
    timestamp: Long,
): String {
    val keyBytes = decodeBase32(secret)
    val counter = timestamp / 30_000L
    val counterBytes = ByteArray(8)
    for (i in 7 downTo 0) {
        counterBytes[i] = ((counter ushr ((7 - i) * 8)) and 0xFFL).toByte()
    }
    val hash = counterBytes.toByteString().hmacSha1(keyBytes.toByteString()).toByteArray()
    val offset = hash[hash.lastIndex].toInt() and 0x0F
    val binary =
        ((hash[offset].toInt() and 0x7F) shl 24) or
            ((hash[offset + 1].toInt() and 0xFF) shl 16) or
            ((hash[offset + 2].toInt() and 0xFF) shl 8) or
            (hash[offset + 3].toInt() and 0xFF)
    val otp = binary % 1_000_000
    return otp.toString().padStart(6, '0')
}

private fun decodeBase32(input: String): ByteArray {
    val clean = input.trim().trimEnd('=').uppercase()
    if (clean.isEmpty()) return ByteArray(0)
    val out = ArrayList<Byte>((clean.length * 5) / 8)
    var buffer = 0
    var bitsLeft = 0
    for (ch in clean) {
        val idx = BASE32_ALPHABET.indexOf(ch)
        if (idx < 0) continue
        buffer = (buffer shl 5) or idx
        bitsLeft += 5
        if (bitsLeft >= 8) {
            bitsLeft -= 8
            out.add(((buffer ushr bitsLeft) and 0xFF).toByte())
        }
    }
    return out.toByteArray()
}