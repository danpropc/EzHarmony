package com.maxrave.simpmusic.expect

internal expect class PlatformBidi(
    text: String,
    defaultLeftToRight: Boolean = true,
) {
    fun baseIsLeftToRight(): Boolean

    val isLeftToRight: Boolean
}

internal expect fun normalizeNfd(text: String): String
