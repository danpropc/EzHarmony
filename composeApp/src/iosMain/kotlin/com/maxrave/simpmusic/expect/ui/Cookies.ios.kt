package com.maxrave.simpmusic.expect.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.UIKitView
import com.maxrave.common.Config
import com.maxrave.logger.Logger
import kotlinx.cinterop.ExperimentalForeignApi
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSDate
import platform.Foundation.NSHTTPCookie
import platform.Foundation.NSHTTPCookieStorage
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequest
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.WebKit.WKNavigation
import platform.WebKit.WKNavigationDelegateProtocol
import platform.WebKit.WKScriptMessage
import platform.WebKit.WKScriptMessageHandlerProtocol
import platform.WebKit.WKUserContentController
import platform.WebKit.WKUserScript
import platform.WebKit.WKUserScriptInjectionTime
import platform.WebKit.WKWebView
import platform.WebKit.WKWebViewConfiguration
import platform.WebKit.WKWebsiteDataStore
import platform.darwin.NSObject

private const val TAG = "PlatformWebView"

/**
 * Google refuses to sign in inside an embedded browser whose user agent does not look like a real
 * one ("This browser or app may not be secure"). WKWebView's default UA lacks the `Version/… Safari/…`
 * tokens, so present desktop Safari — which also makes music.youtube.com land on its plain root URL,
 * the page LogInScreen waits for.
 */
private const val SAFARI_USER_AGENT =
    "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Safari/605.1.15"

private const val DISCORD_LOGIN_URL = "https://discord.com/login"
private const val DISCORD_MESSAGE_HANDLER = "simpDiscordToken"

/**
 * Discord deletes `window.localStorage` once the app loads, so the token is read through a fresh
 * same-origin iframe (the same trick the Android WebView uses). Discord is a single page app: after
 * signing in it only pushes `/app` / `/channels/...` onto history, so a navigation callback never
 * fires — poll instead and post the token back once.
 */
private const val DISCORD_TOKEN_SCRIPT =
    """
(function () {
  if (window.__simpDiscordPoll) return;
  window.__simpDiscordPoll = setInterval(function () {
    try {
      if (!/^\/(app|channels)/.test(location.pathname)) return;
      var frame = document.createElement('iframe');
      frame.style.display = 'none';
      document.body.appendChild(frame);
      var raw = frame.contentWindow.localStorage.token;
      frame.remove();
      if (raw && raw.length > 2) {
        clearInterval(window.__simpDiscordPoll);
        window.webkit.messageHandlers.$DISCORD_MESSAGE_HANDLER.postMessage(raw.slice(1, -1));
      }
    } catch (e) {}
  }, 800);
})();
"""

/**
 * Cookies WKWebView holds live in its own WKHTTPCookieStore, which is only readable asynchronously,
 * while [WebViewCookieManager.getCookie] is synchronous. The login web views copy the store here
 * right before reporting a finished page, so the caller reads a complete jar — HttpOnly cookies
 * (SID, __Secure-3PSID, …) included, which NSHTTPCookieStorage alone would not see.
 */
private var webKitCookieSnapshot: List<NSHTTPCookie> = emptyList()

actual fun createWebViewCookieManager(): WebViewCookieManager =
    object : WebViewCookieManager {
        private val storage get() = NSHTTPCookieStorage.sharedHTTPCookieStorage

        override fun getCookie(url: String): String {
            val nsUrl = NSURL.URLWithString(url) ?: return ""
            val host = nsUrl.host?.lowercase() ?: return ""
            val fromStorage = storage.cookiesForURL(nsUrl).orEmpty().filterIsInstance<NSHTTPCookie>()
            val fromWebKit = webKitCookieSnapshot.filter { it.matchesHost(host) }
            // WebKit's copy wins: it is what the page that just finished signing in actually holds.
            val merged = LinkedHashMap<String, String>()
            fromStorage.forEach { merged[it.name] = it.value }
            fromWebKit.forEach { merged[it.name] = it.value }
            return merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
        }

        override fun removeAllCookies() {
            webKitCookieSnapshot = emptyList()
            storage.cookies.orEmpty().filterIsInstance<NSHTTPCookie>().forEach(storage::deleteCookie)
            clearWebKitData {}
        }
    }

private fun NSHTTPCookie.matchesHost(host: String): Boolean {
    val cookieDomain = domain.lowercase().removePrefix(".")
    return host == cookieDomain || host.endsWith(".$cookieDomain")
}

/** Wipes every cookie / storage entry WKWebView keeps, so a new sign-in starts from a clean slate. */
private fun clearWebKitData(onDone: () -> Unit) {
    WKWebsiteDataStore.defaultDataStore().removeDataOfTypes(
        WKWebsiteDataStore.allWebsiteDataTypes(),
        modifiedSince = NSDate.dateWithTimeIntervalSince1970(0.0),
        completionHandler = onDone,
    )
}

private fun WKWebView.snapshotCookies(onDone: () -> Unit) {
    configuration.websiteDataStore.httpCookieStore.getAllCookies { cookies ->
        webKitCookieSnapshot = cookies.orEmpty().filterIsInstance<NSHTTPCookie>()
        onDone()
    }
}

