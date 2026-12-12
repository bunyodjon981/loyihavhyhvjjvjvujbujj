package com.example.data.remote

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class BridgeHttpResponse(
    val statusCode: Int,
    val body: String,
    val error: String? = null,
)

class WebViewApiBridge(private val appContext: Context) {

    companion object {
        const val CHROME_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36"
        private const val ORIGIN_URL = "https://www.instagram.com/"
    }

    private val initMutex = Mutex()
    private val pending = ConcurrentHashMap<String, CompletableDeferred<BridgeHttpResponse>>()

    @Volatile
    private var webView: WebView? = null

    @Volatile
    private var pageLoaded = false

    @Volatile
    private var readyDeferred: CompletableDeferred<Unit>? = null

    private inner class JsBridge {
        @JavascriptInterface
        fun onFetchResult(requestId: String, jsonPayload: String) {
            val deferred = pending.remove(requestId) ?: return
            val parsed = runCatching {
                val obj = JSONObject(jsonPayload)
                BridgeHttpResponse(
                    statusCode = obj.optInt("status", 0),
                    body = obj.optString("body", ""),
                    error = obj.optString("error", "").takeIf { it.isNotBlank() },
                )
            }.getOrElse {
                BridgeHttpResponse(statusCode = 0, body = "", error = it.localizedMessage)
            }
            deferred.complete(parsed)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun ensureInitialized() {
        if (webView != null && pageLoaded) return

        initMutex.withLock {
            if (webView != null && pageLoaded) return@withLock

            val deferred = CompletableDeferred<Unit>()
            readyDeferred = deferred

            withContext(Dispatchers.Main) {
                if (webView == null) {
                    CookieManager.getInstance().setAcceptCookie(true)
                    val wv = WebView(appContext).apply {
                        settings.apply {
                            javaScriptEnabled = true
                            domStorageEnabled = true
                            databaseEnabled = true
                            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                            userAgentString = CHROME_UA
                        }
                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                        addJavascriptInterface(JsBridge(), "AndroidIgBridge")
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(
                                view: WebView?,
                                request: WebResourceRequest?,
                            ): Boolean {
                                val u = request?.url?.toString().orEmpty()
                                return !u.startsWith("http://") && !u.startsWith("https://") ||
                                    u.contains("applink.instagram.com", ignoreCase = true)
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                super.onPageFinished(view, url)
                                pageLoaded = true
                                readyDeferred?.complete(Unit)
                            }
                        }
                        loadUrl(ORIGIN_URL)
                    }
                    webView = wv
                } else if (!pageLoaded) {
                    webView?.loadUrl(ORIGIN_URL)
                }
            }

            runCatching {
                withTimeout(15_000) {
                    deferred.await()
                }
            }
            pageLoaded = true
        }
    }

    suspend fun reset() {
        initMutex.withLock {
            pageLoaded = false
            withContext(Dispatchers.Main) {
                webView?.destroy()
                webView = null
            }
        }
    }

    suspend fun request(
        url: String,
        method: String = "GET",
        formParams: Map<String, String> = emptyMap(),
        csrfFallback: String = "",
    ): BridgeHttpResponse {
        ensureInitialized()
        val wv = webView ?: return BridgeHttpResponse(0, "", "WebView tayyor emas")

        val requestId = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<BridgeHttpResponse>()
        pending[requestId] = deferred

        val relativeOrFullUrl = url
        val encodedBody = if (method.equals("POST", ignoreCase = true) && formParams.isNotEmpty()) {
            formParams.entries.joinToString("&") { (k, v) ->
                "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
            }
        } else {
            ""
        }

        val js = """
            (async function() {
              try {
                var m = document.cookie.match(/(?:^|;\s*)csrftoken=([^;]+)/);
                var csrf = m ? decodeURIComponent(m[1]) : ${JSONObject.quote(csrfFallback)};
                var opts = {
                  method: ${JSONObject.quote(method.uppercase())},
                  credentials: 'include',
                  headers: {
                    'accept': '*/*',
                    'x-ig-app-id': '936619743392459',
                    'x-asbd-id': '129477',
                    'x-requested-with': 'XMLHttpRequest',
                    'x-ig-www-claim': '0',
                    'x-csrftoken': csrf
                  }
                };
                if (${JSONObject.quote(method.uppercase())} === 'POST') {
                  opts.headers['content-type'] = 'application/x-www-form-urlencoded';
                  opts.body = ${JSONObject.quote(encodedBody)};
                }
                var res = await fetch(${JSONObject.quote(relativeOrFullUrl)}, opts);
                var txt = await res.text();
                AndroidIgBridge.onFetchResult(${JSONObject.quote(requestId)}, JSON.stringify({
                  status: res.status,
                  body: txt
                }));
              } catch (e) {
                AndroidIgBridge.onFetchResult(${JSONObject.quote(requestId)}, JSON.stringify({
                  status: 0,
                  body: '',
                  error: String(e)
                }));
              }
            })();
        """.trimIndent()

        withContext(Dispatchers.Main) {
            wv.evaluateJavascript(js, null)
        }

        return try {
            withTimeout(25_000) {
                deferred.await()
            }
        } catch (e: Exception) {
            pending.remove(requestId)
            BridgeHttpResponse(0, "", "So'rov vaqti tugadi")
        }
    }
}
