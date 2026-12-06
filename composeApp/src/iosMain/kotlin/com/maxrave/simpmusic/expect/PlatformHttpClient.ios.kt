package com.maxrave.simpmusic.expect

import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin

internal actual fun createPlatformHttpClient(): HttpClient =
    HttpClient(Darwin) {
        engine {
            configureRequest {
                setAllowsCellularAccess(true)
                setAllowsExpensiveNetworkAccess(true)
                setAllowsConstrainedNetworkAccess(true)
            }
            configureSession {
                timeoutIntervalForRequest = 30.0
                timeoutIntervalForResource = 300.0
                waitsForConnectivity = true
            }
        }
    }
