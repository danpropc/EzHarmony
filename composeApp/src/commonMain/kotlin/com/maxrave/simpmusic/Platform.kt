package com.maxrave.simpmusic

sealed class Platform {
    object Android : Platform()

    object iOS : Platform()

    object Desktop : Platform()

    fun osName(): String = getPlatformOsName()
}

enum class IosDeviceFlavor {
    NONE,
    IPHONE,
    IPAD,
}

expect fun getPlatform(): Platform

expect fun getIosDeviceFlavor(): IosDeviceFlavor

internal expect fun getPlatformOsName(): String