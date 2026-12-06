package com.maxrave.simpmusic

actual fun getPlatform(): Platform = Platform.Desktop

internal actual fun getPlatformOsName(): String = System.getProperty("os.name") ?: "jvm"