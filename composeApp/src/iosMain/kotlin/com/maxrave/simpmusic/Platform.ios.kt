package com.maxrave.simpmusic

import platform.UIKit.UIDevice

actual fun getPlatform(): Platform = Platform.iOS

internal actual fun getPlatformOsName(): String =
    "${UIDevice.currentDevice.systemName} ${UIDevice.currentDevice.systemVersion}"