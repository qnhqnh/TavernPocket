package app.tavernpocket.client.ui

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import app.tavernpocket.client.data.TavernPrefs
import kotlin.math.abs

/**
 * Makes the edge-docked translucent capsule smoothly draggable, edge-snapping,
 * tap-to-open quick control sheet, and long-press-to-toggle Focus Reading Mode.
 */
class FloatingCapsuleTouchHelper(
    private val capsuleView: View,
    private val parentContainer: View,
    private val prefs: TavernPrefs,
    private val onTap: () -> Unit,
    private val onLongPressToggleFocus: () -> Unit
) {
    private val touchSlop = ViewConfiguration.get(capsuleView.context).scaledTouchSlop
    private val handler = Handler(Looper.getMainLooper())
    private var downRawX = 0f
    private var downRawY = 0f
    private var startTransX = 0f
    private var startTransY = 0f
    private var isDragging = false
    private var longPressTriggered = false

    private val longPressRunnable = Runnable {
        if (!isDragging) {
            longPressTriggered = true
            capsuleView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            onLongPressToggleFocus()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    fun attach() {
        parentContainer.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (!isDragging) {
                applySavedPosition(animated = false)
            }
        }

        capsuleView.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startTransX = view.translationX
                    startTransY = view.translationY
                    isDragging = false
                    longPressTriggered = false
                    view.animate().alpha(0.95f).setDuration(120).start()
                    handler.postDelayed(longPressRunnable, 480L)
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!isDragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        isDragging = true
                        handler.removeCallbacks(longPressRunnable)
                    }
                    if (isDragging) {
                        val maxX = (parentContainer.width - view.width).coerceAtLeast(0).toFloat()
                        val minY = parentContainer.height * 0.10f
                        val maxY = (parentContainer.height * 0.85f - view.height).coerceAtLeast(minY)
                        view.translationX = (startTransX + dx).coerceIn(0f, maxX)
                        view.translationY = (startTransY + dy).coerceIn(minY, maxY)
                    }
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(longPressRunnable)
                    view.animate().alpha(IDLE_ALPHA).setDuration(260).start()
                    if (isDragging) {
                        isDragging = false
                        val centerX = view.translationX + view.width / 2f
                        val snapRight = centerX >= parentContainer.width / 2f
                        prefs.fabOnRight = snapRight
                        if (parentContainer.height > 0) {
                            prefs.fabYFraction = (view.translationY / parentContainer.height)
                                .coerceIn(0.12f, 0.82f)
                        }
                        applySavedPosition(animated = true)
                    } else if (!longPressTriggered && event.actionMasked == MotionEvent.ACTION_UP) {
                        view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        onTap()
                    }
                    true
                }

                else -> false
            }
        }

        parentContainer.post { applySavedPosition(animated = false) }
    }

    fun applySavedPosition(animated: Boolean) {
        val pw = parentContainer.width
        val ph = parentContainer.height
        if (pw <= 0 || ph <= 0) return

        val targetX = if (prefs.fabOnRight) (pw - capsuleView.width).toFloat() else 0f
        val targetY = (ph * prefs.fabYFraction)
            .coerceIn(ph * 0.10f, (ph * 0.85f - capsuleView.height).coerceAtLeast(ph * 0.10f))

        if (animated) {
            capsuleView.animate()
                .translationX(targetX)
                .translationY(targetY)
                .setDuration(180)
                .start()
        } else {
            capsuleView.translationX = targetX
            capsuleView.translationY = targetY
            capsuleView.alpha = IDLE_ALPHA
        }
    }

    companion object {
        private const val IDLE_ALPHA = 0.34f
    }
}
