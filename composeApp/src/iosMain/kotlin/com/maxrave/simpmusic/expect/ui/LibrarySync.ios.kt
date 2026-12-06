package com.maxrave.simpmusic.expect.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect

// Library sync hosts on desktop and pairs from Android; iOS has neither side yet.
@Composable
actual fun LibrarySyncDialog(onDismiss: () -> Unit) {
    LaunchedEffect(Unit) { onDismiss() }
}

actual fun restartAfterSyncedSettings() = Unit
