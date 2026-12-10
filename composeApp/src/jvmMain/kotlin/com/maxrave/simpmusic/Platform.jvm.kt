package com.maxrave.simpmusic

actual fun getPlatform(): Platform = Platform.Desktop

actual fun getIosDeviceFlavor(): IosDeviceFlavor = IosDeviceFlavor.NONE

internal actual fun getPlatformOsName(): String = System.getProperty("os.name") ?: "jvm"