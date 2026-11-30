package app.tavernpocket.client.webview

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.MimeTypeMap
import android.widget.Toast
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Bridges SillyTavern & plugin client-side Blob/Data exports (character PNGs, JSON worldbooks,
 * chat logs, plugin backups) into Android MediaStore Downloads/SillyTavern/ with chunked transfer
 * so large files never hit IPC limits or get revoked before saving.
 */
class TavernJsBridge(
    private val context: Context,
    private val onGenerationFinished: (charName: String, preview: String) -> Unit = { _, _ -> }
) {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val activeExports = ConcurrentHashMap<String, ExportSession>()

    private class ExportSession(
        val fileName: String,
        val mimeType: String,
        val chunks: StringBuilder = StringBuilder()
    )

    @JavascriptInterface
    fun beginExport(exportId: String, fileName: String, mimeType: String) {
        activeExports[exportId] = ExportSession(
            fileName = fileName.ifBlank { "sillytavern_export_${System.currentTimeMillis()}" },
            mimeType = mimeType.ifBlank { "application/octet-stream" }
        )
    }

    @JavascriptInterface
    fun appendExportChunk(exportId: String, base64Chunk: String) {
        activeExports[exportId]?.chunks?.append(base64Chunk)
    }

    @JavascriptInterface
    fun finishExport(exportId: String) {
        val session = activeExports.remove(exportId) ?: return
        val fullBase64 = session.chunks.toString()
        ioExecutor.execute {
            saveDecodedBytes(fullBase64, session.mimeType, session.fileName)
        }
    }

    @JavascriptInterface
    fun saveExportedFile(dataUrlOrBase64: String, mimeType: String, fileName: String) {
        val pureBase64 = dataUrlOrBase64.substringAfter(",", dataUrlOrBase64)
        ioExecutor.execute {
            saveDecodedBytes(pureBase64, mimeType, fileName)
        }
    }

    @JavascriptInterface
    fun onGenerationComplete(charName: String?, preview: String?) {
        val safeName = charName ?: ""
        val safePreview = preview ?: ""
        mainHandler.post {
            onGenerationFinished(safeName, safePreview)
        }
    }

    fun saveRawBytes(bytes: ByteArray, mimeType: String, rawFileName: String) {
        ioExecutor.execute {
            writeToMediaStore(bytes, mimeType, rawFileName)
        }
    }

    private fun saveDecodedBytes(base64Content: String, mimeType: String, rawFileName: String) {
        try {
            val cleaned = base64Content.substringAfter(",", base64Content)
            val bytes = Base64.decode(cleaned, Base64.DEFAULT)
            writeToMediaStore(bytes, mimeType, rawFileName)
        } catch (e: Exception) {
            notifyUser("导出失败：${e.localizedMessage ?: "数据解码异常"}")
        }
    }

    private fun writeToMediaStore(bytes: ByteArray, rawMime: String, rawFileName: String) {
        try {
            val safeMime = rawMime.substringBefore(";").trim().ifBlank { "application/octet-stream" }
            val safeName = ensureExtension(sanitizeFileName(rawFileName), safeMime)
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                put(MediaStore.Downloads.MIME_TYPE, safeMime)
                put(
                    MediaStore.Downloads.RELATIVE_PATH,
                    "${Environment.DIRECTORY_DOWNLOADS}/SillyTavern"
                )
                put(MediaStore.Downloads.IS_PENDING, 1)
            }

            val resolver = appContext.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("无法创建下载目录文件")

            resolver.openOutputStream(uri)?.use { out ->
                out.write(bytes)
                out.flush()
            } ?: throw IllegalStateException("无法写入目标文件流")

            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)

            notifyUser("已保存至 下载/SillyTavern/$safeName")
        } catch (e: Exception) {
            notifyUser("保存失败：${e.localizedMessage ?: "存储写入异常"}")
        }
    }

    private fun sanitizeFileName(name: String): String {
        val trimmed = name.trim().ifBlank { "sillytavern_export_${System.currentTimeMillis()}" }
        return trimmed.replace(Regex("[\\\\/:*?\"<>|]"), "_")
    }

    private fun ensureExtension(name: String, mimeType: String): String {
        if (name.contains('.') && name.substringAfterLast('.').length in 1..6) {
            return name
        }
        val ext = when (mimeType.lowercase()) {
            "application/json", "text/json" -> "json"
            "image/png" -> "png"
            "image/webp" -> "webp"
            "image/jpeg" -> "jpg"
            "text/plain" -> "txt"
            "application/zip" -> "zip"
            else -> MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType)
        }
        return if (!ext.isNullOrBlank()) "$name.$ext" else name
    }

    private fun notifyUser(message: String) {
        mainHandler.post {
            Toast.makeText(appContext, message, Toast.LENGTH_SHORT).show()
        }
    }

    companion object {
        const val BRIDGE_NAME = "TavernBridge"

        /**
         * Injected at document start before SillyTavern & plugins initialize.
         * Provides:
         * 1. Pre-revocation Blob/Data URL export interception with chunked native transfer.
         * 2. Hardware viewport scale controller (__tpApplyScale).
         * 3. Focus reading mode topbar collapse controller (__tpSetFocusMode).
         * 4. Automatic persistent storage request for browser-side local embedding models & plugin data.
         */
        val PRELOAD_JS: String = """
            (function() {
              if (window.__tpInitialized) return;
              window.__tpInitialized = true;

              // 1. Protect CacheStorage & plugin IndexedDB from low-storage eviction
              function requestPersistentStorage() {
                try {
                  if (navigator.storage && typeof navigator.storage.persist === 'function') {
                    navigator.storage.persist().catch(function() {});
                  }
                } catch (e) {}
              }
              if (document.readyState === 'loading') {
                document.addEventListener('DOMContentLoaded', requestPersistentStorage, { once: true });
              } else {
                requestPersistentStorage();
              }

              // 2. Viewport hardware scaling helper
              window.__tpApplyScale = function(scalePercent, baseWidthDp) {
                try {
                  var pct = Math.max(70, Math.min(120, Number(scalePercent) || 100));
                  var meta = document.querySelector('meta[name="viewport"]');
                  if (!meta) {
                    meta = document.createElement('meta');
                    meta.name = 'viewport';
                    (document.head || document.documentElement).appendChild(meta);
                  }
                  if (pct === 100) {
                    meta.setAttribute('content', 'width=device-width, initial-scale=1.0, maximum-scale=5.0, user-scalable=yes, viewport-fit=cover');
                  } else {
                    var scale = (pct / 100).toFixed(3);
                    var baseW = Number(baseWidthDp) || window.screen.width || 412;
                    var targetW = Math.round(baseW / (pct / 100));
                    meta.setAttribute('content', 'width=' + targetW + ', initial-scale=' + scale + ', minimum-scale=' + scale + ', maximum-scale=4.0, user-scalable=yes, viewport-fit=cover');
                  }
                } catch (e) {}
              };

              // 3. Focus reading mode: cleanly collapse SillyTavern's top settings bar
              window.__tpSetFocusMode = function(enabled) {
                try {
                  var styleId = 'tp-focus-reading-style';
                  var existing = document.getElementById(styleId);
                  if (enabled) {
                    if (!existing) {
                      var style = document.createElement('style');
                      style.id = styleId;
                      style.textContent = [
                        ':root, body { --topBarBlockSize: 0px !important; }',
                        '#top-settings-holder {',
                        '  transform: translateY(-120%) !important;',
                        '  opacity: 0 !important;',
                        '  pointer-events: none !important;',
                        '  height: 0px !important;',
                        '  min-height: 0px !important;',
                        '  max-height: 0px !important;',
                        '  padding-top: 0px !important;',
                        '  padding-bottom: 0px !important;',
                        '  margin: 0px !important;',
                        '  border: none !important;',
                        '  overflow: hidden !important;',
                        '}',
                        '#sheld {',
                        '  top: 0px !important;',
                        '  height: 100dvh !important;',
                        '  max-height: 100dvh !important;',
                        '}'
                      ].join('\n');
                      (document.head || document.documentElement).appendChild(style);
                    }
                  } else if (existing) {
                    existing.remove();
                  }
                } catch (e) {}
              };

              // 4. Chunked Blob / Data URL export bridge (captures Blob BEFORE URL.revokeObjectURL)
              var blobMap = new Map();
              var origCreateObjectURL = URL.createObjectURL.bind(URL);
              var origRevokeObjectURL = URL.revokeObjectURL.bind(URL);

              URL.createObjectURL = function(obj) {
                var url = origCreateObjectURL(obj);
                try {
                  if (obj instanceof Blob) {
                    blobMap.set(url, obj);
                    setTimeout(function() { blobMap.delete(url); }, 300000);
                  }
                } catch (e) {}
                return url;
              };

              URL.revokeObjectURL = function(url) {
                if (blobMap.has(url)) {
                  setTimeout(function() { blobMap.delete(url); }, 20000);
                }
                return origRevokeObjectURL(url);
              };

              function sendDataUrlChunked(dataUrl, mime, fileName) {
                if (!window.$BRIDGE_NAME) return;
                var commaIdx = dataUrl.indexOf(',');
                var pure = commaIdx >= 0 ? dataUrl.slice(commaIdx + 1) : dataUrl;
                var chunkSize = 262144; // 256KB per chunk
                if (pure.length <= chunkSize) {
                  window.$BRIDGE_NAME.saveExportedFile(pure, mime, fileName);
                  return;
                }
                var exportId = 'exp_' + Date.now() + '_' + Math.random().toString(36).slice(2, 8);
                window.$BRIDGE_NAME.beginExport(exportId, fileName, mime);
                for (var i = 0; i < pure.length; i += chunkSize) {
                  window.$BRIDGE_NAME.appendExportChunk(exportId, pure.slice(i, i + chunkSize));
                }
                window.$BRIDGE_NAME.finishExport(exportId);
              }

              function exportBlob(blob, fileName, fallbackMime) {
                if (!blob || !window.$BRIDGE_NAME) return false;
                var mime = blob.type || fallbackMime || 'application/octet-stream';
                var reader = new FileReader();
                reader.onloadend = function() {
                  if (typeof reader.result === 'string') {
                    sendDataUrlChunked(reader.result, mime, fileName);
                  }
                };
                reader.readAsDataURL(blob);
                return true;
              }

              function interceptAnchorDownload(anchor) {
                if (!anchor || !window.$BRIDGE_NAME) return false;
                var href = anchor.getAttribute('href') || anchor.href || '';
                var downloadName = anchor.getAttribute('download');
                if (!href) return false;

                if (href.indexOf('blob:') === 0) {
                  var name = downloadName || ('sillytavern_export_' + Date.now());
                  var cachedBlob = blobMap.get(href);
                  if (cachedBlob) {
                    return exportBlob(cachedBlob, name, cachedBlob.type);
                  }
                  fetch(href).then(function(r) { return r.blob(); }).then(function(b) {
                    exportBlob(b, name, b.type);
                  }).catch(function() {});
                  return true;
                }

                if (href.indexOf('data:') === 0 && downloadName !== null) {
                  var mimeMatch = href.match(/^data:([^;,]+)/);
                  var mime = mimeMatch ? mimeMatch[1] : 'application/octet-stream';
                  var dName = downloadName || ('sillytavern_export_' + Date.now());
                  sendDataUrlChunked(href, mime, dName);
                  return true;
                }
                return false;
              }

              var origAnchorClick = HTMLAnchorElement.prototype.click;
              HTMLAnchorElement.prototype.click = function() {
                if (interceptAnchorDownload(this)) return;
                return origAnchorClick.apply(this, arguments);
              };

              document.addEventListener('click', function(ev) {
                var el = ev.target && ev.target.closest ? ev.target.closest('a[download]') : null;
                if (el && interceptAnchorDownload(el)) {
                  ev.preventDefault();
                }
              }, true);

              // 5. Dual-layer AI generation completion watcher (ST eventSource + #mes_stop DOM fallback)
              var lastGenNotifiedAt = 0;
              var eventBusHooked = false;
              var domStopObserverHooked = false;

              function cleanPreviewText(raw) {
                if (!raw) return '';
                var text = String(raw)
                  .replace(/<(think|thought|reasoning|details|style|script)[^>]*>[\s\S]*?<\/\1>/gi, ' ')
                  .replace(/```[\s\S]*?```/g, ' ')
                  .replace(/<[^>]+>/g, ' ')
                  .replace(/\s+/g, ' ')
                  .trim();
                if (text.length > 84) {
                  text = text.slice(0, 84) + '…';
                }
                return text;
              }

              function extractLatestReply() {
                var name = '';
                var preview = '';
                try {
                  if (window.SillyTavern && typeof window.SillyTavern.getContext === 'function') {
                    var ctx = window.SillyTavern.getContext();
                    var chat = ctx && ctx.chat;
                    if (Array.isArray(chat) && chat.length > 0) {
                      for (var i = chat.length - 1; i >= Math.max(0, chat.length - 5); i--) {
                        var msg = chat[i];
                        if (msg && !msg.is_user && !msg.is_system) {
                          name = msg.name || '';
                          preview = cleanPreviewText(msg.mes || '');
                          break;
                        }
                      }
                    }
                  }
                } catch (e) {}

                if (!preview) {
                  try {
                    var nodes = document.querySelectorAll('.mes[is_user="false"]');
                    if (nodes && nodes.length > 0) {
                      var lastNode = nodes[nodes.length - 1];
                      var nameEl = lastNode.querySelector('.ch_name .name_text, .name_text');
                      var textEl = lastNode.querySelector('.mes_text');
                      if (!name && nameEl) name = (nameEl.textContent || '').trim();
                      if (textEl) preview = cleanPreviewText(textEl.innerText || textEl.textContent || '');
                    }
                  } catch (e) {}
                }
                return { name: name, preview: preview };
              }

              function fireGenerationComplete() {
                var now = Date.now();
                if (now - lastGenNotifiedAt < 2500) return;
                lastGenNotifiedAt = now;
                if (!window.$BRIDGE_NAME || typeof window.$BRIDGE_NAME.onGenerationComplete !== 'function') return;
                setTimeout(function() {
                  var info = extractLatestReply();
                  try {
                    window.$BRIDGE_NAME.onGenerationComplete(info.name || '', info.preview || '');
                  } catch (e) {}
                }, 320);
              }

              function tryHookEventBus() {
                if (eventBusHooked) return true;
                try {
                  if (window.SillyTavern && typeof window.SillyTavern.getContext === 'function') {
                    var ctx = window.SillyTavern.getContext();
                    if (ctx && ctx.eventSource && ctx.event_types) {
                      eventBusHooked = true;
                      var et = ctx.event_types;
                      if (et.GENERATION_ENDED) {
                        ctx.eventSource.on(et.GENERATION_ENDED, function() {
                          fireGenerationComplete();
                        });
                      }
                      if (et.MESSAGE_RECEIVED) {
                        ctx.eventSource.on(et.MESSAGE_RECEIVED, function() {
                          fireGenerationComplete();
                        });
                      }
                      return true;
                    }
                  }
                } catch (e) {}
                return false;
              }

              function isStopButtonVisible(el) {
                if (!el) return false;
                if (el.classList && el.classList.contains('displayNone')) return false;
                var style = window.getComputedStyle(el);
                return style && style.display !== 'none' && style.visibility !== 'hidden';
              }

              function tryHookStopButton() {
                if (domStopObserverHooked) return true;
                var stopBtn = document.getElementById('mes_stop');
                if (!stopBtn) return false;
                domStopObserverHooked = true;
                var wasGenerating = isStopButtonVisible(stopBtn);
                var observer = new MutationObserver(function() {
                  var nowGenerating = isStopButtonVisible(stopBtn);
                  if (wasGenerating && !nowGenerating) {
                    fireGenerationComplete();
                  }
                  wasGenerating = nowGenerating;
                });
                observer.observe(stopBtn, { attributes: true, attributeFilter: ['style', 'class'] });
                return true;
              }

              var hookAttempts = 0;
              var hookTimer = setInterval(function() {
                hookAttempts++;
                var busOk = tryHookEventBus();
                var domOk = tryHookStopButton();
                if ((busOk && domOk) || hookAttempts > 45) {
                  clearInterval(hookTimer);
                }
              }, 1000);

              // 6. Smart reading scroll navigation (current/previous visible message top & jump to bottom)
              function getChatScrollContainer() {
                var chat = document.getElementById('chat');
                if (chat && chat.scrollHeight > chat.clientHeight + 2) return chat;
                var sheld = document.getElementById('sheld');
                if (sheld && sheld.scrollHeight > sheld.clientHeight + 2) return sheld;
                return chat || document.scrollingElement || document.documentElement;
              }

              window.__tpScrollToBottom = function() {
                try {
                  var container = getChatScrollContainer();
                  if (!container) return;
                  container.scrollTo({ top: container.scrollHeight, behavior: 'smooth' });
                } catch (e) {}
              };

              window.__tpJumpPrevMessageTop = function() {
                try {
                  var container = getChatScrollContainer();
                  if (!container) return;
                  var chatEl = document.getElementById('chat') || container;
                  var rawNodes = chatEl.querySelectorAll('.mes');
                  var containerRect = container.getBoundingClientRect();
                  var curTop = container.scrollTop;
                  var tolerance = 18;
                  var targetTop = null;

                  for (var i = 0; i < rawNodes.length; i++) {
                    var node = rawNodes[i];
                    if (!node || node.offsetHeight <= 0) continue;
                    if (node.getAttribute('is_hidden') === 'true') continue;
                    var st = window.getComputedStyle(node);
                    if (!st || st.display === 'none' || st.visibility === 'hidden') continue;

                    var msgTop = Math.max(0, Math.round((node.getBoundingClientRect().top - containerRect.top) + curTop));
                    if (msgTop < curTop - tolerance) {
                      targetTop = msgTop;
                    } else {
                      break;
                    }
                  }

                  if (targetTop !== null) {
                    container.scrollTo({ top: targetTop, behavior: 'smooth' });
                  } else {
                    container.scrollTo({ top: 0, behavior: 'smooth' });
                  }
                } catch (e) {}
              };

              // 7. Capture-phase swipe-to-reroll guard ('off' | 'strict' | 'default')
              var swipeRerollMode = 'off';
              var swipeState = null;
              var lastSwipePassedStrict = false;

              window.__tpSetSwipeRerollMode = function(mode) {
                if (mode === 'strict' || mode === 'default' || mode === 'off') {
                  swipeRerollMode = mode;
                } else {
                  swipeRerollMode = 'off';
                }
              };

              function isInsideHorizontalScrollable(target) {
                var el = target && target.nodeType === 1 ? target : (target && target.parentElement);
                while (el && el.id !== 'chat' && el !== document.body) {
                  var tag = el.tagName;
                  if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT' || el.isContentEditable) {
                    return true;
                  }
                  if (el.scrollWidth > el.clientWidth + 6) {
                    var cs = window.getComputedStyle(el);
                    if (cs && (cs.overflowX === 'auto' || cs.overflowX === 'scroll')) {
                      return true;
                    }
                  }
                  el = el.parentElement;
                }
                return false;
              }

              function isTargetInChat(target) {
                var el = target && target.nodeType === 1 ? target : (target && target.parentElement);
                return !!(el && el.closest && el.closest('#chat, .mes'));
              }

              window.addEventListener('touchstart', function(ev) {
                if (!ev.touches || ev.touches.length !== 1) {
                  swipeState = null;
                  return;
                }
                var t = ev.touches[0];
                var inChat = isTargetInChat(ev.target);
                lastSwipePassedStrict = false;
                swipeState = inChat ? {
                  startX: t.clientX,
                  startY: t.clientY,
                  startTime: Date.now(),
                  inHScroll: isInsideHorizontalScrollable(ev.target)
                } : null;
              }, { capture: true, passive: true });

              window.addEventListener('touchend', function(ev) {
                if (swipeRerollMode === 'default' || !swipeState) {
                  swipeState = null;
                  return;
                }
                var st = swipeState;
                swipeState = null;
                var ct = (ev.changedTouches && ev.changedTouches[0]) ? ev.changedTouches[0] : null;
                if (!ct) return;

                var dx = ct.clientX - st.startX;
                var dy = ct.clientY - st.startY;
                var absDx = Math.abs(dx);
                var absDy = Math.abs(dy);
                var duration = Date.now() - st.startTime;

                // Never interfere with normal taps or pure vertical scrolls
                if (absDx < 18) return;

                if (swipeRerollMode === 'off') {
                  if (!st.inHScroll) {
                    ev.stopImmediatePropagation();
                  }
                  return;
                }

                if (swipeRerollMode === 'strict') {
                  var minSwipePx = Math.max(160, Math.round((window.innerWidth || 400) * 0.55));
                  var isIntentionalBigSwipe = (absDx >= minSwipePx) && (absDx >= absDy * 2.5) && (duration <= 650);
                  lastSwipePassedStrict = isIntentionalBigSwipe;
                  if (!isIntentionalBigSwipe && !st.inHScroll) {
                    ev.stopImmediatePropagation();
                  }
                }
              }, { capture: true, passive: true });

              function guardSwipedEvent(ev) {
                if (swipeRerollMode === 'default') return;
                if (!isTargetInChat(ev.target)) return;
                if (swipeRerollMode === 'off' || (swipeRerollMode === 'strict' && !lastSwipePassedStrict)) {
                  ev.stopImmediatePropagation();
                  if (ev.cancelable) ev.preventDefault();
                }
              }

              window.addEventListener('swiped-left', guardSwipedEvent, true);
              window.addEventListener('swiped-right', guardSwipedEvent, true);
            })();
        """.trimIndent()
    }
}
