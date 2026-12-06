package com.maxrave.simpmusic.viewModel

import com.eygraber.uri.Uri
import com.maxrave.data.db.documentDirectory
import com.maxrave.domain.repository.CacheRepository
import com.maxrave.domain.repository.CommonRepository
import com.maxrave.logger.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.Path.Companion.toPath
import okio.SYSTEM
import platform.Foundation.NSBundle
import platform.Foundation.NSUserDefaults

private const val TAG = "SettingsViewModel"

actual suspend fun calculateDataFraction(cacheRepository: CacheRepository): SettingsStorageSectionFraction? = null

actual suspend fun readPickedFile(uri: Uri): ByteArray =
    withContext(Dispatchers.IO) {
        val path = uri.path ?: uri.toString()
        FileSystem.SYSTEM.read(path.toPath()) { readByteArray() }
    }

// Phase 1: the file pickers do not return anything yet, so there is no file to restore from or back up to.
actual suspend fun restoreNative(
    commonRepository: CommonRepository,
    uri: Uri,
    getData: () -> Unit,
) {
    Logger.w(TAG, "Restore is not available on iOS yet ($uri)")
}

actual suspend fun backupNative(
    commonRepository: CommonRepository,
    uri: Uri,
    backupDownloaded: Boolean,
) {
    Logger.w(TAG, "Backup is not available on iOS yet ($uri)")
}

actual fun getPackageName(): String = NSBundle.mainBundle.bundleIdentifier ?: "com.maxrave.simpmusic"

actual fun getFileDir(): String = documentDirectory()

// Foundation reads AppleLanguages when the app starts, so the new language shows from the next launch.
actual fun changeLanguageNative(code: String) {
    val primary =
        code
            .substringBefore(',')
            .trim()
            .replace('_', '-')
            .replace(Regex("-r([A-Za-z]{2})(?=-|$)"), "-$1")
    val defaults = NSUserDefaults.standardUserDefaults
    if (primary.isEmpty()) {
        defaults.removeObjectForKey("AppleLanguages")
    } else {
        defaults.setObject(listOf(primary), forKey = "AppleLanguages")
    }
}
