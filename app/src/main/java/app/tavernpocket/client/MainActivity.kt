package app.tavernpocket.client

import android.Manifest
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.view.View
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import app.tavernpocket.client.data.TavernPrefs
import app.tavernpocket.client.databinding.ActivityMainBinding
import app.tavernpocket.client.network.HfMirrorInterceptor
import app.tavernpocket.client.service.GenerationNotifier
import app.tavernpocket.client.service.KeepAliveService
import app.tavernpocket.client.ui.FloatingCapsuleTouchHelper
import app.tavernpocket.client.ui.ImmersiveHelper
import app.tavernpocket.client.ui.LeftNavController
import app.tavernpocket.client.ui.QuickControlSheet
import app.tavernpocket.client.webview.SafeCacheCleaner
import app.tavernpocket.client.webview.TavernJsBridge
import app.tavernpocket.client.webview.TavernWebViewConfigurator
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: TavernPrefs
    private lateinit var immersiveHelper: ImmersiveHelper
    private lateinit var hfMirrorInterceptor: HfMirrorInterceptor
    private lateinit var generationNotifier: GenerationNotifier
    private lateinit var jsBridge: TavernJsBridge
    private lateinit var webViewConfigurator: TavernWebViewConfigurator
    private lateinit var capsuleHelper: FloatingCapsuleTouchHelper
    private lateinit var leftNavController: LeftNavController

    private var fileChooserCallback: ValueCallback<Array<Uri>>? = null
    private var pendingAudioPermissionRequest: PermissionRequest? = null
    private var pendingNotificationAction: ((Boolean) -> Unit)? = null
    private var pollingJob: Job? = null
    private var hasLoadedMainPage = false
    private var isInForeground = true
    private var lastBackPressTime = 0L
    private var lastGenNotifyTime = 0L

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val callback = fileChooserCallback
        fileChooserCallback = null
        if (callback == null) return@registerForActivityResult

        if (result.resultCode != RESULT_OK || result.data == null) {
            callback.onReceiveValue(null)
            return@registerForActivityResult
        }

        val data = result.data!!
        val uris = mutableListOf<Uri>()
        val clipData: ClipData? = data.clipData
        if (clipData != null && clipData.itemCount > 0) {
            for (i in 0 until clipData.itemCount) {
                clipData.getItemAt(i)?.uri?.let { uris.add(it) }
            }
        } else {
            data.data?.let { uris.add(it) }
        }
        callback.onReceiveValue(if (uris.isEmpty()) null else uris.toTypedArray())
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val action = pendingNotificationAction
        pendingNotificationAction = null
        action?.invoke(granted)
    }

    private val audioPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val req = pendingAudioPermissionRequest
        pendingAudioPermissionRequest = null
        if (req != null) {
            if (granted) {
                req.grant(req.resources)
            } else {
                req.deny()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = TavernPrefs(this)
        immersiveHelper = ImmersiveHelper(window, binding.contentContainer, prefs)
        immersiveHelper.attach()

        hfMirrorInterceptor = HfMirrorInterceptor(prefs)
        generationNotifier = GenerationNotifier(this, prefs)
        jsBridge = TavernJsBridge(this) { charName, preview ->
            if (!isInForeground && prefs.notifyOnComplete) {
                val now = SystemClock.elapsedRealtime()
                if (now - lastGenNotifyTime >= 3000L) {
                    lastGenNotifyTime = now
                    generationNotifier.notifyComplete(charName, preview)
                }
            }
        }

        webViewConfigurator = TavernWebViewConfigurator(
            context = this,
            prefs = prefs,
            hfMirrorInterceptor = hfMirrorInterceptor,
            jsBridge = jsBridge,
            callbacks = object : TavernWebViewConfigurator.Callbacks {
                override fun onPageReady(url: String?) {
                    hasLoadedMainPage = true
                    stopPolling()
                    hideWaitingOverlay()
                    leftNavController.updateVisibility(true)
                }

                override fun onMainFrameConnectionError(url: String?, description: String?) {
                    hasLoadedMainPage = false
                    leftNavController.updateVisibility(false)
                    showWaitingOverlay("连接中断，正在等待本地酒馆恢复响应…")
                    startServerPolling(immediate = false)
                }

                override fun onFileChooserRequested(
                    callback: ValueCallback<Array<Uri>>,
                    params: WebChromeClient.FileChooserParams
                ) {
                    fileChooserCallback?.onReceiveValue(null)
                    fileChooserCallback = callback
                    try {
                        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = "*/*"
                            if (params.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE) {
                                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                            }
                            val accept = params.acceptTypes?.filter { it.isNotBlank() }
                            if (!accept.isNullOrEmpty() && accept.all { it.contains("/") }) {
                                putExtra(Intent.EXTRA_MIME_TYPES, accept.toTypedArray())
                            }
                        }
                        fileChooserLauncher.launch(intent)
                    } catch (_: Exception) {
                        fileChooserCallback = null
                        callback.onReceiveValue(null)
                        toast("无法打开系统文件选择器")
                    }
                }

                override fun onAudioPermissionRequested(request: PermissionRequest) {
                    if (ContextCompat.checkSelfPermission(
                            this@MainActivity,
                            Manifest.permission.RECORD_AUDIO
                        ) == PackageManager.PERMISSION_GRANTED
                    ) {
                        request.grant(request.resources)
                    } else {
                        pendingAudioPermissionRequest = request
                        audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    }
                }

                override fun onOpenExternalUrl(url: String) {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    } catch (_: Exception) {
                        toast("无法打开外部链接")
                    }
                }

                override fun onDownloadToast(message: String) {
                    runOnUiThread { toast(message) }
                }
            }
        )
        webViewConfigurator.configure(binding.webView)

        capsuleHelper = FloatingCapsuleTouchHelper(
            capsuleView = binding.floatingCapsule,
            parentContainer = binding.rootFrame,
            prefs = prefs,
            onTap = { openQuickControlSheet() },
            onLongPressToggleFocus = {
                val next = !prefs.focusHideTopBar
                prefs.focusHideTopBar = next
                immersiveHelper.refreshInsets()
                webViewConfigurator.applyDisplayTweaks(binding.webView)
                toast(if (next) "已开启专注阅读模式（折叠酒馆顶栏）" else "已恢复显示酒馆顶栏")
            }
        )
        capsuleHelper.attach()

        leftNavController = LeftNavController(
            parentContainer = binding.rootFrame,
            capsuleView = binding.leftNavCapsule,
            backdropView = binding.leftNavBackdrop,
            popupView = binding.leftNavPopup,
            btnJumpTop = binding.btnNavJumpTop,
            btnJumpBottom = binding.btnNavJumpBottom,
            prefs = prefs,
            onJumpMessageTop = {
                binding.webView.evaluateJavascript(
                    "window.__tpJumpPrevMessageTop && window.__tpJumpPrevMessageTop();",
                    null
                )
            },
            onScrollToBottom = {
                binding.webView.evaluateJavascript(
                    "window.__tpScrollToBottom && window.__tpScrollToBottom();",
                    null
                )
            }
        )
        leftNavController.attach()
        leftNavController.updateVisibility(false)

        setupWaitingButtons()
        setupBackNavigation()

        if (prefs.keepAliveEnabled) {
            KeepAliveService.start(this)
        }

        binding.tvWaitingUrl.text = prefs.serverUrl
        startServerPolling(immediate = true)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            immersiveHelper.applySystemBars()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        immersiveHelper.refreshInsets()
        if (hasLoadedMainPage) {
            binding.webView.postDelayed({
                webViewConfigurator.applyDisplayTweaks(binding.webView)
            }, 120L)
        }
        binding.rootFrame.post {
            capsuleHelper.applySavedPosition(animated = false)
            leftNavController.applySavedPosition()
        }
    }

    override fun onResume() {
        super.onResume()
        isInForeground = true
        generationNotifier.clear()
        // Keep WebView timers active so background streaming & local plugin workers never stall
        binding.webView.onResume()
        immersiveHelper.applySystemBars()
    }

    override fun onPause() {
        super.onPause()
        isInForeground = false
        // Intentionally do NOT call webView.onPause() or webView.pauseTimers() when keep-alive
        // or active local sessions are running, preventing SSE drops & background worker suspension.
    }

    override fun onDestroy() {
        stopPolling()
        fileChooserCallback?.onReceiveValue(null)
        fileChooserCallback = null
        binding.webView.destroy()
        super.onDestroy()
    }

    private fun setupWaitingButtons() {
        binding.btnRetryNow.setOnClickListener {
            binding.tvWaitingStatus.text = "正在立即检测酒馆端口…"
            startServerPolling(immediate = true)
        }
        binding.btnEditUrl.setOnClickListener {
            showEditServerUrlDialog()
        }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (leftNavController.isExpanded) {
                    leftNavController.collapse()
                    return
                }
                if (hasLoadedMainPage && binding.webView.canGoBack()) {
                    val currentUrl = binding.webView.url
                    if (!currentUrl.isNullOrBlank() && currentUrl != "about:blank") {
                        binding.webView.goBack()
                        return
                    }
                }
                val now = SystemClock.elapsedRealtime()
                if (now - lastBackPressTime < 2000L) {
                    // Move to background instead of destroying Activity so loaded models & chat stay warm
                    moveTaskToBack(true)
                } else {
                    lastBackPressTime = now
                    toast("再滑一次退回桌面（酒馆保留在后台）")
                }
            }
        })
    }

    private fun startServerPolling(immediate: Boolean) {
        stopPolling()
        val targetUrl = prefs.serverUrl
        binding.tvWaitingUrl.text = targetUrl

        pollingJob = lifecycleScope.launch {
            var attempt = 0
            if (!immediate) {
                delay(1200L)
            }
            while (isActive) {
                attempt++
                val ready = hfMirrorInterceptor.probeServerReady(targetUrl)
                if (ready) {
                    binding.tvWaitingStatus.text = "已检测到酒馆就绪，正在进入全屏…"
                    binding.webView.loadUrl(targetUrl)
                    break
                } else {
                    showWaitingOverlay("未检测到酒馆响应，正在自动重连 (第 $attempt 次)…")
                    delay(1500L)
                }
            }
        }
    }

    private fun stopPolling() {
        pollingJob?.cancel()
        pollingJob = null
    }

    private fun showWaitingOverlay(statusText: String) {
        binding.tvWaitingUrl.text = prefs.serverUrl
        binding.tvWaitingStatus.text = statusText
        binding.waitingOverlay.visibility = View.VISIBLE
        binding.waitingOverlay.alpha = 1f
    }

    private fun hideWaitingOverlay() {
        if (binding.waitingOverlay.visibility == View.VISIBLE) {
            binding.waitingOverlay.animate()
                .alpha(0f)
                .setDuration(200)
                .withEndAction {
                    binding.waitingOverlay.visibility = View.GONE
                }
                .start()
        }
    }

    private fun openQuickControlSheet() {
        leftNavController.collapse(immediate = true)
        QuickControlSheet(
            context = this,
            prefs = prefs,
            actions = object : QuickControlSheet.Actions {
                override fun onFocusModeChanged(enabled: Boolean) {
                    immersiveHelper.refreshInsets()
                    webViewConfigurator.applyDisplayTweaks(binding.webView)
                }

                override fun onAvoidCutoutChanged(enabled: Boolean) {
                    immersiveHelper.refreshInsets()
                }

                override fun onImmersiveChanged(enabled: Boolean) {
                    immersiveHelper.applySystemBars()
                }

                override fun onViewportScaleChanged(percent: Int) {
                    webViewConfigurator.applyDisplayTweaks(binding.webView)
                }

                override fun onTextZoomChanged(percent: Int) {
                    webViewConfigurator.applyDisplayTweaks(binding.webView)
                }

                override fun onLeftNavVisibilityChanged(enabled: Boolean) {
                    leftNavController.updateVisibility(hasLoadedMainPage)
                    toast(if (enabled) "已显示左侧阅读导航竖条" else "已隐藏左侧阅读导航竖条")
                }

                override fun onSwipeRerollModeChanged(mode: String) {
                    webViewConfigurator.applyDisplayTweaks(binding.webView)
                    val msg = when (mode) {
                        TavernPrefs.SWIPE_MODE_OFF -> "已完全禁用消息滑动重 Roll（底部 > 按钮照常可用）"
                        TavernPrefs.SWIPE_MODE_STRICT -> "已开启严格防误触（需跨半屏以上纯横滑才触发）"
                        else -> "已恢复酒馆原版滑动手势"
                    }
                    toast(msg)
                }

                override fun onHfMirrorChanged(enabled: Boolean) {
                    toast(
                        if (enabled) "已开启 HuggingFace 国内镜像加速 (hf-mirror)"
                        else "已关闭镜像加速，恢复直连 huggingface.co"
                    )
                }

                override fun onKeepAliveToggled(enabled: Boolean) {
                    if (enabled) {
                        ensureNotificationPermission { granted ->
                            prefs.keepAliveEnabled = true
                            KeepAliveService.start(this@MainActivity)
                            toast(
                                if (granted) "已开启后台防断流保活"
                                else "已开启保活（建议在系统设置允许通知以便查看保活状态）"
                            )
                        }
                    } else {
                        prefs.keepAliveEnabled = false
                        KeepAliveService.stop(this@MainActivity)
                        toast("已关闭后台保活服务")
                    }
                }

                override fun onKeepScreenOnChanged(enabled: Boolean) {
                    immersiveHelper.applyKeepScreenOn()
                }

                override fun onNotifyCompleteToggled(enabled: Boolean) {
                    prefs.notifyOnComplete = enabled
                    if (enabled) {
                        ensureNotificationPermission { granted ->
                            toast(
                                if (granted) "已开启后台生成完成弹窗提醒"
                                else "未授予通知权限，请在系统通知管理中开启悬浮通知"
                            )
                        }
                    } else {
                        toast("已关闭后台生成完成弹窗提醒")
                    }
                }

                override fun onNotifyPrivacyChanged(enabled: Boolean) {
                    toast(
                        if (enabled) "隐私防社死已开启（弹窗不显示正文与角色名）"
                        else "隐私模式已关闭（弹窗将显示角色名与回复预览）"
                    )
                }

                override fun onTestNotifyClicked() {
                    ensureNotificationPermission { granted ->
                        if (!granted) {
                            toast("未获得通知权限，请先允许酒馆口袋发送通知")
                            return@ensureNotificationPermission
                        }
                        toast("2 秒后弹出测试横幅（现在切回桌面可看悬浮弹窗效果）")
                        lifecycleScope.launch {
                            delay(2000L)
                            generationNotifier.notifyComplete(null, null, isTest = true)
                        }
                    }
                }

                override fun onRefreshClicked() {
                    if (hasLoadedMainPage) {
                        binding.webView.reload()
                    } else {
                        startServerPolling(immediate = true)
                    }
                }

                override fun onSafeClearCacheClicked() {
                    val freedBytes = SafeCacheCleaner.clearHttpCachePreservingModels(this@MainActivity)
                    val mb = freedBytes / (1024.0 * 1024.0)
                    toast(String.format("已清理 %.1f MB 临时缓存（本地模型与插件数据完整保留）", mb))
                }

                override fun onEditServerUrlClicked() {
                    showEditServerUrlDialog()
                }
            }
        ).show()
    }

    private fun showEditServerUrlDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
        }
        val hintText = TextView(this).apply {
            text = "默认地址为 http://127.0.0.1:8000。\n提示：修改 IP/端口会切换独立的浏览器存储空间（本地模型与插件缓存按地址隔离）。"
            textSize = 12f
            setTextColor(ContextCompat.getColor(context, R.color.tp_text_secondary))
        }
        val input = EditText(this).apply {
            setText(prefs.serverUrl)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
            setSelection(text.length)
        }
        container.addView(hintText)
        container.addView(input)

        MaterialAlertDialogBuilder(this)
            .setTitle("修改酒馆服务地址")
            .setView(container)
            .setPositiveButton("保存并连接") { _, _ ->
                val newUrl = TavernPrefs.normalizeUrl(input.text.toString())
                prefs.serverUrl = newUrl
                hasLoadedMainPage = false
                showWaitingOverlay("正在连接到 $newUrl …")
                startServerPolling(immediate = true)
            }
            .setNeutralButton("恢复默认") { _, _ ->
                prefs.serverUrl = TavernPrefs.DEFAULT_SERVER_URL
                hasLoadedMainPage = false
                showWaitingOverlay("正在连接到 ${TavernPrefs.DEFAULT_SERVER_URL} …")
                startServerPolling(immediate = true)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun ensureNotificationPermission(onResult: (Boolean) -> Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingNotificationAction = onResult
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            onResult(true)
        }
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}
