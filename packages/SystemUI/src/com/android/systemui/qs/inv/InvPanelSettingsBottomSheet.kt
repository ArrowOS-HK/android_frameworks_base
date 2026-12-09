/*
 * Copyright (C) 2026 ArrowOS-T
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.systemui.qs.inv

import android.app.Dialog
import android.content.Context
import android.graphics.drawable.ColorDrawable
import android.view.CrossWindowBlurListeners
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Switch
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.android.systemui.R

/**
 * In-QS bottom sheet editor for Extended QS:
 * configures Lunaris/ColorOS visual styles, A13 blur, shapes, gradients, sliders, and spacing.
 */
class InvPanelSettingsSheet(
    private val context: Context,
    private val config: InvPanelConfig,
    private val onChanged: () -> Unit
) {
    private var dialog: Dialog? = null

    fun show() {
        dismiss()
        val sheet = LayoutInflater.from(context).inflate(R.layout.inv_panel_settings_bottomsheet, null)
        val dlg = Dialog(context, android.R.style.Theme_DeviceDefault_NoActionBar).apply {
            setContentView(sheet)
            window?.apply {
                setType(WindowManager.LayoutParams.TYPE_STATUS_BAR_SUB_PANEL)
                setBackgroundDrawable(ColorDrawable(0x6C000000))
                setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                setGravity(Gravity.BOTTOM)
                addFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
                if (config.qsGlassBlur && CrossWindowBlurListeners.getInstance().isCrossWindowBlurEnabled()) {
                    addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                    attributes = attributes.apply {
                        blurBehindRadius = InvStyleHelper.getGlassBlurMaxRadiusPx(context)
                    }
                }
                setBackgroundBlurRadius(0)
            }
        }

        val overlay = sheet.findViewById<View>(R.id.inv_settings_overlay)
        val surface = sheet.findViewById<View>(R.id.bottom_sheet_surface)
        val root = sheet.findViewById<View>(R.id.bottom_sheet_root)
        val sheetTarget = surface ?: root
        if (context.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE && sheetTarget != null) {
            val maxW = context.resources.getDimensionPixelSize(R.dimen.inv_panel_settings_sheet_width_landscape)
            val screenW = context.resources.displayMetrics.widthPixels
            sheetTarget.layoutParams = sheetTarget.layoutParams.apply {
                width = maxW.coerceAtMost(screenW)
            }
        }
        overlay?.setOnClickListener { dlg.dismiss() }
        sheetTarget?.setOnClickListener { /* absorb inside taps */ }
        sheet.findViewById<View>(R.id.btn_back)?.setOnClickListener { dlg.dismiss() }

        val blurIntensitySection = sheet.findViewById<View>(R.id.section_blur_intensity)
        val scrimOpacitySection = sheet.findViewById<View>(R.id.section_scrim_opacity)
        val blurDependentChips = listOfNotNull<View>(
            sheet.findViewById(R.id.btn_blur_soft),
            sheet.findViewById(R.id.btn_blur_mid),
            sheet.findViewById(R.id.btn_blur_strong),
            sheet.findViewById(R.id.btn_scrim_clear),
            sheet.findViewById(R.id.btn_scrim_balanced),
            sheet.findViewById(R.id.btn_scrim_tinted)
        )

        fun applySheetGlass() {
            val blurEnabled = config.qsGlassBlur
            blurIntensitySection?.alpha = if (blurEnabled) 1f else 0.42f
            scrimOpacitySection?.alpha = if (blurEnabled) 1f else 0.42f
            blurDependentChips.forEach { chip ->
                chip.isEnabled = blurEnabled
                chip.isClickable = blurEnabled
                chip.alpha = if (blurEnabled) 1f else 0.55f
            }
            if (sheetTarget == null) return
            val r = context.resources.getDimension(R.dimen.inv_panel_settings_sheet_corner_radius)
            if (config.qsGlassBlur) {
                val night = InvStyleHelper.isNightMode(context)
                val bg = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                    setColor(if (night) 0xD41B1B1F.toInt() else 0xE6F4F4F8.toInt())
                    cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
                }
                sheetTarget.background = bg
            } else {
                sheetTarget.setBackgroundResource(R.drawable.inv_bg_panel_bottom_sheet)
            }
            if (config.tileSpotlight) {
                val density = context.resources.displayMetrics.density
                val rim = (sheetTarget.foreground as? com.android.systemui.common.ui.drawable.CosTileBorderDrawable)
                    ?: com.android.systemui.common.ui.drawable.CosTileBorderDrawable(density).also {
                        sheetTarget.foreground = it
                    }
                rim.setDensity(density)
                rim.setLightMode(!InvStyleHelper.isNightMode(context))
                rim.setCornerRadii(floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f))
            } else if (sheetTarget.foreground is com.android.systemui.common.ui.drawable.CosTileBorderDrawable) {
                sheetTarget.foreground = null
            }
            dlg.window?.let { win ->
                val enableBlur = config.qsGlassBlur &&
                    CrossWindowBlurListeners.getInstance().isCrossWindowBlurEnabled()
                if (enableBlur) {
                    val px = InvStyleHelper.getGlassBlurMaxRadiusPx(context)
                    win.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                    win.attributes = win.attributes.apply { blurBehindRadius = px }
                } else {
                    win.clearFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                }
                win.setBackgroundBlurRadius(0)
            }
        }
        applySheetGlass()

        val chipRefreshers = mutableListOf<() -> Unit>()
        var updatingSwitches = false
        fun notifyAndRefreshAll() {
            applySheetGlass()
            updatingSwitches = true
            try {
                chipRefreshers.forEach { it() }
            } finally {
                updatingSwitches = false
            }
            onChanged()
        }

        fun bindSwitch(id: Int, getter: () -> Boolean, setter: (Boolean) -> Unit) {
            val sw = sheet.findViewById<Switch>(id) ?: return
            sw.isChecked = getter()
            sw.setOnCheckedChangeListener { _, isChecked ->
                if (updatingSwitches) return@setOnCheckedChangeListener
                setter(isChecked)
                notifyAndRefreshAll()
            }
            chipRefreshers += {
                val target = getter()
                if (sw.isChecked != target) {
                    sw.isChecked = target
                }
            }
        }

        // Blur & Glass
        bindSwitch(R.id.switch_glass_blur, { config.qsGlassBlur }) { config.qsGlassBlur = it }
        chipRefreshers += bindChipSelector(
            options = listOf(
                sheet.findViewById<TextView>(R.id.btn_blur_soft) to 20,
                sheet.findViewById<TextView>(R.id.btn_blur_mid) to 36,
                sheet.findViewById<TextView>(R.id.btn_blur_strong) to 52
            ),
            current = {
                when {
                    config.qsBlurRadiusDp <= 26 -> 20
                    config.qsBlurRadiusDp >= 46 -> 52
                    else -> 36
                }
            },
            onSelect = {
                if (config.qsGlassBlur) {
                    config.qsBlurRadiusDp = it
                    notifyAndRefreshAll()
                }
            }
        )
        chipRefreshers += bindChipSelector(
            options = listOf(
                sheet.findViewById<TextView>(R.id.btn_scrim_clear) to 18,
                sheet.findViewById<TextView>(R.id.btn_scrim_balanced) to 42,
                sheet.findViewById<TextView>(R.id.btn_scrim_tinted) to 65
            ),
            current = {
                when {
                    config.qsScrimAlphaPct <= 28 -> 18
                    config.qsScrimAlphaPct >= 55 -> 65
                    else -> 42
                }
            },
            onSelect = {
                if (config.qsGlassBlur) {
                    config.qsScrimAlphaPct = it
                    notifyAndRefreshAll()
                }
            }
        )
        bindSwitch(R.id.switch_translucent_tiles, { config.translucentTiles }) {
            config.translucentTiles = it
        }
        bindSwitch(R.id.switch_tile_spotlight, { config.tileSpotlight }) {
            config.tileSpotlight = it
        }

        // Tiles & Layout
        chipRefreshers += bindChipSelector(
            options = listOf(
                sheet.findViewById<TextView>(R.id.btn_tile_style_default) to false,
                sheet.findViewById<TextView>(R.id.btn_tile_style_cos) to true
            ),
            current = { config.cosTileBorder },
            onSelect = {
                config.cosTileBorder = it
                notifyAndRefreshAll()
            }
        )
        chipRefreshers += bindChipSelector(
            options = listOf(
                sheet.findViewById<TextView>(R.id.btn_shape_pill) to InvTileShape.PILL,
                sheet.findViewById<TextView>(R.id.btn_shape_square) to InvTileShape.ROUNDED_SQUARE,
                sheet.findViewById<TextView>(R.id.btn_shape_dynamic) to InvTileShape.DYNAMIC,
                sheet.findViewById<TextView>(R.id.btn_shape_inverted) to InvTileShape.DYNAMIC_INVERTED
            ),
            current = { config.tileShape },
            onSelect = {
                config.tileShape = it
                notifyAndRefreshAll()
            }
        )
        bindSwitch(R.id.switch_labels, { config.showLabels }) { config.showLabels = it }
        bindSwitch(R.id.switch_compact_style, { config.compactStyle }) { config.compactStyle = it }
        bindSwitch(R.id.switch_data_usage, { config.showDataUsage }) { config.showDataUsage = it }

        // Sliders & Media
        chipRefreshers += bindChipSelector(
            options = listOf(
                sheet.findViewById<TextView>(R.id.btn_slider_default) to InvSliderStyle.DEFAULT,
                sheet.findViewById<TextView>(R.id.btn_slider_cos_pill) to InvSliderStyle.COLOROS_PILL_FLAT,
                sheet.findViewById<TextView>(R.id.btn_slider_cos_rounded) to InvSliderStyle.COLOROS_ROUNDED_FLAT
            ),
            current = { config.sliderStyle },
            onSelect = {
                config.sliderStyle = it
                notifyAndRefreshAll()
            }
        )
        bindSwitch(R.id.switch_slider_pct, { config.showSliderPercentage }) { config.showSliderPercentage = it }

        chipRefreshers += bindChipSelector(
            options = listOf(
                sheet.findViewById<TextView>(R.id.btn_media_default) to InvMediaStyle.DEFAULT,
                sheet.findViewById<TextView>(R.id.btn_media_cos) to InvMediaStyle.COLOROS
            ),
            current = { config.mediaStyle },
            onSelect = {
                config.mediaStyle = it
                notifyAndRefreshAll()
            }
        )
        bindSwitch(R.id.switch_media_glow, { config.mediaStatusGlow }) { config.mediaStatusGlow = it }

        dlg.setOnDismissListener { dialog = null }
        dialog = dlg
        try {
            dlg.show()
        } catch (_: Throwable) {
            dialog = null
        }
    }

    fun dismiss() {
        try {
            dialog?.dismiss()
        } catch (_: Throwable) {
        }
        dialog = null
    }

    private fun <T> bindChipSelector(
        options: List<Pair<TextView?, T>>,
        current: () -> T,
        onSelect: (T) -> Unit
    ): () -> Unit {
        fun refresh() {
            val selectedValue = current()
            val cosBorder = config.tileSpotlight
            options.forEach { (btn, value) ->
                if (btn == null) return@forEach
                val selected = (selectedValue == value)
                btn.background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                    setColor(
                        ContextCompat.getColor(
                            context,
                            if (selected) R.color.inv_tile_bg_on else R.color.inv_tile_bg_off
                        )
                    )
                    cornerRadius = InvStyleHelper.dp(context, if (selected) 16f else 18f).toFloat()
                }
                btn.setTextColor(
                    ContextCompat.getColor(
                        context,
                        if (selected) R.color.inv_text_on_accent else R.color.inv_text_primary
                    )
                )
                InvStyleHelper.applyCosBorder(
                    btn,
                    cosBorder,
                    if (selected) -1f else InvStyleHelper.dp(context, 18f)
                )
            }
        }
        refresh()
        options.forEach { (btn, value) ->
            btn?.setOnClickListener {
                if (current() != value) {
                    onSelect(value)
                    refresh()
                }
            }
        }
        return ::refresh
    }
}
