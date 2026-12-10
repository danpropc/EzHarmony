package com.maxrave.simpmusic

actual fun getPlatform(): Platform = Platform.Android

actual fun getIosDeviceFlavor(): IosDeviceFlavor = IosDeviceFlavor.NONE

internal actual fun getPlatformOsName(): String = "android"