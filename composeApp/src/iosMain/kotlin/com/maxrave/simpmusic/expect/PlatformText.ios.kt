package com.maxrave.simpmusic.expect

import kotlinx.cinterop.BetaInteropApi
import platform.Foundation.NSString
import platform.Foundation.create
import platform.Foundation.decomposedStringWithCanonicalMapping

internal actual class PlatformBidi actual constructor(
    text: String,
    defaultLeftToRight: Boolean,
) {
    private val baseLtr: Boolean
    private val allLtr: Boolean

    init {
        var firstStrong: Boolean? = null
        var hasRtl = false
        for (ch in text) {
            when (charDir(ch.code)) {
                1 -> {
                    if (firstStrong == null) firstStrong = true
                }
                -1 -> {
                    if (firstStrong == null) firstStrong = false
                    hasRtl = true
                }
            }
        }
        baseLtr = firstStrong ?: defaultLeftToRight
        allLtr = baseLtr && !hasRtl
    }

    actual fun baseIsLeftToRight(): Boolean = baseLtr

    actual val isLeftToRight: Boolean
        get() = allLtr
}

private fun charDir(cp: Int): Int =
    when {
        // Hebrew, Arabic, Syriac, Thaana, NKo, Samaritan, Mandaic, Arabic Extended/Presentation Forms
        cp in 0x0590..0x08FF ||
            cp in 0xFB1D..0xFDFF ||
            cp in 0xFE70..0xFEFF ||
            cp == 0x200F -> -1
        cp in 0x0041..0x005A ||
            cp in 0x0061..0x007A ||
            cp in 0x00C0..0x02B8 ||
            cp in 0x0370..0x058F ||
            cp in 0x0900..0x1FFF ||
            cp in 0x2E80..0xFAFF ||
            cp == 0x200E -> 1
        else -> 0
    }

@OptIn(BetaInteropApi::class)
internal actual fun normalizeNfd(text: String): String =
    NSString.create(string = text).decomposedStringWithCanonicalMapping
