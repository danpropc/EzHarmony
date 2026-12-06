package com.maxrave.simpmusic.expect

import com.maxrave.data.db.documentDirectory

// The app's Documents folder, which the Files app shows once UIFileSharingEnabled is set.
actual fun getDownloadFolderPath(): String = documentDirectory() + "/Downloads"
