package com.maxrave.simpmusic.expect.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState

// Phase 1: no UIDocumentPickerViewController yet; the launcher answers "nothing picked" straight away.
@Composable
actual fun filePickerResult(onResultUri: (String?) -> Unit): FilePickerLauncher = rememberNoFileLauncher(onResultUri)

@Composable
actual fun fileSaverResult(
    fileName: String,
    mimeType: String,
    onResultUri: (String?) -> Unit,
): FilePickerLauncher = rememberNoFileLauncher(onResultUri)

@Composable
private fun rememberNoFileLauncher(onResultUri: (String?) -> Unit): FilePickerLauncher {
    val current by rememberUpdatedState(onResultUri)
    return remember {
        object : FilePickerLauncher {
            override fun launch() = current(null)
        }
    }
}
