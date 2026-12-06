package com.maxrave.simpmusic.expect

// Alternate icons need CFBundleAlternateIcons in Info.plist; until they ship, iOS keeps its primary icon.
actual fun currentAppIcon(): AppIconStyle? = null

actual fun setAppIcon(style: AppIconStyle) = Unit
