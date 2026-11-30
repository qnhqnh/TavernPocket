package app.tavernpocket.client.webview

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Message
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.PermissionRequest
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.ServiceWorkerClientCompat
import androidx.webkit.ServiceWorkerControllerCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import app.tavernpocket.client.data.TavernPrefs
import app.tavernpocket.client.network.HfMirrorInterceptor
import okhttp3.Request
import java.util.concurrent.Executors

/**
 * Configures Android System WebView for maximum SillyTavern & multi-plugin compatibility:
 * - Browser-side ONNX/WASM Web Workers + CacheStorage + optional hf-mirror interception
 * - Frontend card iframes (TavernHelper / LittleWhiteBox / MVU), mixed content, 3rd-party cookies, autoplay audio
 * - Multi-file uploads (character cards, worldbooks, presets) & Blob/HTTP downloads
 */
class TavernWebViewConfigurator(
    private val context: Context,
    private val prefs: TavernPrefs,
    private val hfMirrorInterceptor: HfMirrorInterceptor,
    private val jsBridge: TavernJsBridge,
    private val callbacks: Callbacks
) {
    interface Callbacks {
        fun onPageReady(url: String?)
        fun onMainFrameConnectionError(url: String?, description: String?)
        fun onFileChooserRequested(
            callback: ValueCallback<Array<Uri>>,
            params: WebChromeClient.FileChooserParams
        )
        fun onAudioPermissionRequested(request: PermissionRequest)
        fun onOpenExternalUrl(url: String)
        fun onDownloadToast(message: String)
    }

    private val downloadExecutor = Executors.newSingleThreadExecutor()

    @SuppressLint("SetJavaScriptEnabled")
    fun configure(webView: WebView) {
        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        @Suppress("DEPRECATION")
        settings.databaseEnabled = true
        settings.allowFileAccess = true
        settings.allowContentAccess = true
        settings.javaScriptCanOpenWindowsAutomatically = true
        settings.setSupportMultipleWindows(true)
        settings.mediaPlaybackRequiresUserGesture = false
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = true
        settings.builtInZoomControls = true
        settings.displayZoomControls = false
        settings.cacheMode = WebSettings.LOAD_DEFAULT
        settings.textZoom = prefs.textZoomPercent

        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(webView, true)
        }

        // Keep WebView renderer & local plugin Web Workers at high memory priority
        webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
        webView.isVerticalScrollBarEnabled = false
        webView.isHorizontalScrollBarEnabled = false
        webView.overScrollMode = WebView.OVER_SCROLL_NEVER

        webView.addJavascriptInterface(jsBridge, TavernJsBridge.BRIDGE_NAME)

        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(
                webView,
                TavernJsBridge.PRELOAD_JS,
                setOf("*")
            )
        }

        if (WebViewFeature.isFeatureSupported(WebViewFeature.SERVICE_WORKER_BASIC_USAGE)) {
            try {
                ServiceWorkerControllerCompat.getInstance().setServiceWorkerClient(
                    object : ServiceWorkerClientCompat() {
                        override fun shouldInterceptRequest(request: WebResourceRequest): WebResourceResponse? {
                            return hfMirrorInterceptor.shouldIntercept(request)
                        }
                    }
                )
            } catch (_: Exception) {
            }
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                return hfMirrorInterceptor.shouldIntercept(request)
                    ?: super.shouldInterceptRequest(view, request)
            }

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val url = request?.url ?: return false
                val scheme = url.scheme?.lowercase() ?: return false
                if (scheme == "http" || scheme == "https") {
                    if (isLocalOrConfiguredHost(url)) {
                        return false
                    }
                    // Keep subframes / auth redirects inside if not top-level user click, else open externally
                    if (request.isForMainFrame && request.hasGesture()) {
                        callbacks.onOpenExternalUrl(url.toString())
                        return true
                    }
                    return false
                }
                if (scheme == "blob" || scheme == "data" || scheme == "about") {
                    return false
                }
                callbacks.onOpenExternalUrl(url.toString())
                return true
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (view != null && url != null && url != "about:blank") {
                    // Ensure preload helper exists even if DOCUMENT_START_SCRIPT wasn't supported
                    view.evaluateJavascript(TavernJsBridge.PRELOAD_JS, null)
                    applyDisplayTweaks(view)
                    callbacks.onPageReady(url)
                }
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true) {
                    val code = error?.errorCode ?: 0
                    if (code == ERROR_CONNECT || code == ERROR_HOST_LOOKUP ||
                        code == ERROR_TIMEOUT || code == ERROR_IO
                    ) {
                        callbacks.onMainFrameConnectionError(
                            request.url?.toString(),
                            error?.description?.toString()
                        )
                    }
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>,
                fileChooserParams: FileChooserParams
            ): Boolean {
                callbacks.onFileChooserRequested(filePathCallback, fileChooserParams)
                return true
            }

            override fun onPermissionRequest(request: PermissionRequest) {
                val resources = request.resources ?: emptyArray()
                val needsMic = resources.contains(PermissionRequest.RESOURCE_AUDIO_CAPTURE)
                if (needsMic) {
                    callbacks.onAudioPermissionRequested(request)
                } else {
                    val safeGrants = resources.filter {
                        it == PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID ||
                            it == PermissionRequest.RESOURCE_MIDI_SYSEX
                    }.toTypedArray()
                    if (safeGrants.isNotEmpty()) {
                        request.grant(safeGrants)
                    } else {
                        request.deny()
                    }
                }
            }

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?
            ): Boolean {
                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                val tempWebView = WebView(context)
                tempWebView.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        subView: WebView?,
                        request: WebResourceRequest?
                    ): Boolean {
                        val targetUrl = request?.url ?: return true
                        if (isLocalOrConfiguredHost(targetUrl)) {
                            view?.loadUrl(targetUrl.toString())
                        } else {
                            callbacks.onOpenExternalUrl(targetUrl.toString())
                        }
                        tempWebView.destroy()
                        return true
                    }
                }
                transport.webView = tempWebView
                resultMsg.sendToTarget()
                return true
            }
        }

        // Fallback DownloadListener for regular HTTP/HTTPS downloads from local SillyTavern server
        webView.setDownloadListener(DownloadListener { url, _, contentDisposition, mimeType, _ ->
            if (url.startsWith("blob:") || url.startsWith("data:")) {
                // Already handled cleanly by our DocumentStart Blob hook; fallback just in case
                val guessedName = URLUtil.guessFileName(url, contentDisposition, mimeType)
                if (url.startsWith("data:")) {
                    jsBridge.saveExportedFile(url, mimeType ?: "application/octet-stream", guessedName)
                }
                return@DownloadListener
            }

            val fileName = URLUtil.guessFileName(url, contentDisposition, mimeType)
            val cookies = CookieManager.getInstance().getCookie(url)
            callbacks.onDownloadToast("正在下载 $fileName...")
            downloadExecutor.execute {
                try {
                    val reqBuilder = Request.Builder().url(url).get()
                    if (!cookies.isNullOrBlank()) {
                        reqBuilder.header("Cookie", cookies)
                    }
                    hfMirrorInterceptor.getDownloadClient().newCall(reqBuilder.build()).execute().use { resp ->
                        if (!resp.isSuccessful) {
                            callbacks.onDownloadToast("下载失败 (HTTP ${resp.code})")
                            return@execute
                        }
                        val bytes = resp.body?.bytes() ?: ByteArray(0)
                        val resolvedMime = resp.header("Content-Type") ?: mimeType ?: "application/octet-stream"
                        jsBridge.saveRawBytes(bytes, resolvedMime, fileName)
                    }
                } catch (e: Exception) {
                    callbacks.onDownloadToast("下载出错：${e.localizedMessage ?: "网络异常"}")
                }
            }
        })
    }

    fun applyDisplayTweaks(webView: WebView) {
        val density = context.resources.displayMetrics.density
        val widthDp = (context.resources.displayMetrics.widthPixels / density).toInt().coerceAtLeast(320)
        val scale = prefs.viewportScalePercent
        val focus = prefs.focusHideTopBar
        val swipeMode = prefs.swipeRerollMode

        webView.settings.textZoom = prefs.textZoomPercent
        webView.evaluateJavascript(
            "window.__tpApplyScale && window.__tpApplyScale($scale, $widthDp); " +
                "window.__tpSetFocusMode && window.__tpSetFocusMode($focus); " +
                "window.__tpSetSwipeRerollMode && window.__tpSetSwipeRerollMode('$swipeMode');",
            null
        )
    }

    private fun isLocalOrConfiguredHost(uri: Uri): Boolean {
        val host = uri.host?.lowercase() ?: return false
        if (host == "127.0.0.1" || host == "localhost" || host == "::1") return true
        val configuredHost = Uri.parse(prefs.serverUrl).host?.lowercase()
        return configuredHost != null && host == configuredHost
    }
}
