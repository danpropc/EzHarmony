package com.maxrave.simpmusic

import platform.Foundation.NSBundle
import platform.UIKit.UIDevice
import platform.UIKit.UIUserInterfaceIdiomPad

actual fun getPlatform(): Platform = Platform.iOS

actual fun getIosDeviceFlavor(): IosDeviceFlavor {
    val raw =
        (NSBundle.mainBundle.objectForInfoDictionaryKey("EzHarmonyDeviceFlavor") as? String)
            ?.trim()
            ?.lowercase()
    return when (raw) {
        "ipad" -> IosDeviceFlavor.IPAD
        "iphone" -> IosDeviceFlavor.IPHONE
        else ->
            if (UIDevice.currentDevice.userInterfaceIdiom == UIUserInterfaceIdiomPad) {
                IosDeviceFlavor.IPAD
            } else {
                IosDeviceFlavor.IPHONE
            }
    }
}

internal actual fun getPlatformOsName(): String =
    "${UIDevice.currentDevice.systemName} ${UIDevice.currentDevice.systemVersion}"