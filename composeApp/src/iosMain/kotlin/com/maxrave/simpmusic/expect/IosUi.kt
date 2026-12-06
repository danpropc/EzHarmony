package com.maxrave.simpmusic.expect

import platform.UIKit.UIActivityViewController
import platform.UIKit.UIApplication
import platform.UIKit.UIViewController
import platform.UIKit.popoverPresentationController
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

/** The view controller currently on top, the one a share sheet or picker has to be presented from. */
@Suppress("DEPRECATION")
internal fun topViewController(): UIViewController? {
    var top = UIApplication.sharedApplication.keyWindow?.rootViewController
    while (top?.presentedViewController != null) {
        top = top.presentedViewController
    }
    return top
}

internal fun runOnMain(block: () -> Unit) {
    dispatch_async(dispatch_get_main_queue()) { block() }
}

/** Presents the system share sheet for [items] (NSString, NSURL, UIImage...). False when no window is up yet. */
internal fun presentShareSheet(items: List<Any>): Boolean {
    val top = topViewController() ?: return false
    runOnMain {
        val controller = UIActivityViewController(activityItems = items, applicationActivities = null)
        // iPad shows the sheet as a popover, which crashes without an anchor.
        controller.popoverPresentationController?.sourceView = top.view
        top.presentViewController(controller, animated = true, completion = null)
    }
    return true
}
