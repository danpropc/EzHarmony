package com.maxrave.simpmusic.expect.ui

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGColorSpaceCreateDeviceRGB
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreImage.CIContext
import platform.CoreImage.CIFilter
import platform.CoreImage.filterWithName
import platform.CoreImage.kCIFormatRGBA8
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.dataUsingEncoding
import platform.Foundation.setValue

// CoreImage's generator draws one pixel per module, so reading its pixels back gives the matrix.
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
actual fun encodeQrMatrix(text: String): QrMatrix {
    val filter = CIFilter.filterWithName("CIQRCodeGenerator") ?: return QrMatrix(1, BooleanArray(1))
    filter.setValue(NSString.create(string = text).dataUsingEncoding(NSUTF8StringEncoding), forKey = "inputMessage")
    filter.setValue("M", forKey = "inputCorrectionLevel")
    val image = filter.outputImage ?: return QrMatrix(1, BooleanArray(1))
    val size = image.extent.useContents { size.width.toInt() }
    if (size <= 0) return QrMatrix(1, BooleanArray(1))
    return memScoped {
        val pixels = allocArray<UByteVar>(size * size * 4)
        val colorSpace = CGColorSpaceCreateDeviceRGB()
        CIContext.contextWithOptions(null).render(
            image,
            toBitmap = pixels,
            rowBytes = (size * 4).toLong(),
            bounds = image.extent,
            format = kCIFormatRGBA8,
            colorSpace = colorSpace,
        )
        CGColorSpaceRelease(colorSpace)
        // Dark pixel = set module. Red channel is enough: the generator draws pure black on white.
        QrMatrix(size, BooleanArray(size * size) { pixels[it * 4].toInt() < 128 })
    }
}
