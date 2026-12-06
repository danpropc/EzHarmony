@file:OptIn(ExperimentalForeignApi::class, DelicateCoroutinesApi::class)

package com.maxrave.ktorext.encoding

import io.ktor.util.ContentEncoder
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.toByteArray
import io.ktor.utils.io.writeFully
import io.ktor.utils.io.writer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import platform.darwin.COMPRESSION_BROTLI
import platform.darwin.compression_decode_buffer
import kotlin.coroutines.CoroutineContext

object BrotliEncoder : ContentEncoder {
    override val name: String = "br"

    override fun encode(
        source: ByteReadChannel,
        coroutineContext: CoroutineContext,
    ): ByteReadChannel = throw UnsupportedOperationException("Brotli encode is not supported on iOS.")

    override fun encode(
        source: ByteWriteChannel,
        coroutineContext: CoroutineContext,
    ): ByteWriteChannel = throw UnsupportedOperationException("Brotli encode is not supported on iOS.")

    override fun decode(
        source: ByteReadChannel,
        coroutineContext: CoroutineContext,
    ): ByteReadChannel =
        CoroutineScope(coroutineContext)
            .writer {
                val compressed = source.toByteArray()
                if (compressed.isEmpty()) return@writer
                val decoded = decompressBrotli(compressed) ?: compressed
                channel.writeFully(decoded)
            }.channel

    private fun decompressBrotli(src: ByteArray): ByteArray? {
        var capacity = (src.size * 4).coerceAtLeast(4096)
        repeat(6) {
            val dst = ByteArray(capacity)
            val written =
                src.usePinned { srcPinned ->
                    dst.usePinned { dstPinned ->
                        compression_decode_buffer(
                            dstPinned.addressOf(0).reinterpret(),
                            dst.size.convert(),
                            srcPinned.addressOf(0).reinterpret(),
                            src.size.convert(),
                            null,
                            COMPRESSION_BROTLI,
                        ).toInt()
                    }
                }
            if (written in 1 until capacity) {
                return dst.copyOf(written)
            }
            if (written == 0) {
                return null
            }
            capacity *= 2
        }
        return null
    }
}

actual fun createBrotliEncoder(): ContentEncoder = BrotliEncoder