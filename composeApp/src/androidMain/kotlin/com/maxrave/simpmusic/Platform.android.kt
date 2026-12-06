package com.maxrave.simpmusic

actual fun getPlatform(): Platform = Platform.Android

internal actual fun getPlatformOsName(): String = "android"