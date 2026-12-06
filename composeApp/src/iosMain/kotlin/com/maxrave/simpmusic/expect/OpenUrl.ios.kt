package com.maxrave.simpmusic.expect

import com.maxrave.logger.Logger
import platform.Foundation.NSURL
import platform.UIKit.UIApplication

actual fun openUrl(url: String) {
    val nsUrl = NSURL.URLWithString(url)
    if (nsUrl == null) {
        Logger.w("OpenUrl", "Not a valid URL: $url")
        return
    }
    runOnMain {
        UIApplication.sharedApplication.openURL(nsUrl, options = emptyMap<Any?, Any?>(), completionHandler = null)
    }
}

actual fun shareUrl(
    title: String,
    url: String,
) {
    val items = listOfNotNull<Any>(title.takeIf { it.isNotBlank() }, NSURL.URLWithString(url) ?: url)
    presentShareSheet(items)
}
