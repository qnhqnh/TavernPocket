package app.tavernpocket.client.network

import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import app.tavernpocket.client.data.TavernPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayInputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.util.concurrent.TimeUnit

/**
 * Transparently accelerates HuggingFace model/tokenizer downloads (used by browser-side
 * transformers.js / local embedding Web Workers) via hf-mirror.com when enabled, while
 * preserving original origin cache keys, streaming Content-Length progress headers, and CORS headers.
 */
class HfMirrorInterceptor(private val prefs: TavernPrefs) {

    private val proxyClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val probeClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(1200, TimeUnit.MILLISECONDS)
        .readTimeout(1500, TimeUnit.MILLISECONDS)
        .followRedirects(true)
        .build()

    fun shouldIntercept(request: WebResourceRequest?): WebResourceResponse? {
        if (!prefs.hfMirrorEnabled || request == null) return null
        val uri = request.url ?: return null
        val host = uri.host?.lowercase() ?: return null
        if (!isHuggingFaceHost(host)) return null

        val method = request.method?.uppercase() ?: "GET"
        if (method == "OPTIONS") {
            return buildCorsPreflightResponse(request.requestHeaders)
        }
        if (method != "GET" && method != "HEAD") {
            return null
        }

        val mirrorUrl = rewriteToMirror(uri) ?: return null
        return try {
            val reqBuilder = Request.Builder().url(mirrorUrl)
            if (method == "HEAD") {
                reqBuilder.head()
            } else {
                reqBuilder.get()
            }

            request.requestHeaders?.forEach { (key, value) ->
                val lower = key.lowercase()
                if (lower != "host" && lower != "origin" && lower != "referer" && lower != "accept-encoding") {
                    reqBuilder.header(key, value)
                }
            }
            // Let OkHttp handle transparent gzip only when appropriate; avoid mismatched Content-Length
            reqBuilder.header("Accept-Encoding", "identity")

            val response = proxyClient.newCall(reqBuilder.build()).execute()
            val code = response.code
            if (code >= 500) {
                response.close()
                return null
            }

            val contentTypeHeader = response.header("Content-Type") ?: "application/octet-stream"
            val mimeType = contentTypeHeader.substringBefore(";").trim().ifEmpty { "application/octet-stream" }
            val charset = parseCharset(contentTypeHeader)

            val responseHeaders = mutableMapOf<String, String>()
            val passthroughKeys = listOf(
                "Content-Length",
                "Content-Range",
                "Accept-Ranges",
                "ETag",
                "Last-Modified",
                "Cache-Control",
                "X-Linked-ETag",
                "X-Linked-Size",
                "X-Repo-Commit",
                "Content-Disposition"
            )
            for (headerKey in passthroughKeys) {
                response.header(headerKey)?.let { responseHeaders[headerKey] = it }
            }

            val origin = request.requestHeaders?.entries
                ?.firstOrNull { it.key.equals("Origin", ignoreCase = true) }
                ?.value ?: "*"
            responseHeaders["Access-Control-Allow-Origin"] = origin
            responseHeaders["Access-Control-Allow-Methods"] = "GET, HEAD, OPTIONS"
            responseHeaders["Access-Control-Allow-Headers"] = "*"
            responseHeaders["Access-Control-Expose-Headers"] =
                "Content-Length, Content-Range, ETag, X-Linked-ETag, X-Linked-Size, Content-Disposition"

            val reasonPhrase = response.message.ifEmpty { statusReasonFallback(code) }
            val stream: InputStream = if (method == "HEAD" || response.body == null) {
                response.close()
                ByteArrayInputStream(ByteArray(0))
            } else {
                ClosingResponseStream(response.body!!.byteStream(), response)
            }

            WebResourceResponse(mimeType, charset, code, reasonPhrase, responseHeaders, stream)
        } catch (_: Exception) {
            // Gracefully fall back to WebView's default direct network path
            null
        }
    }

    suspend fun probeServerReady(url: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url(url)
                .get()
                .header("Accept", "text/html,*/*")
                .build()
            probeClient.newCall(request).execute().use { resp ->
                resp.code in 200..499
            }
        } catch (_: Exception) {
            false
        }
    }

    fun getDownloadClient(): OkHttpClient = proxyClient

    private fun isHuggingFaceHost(host: String): Boolean {
        return host == "huggingface.co" || host == "www.huggingface.co"
    }

    private fun rewriteToMirror(uri: Uri): String? {
        return uri.buildUpon()
            .scheme("https")
            .authority(MIRROR_HOST)
            .build()
            .toString()
    }

    private fun buildCorsPreflightResponse(reqHeaders: Map<String, String>?): WebResourceResponse {
        val origin = reqHeaders?.entries
            ?.firstOrNull { it.key.equals("Origin", ignoreCase = true) }
            ?.value ?: "*"
        val headers = mapOf(
            "Access-Control-Allow-Origin" to origin,
            "Access-Control-Allow-Methods" to "GET, HEAD, OPTIONS",
            "Access-Control-Allow-Headers" to "*",
            "Access-Control-Max-Age" to "86400"
        )
        return WebResourceResponse(
            "text/plain",
            "utf-8",
            204,
            "No Content",
            headers,
            ByteArrayInputStream(ByteArray(0))
        )
    }

    private fun parseCharset(contentType: String): String? {
        val parts = contentType.split(";")
        for (part in parts) {
            val trimmed = part.trim()
            if (trimmed.startsWith("charset=", ignoreCase = true)) {
                return trimmed.substringAfter("=").trim().trim('"')
            }
        }
        return null
    }

    private fun statusReasonFallback(code: Int): String = when (code) {
        200 -> "OK"
        204 -> "No Content"
        206 -> "Partial Content"
        304 -> "Not Modified"
        404 -> "Not Found"
        else -> "HTTP $code"
    }

    private class ClosingResponseStream(
        source: InputStream,
        private val response: Response
    ) : FilterInputStream(source) {
        override fun close() {
            try {
                super.close()
            } finally {
                response.close()
            }
        }
    }

    companion object {
        private const val MIRROR_HOST = "hf-mirror.com"
    }
}
