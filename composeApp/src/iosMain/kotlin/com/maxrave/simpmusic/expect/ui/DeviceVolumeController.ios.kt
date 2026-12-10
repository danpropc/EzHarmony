package com.maxrave.simpmusic.expect.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.delay
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.outputVolume
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSDate
import platform.Foundation.timeIntervalSince1970
import platform.MediaPlayer.MPVolumeView
import platform.UIKit.UIApplication
import platform.UIKit.UIControlEventValueChanged
import platform.UIKit.UISlider
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

@OptIn(ExperimentalForeignApi::class)
private class IosDeviceVolumeController : DeviceVolumeController {
    private var _volumeFraction by mutableFloatStateOf(readSystemVolume())
    private var lastLocalWriteSec: Double = 0.0
    private var volumeView: MPVolumeView? = null

    override val volumeFraction: Float
        get() = _volumeFraction

    fun syncFromSystem() {
        val now = NSDate().timeIntervalSince1970
        if (now - lastLocalWriteSec < 0.45) return
        val current = readSystemVolume()
        if (kotlin.math.abs(current - _volumeFraction) > 0.005f) {
            _volumeFraction = current
        }
    }

    override fun setVolumeFraction(fraction: Float) {
        val clamped = fraction.coerceIn(0f, 1f)
        _volumeFraction = clamped
        lastLocalWriteSec = NSDate().timeIntervalSince1970
        dispatch_async(dispatch_get_main_queue()) {
            val view = ensureVolumeView() ?: return@dispatch_async
            val slider = findSlider(view) ?: return@dispatch_async
            slider.setValue(clamped, animated = false)
            slider.sendActionsForControlEvents(UIControlEventValueChanged)
        }
    }

    fun dispose() {
        dispatch_async(dispatch_get_main_queue()) {
            volumeView?.removeFromSuperview()
            volumeView = null
        }
    }

    private fun ensureVolumeView(): MPVolumeView? {
        volumeView?.let { existing ->
            if (existing.superview != null) return existing
        }
        val window = UIApplication.sharedApplication.keyWindow ?: return null
        val view =
            volumeView ?: MPVolumeView(frame = CGRectMake(-2000.0, -2000.0, 1.0, 1.0)).apply {
                alpha = 0.01
                clipsToBounds = true
            }
        if (view.superview == null) {
            window.addSubview(view)
        }
        volumeView = view
        return view
    }

    private fun findSlider(view: MPVolumeView): UISlider? {
        for (subview in view.subviews) {
            if (subview is UISlider) return subview
        }
        return null
    }

    private fun readSystemVolume(): Float =
        runCatching { AVAudioSession.sharedInstance().outputVolume.coerceIn(0f, 1f) }.getOrDefault(0.5f)
}

@Composable
actual fun rememberDeviceVolumeController(): DeviceVolumeController? {
    val controller = remember { IosDeviceVolumeController() }
    LaunchedEffect(controller) {
        while (true) {
            controller.syncFromSystem()
            delay(250L)
        }
    }
    DisposableEffect(controller) {
        onDispose { controller.dispose() }
    }
    return controller
}
