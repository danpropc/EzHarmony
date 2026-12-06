package com.maxrave.data.io

import com.maxrave.data.db.documentDirectory
import okio.FileSystem
import okio.SYSTEM

actual fun fileSystem(): FileSystem = FileSystem.SYSTEM
actual fun fileDir(): String = documentDirectory() + "/SimpMusic"