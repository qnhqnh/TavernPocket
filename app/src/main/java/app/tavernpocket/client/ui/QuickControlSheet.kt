package app.tavernpocket.client.ui

import android.content.Context
import android.view.LayoutInflater
import androidx.core.content.ContextCompat
import app.tavernpocket.client.R
import app.tavernpocket.client.data.TavernPrefs
import app.tavernpocket.client.databinding.SheetQuickControlBinding
import com.google.android.material.bottomsheet.BottomSheetDialog

class QuickControlSheet(
    private val context: Context,
    private val prefs: TavernPrefs,
    private val actions: Actions
) {
    interface Actions {
        fun onFocusModeChanged(enabled: Boolean)
        fun onAvoidCutoutChanged(enabled: Boolean)
        fun onImmersiveChanged(enabled: Boolean)
        fun onViewportScaleChanged(percent: Int)
        fun onTextZoomChanged(percent: Int)
        fun onLeftNavVisibilityChanged(enabled: Boolean)
        fun onSwipeRerollModeChanged(mode: String)
        fun onHfMirrorChanged(enabled: Boolean)
        fun onKeepAliveToggled(enabled: Boolean)
        fun onKeepScreenOnChanged(enabled: Boolean)
        fun onNotifyCompleteToggled(enabled: Boolean)
        fun onNotifyPrivacyChanged(enabled: Boolean)
        fun onTestNotifyClicked()
        fun onRefreshClicked()
        fun onSafeClearCacheClicked()
        fun onEditServerUrlClicked()
    }

    fun show() {
        val dialog = BottomSheetDialog(context)
        val binding = SheetQuickControlBinding.inflate(LayoutInflater.from(context))
        dialog.setContentView(binding.root)

        binding.tvCurrentUrl.text = prefs.serverUrl

        // Initialize toggle states without firing listeners
        binding.switchFocusMode.isChecked = prefs.focusHideTopBar
        binding.switchAvoidCutout.isChecked = prefs.avoidDisplayCutout
        binding.switchImmersive.isChecked = prefs.immersiveFullscreen
        binding.switchLeftNav.isChecked = prefs.showLeftNavCapsule
        binding.switchHfMirror.isChecked = prefs.hfMirrorEnabled
        binding.switchKeepAlive.isChecked = prefs.keepAliveEnabled
        binding.switchKeepScreenOn.isChecked = prefs.keepScreenOn
        binding.switchNotifyComplete.isChecked = prefs.notifyOnComplete
        binding.switchNotifyPrivacy.isChecked = prefs.notifyPrivacyMode

        binding.sliderScale.value = prefs.viewportScalePercent.toFloat()
        binding.tvScaleValue.text = "${prefs.viewportScalePercent}%"
        binding.sliderTextZoom.value = prefs.textZoomPercent.toFloat()
        binding.tvTextZoomValue.text = "${prefs.textZoomPercent}%"

        binding.switchFocusMode.setOnCheckedChangeListener { _, checked ->
            prefs.focusHideTopBar = checked
            actions.onFocusModeChanged(checked)
        }

        binding.switchAvoidCutout.setOnCheckedChangeListener { _, checked ->
            prefs.avoidDisplayCutout = checked
            actions.onAvoidCutoutChanged(checked)
        }

        binding.switchImmersive.setOnCheckedChangeListener { _, checked ->
            prefs.immersiveFullscreen = checked
            actions.onImmersiveChanged(checked)
        }

        val applyScalePreset: (Int) -> Unit = { pct ->
            binding.sliderScale.value = pct.toFloat()
            binding.tvScaleValue.text = "${pct}%"
            prefs.viewportScalePercent = pct
            actions.onViewportScaleChanged(pct)
        }

        binding.sliderScale.addOnChangeListener { _, value, fromUser ->
            val pct = value.toInt()
            binding.tvScaleValue.text = "${pct}%"
            if (fromUser) {
                prefs.viewportScalePercent = pct
                actions.onViewportScaleChanged(pct)
            }
        }
        binding.btnScale80.setOnClickListener { applyScalePreset(80) }
        binding.btnScale85.setOnClickListener { applyScalePreset(85) }
        binding.btnScale90.setOnClickListener { applyScalePreset(90) }
        binding.btnScale100.setOnClickListener { applyScalePreset(100) }

        binding.sliderTextZoom.addOnChangeListener { _, value, fromUser ->
            val pct = value.toInt()
            binding.tvTextZoomValue.text = "${pct}%"
            if (fromUser) {
                prefs.textZoomPercent = pct
                actions.onTextZoomChanged(pct)
            }
        }
        binding.btnResetTextZoom.setOnClickListener {
            binding.sliderTextZoom.value = 100f
            binding.tvTextZoomValue.text = "100%"
            prefs.textZoomPercent = 100
            actions.onTextZoomChanged(100)
        }

        binding.switchLeftNav.setOnCheckedChangeListener { _, checked ->
            prefs.showLeftNavCapsule = checked
            actions.onLeftNavVisibilityChanged(checked)
        }

        fun renderSwipeModeChips(activeMode: String) {
            val accent = ContextCompat.getColor(context, R.color.tp_accent)
            val normal = ContextCompat.getColor(context, R.color.tp_text_secondary)
            val pairs = listOf(
                binding.btnSwipeOff to TavernPrefs.SWIPE_MODE_OFF,
                binding.btnSwipeStrict to TavernPrefs.SWIPE_MODE_STRICT,
                binding.btnSwipeDefault to TavernPrefs.SWIPE_MODE_DEFAULT
            )
            for ((chip, mode) in pairs) {
                val selected = mode == activeMode
                chip.setBackgroundResource(
                    if (selected) R.drawable.bg_preset_chip_selected else R.drawable.bg_preset_chip
                )
                chip.setTextColor(if (selected) accent else normal)
            }
        }
        renderSwipeModeChips(prefs.swipeRerollMode)

        val selectSwipeMode: (String) -> Unit = { mode ->
            prefs.swipeRerollMode = mode
            renderSwipeModeChips(mode)
            actions.onSwipeRerollModeChanged(mode)
        }
        binding.btnSwipeOff.setOnClickListener { selectSwipeMode(TavernPrefs.SWIPE_MODE_OFF) }
        binding.btnSwipeStrict.setOnClickListener { selectSwipeMode(TavernPrefs.SWIPE_MODE_STRICT) }
        binding.btnSwipeDefault.setOnClickListener { selectSwipeMode(TavernPrefs.SWIPE_MODE_DEFAULT) }

        binding.switchHfMirror.setOnCheckedChangeListener { _, checked ->
            prefs.hfMirrorEnabled = checked
            actions.onHfMirrorChanged(checked)
        }

        binding.switchKeepAlive.setOnCheckedChangeListener { _, checked ->
            actions.onKeepAliveToggled(checked)
        }

        binding.switchKeepScreenOn.setOnCheckedChangeListener { _, checked ->
            prefs.keepScreenOn = checked
            actions.onKeepScreenOnChanged(checked)
        }

        binding.switchNotifyComplete.setOnCheckedChangeListener { _, checked ->
            actions.onNotifyCompleteToggled(checked)
        }

        binding.switchNotifyPrivacy.setOnCheckedChangeListener { _, checked ->
            prefs.notifyPrivacyMode = checked
            actions.onNotifyPrivacyChanged(checked)
        }

        binding.btnTestNotify.setOnClickListener {
            dialog.dismiss()
            actions.onTestNotifyClicked()
        }

        binding.btnChangeUrlTop.setOnClickListener {
            dialog.dismiss()
            actions.onEditServerUrlClicked()
        }

        binding.btnRefresh.setOnClickListener {
            dialog.dismiss()
            actions.onRefreshClicked()
        }

        binding.btnSafeClearCache.setOnClickListener {
            dialog.dismiss()
            actions.onSafeClearCacheClicked()
        }

        dialog.show()
    }
}
