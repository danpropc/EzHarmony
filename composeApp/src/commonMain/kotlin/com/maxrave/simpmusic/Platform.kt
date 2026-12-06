package com.maxrave.simpmusic

sealed class Platform {
    object Android : Platform()

    object iOS : Platform()

    object Desktop : Platform()

    fun osName(): String = getPlatformOsName()
}

expect fun getPlatform(): Platform

internal expect fun getPlatformOsName(): String