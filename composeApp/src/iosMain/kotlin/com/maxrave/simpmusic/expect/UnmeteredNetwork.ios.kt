package com.maxrave.simpmusic.expect

// No NWPathMonitor yet, so Smart downloads treat the network as metered and wait.
actual fun isOnUnmeteredNetwork(): Boolean = false
