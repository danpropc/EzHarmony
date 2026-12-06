package com.maxrave.simpmusic.expect

import io.ktor.client.HttpClient

/** Creates an [HttpClient] backed by the native platform engine (Darwin/NSURLSession on iOS, CIO on Android/JVM). */
internal expect fun createPlatformHttpClient(): HttpClient
