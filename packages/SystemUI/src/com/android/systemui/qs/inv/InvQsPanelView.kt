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

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.Settings
import android.util.AttributeSet
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManagerGlobal
import android.widget.GridLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.android.systemui.Dependency
import com.android.systemui.R
import com.android.systemui.animation.ActivityLaunchAnimator
import com.android.systemui.animation.LaunchableFrameLayout
import com.android.systemui.animation.LaunchableView
import com.android.systemui.plugins.ActivityStarter
import com.android.systemui.qs.QSHost
import com.android.systemui.qs.TileUtils
import com.android.systemui.statusbar.policy.ConfigurationController
import com.android.systemui.util.LargeScreenUtils
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Root view for the Extended QS panel inside SystemUI `QSPanel`.
 * Hosts the single unified Controls + Tiles grid, drag-and-drop reordering,
 * live drag resizing, and the in-QS BottomSheet editor (`InvPanelSettingsSheet`).
 */
class InvQsPanelView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr),
    LaunchableView,
    ConfigurationController.ConfigurationListener {

    private val inflater = LayoutInflater.from(context)
    private val handler = Handler(Looper.getMainLooper())
    private val config = InvPanelConfig(context)
    private val controlGrid = InvControlGridBinder(context, config)
    private val activityStarter = Dependency.get(ActivityStarter::class.java)
    private val configController = Dependency.get(ConfigurationController::class.java)

    private val catalogLoader = InvTileCatalogLoader(context)
    private var settingsSheet: InvPanelSettingsSheet? = null
    private val blurPrefListener = Runnable {
        if (isAttachedToWindow && TileUtils.isInvQsEnabled(context)) {
            applyThemeColors()
            rebuildPanel()
        }
    }
    private var qsHost: QSHost? = null
    private var isEditMode = false
    private var editingQqsTab = false
    private var blockVisibilityChanges = false
    private var isListening = false
    private var lastExpansion = 0f
    private var lastBuiltCols = 0
    private var lastBuiltWidth = 0
    private var customObserverRegistered = false

    private val headerNormal: View
    private val headerEdit: View
    private val editModeTabs: View
    private val btnTabQs: TextView
    private val btnTabQqs: TextView
    private val bodyHost: LinearLayout
    private val controlsColumn: LinearLayout
    private val controlsHost: LinearLayout
    private val unifiedCatalogContainer: LinearLayout
    private val tilesColumn: LinearLayout
    private val tilesHost: LinearLayout
    private val labelControls: TextView
    private val controlsHeaderRow: View
    private val labelTiles: TextView

    private val btnEdit: ImageButton
    private val btnSettings: LaunchableFrameLayout
    private val btnMore: ImageButton
    private val invHeaderClockContainer: View?
    private val invHeaderSpacer: View?
    private val invHeaderClock: View?
    private val invHeaderDate: View?
    private val btnPanelSettings: View
    private val btnReset: View
    private val btnDone: View

    private val hostCallback = QSHost.Callback {
        handler.post {
            if (!TileUtils.isInvQsEnabled(context)) {
                return@post
            }
            val hostSpecs = qsHost?.tiles?.map { it.tileSpec }.orEmpty()
            if (!config.hasMigratedScopes() && hostSpecs.isNotEmpty()) {
                config.syncExternalHostTiles(hostSpecs)
            }
            rebuildPanel()
        }
    }

    private val customContentObserver = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            val changedKey = uri?.lastPathSegment
            if (changedKey == "invos_qs_custom_image") {
                val cur = Settings.System.getStringForUser(
                    context.contentResolver,
                    "invos_qs_custom_image",
                    UserHandle.USER_CURRENT
                )
                if (!cur.isNullOrBlank() && config.ensureControl(InvControlId.CUSTOM_IMAGE, forceShow = true)) {
                    rebuildPanel()
                    return
                }
            }
            controlGrid.refreshDynamicValues()
        }
    }

    init {
        orientation = VERTICAL
        clipChildren = false
        clipToPadding = false
        inflater.inflate(R.layout.inv_view_qs_panel, this, true)

        headerNormal = findViewById(R.id.header_normal)
        headerNormal.visibility = View.INVISIBLE
        headerNormal.alpha = 0f
        headerEdit = findViewById(R.id.header_edit)
        editModeTabs = findViewById(R.id.edit_mode_tabs)
        btnTabQs = findViewById(R.id.btn_tab_qs)
        btnTabQqs = findViewById(R.id.btn_tab_qqs)
        bodyHost = findViewById(R.id.body_host)
        controlsColumn = findViewById(R.id.controls_column)
        controlsHost = findViewById(R.id.controls_host)
        unifiedCatalogContainer = findViewById(R.id.unified_catalog_container)
        tilesColumn = findViewById(R.id.tiles_column)
        tilesHost = findViewById(R.id.tiles_host)
        labelControls = findViewById(R.id.label_controls)
        controlsHeaderRow = findViewById(R.id.controls_header_row)
        labelTiles = findViewById(R.id.label_tiles)
        findViewById<View>(R.id.inv_bottom_edit_spacer)?.visibility = View.GONE

        tilesColumn.visibility = View.GONE
        labelControls.visibility = View.GONE
        controlsHeaderRow.visibility = View.GONE
        labelTiles.visibility = View.GONE

        btnEdit = findViewById(R.id.btn_edit)
        btnSettings = findViewById(R.id.btn_settings)
        btnMore = findViewById(R.id.btn_more)
        invHeaderClockContainer = findViewById(R.id.inv_header_clock_container)
        invHeaderSpacer = findViewById(R.id.inv_header_spacer)
        invHeaderClock = findViewById(R.id.inv_header_clock)
        invHeaderDate = findViewById(R.id.inv_header_date)
        btnPanelSettings = findViewById(R.id.btn_panel_settings)
        btnReset = findViewById(R.id.btn_reset)
        btnDone = findViewById(R.id.btn_done)

        wireHeaderButtons()
        controlsHost.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            val availCols = config.computeAutoColumns(v.width)
            if (v.width > 0 && (availCols != lastBuiltCols || v.width != lastBuiltWidth)) {
                v.post { rebuildPanel() }
            }
        }
        applyResponsiveOrientation()
        if (TileUtils.isInvQsEnabled(context)) {
            rebuildPanel()
        }
    }

    fun bindHost(host: QSHost?) {
        if (qsHost === host) return
        qsHost?.removeCallback(hostCallback)
        qsHost = host
        controlGrid.bindHost(host)
        if (isAttachedToWindow && host != null) {
            host.addCallback(hostCallback)
        }
        if (!TileUtils.isInvQsEnabled(context)) {
            return
        }
        val hostSpecs = host?.tiles?.map { it.tileSpec }.orEmpty()
        if (hostSpecs.isNotEmpty() && !config.hasMigratedScopes()) {
            config.syncExternalHostTiles(hostSpecs)
        }
        rebuildPanel()
    }

    fun setListening(listening: Boolean) {
        if (isListening == listening) return
        isListening = listening
        if (listening) {
            controlGrid.startListening()
        } else {
            controlGrid.stopListening()
        }
    }

    fun onNativeQsExpansion(expansion: Float) {
        val safeExpansion = if (expansion.isFinite()) expansion else 0f
        val clamped = safeExpansion.coerceIn(0f, 1f)
        if (clamped > 0f && clamped < 1f && abs(clamped - lastExpansion) < 0.002f) {
            return
        }
        lastExpansion = clamped
        if (clamped <= 0.001f && !isEditMode) {
            controlGrid.resetTilePage()
        }
        if (isEditMode) {
            syncHeaderVisibilitySignal()
            return
        }

        val miuiAnim = InvStyleHelper.isMiuiAnimationActive(context)
        if (miuiAnim) {
            val hRaw = ((clamped - 0.16f) / 0.48f).coerceIn(0f, 1f)
            val hEased = hRaw * hRaw * (3f - 2f * hRaw)
            val density = context.resources.displayMetrics.density
            if (headerNormal.width > 0) {
                val px = headerNormal.width * 0.5f
                if (headerNormal.pivotX != px) headerNormal.pivotX = px
                if (headerNormal.pivotY != 0f) headerNormal.pivotY = 0f
            }
            val headerAnimLayer = if (hEased > 0.005f && hEased < 0.995f) {
                View.LAYER_TYPE_HARDWARE
            } else {
                View.LAYER_TYPE_NONE
            }
            if (headerNormal.layerType != headerAnimLayer) {
                headerNormal.setLayerType(headerAnimLayer, null)
            }
            val headerVis = if (hEased <= 0.005f) View.INVISIBLE else View.VISIBLE
            if (headerNormal.visibility != headerVis) {
                headerNormal.visibility = headerVis
            }
            if (headerNormal.alpha != hEased) {
                headerNormal.alpha = hEased
            }
            if (headerVis == View.VISIBLE) {
                val hScale = 0.965f + 0.035f * hEased
                headerNormal.scaleX = hScale
                headerNormal.scaleY = hScale
                headerNormal.translationY = (1f - hEased) * -10f * density
            } else {
                if (headerNormal.scaleX != 1f) headerNormal.scaleX = 1f
                if (headerNormal.scaleY != 1f) headerNormal.scaleY = 1f
                if (headerNormal.translationY != 0f) headerNormal.translationY = 0f
            }

            if (controlsColumn.layerType != View.LAYER_TYPE_NONE) {
                controlsColumn.setLayerType(View.LAYER_TYPE_NONE, null)
            }
            if (controlsColumn.alpha != 1f) controlsColumn.alpha = 1f
            if (controlsColumn.translationY != 0f) controlsColumn.translationY = 0f
            controlGrid.applyMiuiExpansionMotion(controlsHost, clamped, enabled = true)
        } else {
            if (controlsColumn.layerType != View.LAYER_TYPE_NONE) {
                controlsColumn.setLayerType(View.LAYER_TYPE_NONE, null)
            }

            val headerAlpha = ((clamped - 0.15f) / 0.55f).coerceIn(0f, 1f)
            val headerVis = if (headerAlpha <= 0.005f) View.INVISIBLE else View.VISIBLE
            if (headerNormal.visibility != headerVis) {
                headerNormal.visibility = headerVis
            }
            headerNormal.alpha = headerAlpha
            headerNormal.scaleX = 1f
            headerNormal.scaleY = 1f
            headerNormal.translationY = (1f - headerAlpha) * -10f

            val controlsAlpha = ((clamped - 0.08f) / 0.52f).coerceIn(0f, 1f)
            controlsColumn.alpha = controlsAlpha
            controlsColumn.translationY = (1f - controlsAlpha) * -14f
            controlGrid.applyMiuiExpansionMotion(controlsHost, clamped, enabled = false)
        }
        syncHeaderVisibilitySignal()
    }

    private fun syncHeaderVisibilitySignal() {
        val invEnabled = TileUtils.isInvQsEnabled(context)
        InvStyleHelper.setInvEditMode(isEditMode)
        InvStyleHelper.setCosExpandedHeaderActive(invEnabled && config.cosTileBorder)
        val active = invEnabled &&
            isShown &&
            lastExpansion > 0.12f &&
            (isEditMode || (headerNormal.visibility == View.VISIBLE && headerNormal.alpha > 0.02f))
        InvStyleHelper.setInvExpandedHeaderVisible(active)
    }

    fun resetTilePage() {
        controlGrid.resetTilePage()
    }

    fun exitEditModeIfNeeded() {
        settingsSheet?.dismiss()
        controlGrid.resetTilePage()
        if (isEditMode) {
            setEditMode(false)
        }
    }

    private fun findScrollViewAncestor(): View? {
        var p: android.view.ViewParent? = parent
        while (p != null) {
            if (p is com.android.systemui.qs.NonInterceptingScrollView) return p
            p = p.parent
        }
        return null
    }

    override fun setShouldBlockVisibilityChanges(block: Boolean) {
        blockVisibilityChanges = block
    }

    override fun setVisibility(visibility: Int) {
        if (!blockVisibilityChanges) {
            super.setVisibility(visibility)
            syncHeaderVisibilitySignal()
        }
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        syncHeaderVisibilitySignal()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        configController.addCallback(this)
        InvStyleHelper.ensureSystemObserver(context)
        InvStyleHelper.registerBlurListener(blurPrefListener)
        InvStyleHelper.registerHeaderAnchor(headerNormal, btnEdit, findScrollViewAncestor())
        qsHost?.addCallback(hostCallback)
        registerCustomContentObservers()
        if (!TileUtils.isInvQsEnabled(context)) {
            return
        }
        val curCustomImg = Settings.System.getStringForUser(
            context.contentResolver,
            "invos_qs_custom_image",
            UserHandle.USER_CURRENT
        )
        if (!curCustomImg.isNullOrBlank()) {
            config.ensureControl(InvControlId.CUSTOM_IMAGE)
        }
        rebuildPanel()
        applyThemeColors()
        if (isShown) {
            setListening(true)
        }
    }

    override fun onDetachedFromWindow() {
        InvQsBanner.dismiss(this)
        InvStyleHelper.unregisterHeaderAnchor(headerNormal)
        InvStyleHelper.setInvExpandedHeaderVisible(false)
        InvStyleHelper.setInvEditMode(false)
        InvStyleHelper.setCosExpandedHeaderActive(false)
        catalogLoader.cancel()
        settingsSheet?.dismiss()
        setListening(false)
        controlGrid.releaseExtraTiles()
        qsHost?.removeCallback(hostCallback)
        InvStyleHelper.unregisterBlurListener(blurPrefListener)
        configController.removeCallback(this)
        if (customObserverRegistered) {
            try {
                context.contentResolver.unregisterContentObserver(customContentObserver)
            } catch (_: Throwable) {
            }
            customObserverRegistered = false
        }
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (!TileUtils.isInvQsEnabled(context)) return
        if (w > 0 && w != oldw) {
            val availCols = config.computeAutoColumns(controlsHost.width)
            if (availCols != lastBuiltCols || controlsHost.width != lastBuiltWidth) {
                post { rebuildPanel() }
            }
        }
    }

    override fun onConfigChanged(newConfig: Configuration?) {
        if (!TileUtils.isInvQsEnabled(context)) return
        applyResponsiveOrientation()
        applyThemeColors()
        rebuildPanel()
    }

    override fun onThemeChanged() {
        settingsSheet?.dismiss()
        if (!TileUtils.isInvQsEnabled(context)) return
        applyThemeColors()
        rebuildPanel()
    }

    override fun onUiModeChanged() {
        settingsSheet?.dismiss()
        if (!TileUtils.isInvQsEnabled(context)) return
        applyThemeColors()
        rebuildPanel()
    }

    private fun applyThemeColors() {
        val dm = resources.displayMetrics
        val shortSide = minOf(dm.widthPixels, dm.heightPixels).coerceAtLeast(1)
        val glass = config.translucentTiles
        val cosBorder = config.cosTileBorder
        val tileGlow = config.tileSpotlight
        val primaryTextInt = ContextCompat.getColor(context, R.color.inv_text_primary)
        val secondaryText = ContextCompat.getColor(context, R.color.inv_text_secondary)
        (invHeaderClock as? TextView)?.apply {
            setTextColor(primaryTextInt)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, minOf(24.dp().toFloat(), shortSide * 0.060f))
        }
        (invHeaderDate as? TextView)?.apply {
            setTextColor(secondaryText)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, minOf(13f * dm.density, shortSide * 0.032f))
        }

        val primaryIcon = ColorStateList.valueOf(
            ContextCompat.getColor(context, R.color.inv_icon_primary)
        )
        invHeaderClockContainer?.visibility = if (cosBorder) View.GONE else View.VISIBLE
        invHeaderSpacer?.visibility = if (cosBorder) View.VISIBLE else View.GONE
        btnMore.visibility = if (cosBorder) View.GONE else View.VISIBLE

        val editPad = if (cosBorder) 10.dp() else 9.dp()
        btnEdit.setPadding(editPad, editPad, editPad, editPad)
        (btnEdit.layoutParams as? ViewGroup.MarginLayoutParams)?.let { elp ->
            val endMargin = if (cosBorder) 0 else 8.dp()
            if (elp.marginEnd != endMargin) {
                elp.marginEnd = endMargin
                btnEdit.layoutParams = elp
            }
        }
        val settingsPad = if (cosBorder) 6.dp() else 9.dp()
        btnSettings.setPadding(settingsPad, settingsPad, settingsPad, settingsPad)
        (btnSettings.layoutParams as? ViewGroup.MarginLayoutParams)?.let { slp ->
            val endMargin = if (cosBorder) 0 else 8.dp()
            if (slp.marginEnd != endMargin) {
                slp.marginEnd = endMargin
                btnSettings.layoutParams = slp
            }
        }

        val headerColors = InvStyleHelper.resolveTileSurfaceColors(context, config, active = false)
        listOf<View>(btnEdit, btnMore, btnReset, btnSettings).forEach { btn ->
            btn.background = InvStyleHelper.buildTileDrawable(context, headerColors, -1f, 0)
            InvStyleHelper.applyCosBorder(btn, tileGlow, -1f)
        }
        btnEdit.imageTintList = primaryIcon
        btnMore.imageTintList = primaryIcon
        (btnReset as? ImageView)?.imageTintList = primaryIcon

        for (i in 0 until btnSettings.childCount) {
            (btnSettings.getChildAt(i) as? ImageView)?.imageTintList = primaryIcon
        }

        val onAccent = ContextCompat.getColor(context, R.color.inv_icon_on_accent)
        if (cosBorder) {
            val doneColors = InvStyleHelper.resolveColorOsTileColors(context, active = true, isWide = false)
            btnPanelSettings.background = InvStyleHelper.buildTileDrawable(context, headerColors, -1f, 0)
            (btnPanelSettings as? TextView)?.setTextColor(primaryTextInt)
            InvStyleHelper.applyCosBorder(btnPanelSettings, tileGlow, -1f)

            btnDone.background = InvStyleHelper.buildTileDrawable(context, doneColors, -1f, 0)
            (btnDone as? TextView)?.setTextColor(doneColors.iconColor)
            InvStyleHelper.applyCosBorder(btnDone, tileGlow, -1f)
        } else {
            btnPanelSettings.setBackgroundResource(R.drawable.inv_bg_btn_secondary_pill)
            (btnPanelSettings as? TextView)?.setTextColor(onAccent)
            InvStyleHelper.applyCosBorder(btnPanelSettings, tileGlow, -1f)

            btnDone.setBackgroundResource(R.drawable.inv_bg_btn_done)
            (btnDone as? TextView)?.setTextColor(onAccent)
            InvStyleHelper.applyCosBorder(btnDone, tileGlow, -1f)
        }
        refreshEditTabUi()
        applyResponsiveOrientation()
        syncHeaderVisibilitySignal()
    }

    private fun refreshEditTabUi() {
        val density = resources.displayMetrics.density
        val cosBorder = config.cosTileBorder
        val tileGlow = config.tileSpotlight
        val headerColors = if (cosBorder) {
            InvStyleHelper.resolveTileSurfaceColors(context, config, active = false)
        } else {
            null
        }
        val activeCosColors = if (cosBorder) {
            InvStyleHelper.resolveColorOsTileColors(context, active = true, isWide = false)
        } else {
            null
        }
        val accentBg = activeCosColors?.fillStart ?: ContextCompat.getColor(context, R.color.inv_tile_bg_on)
        val offBg = headerColors?.fillStart ?: ContextCompat.getColor(context, R.color.inv_tile_bg_off)
        val onAccent = activeCosColors?.iconColor ?: ContextCompat.getColor(context, R.color.inv_text_on_accent)
        val primaryText = ContextCompat.getColor(context, R.color.inv_text_primary)
        val secondaryText = ContextCompat.getColor(context, R.color.inv_text_secondary)
        editModeTabs.background = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
            setColor(offBg)
            cornerRadius = 19f * density
        }
        InvStyleHelper.applyCosBorder(editModeTabs, tileGlow, 19f * density)
        fun styleSeg(view: TextView, selected: Boolean, radiusDp: Float) {
            view.background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                setColor(if (selected) accentBg else 0x00000000)
                cornerRadius = radiusDp * density
            }
            InvStyleHelper.applyCosBorder(view, tileGlow && selected, radiusDp * density)
            view.setTextColor(if (selected) onAccent else secondaryText)
        }
        styleSeg(btnTabQs, !editingQqsTab, 16f)
        styleSeg(btnTabQqs, editingQqsTab, 16f)
        labelControls.setTextColor(primaryText)
        labelTiles.setTextColor(primaryText)
    }

    private fun registerCustomContentObservers() {
        if (customObserverRegistered) return
        customObserverRegistered = true
        val resolver = context.contentResolver
        listOf(
            "invos_qs_custom_username",
            "invos_qs_custom_subtitle",
            "invos_qs_custom_image",
            "invos_qs_custom_gif_animate",
            "invos_qs_custom_image_alpha"
        ).forEach { key ->
            resolver.registerContentObserver(
                Settings.System.getUriFor(key),
                false,
                customContentObserver,
                UserHandle.USER_ALL
            )
        }
    }

    private fun wireHeaderButtons() {
        btnEdit.setOnClickListener { setEditMode(true) }
        btnEdit.setOnLongClickListener {
            if (isAttachedToWindow) {
                val sheet = settingsSheet ?: InvPanelSettingsSheet(context, config) {
                    applyThemeColors()
                    rebuildPanel()
                }.also { settingsSheet = it }
                sheet.show()
            }
            true
        }
        btnDone.setOnClickListener { setEditMode(false) }
        btnTabQs.setOnClickListener {
            if (editingQqsTab) {
                editingQqsTab = false
                refreshEditTabUi()
                rebuildPanel()
            }
        }
        btnTabQqs.setOnClickListener {
            if (!editingQqsTab) {
                editingQqsTab = true
                refreshEditTabUi()
                rebuildPanel()
            }
        }

        btnSettings.setOnClickListener {
            val controller = ActivityLaunchAnimator.Controller.fromView(btnSettings)
            activityStarter.postStartActivityDismissingKeyguard(
                Intent(Settings.ACTION_SETTINGS), 0, controller
            )
        }
        btnSettings.setOnLongClickListener {
            try {
                WindowManagerGlobal.getWindowManagerService().showGlobalActions()
            } catch (_: Throwable) {
            }
            true
        }

        btnMore.setOnClickListener {
            try {
                WindowManagerGlobal.getWindowManagerService().showGlobalActions()
            } catch (_: Throwable) {
            }
        }

        invHeaderClock?.setOnClickListener {
            activityStarter.postStartActivityDismissingKeyguard(
                Intent(AlarmClock.ACTION_SHOW_ALARMS), 0
            )
        }

        invHeaderDate?.setOnClickListener {
            val builder = CalendarContract.CONTENT_URI.buildUpon()
            builder.appendPath("time")
            builder.appendPath(System.currentTimeMillis().toString())
            activityStarter.postStartActivityDismissingKeyguard(
                Intent(Intent.ACTION_VIEW, builder.build()), 0
            )
        }

        btnPanelSettings.setOnClickListener {
            if (!isAttachedToWindow) return@setOnClickListener
            val sheet = settingsSheet ?: InvPanelSettingsSheet(context, config) {
                applyThemeColors()
                rebuildPanel()
            }.also { settingsSheet = it }
            sheet.show()
        }

        btnReset.setOnClickListener {
            val defaultSpecs = context.getString(R.string.quick_settings_tiles_default)
                .split(",")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            config.resetDefaults(defaultSpecs)
            applyThemeColors()
            rebuildPanel()
        }
    }

    private fun setEditMode(editing: Boolean) {
        isEditMode = editing
        if (!editing) {
            editingQqsTab = false
        }
        headerNormal.visibility = if (editing) View.GONE else View.VISIBLE
        headerEdit.visibility = if (editing) View.VISIBLE else View.GONE
        editModeTabs.visibility = if (editing) View.VISIBLE else View.GONE
        labelControls.visibility = if (editing) View.VISIBLE else View.GONE
        labelTiles.visibility = if (editing && !editingQqsTab) View.VISIBLE else View.GONE
        tilesColumn.visibility = if (editing && !editingQqsTab) View.VISIBLE else View.GONE
        findViewById<View>(R.id.inv_bottom_edit_spacer)?.visibility = if (editing) View.VISIBLE else View.GONE
        refreshEditTabUi()

        if (editing) {
            if (headerNormal.layerType != View.LAYER_TYPE_NONE) {
                headerNormal.setLayerType(View.LAYER_TYPE_NONE, null)
            }
            controlsColumn.alpha = 1f
            controlsColumn.translationY = 0f
            controlsColumn.scaleX = 1f
            controlsColumn.scaleY = 1f
        } else {
            onNativeQsExpansion(lastExpansion)
        }
        syncHeaderVisibilitySignal()
        rebuildPanel()
    }

    private fun applyResponsiveOrientation() {
        bodyHost.orientation = VERTICAL
        tilesColumn.visibility = View.GONE
        val ctrlLp = controlsColumn.layoutParams as LayoutParams
        ctrlLp.width = ViewGroup.LayoutParams.MATCH_PARENT
        ctrlLp.weight = 0f
        ctrlLp.marginEnd = 0
        controlsColumn.layoutParams = ctrlLp
        val isLand = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val cosBorder = config.cosTileBorder
        val cosPortraitStatusRow = cosBorder && !isLand &&
            !LargeScreenUtils.shouldUseLargeScreenShadeHeader(resources)
        val headerPadBot = when {
            cosPortraitStatusRow -> 42.dp()
            isLand -> 4.dp()
            else -> 8.dp()
        }
        if (headerNormal.paddingBottom != headerPadBot) {
            headerNormal.setPadding(
                headerNormal.paddingLeft, headerNormal.paddingTop,
                headerNormal.paddingRight, headerPadBot
            )
        }
        (headerEdit.layoutParams as? ViewGroup.MarginLayoutParams)?.let { hlp ->
            val targetTop = if (isLand) 4.dp() else resources.getDimensionPixelSize(R.dimen.inv_edit_header_margin_top)
            val editBot = if (isLand) 4.dp() else 8.dp()
            if (hlp.topMargin != targetTop || hlp.bottomMargin != editBot) {
                hlp.topMargin = targetTop
                hlp.bottomMargin = editBot
                headerEdit.layoutParams = hlp
            }
        }
    }

    private fun rebuildPanel() {
        catalogLoader.cancel()
        val sidePadPx = config.computeSidePaddingPx()
        (layoutParams as? ViewGroup.MarginLayoutParams)?.let { mlp ->
            if (mlp.marginStart != sidePadPx || mlp.marginEnd != sidePadPx) {
                mlp.marginStart = sidePadPx
                mlp.marginEnd = sidePadPx
                layoutParams = mlp
            }
        }
        val cols = config.computeAutoColumns(controlsHost.width)
        lastBuiltCols = cols
        lastBuiltWidth = controlsHost.width

        val editQqs = isEditMode && editingQqsTab
        if (isEditMode) {
            labelControls.text = if (editQqs) "Quick QS" else "Pinned"
            labelTiles.text = "Quick Tiles"
            controlsHeaderRow.visibility = View.VISIBLE
            labelControls.visibility = View.VISIBLE
            tilesColumn.visibility = if (editQqs) View.GONE else View.VISIBLE
            labelTiles.visibility = if (editQqs) View.GONE else View.VISIBLE
        } else {
            controlsHeaderRow.visibility = View.GONE
            labelControls.visibility = View.GONE
            tilesColumn.visibility = View.GONE
            labelTiles.visibility = View.GONE
        }

        if (editQqs) {
            tilesHost.removeAllViews()
            controlGrid.rebuild(
                controlsHost = controlsHost,
                editMode = true,
                maxRows = config.qqsControlCount,
                qqsMode = true,
                scope = InvGridScope.QQS,
                clearBindings = true
            ) {
                rebuildPanel()
            }
        } else if (isEditMode) {
            controlGrid.rebuild(
                controlsHost = controlsHost,
                editMode = true,
                scope = InvGridScope.QS_PINNED,
                clearBindings = true
            ) {
                rebuildPanel()
            }
            controlGrid.rebuild(
                controlsHost = tilesHost,
                editMode = true,
                scope = InvGridScope.QS_TILES,
                clearBindings = false
            ) {
                rebuildPanel()
            }
        } else {
            tilesHost.removeAllViews()
            controlGrid.rebuild(
                controlsHost = controlsHost,
                editMode = false,
                clearBindings = true
            ) {
                rebuildPanel()
            }
        }
        controlGrid.applyMiuiExpansionMotion(
            controlsHost,
            if (isEditMode) 1f else lastExpansion,
            enabled = !isEditMode && InvStyleHelper.isMiuiAnimationActive(context)
        )

        if (!isEditMode) {
            unifiedCatalogContainer.removeAllViews()
            unifiedCatalogContainer.visibility = View.GONE
            return
        }

        val host = qsHost
        unifiedCatalogContainer.removeAllViews()
        unifiedCatalogContainer.visibility = View.VISIBLE
        populateUnifiedCatalog(unifiedCatalogContainer, host, cols, editQqs)
    }

    private fun populateUnifiedCatalog(
        catalogSection: LinearLayout,
        host: QSHost?,
        columns: Int,
        targetQqs: Boolean
    ) {
        val gap = resources.getDimensionPixelSize(R.dimen.inv_qs_control_grid_item_spacing)
        val halfGap = gap / 2
        val hostSpecs = host?.tiles?.map { it.tileSpec }.orEmpty()
        val activeUnified = if (targetQqs) {
            config.getScopeItems(InvGridScope.QQS, hostSpecs)
        } else {
            (config.getScopeItems(InvGridScope.QS_PINNED, hostSpecs) +
                config.getScopeItems(InvGridScope.QS_TILES, hostSpecs)).distinct()
        }
        val activeControls = activeUnified.mapNotNull { InvPanelConfig.parseControlId(it) }.toSet()
        val activeTileSpecs = activeUnified.mapNotNull { InvPanelConfig.parseTileSpec(it) }.toSet()

        val density = resources.displayMetrics.density
        val accentBg = ContextCompat.getColor(context, R.color.inv_tile_bg_on)
        val offBg = ContextCompat.getColor(context, R.color.inv_tile_bg_off)
        val onAccent = ContextCompat.getColor(context, R.color.inv_text_on_accent)
        val primaryText = ContextCompat.getColor(context, R.color.inv_text_primary)
        val secondaryText = ContextCompat.getColor(context, R.color.inv_text_secondary)

        fun createCategorySection(titleText: String): Pair<LinearLayout, GridLayout> {
            val wrapper = LinearLayout(context).apply {
                orientation = VERTICAL
                clipChildren = false
                clipToPadding = false
                layoutParams = LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = 10.dp()
                }
            }
            val headerRow = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(4.dp(), 4.dp(), 4.dp(), 8.dp())
            }
            val titleView = TextView(context).apply {
                text = titleText
                textSize = 14f
                typeface = android.graphics.Typeface.create("google-sans-medium", android.graphics.Typeface.NORMAL)
                setTextColor(primaryText)
                layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            headerRow.addView(titleView)
            wrapper.addView(headerRow)

            val grid = GridLayout(context).apply {
                columnCount = columns
                clipChildren = false
                clipToPadding = false
                useDefaultMargins = false
            }
            wrapper.addView(grid)
            catalogSection.addView(wrapper)
            return wrapper to grid
        }

        fun appendCatalogItem(
            targetGrid: GridLayout,
            titleText: String,
            iconRes: Int? = null,
            iconDrawable: android.graphics.drawable.Drawable? = null,
            onAddClick: () -> Unit
        ) {
            val catalogView = inflater.inflate(R.layout.inv_item_catalog_tile, targetGrid, false)
            val icon = catalogView.findViewById<ImageView>(R.id.icon)
            val title = catalogView.findViewById<TextView>(R.id.tile_title)
            val btnAdd = catalogView.findViewById<View>(R.id.btn_add)
            val tileBody = catalogView.findViewById<View>(R.id.tile_body)

            if (iconRes != null) {
                icon.setImageResource(iconRes)
            } else if (iconDrawable != null) {
                icon.setImageDrawable(iconDrawable)
            }
            title.text = titleText

            val action = View.OnClickListener { onAddClick() }
            tileBody.setOnClickListener(action)
            btnAdd.setOnClickListener(action)

            val lp = GridLayout.LayoutParams(
                GridLayout.spec(GridLayout.UNDEFINED, 1f),
                GridLayout.spec(GridLayout.UNDEFINED, 1f)
            ).apply {
                width = 0
                height = ViewGroup.LayoutParams.WRAP_CONTENT
                setMargins(halfGap, halfGap, halfGap, halfGap)
            }
            targetGrid.addView(catalogView, lp)
        }

        fun tryAddToken(token: String, destScope: InvGridScope) {
            if (!config.canPlaceInScope(destScope, token)) {
                InvQsBanner.show(
                    this@InvQsPanelView,
                    config.scopeRejectionMessage(destScope, token),
                    isError = true
                )
                return
            }
            if (targetQqs) {
                val hostTilesBySpec = host?.tiles?.associateBy { it.tileSpec }.orEmpty()
                val validQqs = config.getScopeItems(InvGridScope.QQS, hostSpecs).filter { t ->
                    InvPanelConfig.parseControlId(t) != null || hostTilesBySpec.containsKey(InvPanelConfig.parseTileSpec(t))
                }
                val candidate = (validQqs + token).distinct()
                if (!config.fitsInQqsRows(candidate, columns, config.qqsControlCount)) {
                    InvQsBanner.show(
                        this@InvQsPanelView,
                        context.getString(R.string.inv_qs_err_qqs_max_rows_hint, config.qqsControlCount),
                        isError = true
                    )
                    return
                }
            }
            if (config.addScopeItem(destScope, token, hostSpecs)) {
                rebuildPanel()
            }
        }

        val inactiveControls = InvControlId.values().filter { !activeControls.contains(it) }
        if (inactiveControls.isNotEmpty()) {
            val pinnedDest = if (targetQqs) InvGridScope.QQS else InvGridScope.QS_PINNED
            val (_, controlsGrid) = createCategorySection("Pinned Controllers")
            inactiveControls.forEach { ctrlId ->
                val token = InvPanelConfig.controlToken(ctrlId)
                appendCatalogItem(
                    targetGrid = controlsGrid,
                    titleText = ctrlId.title,
                    iconRes = ctrlId.iconRes
                ) {
                    tryAddToken(token, pinnedDest)
                }
            }
        }

        if (host == null) {
            if (inactiveControls.isEmpty()) {
                catalogSection.visibility = View.GONE
            }
            return
        }

        val tilesDest = if (targetQqs) InvGridScope.QQS else InvGridScope.QS_TILES
        val (tilesSection, tilesCatalogGrid) = createCategorySection("Quick Tiles")
        tilesSection.visibility = View.GONE

        catalogLoader.loadAvailableTiles(host, activeTileSpecs) { entries ->
            if (!isEditMode || qsHost == null || !catalogSection.isAttachedToWindow) return@loadAvailableTiles
            if (entries.isEmpty()) {
                tilesSection.visibility = View.GONE
                if (inactiveControls.isEmpty()) {
                    catalogSection.visibility = View.GONE
                }
                return@loadAvailableTiles
            }
            tilesSection.visibility = View.VISIBLE
            entries.forEach { entry ->
                val label = if (!entry.appLabel.isNullOrBlank()) {
                    "${entry.label} (${entry.appLabel})"
                } else {
                    entry.label
                }
                appendCatalogItem(
                    targetGrid = tilesCatalogGrid,
                    titleText = label,
                    iconDrawable = entry.icon
                ) {
                    tryAddToken(InvPanelConfig.tileToken(entry.spec), tilesDest)
                }
            }
        }
    }

    private fun Int.dp(): Int = (this * resources.displayMetrics.density).roundToInt()
}
