package app.tavernpocket.client.webview

import android.content.Context
import java.io.File

/**
 * Clears transient HTTP WebView disk cache ONLY while physically preserving:
 * - app_webview/Default/Service Worker/CacheStorage (transformers.js local embedding models!)
 * - app_webview/Default/IndexedDB (plugin ledgers & vectors!)
 * - app_webview/Default/Local Storage & Cookies
 */
object SafeCacheCleaner {

    fun clearHttpCachePreservingModels(context: Context): Long {
        var freedBytes = 0L
        val httpCacheCandidates = listOf(
            File(context.cacheDir, "WebView/Default/HTTP Cache"),
            File(context.cacheDir, "WebView/Default/Code Cache"),
            File(context.cacheDir, "org.chromium.android_webview")
        )
        for (dir in httpCacheCandidates) {
            if (dir.exists()) {
                freedBytes += deleteChildrenRecursive(dir)
            }
        }
        return freedBytes
    }

    private fun deleteChildrenRecursive(dir: File): Long {
        var bytes = 0L
        val children = dir.listFiles() ?: return 0L
        for (child in children) {
            if (child.isDirectory) {
                bytes += deleteChildrenRecursive(child)
                child.delete()
            } else {
                val len = child.length()
                if (child.delete()) {
                    bytes += len
                }
            }
        }
        return bytes
    }
}
