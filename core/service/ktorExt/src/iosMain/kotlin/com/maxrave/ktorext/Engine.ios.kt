package com.maxrave.ktorext

import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.HttpClientEngineConfig
import io.ktor.client.engine.HttpClientEngineFactory
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.engine.darwin.DarwinClientEngineConfig

/**
 * Shared iOS engine factory backed by NSURLSession ([Darwin]), pre-configured for cellular /
 * Low-Data-Mode streaming, connectivity handoff (Wi-Fi <-> cellular), and media-friendly timeouts.
 * Callers may still customize [DarwinClientEngineConfig] (such as proxy settings) inside `engine {}`.
 */
private object ConfiguredDarwinEngine : HttpClientEngineFactory<DarwinClientEngineConfig> {
    override fun create(block: DarwinClientEngineConfig.() -> Unit): HttpClientEngine =
        Darwin.create {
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
            block()
        }
}

actual fun getEngine(): HttpClientEngineFactory<HttpClientEngineConfig> = ConfiguredDarwinEngine