private fun WKWebView.loadUrl(url: String) {
    val nsUrl = NSURL.URLWithString(url)
    if (nsUrl == null) {
        Logger.e(TAG, "Invalid login URL: $url")
        return
    }
    loadRequest(NSURLRequest.requestWithURL(nsUrl))
}

/**
 * music.youtube.com may come back as `https://music.youtube.com` or with tracking query items;
 * LogInScreen compares against [Config.YOUTUBE_MUSIC_MAIN_URL] exactly, so report the root that way.
 */
private fun NSURL.reportedUrl(): String {
    val raw = absoluteString ?: return ""
    val path = path.orEmpty()
    return if (host == "music.youtube.com" && (path.isEmpty() || path == "/")) Config.YOUTUBE_MUSIC_MAIN_URL else raw
}

@OptIn(ExperimentalForeignApi::class)
private fun newWebView(configuration: WKWebViewConfiguration = WKWebViewConfiguration()): WKWebView {
    configuration.websiteDataStore = WKWebsiteDataStore.defaultDataStore()
    return WKWebView(frame = CGRectMake(0.0, 0.0, 0.0, 0.0), configuration = configuration).apply {
        customUserAgent = SAFARI_USER_AGENT
        allowsBackForwardNavigationGestures = true
    }
}

private class LoginNavigationDelegate(
    private val state: MutableState<WebViewState>,
    private val onFinished: (String) -> Unit,
) : NSObject(),
    WKNavigationDelegateProtocol {
    override fun webView(
        webView: WKWebView,
        didFinishNavigation: WKNavigation?,
    ) {
        state.value = WebViewState.Finished
        val url = webView.URL?.reportedUrl() ?: return
        webView.snapshotCookies { onFinished(url) }
    }
}

private class DiscordTokenHandler(
    private val onToken: (String) -> Unit,
) : NSObject(),
    WKScriptMessageHandlerProtocol {
    private var delivered = false

    override fun userContentController(
        userContentController: WKUserContentController,
        didReceiveScriptMessage: WKScriptMessage,
    ) {
        val token = (didReceiveScriptMessage.body as? String)?.takeIf { it.isNotBlank() } ?: return
        if (delivered) return
        delivered = true
        onToken(token)
    }
}

@Composable
actual fun PlatformWebView(
    state: MutableState<WebViewState>,
    initUrl: String,
    aboveContent: @Composable (BoxScope.() -> Unit),
    clearCookies: Boolean,
    onPageFinished: (String) -> Unit,
) {
    val currentOnPageFinished by rememberUpdatedState(onPageFinished)
    // WKWebView keeps its navigation delegate weakly, so Compose has to own it.
    val delegate =
        remember(state) {
            LoginNavigationDelegate(state) { url ->
                Logger.d(TAG, "Finished: $url")
                currentOnPageFinished(url)
            }
        }
    Box(Modifier.fillMaxSize()) {
        UIKitView(
            factory = {
                newWebView().apply {
                    navigationDelegate = delegate
                    state.value = WebViewState.Loading(0)
                    if (clearCookies) {
                        webKitCookieSnapshot = emptyList()
                        clearWebKitData { loadUrl(initUrl) }
                    } else {
                        loadUrl(initUrl)
                    }
                }
            },
            modifier = Modifier.fillMaxSize(),
            onRelease = { webView ->
                webView.stopLoading()
                webView.navigationDelegate = null
            },
        )
        aboveContent()
    }
}

@Composable
actual fun DiscordWebView(
    state: MutableState<WebViewState>,
    aboveContent: @Composable (BoxScope.() -> Unit),
    onLoginDone: (token: String) -> Unit,
) {
    val currentOnLoginDone by rememberUpdatedState(onLoginDone)
    val tokenHandler = remember { DiscordTokenHandler { token -> currentOnLoginDone(token) } }
    val delegate = remember(state) { LoginNavigationDelegate(state) {} }
    Box(Modifier.fillMaxSize()) {
        UIKitView(
            factory = {
                val configuration =
                    WKWebViewConfiguration().apply {
                        userContentController.addUserScript(
                            WKUserScript(
                                source = DISCORD_TOKEN_SCRIPT,
                                injectionTime = WKUserScriptInjectionTime.WKUserScriptInjectionTimeAtDocumentEnd,
                                forMainFrameOnly = true,
                            ),
                        )
                        userContentController.addScriptMessageHandler(tokenHandler, name = DISCORD_MESSAGE_HANDLER)
                    }
                newWebView(configuration).apply {
                    navigationDelegate = delegate
                    state.value = WebViewState.Loading(0)
                    loadUrl(DISCORD_LOGIN_URL)
                }
            },
            modifier = Modifier.fillMaxSize(),
            onRelease = { webView ->
                webView.stopLoading()
                webView.navigationDelegate = null
                // The content controller retains its handler strongly; drop it so nothing leaks.
                webView.configuration.userContentController
                    .removeScriptMessageHandlerForName(DISCORD_MESSAGE_HANDLER)
            },
        )
        aboveContent()
    }
}
