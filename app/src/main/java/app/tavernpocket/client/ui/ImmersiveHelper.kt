package app.tavernpocket.client.ui

import android.os.Build
import android.view.View
import android.view.Window
import android.view.WindowManager
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import app.tavernpocket.client.data.TavernPrefs
import kotlin.math.max

/**
 * Manages true immersive fullscreen, Xiaomi display cutout safe-area toggling,
 * and IME (soft keyboard) resize insets so SillyTavern's chat input is never covered.
 */
class ImmersiveHelper(
    private val window: Window,
    private val contentContainer: View,
    private val prefs: TavernPrefs
) {
    private var lastInsets: WindowInsetsCompat? = null

    fun attach() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.isAppearanceLightStatusBars = false
        controller.isAppearanceLightNavigationBars = false

        ViewCompat.setOnApplyWindowInsetsListener(contentContainer) { _, insets ->
            lastInsets = insets
            applyPaddingFromInsets(insets)
            insets
        }

        applySystemBars()
        applyKeepScreenOn()
        ViewCompat.requestApplyInsets(contentContainer)
    }

    fun applySystemBars() {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        if (prefs.immersiveFullscreen) {
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
        lastInsets?.let { applyPaddingFromInsets(it) }
            ?: ViewCompat.requestApplyInsets(contentContainer)
    }

    fun applyKeepScreenOn() {
        if (prefs.keepScreenOn) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    fun refreshInsets() {
        lastInsets?.let { applyPaddingFromInsets(it) }
            ?: ViewCompat.requestApplyInsets(contentContainer)
    }

    private fun applyPaddingFromInsets(insets: WindowInsetsCompat) {
        val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
        val cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
        val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())

        val topPadding = if (prefs.immersiveFullscreen) {
            if (prefs.avoidDisplayCutout && !prefs.focusHideTopBar) cutout.top else 0
        } else {
            max(systemBars.top, cutout.top)
        }

        val bottomPadding = if (prefs.immersiveFullscreen) {
            ime.bottom
        } else {
            max(systemBars.bottom, ime.bottom)
        }

        val leftPadding = if (prefs.avoidDisplayCutout) cutout.left else 0
        val rightPadding = if (prefs.avoidDisplayCutout) cutout.right else 0

        if (contentContainer.paddingLeft != leftPadding ||
            contentContainer.paddingTop != topPadding ||
            contentContainer.paddingRight != rightPadding ||
            contentContainer.paddingBottom != bottomPadding
        ) {
            contentContainer.setPadding(leftPadding, topPadding, rightPadding, bottomPadding)
        }
    }
}
