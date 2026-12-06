package com.maxrave.simpmusic.expect.ui

import androidx.compose.runtime.Composable

// iOS lets apps set the system volume only through MPVolumeView; null hides the volume row for now.
@Composable
actual fun rememberDeviceVolumeController(): DeviceVolumeController? = null
