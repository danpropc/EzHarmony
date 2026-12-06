package com.maxrave.simpmusic.expect

import com.maxrave.data.db.documentDirectory
import com.maxrave.logger.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import okio.SYSTEM
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL

private const val TAG = "ShareImage"

private fun writeBytes(
    dir: String,
    fileName: String,
    bytes: ByteArray,
): Path {
    val fs = FileSystem.SYSTEM
    val folder = dir.toPath()
    fs.createDirectories(folder)
    val file = folder / fileName
    fs.write(file) { write(bytes) }
    return file
}

// Saved under Documents/SimpMusic, which the Files app lists. Photos would need a library permission.
actual suspend fun saveImageToDevice(
    bytes: ByteArray,
    fileName: String,
): Boolean =
    withContext(Dispatchers.IO) {
        runCatching { writeBytes(documentDirectory() + "/SimpMusic", fileName, bytes) }
            .onFailure { Logger.w(TAG, "Could not save $fileName: ${it.message}") }
            .isSuccess
    }

actual suspend fun shareImage(
    bytes: ByteArray,
    fileName: String,
    chooserTitle: String,
    mimeType: String,
): Boolean {
    val file =
        withContext(Dispatchers.IO) {
            runCatching { writeBytes(NSTemporaryDirectory() + "share", fileName, bytes) }
                .onFailure { Logger.w(TAG, "Could not write $fileName: ${it.message}") }
                .getOrNull()
        } ?: return false
    return presentShareSheet(listOf(NSURL.fileURLWithPath(file.toString())))
}
