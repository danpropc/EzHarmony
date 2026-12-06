package com.maxrave.simpmusic.expect

import java.text.Bidi
import java.text.Normalizer

internal actual class PlatformBidi actual constructor(
    text: String,
    defaultLeftToRight: Boolean,
) {
    private val delegate =
        Bidi(
            text,
            if (defaultLeftToRight) Bidi.DIRECTION_DEFAULT_LEFT_TO_RIGHT else Bidi.DIRECTION_DEFAULT_RIGHT_TO_LEFT,
        )

    actual fun baseIsLeftToRight(): Boolean = delegate.baseIsLeftToRight()

    actual val isLeftToRight: Boolean
        get() = delegate.isLeftToRight
}

internal actual fun normalizeNfd(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFD)
