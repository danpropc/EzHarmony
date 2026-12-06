package com.maxrave.simpmusic.expect.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect

// Phase 1: no AVCaptureSession scanner yet; the room code can still be typed in.
@Composable
actual fun RoomQrScanner(
    onRoomCode: (String) -> Unit,
    onUnreadable: () -> Unit,
    onDismiss: () -> Unit,
) {
    LaunchedEffect(Unit) { onDismiss() }
}
