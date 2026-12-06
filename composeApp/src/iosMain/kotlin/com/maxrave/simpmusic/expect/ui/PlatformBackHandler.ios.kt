package com.maxrave.simpmusic.expect.ui

import androidx.compose.runtime.Composable

@Composable
internal actual fun PlatformBackHandler(
    enabled: Boolean,
    onBack: () -> Unit,
) {
    // iOS has no system back button; screens use their own back arrows.
}
