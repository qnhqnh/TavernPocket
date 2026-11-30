package app.tavernpocket.client.ui

import android.annotation.SuppressLint
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import app.tavernpocket.client.data.TavernPrefs
import kotlin.math.abs

/**
 * Manages the collapsible left-edge reading navigation capsule:
 * - Idle: slim translucent blue-white edge bar (zero obstruction, vertically draggable)
 * - Tap: expands a compact dark frosted popup right beside the bar
 * - Tap outside (backdrop) or press Back: smoothly collapses back to the edge bar
 * - "Jump Message Top" keeps popup open for rapid multi-message stepping
 * - "Jump Bottom" jumps to bottom and auto-collapses for distraction-free reading
 */
class LeftNavController(
    private val parentContainer: View,
    private val capsuleView: View,
    private val backdropView: View,
    private val popupView: View,
    private val btnJumpTop: View,
    private val btnJumpBottom: View,
    private val prefs: TavernPrefs,
    private val onJumpMessageTop: () -> Unit,
    private val onScrollToBottom: () -> Unit
) {
    private val touchSlop = ViewConfiguration.get(capsuleView.context).scaledTouchSlop
    private var downRawX = 0f
    private var downRawY = 0f
    private var startTransY = 0f
    private var isDragging = false

    var isExpanded: Boolean = false
        private set

    @SuppressLint("ClickableViewAccessibility")
    fun attach() {
        parentContainer.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (!isDragging) {
                applySavedPosition()
                if (isExpanded) {
                    positionPopupNearCapsule()
                }
            }
        }

        capsuleView.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startTransY = view.translationY
                    isDragging = false
                    view.animate().alpha(0.95f).setDuration(110).start()
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!isDragging && (abs(dy) > touchSlop || abs(dx) > touchSlop * 1.5f)) {
                        isDragging = true
                        if (isExpanded) collapse()
                    }
                    if (isDragging) {
                        val ph = parentContainer.height
                        if (ph > 0) {
                            val minY = ph * 0.12f
                            val maxY = (ph * 0.84f - view.height).coerceAtLeast(minY)
                            view.translationY = (startTransY + dy).coerceIn(minY, maxY)
                        }
                    }
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (isDragging) {
                        isDragging = false
                        view.animate().alpha(IDLE_ALPHA).setDuration(220).start()
                        if (parentContainer.height > 0) {
                            prefs.leftNavYFraction = (view.translationY / parentContainer.height)
                                .coerceIn(0.12f, 0.82f)
                        }
                    } else if (event.actionMasked == MotionEvent.ACTION_UP) {
                        view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        if (isExpanded) {
                            collapse()
                        } else {
                            expand()
                        }
                    } else {
                        view.animate().alpha(if (isExpanded) 0.9f else IDLE_ALPHA).setDuration(180).start()
                    }
                    true
                }

                else -> false
            }
        }

        backdropView.setOnClickListener {
            collapse()
        }

        btnJumpTop.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            onJumpMessageTop()
            // Keep popup open so user can tap multiple times to step up message-by-message
        }

        btnJumpBottom.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            onScrollToBottom()
            collapse()
        }

        parentContainer.post { applySavedPosition() }
    }

    fun updateVisibility(webReady: Boolean) {
        val visible = webReady && prefs.showLeftNavCapsule
        if (!visible) {
            collapse(immediate = true)
            capsuleView.visibility = View.GONE
        } else {
            capsuleView.visibility = View.VISIBLE
            parentContainer.post { applySavedPosition() }
        }
    }

    fun applySavedPosition() {
        val ph = parentContainer.height
        if (ph <= 0) return
        val minY = ph * 0.12f
        val maxY = (ph * 0.84f - capsuleView.height).coerceAtLeast(minY)
        capsuleView.translationX = 0f
        capsuleView.translationY = (ph * prefs.leftNavYFraction).coerceIn(minY, maxY)
        capsuleView.alpha = if (isExpanded) 0.92f else IDLE_ALPHA
    }

    fun expand() {
        if (isExpanded || capsuleView.visibility != View.VISIBLE) return
        isExpanded = true
        backdropView.visibility = View.VISIBLE
        popupView.visibility = View.VISIBLE
        popupView.alpha = 0f
        popupView.scaleX = 0.88f
        popupView.scaleY = 0.88f
        capsuleView.animate().alpha(0.92f).setDuration(120).start()

        popupView.post {
            positionPopupNearCapsule()
            popupView.pivotX = 0f
            popupView.pivotY = popupView.height / 2f
            popupView.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(150)
                .start()
        }
    }

    fun collapse(immediate: Boolean = false) {
        if (!isExpanded && popupView.visibility == View.GONE && backdropView.visibility == View.GONE) {
            return
        }
        isExpanded = false
        backdropView.visibility = View.GONE
        capsuleView.animate().alpha(IDLE_ALPHA).setDuration(220).start()

        if (immediate) {
            popupView.animate().cancel()
            popupView.visibility = View.GONE
        } else {
            popupView.animate()
                .alpha(0f)
                .scaleX(0.90f)
                .scaleY(0.90f)
                .setDuration(120)
                .withEndAction {
                    if (!isExpanded) {
                        popupView.visibility = View.GONE
                    }
                }
                .start()
        }
    }

    private fun positionPopupNearCapsule() {
        val density = parentContainer.resources.displayMetrics.density
        val ph = parentContainer.height
        if (ph <= 0) return

        val popupH = popupView.height.takeIf { it > 0 } ?: (110 * density).toInt()
        val capsuleCenterY = capsuleView.translationY + capsuleView.height / 2f
        val marginV = 24 * density
        val maxY = (ph - popupH - marginV).coerceAtLeast(marginV)
        val targetY = (capsuleCenterY - popupH / 2f).coerceIn(marginV, maxY)

        popupView.translationX = capsuleView.width + (4 * density)
        popupView.translationY = targetY
    }

    companion object {
        private const val IDLE_ALPHA = 0.34f
    }
}
