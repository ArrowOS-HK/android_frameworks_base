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

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.UserHandle
import android.provider.Settings
import android.service.quicksettings.Tile
import android.telephony.TelephonyManager
import android.text.format.Formatter
import android.transition.TransitionManager
import android.util.TypedValue
import android.view.DragEvent
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.Space
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.airbnb.lottie.LottieAnimationView
import com.airbnb.lottie.LottieProperty
import com.airbnb.lottie.model.KeyPath
import com.android.settingslib.net.DataUsageController
import com.android.systemui.Dependency
import com.android.systemui.R
import com.android.systemui.animation.LaunchableFrameLayout
import com.android.systemui.plugins.ActivityStarter
import com.android.systemui.plugins.qs.QSTile
import com.android.systemui.qs.QSHost
import com.android.systemui.qs.tiles.dialog.BluetoothDialogFactory
import com.android.systemui.qs.tiles.dialog.InternetDialogFactory
import com.android.systemui.statusbar.policy.BluetoothController
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Dynamically lays out and binds all InvControlId blocks inside a reusable 2D GridLayout,
 * supporting live system sync, per-control resizing (1x1 / 2x1 / slider / card spans),
 * drag-and-drop reordering, and Android 17 springy transitions.
 */
class InvControlGridBinder(
    private val context: Context,
    private val config: InvPanelConfig
) {

    private val inflater = LayoutInflater.from(context)
    private val handler = Handler(Looper.getMainLooper())
    private val bgExecutor = Executors.newSingleThreadExecutor()
    private val sliders = InvSlidersController(context)
    private val media = InvMediaController(context)

    private val bluetoothController = Dependency.get(BluetoothController::class.java)
    private val internetDialogFactory = Dependency.get(InternetDialogFactory::class.java)
    private val bluetoothDialogFactory = Dependency.get(BluetoothDialogFactory::class.java)
    private val activityStarter = Dependency.get(ActivityStarter::class.java)

    private val connectivityManager = context.getSystemService(ConnectivityManager::class.java)
    private val wifiManager = context.getSystemService(WifiManager::class.java)
    private val telephonyManager = context.getSystemService(TelephonyManager::class.java)
    private val bluetoothManager = context.getSystemService(BluetoothManager::class.java)
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val dataUsageController = DataUsageController(context)

    private var qsHost: QSHost? = null
    private val controlBindings = mutableMapOf<InvControlId, ControlSurfaceBinding>()
    private data class TileHolder(
        val tile: QSTile,
        val callback: QSTile.Callback,
        val refresh: () -> Unit
    )
    private data class UnifiedDragPayload(val token: String, val scope: InvGridScope)
    private val tileHolders = mutableListOf<TileHolder>()
    private val extraTiles = LinkedHashMap<String, QSTile>()
    private var customImageView: InvGifImageView? = null
    private var customNameTitle: TextView? = null
    private var customNameSubtitle: TextView? = null
    private var ringerPillBinding: RingerPillBinding? = null

    private var listening = false
    private var lastBuiltCols = 0
    private var lastBuiltWidth = 0
    private var lastBuiltGap = 0
    private var lastBuiltCell = 0
    private var lastBuiltVisualStyleSig: String? = null
    private val editTransitionReady = java.util.WeakHashMap<ViewGroup, Boolean>()
    private var savedTilePage = 0
    private var activePager: InvTilePager? = null
    private var lastPagedSignature: String? = null
    private var bluetoothTransientPending: Boolean? = null
    private var lastResizedToken: String? = null
    @Volatile
    private var cachedDataUsageSubtitle: String = "Unavailable"
    @Volatile
    private var cachedDataUsageActive: Boolean = false
    private var lastDataUsageQueryMs: Long = 0L

    private data class PillBinding(
        val root: LaunchableFrameLayout,
        val body: View,
        val icon: ImageView,
        val chipView: View? = null,
        val lottieView: LottieAnimationView? = null,
        val label: TextView,
        val summary: TextView,
        val divider: View? = null
    )

    private data class CircleBinding(
        val launchRoot: LaunchableFrameLayout,
        val icon: ImageView
    )

    private inner class RingerPillBinding(
        val root: LaunchableFrameLayout,
        val body: FrameLayout,
        val bubble: View,
        val slots: List<View>,
        val icons: List<LottieAnimationView>,
        val editMode: Boolean
    ) {
        private var lastMode: Int = -1
        private val slotColors = IntArray(icons.size) { Color.WHITE }

        init {
            icons.forEachIndexed { idx, lottie ->
                lottie.setTag(R.id.ringer_pill_body, this to idx)
                if (lottie.getTag(R.id.ringer_indicator_bubble) == null) {
                    lottie.setTag(R.id.ringer_indicator_bubble, true)
                    lottie.addValueCallback(KeyPath("**"), LottieProperty.COLOR) {
                        val tag = lottie.getTag(R.id.ringer_pill_body) as? Pair<*, *>
                        val owner = tag?.first as? RingerPillBinding
                        val slot = (tag?.second as? Int) ?: 0
                        owner?.slotColors?.getOrNull(slot) ?: Color.WHITE
                    }
                    lottie.addValueCallback(KeyPath("**"), LottieProperty.STROKE_COLOR) {
                        val tag = lottie.getTag(R.id.ringer_pill_body) as? Pair<*, *>
                        val owner = tag?.first as? RingerPillBinding
                        val slot = (tag?.second as? Int) ?: 0
                        owner?.slotColors?.getOrNull(slot) ?: Color.WHITE
                    }
                }
            }
        }

        fun applySurfaceStyle(square: Boolean) {
            val cornerPx = InvStyleHelper.resolveTileCornerRadiusPx(
                context, config.tileShape, active = false, isWide = true, perTileSquare = square
            )
            val colorOs = config.cosTileBorder
            val colors = if (colorOs) {
                InvStyleHelper.resolveColorOsTileColors(
                    context, active = false, isWide = true, translucent = config.translucentTiles
                )
            } else {
                InvStyleHelper.resolveTileSurfaceColors(context, config, active = false)
            }
            body.background = InvStyleHelper.buildTileDrawable(
                context, colors, cornerPx, config.gradientRotation
            )
            InvStyleHelper.applyCosBorder(body, config.tileSpotlight, cornerPx)
        }

        fun update(animate: Boolean) {
            val mode = if (editMode) AudioManager.RINGER_MODE_VIBRATE else audioManager.ringerMode
            val selected = when (mode) {
                AudioManager.RINGER_MODE_NORMAL -> 0
                AudioManager.RINGER_MODE_VIBRATE -> 1
                AudioManager.RINGER_MODE_SILENT -> 2
                else -> 0
            }
            val shouldAnimate = animate && lastMode != -1 && lastMode != selected
            lastMode = selected

            val night = InvStyleHelper.isNightMode(context)
            val colorOs = config.cosTileBorder
            val dynamicAccent = ContextCompat.getColor(context, android.R.color.system_accent1_600)
            val bubbleColor = when {
                colorOs && night -> 0xF2FFFFFF.toInt()
                colorOs && !night -> if (mode == AudioManager.RINGER_MODE_NORMAL) dynamicAccent else 0xFFF2453D.toInt()
                else -> ContextCompat.getColor(context, R.color.inv_tile_bg_on)
            }
            val selectedIconColor = when {
                colorOs && night -> 0xFFF2453D.toInt()
                colorOs && !night -> Color.WHITE
                else -> ContextCompat.getColor(context, R.color.inv_icon_on_accent)
            }
            val unselectedIconColor = when {
                colorOs && night -> Color.WHITE
                colorOs && !night -> ContextCompat.getColor(context, R.color.inv_icon_primary)
                else -> ContextCompat.getColor(context, R.color.inv_icon_primary)
            }

            bubble.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(bubbleColor)
            }

            val bodyW = body.width
            val bodyH = body.height
            if (bodyW > 0 && bodyH > 0) {
                val bubblePx = (bodyH * 0.68f).roundToInt().coerceAtLeast(24)
                val lp = bubble.layoutParams
                if (lp.width != bubblePx || lp.height != bubblePx) {
                    lp.width = bubblePx
                    lp.height = bubblePx
                    bubble.layoutParams = lp
                }
                val iconPx = (bodyH * 0.34f).roundToInt().coerceAtLeast(16)
                icons.forEach { iv ->
                    iv.layoutParams?.let { ilp ->
                        if (ilp.width != iconPx || ilp.height != iconPx) {
                            ilp.width = iconPx
                            ilp.height = iconPx
                            iv.layoutParams = ilp
                        }
                    }
                }
                val segPx = bodyW / 3f
                val nudge = when (selected) {
                    0 -> 0.1f * segPx
                    2 -> -0.1f * segPx
                    else -> 0f
                }
                val targetX = selected * segPx + (segPx - bubblePx) / 2f + nudge
                val interp = PathInterpolator(0.2f, 0.9f, 0.25f, 1.0f)

                bubble.animate().cancel()
                if (shouldAnimate) {
                    bubble.animate()
                        .translationX(targetX)
                        .setDuration(260L)
                        .setInterpolator(interp)
                        .start()
                } else {
                    bubble.translationX = targetX
                }

                icons.forEachIndexed { idx, iv ->
                    val isSel = idx == selected
                    slotColors[idx] = if (isSel) selectedIconColor else unselectedIconColor
                    iv.invalidate()
                    if (shouldAnimate && isSel) {
                        iv.cancelAnimation()
                        iv.progress = 0f
                        iv.playAnimation()
                    } else if (!iv.isAnimating) {
                        iv.progress = 1f
                    }
                    val targetScale = if (isSel) 1.20f else 1f
                    iv.animate().cancel()
                    if (shouldAnimate) {
                        iv.animate()
                            .translationX(nudge)
                            .scaleX(targetScale)
                            .scaleY(targetScale)
                            .setDuration(240L)
                            .setInterpolator(interp)
                            .start()
                    } else {
                        iv.translationX = nudge
                        iv.scaleX = targetScale
                        iv.scaleY = targetScale
                    }
                }
            } else {
                icons.forEachIndexed { idx, iv ->
                    val isSel = idx == selected
                    slotColors[idx] = if (isSel) selectedIconColor else unselectedIconColor
                    iv.progress = 1f
                    iv.invalidate()
                }
            }
        }
    }

    private inner class ControlSurfaceBinding(
        val pill: PillBinding? = null,
        val circle: CircleBinding? = null,
        private val squareKey: String? = null,
        private val lottieSpec: String? = null
    ) {
        val actionView: View? get() = pill?.root ?: circle?.launchRoot

        fun apply(
            active: Boolean,
            iconRes: Int,
            title: String,
            subtitle: String,
            showSubtitle: Boolean = true,
            lottieSpecOverride: String? = null
        ) {
            val effectiveLottieSpec = lottieSpecOverride ?: lottieSpec
            val square = squareKey != null && config.isTileSquare(squareKey)
            if (pill != null) {
                pill.icon.setImageResource(iconRes)
                pill.label.text = title
                pill.summary.text = subtitle
                pill.summary.visibility = if (showSubtitle && subtitle.isNotBlank()) View.VISIBLE else View.GONE
                applyUnifiedTileStyle(
                    bodyView = pill.body,
                    iconView = pill.icon,
                    labelView = pill.label,
                    summaryView = pill.summary,
                    dividerView = pill.divider,
                    isWide = true,
                    active = active,
                    unavailable = false,
                    perTileSquare = square,
                    iconDrawable = null,
                    iconChipView = pill.chipView,
                    lottieView = pill.lottieView,
                    lottieSpec = effectiveLottieSpec,
                    isAutoBrightness = squareKey == InvControlId.AUTO_BRIGHTNESS.name
                )
            } else if (circle != null) {
                circle.icon.setImageResource(iconRes)
                applyUnifiedTileStyle(
                    bodyView = circle.launchRoot,
                    iconView = circle.icon,
                    labelView = null,
                    summaryView = null,
                    dividerView = null,
                    isWide = false,
                    active = active,
                    unavailable = false,
                    perTileSquare = square,
                    iconDrawable = null,
                    isAutoBrightness = squareKey == InvControlId.AUTO_BRIGHTNESS.name
                )
            }
            val spotTarget = actionView
            val spotBody = pill?.body ?: circle?.launchRoot
            InvStyleHelper.attachCosSpotLight(spotTarget, spotBody, config.tileSpotlight)
        }
    }

    private val bluetoothCallback = object : BluetoothController.Callback {
        override fun onBluetoothStateChange(enabled: Boolean) {
            bluetoothTransientPending = null
            handler.post { refreshBluetooth() }
        }

        override fun onBluetoothDevicesChanged() {
            handler.post { refreshBluetooth() }
        }
    }

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            handler.post {
                refreshInternet()
                refreshDataUsage()
            }
        }

        override fun onLost(network: Network) {
            handler.post {
                refreshInternet()
                refreshDataUsage()
            }
        }

        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            handler.post { refreshInternet() }
        }
    }

    private val systemReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    bluetoothTransientPending = null
                    refreshBluetooth()
                }
                AudioManager.RINGER_MODE_CHANGED_ACTION,
                AudioManager.VOLUME_CHANGED_ACTION -> refreshExtraControls()
                WifiManager.WIFI_STATE_CHANGED_ACTION,
                WifiManager.NETWORK_STATE_CHANGED_ACTION -> {
                    refreshInternet()
                    refreshDataUsage()
                }
                Intent.ACTION_BATTERY_CHANGED -> refreshBatteryControl(intent)
            }
        }
    }

    private val fpsRunnable = object : Runnable {
        override fun run() {
            if (listening && controlBindings.containsKey(InvControlId.FPS_INFO)) {
                refreshFpsControl()
                handler.postDelayed(this, 1000L)
            }
        }
    }

    fun bindHost(host: QSHost?) {
        if (qsHost !== host) {
            releaseExtraTiles()
        }
        qsHost = host
    }

    fun releaseExtraTiles() {
        extraTiles.values.forEach { tile ->
            try {
                tile.removeCallbacks()
                tile.setListening(this, false)
                tile.destroy()
            } catch (_: Throwable) {
            }
        }
        extraTiles.clear()
    }

    private fun resolveTilesBySpec(hostSpecs: List<String>, qqsOnly: Boolean = false): Map<String, QSTile> {
        val host = qsHost ?: return emptyMap()
        val hostMap = host.tiles.associateBy { it.tileSpec }
        if (!config.hasMigratedScopes() && hostMap.isEmpty()) {
            return emptyMap()
        }
        val wantedTokens = if (qqsOnly) {
            config.getScopeItems(InvGridScope.QQS, hostSpecs)
        } else if (config.hasMigratedScopes()) {
            config.getScopeItems(InvGridScope.QS_PINNED) +
                config.getScopeItems(InvGridScope.QS_TILES) +
                config.getScopeItems(InvGridScope.QQS, hostSpecs)
        } else {
            emptyList()
        }
        val wantedSpecs = wantedTokens
            .mapNotNull { InvPanelConfig.parseTileSpec(it) }
            .toSet()
        val combined = LinkedHashMap<String, QSTile>(hostMap.size + wantedSpecs.size)
        combined.putAll(hostMap)

        val iter = extraTiles.entries.iterator()
        while (iter.hasNext()) {
            val (spec, tile) = iter.next()
            if (hostMap.containsKey(spec) || !wantedSpecs.contains(spec)) {
                try {
                    tile.removeCallbacks()
                    tile.setListening(this, false)
                    tile.destroy()
                } catch (_: Throwable) {
                }
                iter.remove()
            }
        }

        for (spec in wantedSpecs) {
            if (combined.containsKey(spec)) continue
            var tile = extraTiles[spec]
            if (tile != null && !tile.isAvailable) {
                try {
                    tile.removeCallbacks()
                    tile.setListening(this, false)
                    tile.destroy()
                } catch (_: Throwable) {
                }
                extraTiles.remove(spec)
                tile = null
            }
            if (tile == null) {
                tile = try {
                    host.createTile(spec)?.also { created ->
                        created.setTileSpec(spec)
                        if (!created.isAvailable) {
                            created.destroy()
                        }
                    }?.takeIf { it.isAvailable }
                } catch (_: Throwable) {
                    null
                }
                if (tile != null) {
                    extraTiles[spec] = tile
                }
            }
            if (tile != null) {
                combined[spec] = tile
            }
        }
        return combined
    }

    @JvmOverloads
    fun rebuild(
        controlsHost: ViewGroup,
        editMode: Boolean,
        maxRows: Int = Int.MAX_VALUE,
        maxItems: Int = Int.MAX_VALUE,
        controlsOnly: Boolean = false,
        qqsMode: Boolean = false,
        scope: InvGridScope? = null,
        clearBindings: Boolean = true,
        onConfigChanged: () -> Unit
    ) {
        val cols = config.computeAutoColumns(controlsHost.width)
        val hostWidth = controlsHost.width
        val gap = config.computeGridGapPx(hostWidth, cols)
        val activeScope = scope ?: if (qqsMode) InvGridScope.QQS else InvGridScope.QS_PINNED
        val showLabels = if (qqsMode || activeScope == InvGridScope.QQS) false else config.showLabels
        val currentStyleSig = config.visualStyleSignature()
        val rawHostSpecs = qsHost?.tiles?.map { it.tileSpec }.orEmpty()
        val hostTilesBySpec = resolveTilesBySpec(rawHostSpecs, qqsOnly = qqsMode || activeScope == InvGridScope.QQS)
        val hostSpecs = rawHostSpecs
        fun filterValid(raw: List<String>): List<String> = raw.filter { token ->
            InvPanelConfig.parseControlId(token) != null ||
                hostTilesBySpec.containsKey(InvPanelConfig.parseTileSpec(token))
        }
        val unifiedItems = filterValid(config.getScopeItems(activeScope, hostSpecs))
        val filteredByKind = if (controlsOnly) {
            val onlyCtrls = unifiedItems.filter { InvPanelConfig.parseControlId(it) != null }
            onlyCtrls.ifEmpty { unifiedItems }
        } else {
            unifiedItems
        }
        val items = if (maxItems < filteredByKind.size) filteredByKind.take(maxItems.coerceAtLeast(1)) else filteredByKind

        val paginate = !editMode && maxRows == Int.MAX_VALUE && !qqsMode && scope == null
        val dm = context.resources.displayMetrics
        val shortSide = minOf(dm.widthPixels, dm.heightPixels).coerceAtLeast(1)
        val rowsPerPage = if (context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE ||
            (dm.heightPixels.toFloat() / shortSide.toFloat()) < 1.60f
        ) 2 else 3
        val pinnedItemsForPaged: List<String>
        val tileItemsForPaged: List<String>
        if (paginate) {
            pinnedItemsForPaged = filterValid(config.getScopeItems(InvGridScope.QS_PINNED, hostSpecs))
            tileItemsForPaged = filterValid(config.getScopeItems(InvGridScope.QS_TILES, hostSpecs))
            val tileIdsSig = hostTilesBySpec.values.joinToString(",") {
                System.identityHashCode(it).toString()
            }
            val pagedSig = "${pinnedItemsForPaged.joinToString(",")}|${tileItemsForPaged.joinToString(",")}|$tileIdsSig|$cols|$hostWidth|$gap|$showLabels|$rowsPerPage|${uiNightMode()}|${config.visualStyleSignature()}"
            if (pagedSig == lastPagedSignature && controlsHost.childCount > 0 && tileHolders.isNotEmpty()) {
                lastBuiltCols = cols
                lastBuiltWidth = hostWidth
                refreshDynamicValues()
                return
            }
            lastPagedSignature = pagedSig
        } else {
            pinnedItemsForPaged = emptyList()
            tileItemsForPaged = emptyList()
            lastPagedSignature = null
        }
        lastBuiltVisualStyleSig = currentStyleSig

        if (clearBindings) {
            clearTileCallbacks()
            controlBindings.clear()
            customImageView = null
            customNameTitle = null
            customNameSubtitle = null
            ringerPillBinding = null
        }

        lastBuiltCols = cols
        lastBuiltWidth = hostWidth
        lastBuiltGap = gap
        val isLandscape = context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val halfGap = gap / 2
        val baseCell = context.resources.getDimensionPixelSize(R.dimen.inv_qs_control_grid_cell_size)
        val columnCell = if (hostWidth > 0) {
            ((hostWidth.toFloat() - gap * (cols - 1)) / cols)
                .roundToInt()
                .coerceAtLeast(48)
        } else {
            baseCell
        }
        val cell = if (isLandscape) {
            val maxLandCell = (shortSide * 0.175f).roundToInt().coerceAtLeast(80)
            minOf(columnCell, maxLandCell)
        } else if (config.compactStyle) {
            // Evolution-X colorOSFit: tileSize equals 4-col columnSize (~66dp) when portrait height
            // permits, shrinking cleanly down to >=56dp equivalent only on shorter displays.
            val availH = (dm.heightPixels * 0.80f).roundToInt()
            val minTilePx = (shortSide * (56f / 392.7f)).roundToInt().coerceAtLeast(48)
            val rows = 3
            val labelH = if (showLabels) (shortSide * (32f / 392.7f)).roundToInt() else 0
            val iconRowGapPx = if (showLabels) (shortSide * (4f / 392.7f)).roundToInt() else gap
            val headroomPx = (shortSide * (6f / 392.7f)).roundToInt()
            val footerPx = (shortSide * (48f / 392.7f)).roundToInt()
            val fixedH = gap * 4 + headroomPx + labelH * rows + iconRowGapPx * (rows - 1) + footerPx
            val fittedTile = ((availH - fixedH) / (4 + rows)).coerceAtLeast(minTilePx)
            minOf(columnCell, fittedTile).coerceAtLeast(minTilePx)
        } else {
            columnCell
        }
        lastBuiltCell = cell
        val circleTileSize = cell

        if (controlsHost.getTag(R.id.controls_host) == null) {
            val listener = View.OnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                val newCols = config.computeAutoColumns(v.width)
                if (v.width > 0 && (newCols != lastBuiltCols || v.width != lastBuiltWidth)) {
                    lastBuiltWidth = v.width
                    v.post { onConfigChanged() }
                }
            }
            controlsHost.addOnLayoutChangeListener(listener)
            controlsHost.setTag(R.id.controls_host, listener)
        }

        if (paginate) {
            editTransitionReady.clear()
            activePager = null
            rebuildPagedTiles(controlsHost, pinnedItemsForPaged, tileItemsForPaged, hostTilesBySpec, cols, gap, cell, circleTileSize, showLabels)
            refreshDynamicValues()
            return
        }
        if (clearBindings) {
            activePager = null
        }

        val isQqsScope = activeScope == InvGridScope.QQS
        var grid = controlsHost.getChildAt(0) as? GridLayout
        if (grid == null) {
            controlsHost.removeAllViews()
            grid = GridLayout(context).apply {
                clipChildren = false
                clipToPadding = false
                useDefaultMargins = false
            }
            controlsHost.addView(
                grid,
                ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            )
        } else {
            for (i in controlsHost.childCount - 1 downTo 0) {
                if (controlsHost.getChildAt(i) !== grid) {
                    controlsHost.removeViewAt(i)
                }
            }
            val wasReady = editTransitionReady[grid] == true
            if (editMode && wasReady && grid.childCount > 0) {
                InvGridAnimator.beginBouncyGridTransition(grid)
            } else {
                TransitionManager.endTransitions(grid)
            }
        }
        editTransitionReady[grid] = editMode

        val placed = InvGridPacker.pack(
            items = items,
            cols = cols,
            maxRows = maxRows,
            shrinkHeightToFit = false
        ) { token ->
            val sz = config.getUnifiedItemSize(token, cols, qqs = isQqsScope)
            sz.rows to sz.cols.coerceIn(1, cols)
        }

        val existingBySignature = LinkedHashMap<String, View>()
        for (i in 0 until grid.childCount) {
            val child = grid.getChildAt(i)
            val sig = child.getTag(R.id.inv_grid_item_signature) as? String
            if (sig != null && !existingBySignature.containsKey(sig)) {
                existingBySignature[sig] = child
            }
        }

        val desiredSignatures = placed.map { placedItem ->
            unifiedViewSignature(placedItem, editMode, showLabels, isQqsScope)
        }.toSet()

        // Remove only obsolete or changed-template views so unchanged neighbors animate smoothly.
        for (i in grid.childCount - 1 downTo 0) {
            val child = grid.getChildAt(i)
            val sig = child.getTag(R.id.inv_grid_item_signature) as? String
            if (sig == null || !desiredSignatures.contains(sig)) {
                grid.removeViewAt(i)
                existingBySignature.remove(sig)
            }
        }

        val targetRowCount = if (placed.isNotEmpty()) placed.maxOf { it.row + it.rowSpan } else 1
        // Expand grid counts BEFORE applying/adding children, and only shrink AFTER updating child LayoutParams.
        if (cols > grid.columnCount) {
            grid.columnCount = cols
        }
        if (targetRowCount > grid.rowCount) {
            grid.rowCount = targetRowCount
        }
        grid.minimumHeight = if (editMode && placed.isEmpty()) (cell * 0.85f).roundToInt() else 0
        if (editMode) {
            grid.setOnDragListener { _, event ->
                when (event.action) {
                    DragEvent.ACTION_DRAG_STARTED -> event.localState is UnifiedDragPayload
                    DragEvent.ACTION_DROP -> {
                        val payload = event.localState as? UnifiedDragPayload
                            ?: return@setOnDragListener false
                        if (payload.scope != activeScope) {
                            if (!config.canPlaceInScope(activeScope, payload.token)) {
                                InvQsBanner.show(
                                    grid,
                                    config.scopeRejectionMessage(activeScope, payload.token),
                                    isError = true
                                )
                                false
                            } else if (config.moveItemAcrossScopes(payload.scope, activeScope, payload.token, null)) {
                                onConfigChanged()
                                true
                            } else {
                                false
                            }
                        } else {
                            false
                        }
                    }
                    else -> true
                }
            }
        } else {
            grid.setOnDragListener(null)
        }

        if (clearBindings) {
            sliders.clear()
        }
        val justResized = lastResizedToken
        lastResizedToken = null

        for (item in placed) {
            val token = item.data
            val signature = unifiedViewSignature(item, editMode, showLabels, isQqsScope)
            val reused = existingBySignature.remove(signature)
            val view = if (reused != null) {
                rebindExistingUnifiedView(reused, item, editMode, showLabels, circleTileSize, hostTilesBySpec)
                reused
            } else {
                createUnifiedView(item, grid, editMode, showLabels, circleTileSize, hostTilesBySpec)?.also { created ->
                    created.setTag(R.id.inv_grid_item_signature, signature)
                } ?: continue
            }
            view.setTag(R.id.inv_grid_item_spec, token)
            view.setTag(R.id.inv_grid_item_row, item.row)

            val isLabeledSmallTile = InvPanelConfig.parseTileSpec(token) != null && item.colSpan < 2 && showLabels
            val rowSpec = if (item.rowSpan == 1 && showLabels) {
                GridLayout.spec(item.row, item.rowSpan, GridLayout.TOP)
            } else {
                GridLayout.spec(item.row, item.rowSpan)
            }
            val isVerticalSlider = InvPanelConfig.parseControlId(token).let {
                it == InvControlId.BRIGHTNESS_V || it == InvControlId.VOLUME_V
            }
            val moduleH = cell * item.rowSpan + gap * (item.rowSpan - 1)
            val maxSliderW = if (config.compactStyle && !isLandscape && isVerticalSlider && item.colSpan == 1) {
                (moduleH / 2.1f).roundToInt().coerceAtMost(cell)
            } else {
                0
            }
            val lp = GridLayout.LayoutParams(
                rowSpec,
                GridLayout.spec(
                    item.col,
                    item.colSpan,
                    if (maxSliderW in 1 until circleTileSize) GridLayout.CENTER else GridLayout.FILL,
                    item.colSpan.toFloat()
                )
            ).apply {
                width = if (maxSliderW in 1 until circleTileSize) maxSliderW else 0
                height = if (isLabeledSmallTile) {
                    ViewGroup.LayoutParams.WRAP_CONTENT
                } else {
                    moduleH
                }
                setMargins(
                    if (item.col > 0) halfGap else 0,
                    if (item.row > 0) halfGap else 0,
                    if (item.col + item.colSpan < cols) halfGap else 0,
                    halfGap
                )
            }
            attachEditCapabilities(view, grid, item, cols, cell, editMode, activeScope, onConfigChanged)

            if (reused != null) {
                view.layoutParams = lp
            } else {
                grid.addView(view, lp)
                if (justResized == token) {
                    InvGridAnimator.springPopIn(view)
                }
            }
        }

        grid.columnCount = cols
        grid.rowCount = targetRowCount

        refreshDynamicValues()
    }

    private fun rebuildPagedTiles(
        controlsHost: ViewGroup,
        pinnedItems: List<String>,
        tileItems: List<String>,
        hostTilesBySpec: Map<String, QSTile>,
        cols: Int,
        gap: Int,
        cell: Int,
        circleTileSize: Int,
        showLabels: Boolean
    ) {
        sliders.clear()
        controlsHost.removeAllViews()
        val halfGap = gap / 2
        val topPlaced = InvGridPacker.pack(pinnedItems, cols, Int.MAX_VALUE, false) { token ->
            val sz = config.getUnifiedItemSize(token, cols)
            sz.rows to sz.cols
        }
        val topCutoffRow = if (topPlaced.isNotEmpty()) {
            topPlaced.maxOf { it.row + it.rowSpan }
        } else {
            0
        }

        if (topPlaced.isNotEmpty()) {
            val grid = GridLayout(context).apply {
                clipChildren = false
                clipToPadding = false
                useDefaultMargins = false
            }
            grid.columnCount = cols
            grid.rowCount = topCutoffRow.coerceAtLeast(1)
            for (item in topPlaced) {
                val view = createUnifiedView(item, grid, false, showLabels, circleTileSize, hostTilesBySpec) ?: continue
                view.setTag(R.id.inv_grid_item_signature, unifiedViewSignature(item, false, showLabels))
                view.setTag(R.id.inv_grid_item_spec, item.data)
                view.setTag(R.id.inv_grid_item_row, item.row)
                val isLabeledSmall = InvPanelConfig.parseTileSpec(item.data) != null &&
                    item.colSpan < 2 && showLabels
                val rowSpec = if (item.rowSpan == 1 && showLabels) {
                    GridLayout.spec(item.row, item.rowSpan, GridLayout.TOP)
                } else {
                    GridLayout.spec(item.row, item.rowSpan)
                }
                val isVerticalSlider = InvPanelConfig.parseControlId(item.data).let {
                    it == InvControlId.BRIGHTNESS_V || it == InvControlId.VOLUME_V
                }
                val moduleH = cell * item.rowSpan + gap * (item.rowSpan - 1)
                val maxSliderW = if (config.compactStyle && context.resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE &&
                    isVerticalSlider && item.colSpan == 1
                ) {
                    (moduleH / 2.1f).roundToInt().coerceAtMost(cell)
                } else {
                    0
                }
                view.layoutParams = GridLayout.LayoutParams(
                    rowSpec,
                    GridLayout.spec(
                        item.col,
                        item.colSpan,
                        if (maxSliderW in 1 until circleTileSize) GridLayout.CENTER else GridLayout.FILL,
                        item.colSpan.toFloat()
                    )
                ).apply {
                    width = if (maxSliderW in 1 until circleTileSize) maxSliderW else 0
                    height = if (isLabeledSmall) {
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    } else {
                        moduleH
                    }
                    setMargins(
                        if (item.col > 0) halfGap else 0,
                        if (item.row > 0) halfGap else 0,
                        if (item.col + item.colSpan < cols) halfGap else 0,
                        halfGap
                    )
                }
                grid.addView(view)
            }
            controlsHost.addView(
                grid,
                ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            )
        }

        val dm = context.resources.displayMetrics
        val shortSide = minOf(dm.widthPixels, dm.heightPixels).coerceAtLeast(1)
        val rowsPerPage = if (context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE ||
            (dm.heightPixels.toFloat() / shortSide.toFloat()) < 1.60f
        ) 2 else 3
        val allTilePlacements = InvGridPacker.pack(tileItems, cols, Int.MAX_VALUE, false) { token ->
            val sz = config.getUnifiedItemSize(token, cols)
            sz.rows.coerceIn(1, rowsPerPage) to sz.cols.coerceIn(1, cols)
        }
        if (allTilePlacements.isEmpty()) return
        val groupedByPage = allTilePlacements.groupBy { it.row / rowsPerPage }
        val maxPageIdx = groupedByPage.keys.maxOrNull() ?: 0
        val pages = (0..maxPageIdx).map { pageIdx ->
            val pageItems = groupedByPage[pageIdx].orEmpty()
            val pageGrid = GridLayout(context).apply {
                clipChildren = false
                clipToPadding = false
                useDefaultMargins = false
            }
            pageGrid.columnCount = cols
            val maxLocalRow = if (pageItems.isNotEmpty()) {
                pageItems.maxOf { (it.row % rowsPerPage) + it.rowSpan }
            } else {
                1
            }
            pageGrid.rowCount = maxLocalRow
            for (item in pageItems) {
                val localRow = item.row % rowsPerPage
                val view = createUnifiedView(item, pageGrid, false, showLabels, circleTileSize, hostTilesBySpec) ?: continue
                view.setTag(R.id.inv_grid_item_spec, item.data)
                view.setTag(R.id.inv_grid_item_row, localRow + 4)
                val isLabeledSmall = InvPanelConfig.parseTileSpec(item.data) != null &&
                    item.colSpan < 2 && showLabels
                val rowSpec = if (item.rowSpan == 1 && showLabels) {
                    GridLayout.spec(localRow, item.rowSpan, GridLayout.TOP)
                } else {
                    GridLayout.spec(localRow, item.rowSpan)
                }
                val useCompactRowGap = config.compactStyle && showLabels
                val compactRowGap = (circleTileSize * (4f / 66f)).roundToInt().coerceAtLeast(4)
                view.layoutParams = GridLayout.LayoutParams(
                    rowSpec,
                    GridLayout.spec(item.col, item.colSpan, item.colSpan.toFloat())
                ).apply {
                    width = 0
                    height = if (isLabeledSmall) {
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    } else {
                        cell * item.rowSpan + gap * (item.rowSpan - 1)
                    }
                    setMargins(
                        if (item.col > 0) halfGap else 0,
                        if (useCompactRowGap) 0 else if (localRow > 0) halfGap else 0,
                        if (item.col + item.colSpan < cols) halfGap else 0,
                        if (useCompactRowGap) {
                            if (localRow + item.rowSpan < maxLocalRow) compactRowGap else 0
                        } else {
                            if (localRow + item.rowSpan < maxLocalRow) halfGap else 0
                        }
                    )
                }
                pageGrid.addView(view)
            }
            // Anchor empty columns on sparse pages so Android GridLayout does not collapse
            // trailing columns and stretch remaining tiles across multiple columns.
            val coveredCols = BooleanArray(cols)
            for (item in pageItems) {
                for (c in item.col until (item.col + item.colSpan).coerceAtMost(cols)) {
                    coveredCols[c] = true
                }
            }
            val missingCols = (0 until cols).filter { !coveredCols[it] }
            if (missingCols.isNotEmpty()) {
                pageGrid.rowCount = maxLocalRow + 1
                for (c in missingCols) {
                    val filler = Space(context)
                    filler.layoutParams = GridLayout.LayoutParams(
                        GridLayout.spec(maxLocalRow, 1),
                        GridLayout.spec(c, 1, 1f)
                    ).apply {
                        width = 0
                        height = 0
                        setMargins(
                            if (c > 0) halfGap else 0,
                            0,
                            if (c + 1 < cols) halfGap else 0,
                            0
                        )
                    }
                    pageGrid.addView(filler)
                }
            }
            pageGrid
        }
        val pager = InvTilePager(context)
        activePager = pager
        val pw = controlsHost.width.takeIf { it > 0 } ?: dm.widthPixels
        savedTilePage = savedTilePage.coerceIn(0, (pages.size - 1).coerceAtLeast(0))
        pager.submitPages(pages, pw, gap, initialPage = savedTilePage) { page ->
            savedTilePage = page
        }
        controlsHost.addView(
            pager,
            ViewGroup.MarginLayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                if (topPlaced.isNotEmpty()) {
                    val endsWithLabeledTile = showLabels && topPlaced.any {
                        it.row + it.rowSpan == topCutoffRow &&
                            InvPanelConfig.parseTileSpec(it.data) != null &&
                            it.colSpan < 2
                    }
                    topMargin = if (config.compactStyle) {
                        halfGap + (circleTileSize * (6f / 66f)).roundToInt()
                    } else if (endsWithLabeledTile) {
                        (shortSide * 0.008f).roundToInt()
                    } else {
                        halfGap + (shortSide * 0.015f).roundToInt().coerceAtLeast(6)
                    }
                }
            }
        )
    }

    private fun uiNightMode(): Int =
        context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK

    private fun unifiedViewSignature(
        item: InvGridPacker.PlacedItem<String>,
        editMode: Boolean,
        showLabels: Boolean,
        qqsMode: Boolean = false
    ): String {
        val token = item.data
        val nightMode = uiNightMode()
        val styleSig = config.visualStyleSignature()
        val ctrl = InvPanelConfig.parseControlId(token)
        if (ctrl != null) {
            return when (ctrl) {
                InvControlId.MEDIA -> "$token:$nightMode:$styleSig:$qqsMode"
                InvControlId.CUSTOM_IMAGE,
                InvControlId.BRIGHTNESS_H,
                InvControlId.VOLUME_H,
                InvControlId.BRIGHTNESS_V,
                InvControlId.VOLUME_V,
                InvControlId.CUSTOM_NAME -> "$token:$editMode:$nightMode:$styleSig:$qqsMode"
                else -> "$token:${if (item.colSpan >= 2) "pill" else "circle"}:$editMode:$nightMode:$styleSig:$qqsMode"
            }
        }
        return "$token:${if (item.colSpan >= 2) "pill" else "circle"}:$editMode:$showLabels:$nightMode:$styleSig:$qqsMode"
    }

    /**
     * Reflows all unified items inside [grid] IN-PLACE during an active drag gesture
     * without detaching any view, so live size changes & neighbor movement happen immediately
     * before lifting the finger.
     */
    private fun reflowLiveItemsInPlace(
        grid: GridLayout,
        cols: Int,
        cellHeight: Int,
        scope: InvGridScope = InvGridScope.QS_PINNED
    ) {
        val isQqsScope = scope == InvGridScope.QQS
        val gap = config.computeGridGapPx(grid.width.takeIf { it > 0 } ?: 0, cols)
        val halfGap = gap / 2
        val showLabels = if (isQqsScope) false else config.showLabels
        val rawHostSpecs = qsHost?.tiles?.map { it.tileSpec }.orEmpty()
        val hostTilesBySpec = resolveTilesBySpec(rawHostSpecs, qqsOnly = isQqsScope)
        val items = config.getScopeItems(scope, rawHostSpecs).filter { token ->
            InvPanelConfig.parseControlId(token) != null ||
                hostTilesBySpec.containsKey(InvPanelConfig.parseTileSpec(token))
        }
        val placed = InvGridPacker.pack(items, cols, Int.MAX_VALUE) { token ->
            val sz = config.getUnifiedItemSize(token, cols, qqs = isQqsScope)
            sz.rows.coerceIn(1, 2) to sz.cols.coerceIn(1, cols)
        }
        val targetRowCount = if (placed.isNotEmpty()) placed.maxOf { it.row + it.rowSpan } else 1

        InvGridAnimator.beginBouncyGridTransition(grid)
        if (cols > grid.columnCount) grid.columnCount = cols
        if (targetRowCount > grid.rowCount) grid.rowCount = targetRowCount

        val viewByToken = HashMap<String, View>()
        for (i in 0 until grid.childCount) {
            val child = grid.getChildAt(i)
            val tok = child.getTag(R.id.inv_grid_item_spec) as? String
            if (tok != null) viewByToken[tok] = child
        }

        for (item in placed) {
            val view = viewByToken[item.data] ?: continue
            if (InvPanelConfig.parseControlId(item.data) == InvControlId.MEDIA) {
                val (expW, expH) = expectedItemBounds(
                    item = item,
                    gridWidth = grid.width.takeIf { it > 0 } ?: lastBuiltWidth,
                    cols = cols,
                    gap = gap,
                    cell = cellHeight
                )
                media.bind(
                    view,
                    item.rowSpan,
                    item.colSpan,
                    editMode = true,
                    square = config.isTileSquare(item.data),
                    mediaStyle = config.mediaStyle,
                    cosBorder = config.tileSpotlight,
                    glassBlur = config.translucentTiles,
                    statusGlow = config.mediaStatusGlow,
                    expectedWidth = expW,
                    expectedHeight = expH
                )
            }
            val isLabeledSmallTile = InvPanelConfig.parseTileSpec(item.data) != null && item.colSpan < 2 && showLabels
            val rowSpec = if (item.rowSpan == 1 && showLabels) {
                GridLayout.spec(item.row, item.rowSpan, GridLayout.TOP)
            } else {
                GridLayout.spec(item.row, item.rowSpan)
            }
            view.layoutParams = GridLayout.LayoutParams(
                rowSpec,
                GridLayout.spec(item.col, item.colSpan, item.colSpan.toFloat())
            ).apply {
                width = 0
                height = if (isLabeledSmallTile) {
                    ViewGroup.LayoutParams.WRAP_CONTENT
                } else {
                    cellHeight * item.rowSpan + gap * (item.rowSpan - 1)
                }
                setMargins(
                    if (item.col > 0) halfGap else 0,
                    if (item.row > 0) halfGap else 0,
                    if (item.col + item.colSpan < cols) halfGap else 0,
                    halfGap
                )
            }
        }

        grid.columnCount = cols
        grid.rowCount = targetRowCount
    }

    /**
     * Smooth ColorOS / MIUI staggered entrance cascade during 1x QQS -> 2x QS pulldown.
     * Uses S-curve easing (zero initial/final velocity), gentle per-section glide, and clean
     * handoff after QQS fades out so Quick Tiles appear silky without harsh pop-in or overshoot.
     */
    fun applyMiuiExpansionMotion(controlsHost: ViewGroup, expansion: Float, enabled: Boolean) {
        val clamped = if (expansion.isFinite()) expansion.coerceIn(0f, 1f) else 1f
        val resetOnly = !enabled || clamped >= 0.999f
        val density = context.resources.displayMetrics.density

        fun smoothEase(raw: Float): Float {
            val hermite = raw * raw * (3f - 2f * raw)
            val inv = 1f - raw
            val cubicOut = 1f - inv * inv * inv
            return 0.65f * hermite + 0.35f * cubicOut
        }

        fun animatePinnedChild(child: View, row: Int) {
            if (child.layerType != View.LAYER_TYPE_NONE) {
                child.setLayerType(View.LAYER_TYPE_NONE, null)
            }
            if (resetOnly) {
                if (child.visibility != View.VISIBLE) child.visibility = View.VISIBLE
                if (child.alpha != 1f) child.alpha = 1f
                if (child.scaleX != 1f) child.scaleX = 1f
                if (child.scaleY != 1f) child.scaleY = 1f
                if (child.translationY != 0f) child.translationY = 0f
                return
            }
            val rowStart = (0.16f + row * 0.04f).coerceAtMost(0.36f)
            val raw = ((clamped - rowStart) / 0.44f).coerceIn(0f, 1f)
            val eased = smoothEase(raw)
            val vis = if (eased <= 0.002f) View.INVISIBLE else View.VISIBLE
            if (child.visibility != vis) child.visibility = vis
            if (vis != View.VISIBLE) {
                if (child.alpha != 0f) child.alpha = 0f
                return
            }
            if (child.width > 0) {
                val px = child.width * 0.5f
                val py = child.height * 0.35f
                if (child.pivotX != px) child.pivotX = px
                if (child.pivotY != py) child.pivotY = py
            }
            child.alpha = eased
            val scale = 0.945f + 0.055f * eased
            child.scaleX = scale
            child.scaleY = scale
            child.translationY = (1f - eased) * -(10f + row * 3.5f) * density
        }

        fun animateQuickTileChild(child: View, localRow: Int) {
            if (resetOnly) {
                if (child.layerType != View.LAYER_TYPE_NONE) {
                    child.setLayerType(View.LAYER_TYPE_NONE, null)
                }
                if (child.visibility != View.VISIBLE) child.visibility = View.VISIBLE
                if (child.alpha != 1f) child.alpha = 1f
                if (child.scaleX != 1f) child.scaleX = 1f
                if (child.scaleY != 1f) child.scaleY = 1f
                if (child.translationY != 0f) child.translationY = 0f
                return
            }
            val rowStart = (0.28f + localRow * 0.055f).coerceAtMost(0.48f)
            val raw = ((clamped - rowStart) / 0.46f).coerceIn(0f, 1f)
            val eased = smoothEase(raw)
            val vis = if (eased <= 0.002f) View.INVISIBLE else View.VISIBLE
            if (child.visibility != vis) child.visibility = vis
            if (vis != View.VISIBLE) {
                if (child.layerType != View.LAYER_TYPE_NONE) {
                    child.setLayerType(View.LAYER_TYPE_NONE, null)
                }
                if (child.alpha != 0f) child.alpha = 0f
                return
            }
            val desiredLayer = if (eased < 0.998f) View.LAYER_TYPE_HARDWARE else View.LAYER_TYPE_NONE
            if (child.layerType != desiredLayer) {
                child.setLayerType(desiredLayer, null)
            }
            if (child.width > 0) {
                val px = child.width * 0.5f
                val py = child.height * 0.4f
                if (child.pivotX != px) child.pivotX = px
                if (child.pivotY != py) child.pivotY = py
            }
            child.alpha = eased
            val scale = 0.925f + 0.075f * eased
            child.scaleX = scale
            child.scaleY = scale
            child.translationY = (1f - eased) * -(14f + localRow * 5.5f) * density
        }

        for (cIdx in 0 until controlsHost.childCount) {
            val hostChild = controlsHost.getChildAt(cIdx)
            if (hostChild is GridLayout) {
                for (i in 0 until hostChild.childCount) {
                    val child = hostChild.getChildAt(i)
                    val row = (child.getTag(R.id.inv_grid_item_row) as? Int) ?: 0
                    animatePinnedChild(child, row)
                }
            } else if (hostChild is InvTilePager) {
                val activePage = hostChild.getCurrentPageView()
                for (pageView in hostChild.getAllPageViews()) {
                    val pageGrid = pageView as? GridLayout ?: continue
                    val isActivePage = pageView === activePage
                    for (i in 0 until pageGrid.childCount) {
                        val child = pageGrid.getChildAt(i)
                        if (!isActivePage || resetOnly) {
                            if (child.layerType != View.LAYER_TYPE_NONE) {
                                child.setLayerType(View.LAYER_TYPE_NONE, null)
                            }
                            if (child.visibility != View.VISIBLE) child.visibility = View.VISIBLE
                            if (child.alpha != 1f) child.alpha = 1f
                            if (child.scaleX != 1f) child.scaleX = 1f
                            if (child.scaleY != 1f) child.scaleY = 1f
                            if (child.translationY != 0f) child.translationY = 0f
                        } else {
                            val rawRow = (child.getTag(R.id.inv_grid_item_row) as? Int) ?: 4
                            val localRow = (rawRow - 4).coerceAtLeast(0)
                            animateQuickTileChild(child, localRow)
                        }
                    }
                }
                animateQuickTileChild(hostChild.getDotsView(), 3)
            }
        }
    }

    fun resetTilePage() {
        savedTilePage = 0
        activePager?.resetToFirstPage()
    }

    fun needsVisualRebuild(): Boolean {
        val prev = lastBuiltVisualStyleSig ?: return false
        return prev != config.visualStyleSignature()
    }

    fun startListening() {
        if (listening) return
        listening = true
        sliders.startListening()
        media.startListening()
        tileHolders.forEach { it.tile.setListening(this, true) }
        if (needsVisualRebuild()) {
            lastBuiltVisualStyleSig = config.visualStyleSignature()
            tileHolders.forEach { it.refresh() }
        }
        bluetoothController.addCallback(bluetoothCallback)
        try {
            connectivityManager?.registerNetworkCallback(
                NetworkRequest.Builder().build(),
                networkCallback
            )
        } catch (_: Throwable) {
        }
        val filter = IntentFilter().apply {
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
            addAction(AudioManager.VOLUME_CHANGED_ACTION)
            addAction(WifiManager.WIFI_STATE_CHANGED_ACTION)
            addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION)
            addAction(Intent.ACTION_BATTERY_CHANGED)
        }
        val stickyBattery = context.registerReceiver(systemReceiver, filter)
        stickyBattery?.let { refreshBatteryControl(it) }
        handler.removeCallbacks(fpsRunnable)
        if (controlBindings.containsKey(InvControlId.FPS_INFO)) {
            handler.post(fpsRunnable)
        }
        refreshDynamicValues()
    }

    fun stopListening() {
        if (!listening) return
        listening = false
        handler.removeCallbacks(fpsRunnable)
        sliders.stopListening()
        media.stopListening()
        tileHolders.forEach { it.tile.setListening(this, false) }
        bluetoothController.removeCallback(bluetoothCallback)
        try {
            connectivityManager?.unregisterNetworkCallback(networkCallback)
        } catch (_: Throwable) {
        }
        try {
            context.unregisterReceiver(systemReceiver)
        } catch (_: Throwable) {
        }
    }

    private fun clearTileCallbacks() {
        tileHolders.forEach {
            try {
                it.tile.removeCallback(it.callback)
                it.tile.setListening(this, false)
            } catch (_: Throwable) {
            }
        }
        tileHolders.clear()
    }

    fun refreshDynamicValues() {
        refreshInternet()
        refreshBluetooth()
        refreshDataUsage()
        refreshCustomBlocks()
        refreshExtraControls()
        refreshFpsControl()
        sliders.refreshAll()
    }

    private fun expectedItemBounds(
        item: InvGridPacker.PlacedItem<String>,
        gridWidth: Int = lastBuiltWidth,
        cols: Int = lastBuiltCols,
        gap: Int = lastBuiltGap,
        cell: Int = lastBuiltCell
    ): Pair<Int, Int> {
        val safeCols = cols.coerceAtLeast(1)
        val safeGap = if (gap > 0) gap else config.computeGridGapPx(gridWidth.takeIf { it > 0 } ?: 0, safeCols)
        val safeCell = cell.coerceAtLeast(1)
        val colW = if (gridWidth > 0) {
            ((gridWidth.toFloat() - safeGap * (safeCols - 1)) / safeCols).coerceAtLeast(1f)
        } else {
            safeCell.toFloat()
        }
        val expW = (colW * item.colSpan + safeGap * (item.colSpan - 1)).roundToInt().coerceAtLeast(0)
        val expH = (safeCell * item.rowSpan + safeGap * (item.rowSpan - 1)).coerceAtLeast(0)
        return expW to expH
    }

    private fun bindControlView(
        view: View,
        controlId: InvControlId,
        item: InvGridPacker.PlacedItem<String>,
        editMode: Boolean,
        tileSize: Int
    ) {
        val square = config.isTileSquare(item.data)
        val cosBorder = config.cosTileBorder
        when (controlId) {
            InvControlId.MEDIA -> {
                val (expW, expH) = expectedItemBounds(item = item, cell = tileSize)
                media.bind(
                    view,
                    item.rowSpan,
                    item.colSpan,
                    editMode = editMode,
                    square = square,
                    mediaStyle = config.mediaStyle,
                    cosBorder = config.tileSpotlight,
                    glassBlur = config.translucentTiles,
                    statusGlow = config.mediaStatusGlow,
                    expectedWidth = expW,
                    expectedHeight = expH
                )
            }
            InvControlId.BRIGHTNESS_V ->
                sliders.bindBrightness(view, vertical = true, editMode = editMode, square = square, config = config)
            InvControlId.VOLUME_V ->
                sliders.bindVolume(view, vertical = true, editMode = editMode, square = square, config = config)
            InvControlId.BRIGHTNESS_H ->
                sliders.bindBrightness(view, vertical = false, editMode = editMode, square = square, config = config)
            InvControlId.VOLUME_H ->
                sliders.bindVolume(view, vertical = false, editMode = editMode, square = square, config = config)
            InvControlId.CUSTOM_NAME -> {
                customNameTitle = view.findViewById(R.id.custom_name_title)
                customNameSubtitle = view.findViewById(R.id.custom_name_subtitle)
                val body = view.findViewById<View>(R.id.custom_name_body)
                val chip = view.findViewById<View>(R.id.custom_name_icon_chip)
                val icon = view.findViewById<ImageView>(R.id.custom_name_icon)
                val divider = view.findViewById<View>(R.id.custom_name_divider)
                val cornerPx = InvStyleHelper.resolveTileCornerRadiusPx(
                    context, config.tileShape, active = false, isWide = true, perTileSquare = square
                )
                val colors = if (cosBorder) {
                    InvStyleHelper.resolveColorOsTileColors(
                        context, active = false, isWide = true, translucent = config.translucentTiles
                    )
                } else {
                    InvStyleHelper.resolveTileSurfaceColors(context, config, active = false)
                }
                body?.background = InvStyleHelper.buildTileDrawable(
                    context, colors, cornerPx, config.gradientRotation
                )
                InvStyleHelper.applyCosBorder(body, config.tileSpotlight, cornerPx)
                val compactCos = cosBorder && config.compactStyle
                val padH = (tileSize * (if (compactCos) 0.16f else 0.17f)).roundToInt()
                body?.setPadding(padH, 0, padH, 0)
                if (cosBorder) {
                    divider?.visibility = View.GONE
                    val chipPx = (tileSize * (if (compactCos) 0.667f else 0.66f)).roundToInt()
                    chip?.layoutParams = chip?.layoutParams?.apply {
                        width = chipPx
                        height = chipPx
                    }
                    chip?.background = InvStyleHelper.colorOsChipDrawable(context, active = false)
                    val chipPad = (chipPx * (if (compactCos) 0.227f else 0.25f)).roundToInt()
                    chip?.setPadding(chipPad, chipPad, chipPad, chipPad)
                    (view.findViewById<View>(R.id.custom_name_text_stack)?.layoutParams as? ViewGroup.MarginLayoutParams)?.let { tlp ->
                        tlp.marginStart = (tileSize * (if (compactCos) 0.125f else 0.14f)).roundToInt()
                    }
                } else {
                    divider?.visibility = View.VISIBLE
                    chip?.background = null
                    chip?.setPadding(0, 0, 0, 0)
                    val iconPx = (tileSize * 0.36f).roundToInt()
                    chip?.layoutParams = chip?.layoutParams?.apply {
                        width = iconPx
                        height = iconPx
                    }
                }
                icon?.imageTintList = ColorStateList.valueOf(colors.iconColor)
                val dm = context.resources.displayMetrics
                val shortSide = minOf(dm.widthPixels, dm.heightPixels).coerceAtLeast(1)
                customNameTitle?.apply {
                    setTextColor(colors.titleColor)
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, (tileSize * 0.205f).coerceAtLeast(shortSide * 0.030f).coerceAtLeast(18f))
                }
                customNameSubtitle?.apply {
                    setTextColor(colors.subtitleColor)
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, (tileSize * 0.17f).coerceAtLeast(shortSide * 0.024f).coerceAtLeast(15f))
                }
                if (!editMode) {
                    view.isClickable = true
                    view.setOnClickListener { openCustomControlsSettings() }
                } else {
                    view.setOnClickListener(null)
                }
            }
            InvControlId.CUSTOM_IMAGE -> {
                customImageView = view.findViewById(R.id.custom_image_view)
                val imgBg = if (square) R.drawable.inv_bg_media_square else R.drawable.inv_bg_media
                val body = view.findViewById<View>(R.id.custom_image_body)
                body?.setBackgroundResource(imgBg)
                customImageView?.setBackgroundResource(imgBg)
                InvStyleHelper.applyCosBorder(
                    body,
                    config.tileSpotlight,
                    InvStyleHelper.dp(context, if (square) 14f else 28f)
                )
                if (!editMode) {
                    view.isClickable = true
                    view.setOnClickListener { openCustomControlsSettings() }
                } else {
                    view.setOnClickListener(null)
                }
            }
            InvControlId.RINGER -> {
                if (item.colSpan >= 2) {
                    bindRingerPill(view, square, editMode)
                } else {
                    bindToggleableControl(view, controlId, item.colSpan, editMode, tileSize)
                }
            }
            else -> bindToggleableControl(view, controlId, item.colSpan, editMode, tileSize)
        }
    }

    private fun rebindExistingUnifiedView(
        view: View,
        item: InvGridPacker.PlacedItem<String>,
        editMode: Boolean,
        showLabels: Boolean,
        tileSize: Int,
        hostTilesBySpec: Map<String, QSTile>
    ) {
        val controlId = InvPanelConfig.parseControlId(item.data)
        if (controlId == null) {
            val spec = InvPanelConfig.parseTileSpec(item.data) ?: return
            val tile = hostTilesBySpec[spec] ?: return
            bindUnifiedTile(view, tile, item.colSpan, editMode, showLabels, tileSize)
            return
        }
        bindControlView(view, controlId, item, editMode, tileSize)
    }

    private fun createUnifiedView(
        item: InvGridPacker.PlacedItem<String>,
        parent: ViewGroup,
        editMode: Boolean,
        showLabels: Boolean,
        tileSize: Int,
        hostTilesBySpec: Map<String, QSTile>
    ): View? {
        val controlId = InvPanelConfig.parseControlId(item.data)
        if (controlId == null) {
            val spec = InvPanelConfig.parseTileSpec(item.data) ?: return null
            val tile = hostTilesBySpec[spec] ?: return null
            val layoutRes = if (item.colSpan >= 2) R.layout.inv_item_pill else R.layout.inv_item_tile
            val view = inflater.inflate(layoutRes, parent, false)
            bindUnifiedTile(view, tile, item.colSpan, editMode, showLabels, tileSize)
            return view
        }
        val layoutRes = when (controlId) {
            InvControlId.MEDIA -> R.layout.inv_item_media
            InvControlId.BRIGHTNESS_V, InvControlId.VOLUME_V -> R.layout.inv_item_slider_vertical
            InvControlId.BRIGHTNESS_H, InvControlId.VOLUME_H -> R.layout.inv_item_slider_horizontal
            InvControlId.CUSTOM_NAME -> R.layout.inv_item_custom_name
            InvControlId.CUSTOM_IMAGE -> R.layout.inv_item_custom_image
            InvControlId.RINGER -> if (item.colSpan >= 2) R.layout.inv_item_ringer_pill else R.layout.inv_item_control_circle
            else -> if (item.colSpan >= 2) R.layout.inv_item_pill else R.layout.inv_item_control_circle
        }
        val view = inflater.inflate(layoutRes, parent, false)
        bindControlView(view, controlId, item, editMode, tileSize)
        return view
    }

    private fun bindUnifiedTile(
        itemView: View,
        tile: QSTile,
        colSpan: Int,
        editMode: Boolean,
        showLabels: Boolean,
        tileSize: Int
    ) {
        val isWide = colSpan >= 2
        val bodyView: View
        val clickTarget: View
        val icon: ImageView
        val chipView: View?
        val lottieView: LottieAnimationView?
        val label: TextView
        val summary: TextView?
        val divider: View?

        if (isWide) {
            val pillRoot = itemView as LaunchableFrameLayout
            pillRoot.isClickable = !editMode
            pillRoot.isFocusable = !editMode
            val pillBody = pillRoot.findViewById<View>(R.id.pill_body).apply {
                isClickable = false
                isFocusable = false
            }
            bodyView = pillBody
            clickTarget = pillRoot
            icon = pillRoot.findViewById(R.id.pill_icon)
            chipView = pillRoot.findViewById(R.id.pill_icon_chip)
            lottieView = pillRoot.findViewById(R.id.pill_lottie)
            label = pillRoot.findViewById(R.id.pill_label)
            summary = pillRoot.findViewById(R.id.pill_summary)
            divider = pillRoot.findViewById(R.id.pill_divider)
        } else {
            val circle = itemView.findViewById<View>(R.id.tile_circle).apply {
                layoutParams = layoutParams.apply {
                    width = tileSize
                    height = tileSize
                }
                isClickable = !editMode
                isFocusable = !editMode
                isLongClickable = !editMode
            }
            (circle.parent as? View)?.let { slotFrame ->
                slotFrame.layoutParams = slotFrame.layoutParams.apply {
                    width = ViewGroup.LayoutParams.MATCH_PARENT
                    height = tileSize
                }
            }
            bodyView = circle
            clickTarget = circle
            icon = itemView.findViewById(R.id.tile_icon)
            chipView = null
            lottieView = itemView.findViewById(R.id.tile_lottie)
            label = itemView.findViewById(R.id.tile_label)
            summary = null
            divider = null
            label.visibility = if (showLabels) View.VISIBLE else View.GONE
        }

        val colorOs = config.cosTileBorder
        val compactCos = config.compactStyle && colorOs
        val iconPx = if (isWide && colorOs) {
            (tileSize * (if (compactCos) 0.667f else 0.66f)).roundToInt()
        } else if (!isWide && compactCos) {
            (tileSize * (24f / 66f)).roundToInt()
        } else {
            (tileSize * (if (isWide) 0.36f else 0.42f)).roundToInt()
        }
        val dm = context.resources.displayMetrics
        val shortSide = minOf(dm.widthPixels, dm.heightPixels).coerceAtLeast(1)
        if (isWide) {
            val padH = (tileSize * (if (compactCos) 0.16f else 0.17f)).roundToInt()
            bodyView.setPadding(padH, 0, padH, 0)
            (itemView.findViewById<View>(R.id.pill_text_stack)?.layoutParams as? ViewGroup.MarginLayoutParams)?.let { tlp ->
                tlp.marginStart = if (colorOs) (tileSize * (if (compactCos) 0.125f else 0.14f)).roundToInt() else 0
            }
            label.typeface = android.graphics.Typeface.create("google-sans-medium", android.graphics.Typeface.NORMAL)
            label.setTextSize(
                TypedValue.COMPLEX_UNIT_PX,
                if (colorOs) {
                    (shortSide * (14f / 392.7f)).coerceAtLeast(18f)
                } else {
                    (tileSize * 0.205f).coerceAtLeast(shortSide * 0.030f).coerceAtLeast(18f)
                }
            )
            summary?.typeface = android.graphics.Typeface.create("google-sans", android.graphics.Typeface.NORMAL)
            summary?.setTextSize(
                TypedValue.COMPLEX_UNIT_PX,
                if (colorOs) {
                    (shortSide * (12f / 392.7f)).coerceAtLeast(15f)
                } else {
                    (tileSize * 0.17f).coerceAtLeast(shortSide * 0.024f).coerceAtLeast(15f)
                }
            )
        } else if (showLabels) {
            if (colorOs) {
                // Match Evolution-X ColorOS CommonTile labelMedium + FontWeight.SemiBold (600) + 13sp lineHeight
                label.typeface = android.graphics.Typeface.create(
                    android.graphics.Typeface.create("google-sans-medium", android.graphics.Typeface.NORMAL),
                    600,
                    false
                )
                label.hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NORMAL
                label.setTextSize(TypedValue.COMPLEX_UNIT_PX, (shortSide * (12f / 392.7f)).coerceAtLeast(15f))
                label.setLineSpacing(0f, 1.08f)
                label.minHeight = if (config.compactStyle) {
                    (tileSize * (28f / 66f)).roundToInt()
                } else {
                    (shortSide * (28f / 392.7f)).roundToInt()
                }
                (label.layoutParams as? ViewGroup.MarginLayoutParams)?.let { llp ->
                    llp.topMargin = if (config.compactStyle) {
                        (tileSize * (4f / 66f)).roundToInt()
                    } else {
                        (tileSize * 0.05f).roundToInt()
                    }
                }
            } else if (config.compactStyle) {
                label.typeface = android.graphics.Typeface.create("google-sans", android.graphics.Typeface.NORMAL)
                label.hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
                label.setTextSize(TypedValue.COMPLEX_UNIT_PX, (tileSize * (12f / 66f)).coerceAtLeast(shortSide * 0.024f).coerceAtLeast(15f))
                label.minHeight = (tileSize * (28f / 66f)).roundToInt()
                label.setLineSpacing(0f, 1.06f)
                (label.layoutParams as? ViewGroup.MarginLayoutParams)?.let { llp ->
                    llp.topMargin = (tileSize * (4f / 66f)).roundToInt()
                }
            } else {
                label.typeface = android.graphics.Typeface.create("google-sans", android.graphics.Typeface.NORMAL)
                label.hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
                label.setTextSize(TypedValue.COMPLEX_UNIT_PX, (tileSize * 0.17f).coerceAtLeast(shortSide * 0.025f).coerceAtLeast(15f))
                label.minHeight = (tileSize * 0.36f).roundToInt()
                label.setLineSpacing(0f, 1.0f)
                (label.layoutParams as? ViewGroup.MarginLayoutParams)?.let { llp ->
                    llp.topMargin = (tileSize * 0.06f).roundToInt()
                }
            }
        }
        if (chipView != null) {
            chipView.layoutParams = chipView.layoutParams.apply {
                width = iconPx
                height = iconPx
            }
            icon.layoutParams = icon.layoutParams.apply {
                width = ViewGroup.LayoutParams.MATCH_PARENT
                height = ViewGroup.LayoutParams.MATCH_PARENT
            }
            lottieView?.layoutParams = lottieView?.layoutParams?.apply {
                width = ViewGroup.LayoutParams.MATCH_PARENT
                height = ViewGroup.LayoutParams.MATCH_PARENT
            }
        } else {
            icon.layoutParams = icon.layoutParams.apply {
                width = iconPx
                height = iconPx
            }
            lottieView?.layoutParams = lottieView?.layoutParams?.apply {
                width = iconPx
                height = iconPx
            }
        }

        val refreshTile: () -> Unit = {
            renderTileState(
                tile, tile.state, bodyView, icon, label, summary, divider, isWide,
                config.isTileSquare(tile.tileSpec), chipView, lottieView
            )
        }
        val cb = QSTile.Callback { state ->
            handler.post {
                renderTileState(
                    tile, state, bodyView, icon, label, summary, divider, isWide,
                    config.isTileSquare(tile.tileSpec), chipView, lottieView
                )
            }
        }
        tileHolders.add(TileHolder(tile, cb, refreshTile))
        tile.addCallback(cb)
        tile.setListening(this, listening)
        renderTileState(
            tile, tile.state, bodyView, icon, label, summary, divider, isWide,
            config.isTileSquare(tile.tileSpec), chipView, lottieView
        )
        InvStyleHelper.attachCosSpotLight(clickTarget, bodyView, config.tileSpotlight)

        if (editMode) {
            clickTarget.setOnClickListener(null)
            clickTarget.setOnLongClickListener(null)
        } else {
            clickTarget.setOnClickListener { v -> tile.click(v) }
            clickTarget.setOnLongClickListener { v ->
                tile.longClick(v)
                true
            }
        }
    }

    private fun renderTileState(
        tile: QSTile,
        state: QSTile.State,
        bodyView: View,
        iconView: ImageView,
        labelView: TextView,
        summaryView: TextView?,
        dividerView: View?,
        isWide: Boolean,
        square: Boolean,
        iconChipView: View? = null,
        lottieView: LottieAnimationView? = null
    ) {
        val tileState = state.state
        val isActive = tileState == Tile.STATE_ACTIVE
        val isUnavailable = tileState == Tile.STATE_UNAVAILABLE
        val labelText = state.label?.toString() ?: tile.tileSpec
        val secondaryText = if (summaryView != null) {
            state.secondaryLabel?.toString()?.takeIf { it.isNotBlank() }
                ?: when (tileState) {
                    Tile.STATE_ACTIVE -> if (tile.tileSpec == "bt") "" else "On"
                    Tile.STATE_UNAVAILABLE -> "Unavailable"
                    else -> "Off"
                }
        } else null
        val renderKey = "${tile.tileSpec}:${tileState}:${isWide}:$square:${config.visualStyleSignature()}:$labelText:$secondaryText:${state.icon}:${uiNightMode()}"
        if (bodyView.getTag(R.id.inv_grid_item_signature) == renderKey) {
            return
        }
        bodyView.setTag(R.id.inv_grid_item_signature, renderKey)

        labelView.text = labelText
        if (summaryView != null) {
            summaryView.text = secondaryText
            summaryView.visibility = if (!secondaryText.isNullOrBlank()) View.VISIBLE else View.GONE
        }
        val drawable = state.icon?.getDrawable(context)
            ?: state.iconSupplier?.get()?.getDrawable(context)
        applyUnifiedTileStyle(
            bodyView = bodyView,
            iconView = iconView,
            labelView = labelView,
            summaryView = summaryView,
            dividerView = dividerView,
            isWide = isWide,
            active = isActive,
            unavailable = isUnavailable,
            perTileSquare = square,
            iconDrawable = drawable,
            iconChipView = iconChipView,
            lottieView = lottieView,
            lottieSpec = tile.tileSpec,
            isAutoBrightness = tile.tileSpec.equals("autobrightness", ignoreCase = true)
        )
    }

    private fun applyUnifiedTileStyle(
        bodyView: View,
        iconView: ImageView,
        labelView: TextView?,
        summaryView: TextView?,
        dividerView: View?,
        isWide: Boolean,
        active: Boolean,
        unavailable: Boolean,
        perTileSquare: Boolean,
        iconDrawable: android.graphics.drawable.Drawable?,
        iconChipView: View? = null,
        lottieView: LottieAnimationView? = null,
        lottieSpec: String? = null,
        isAutoBrightness: Boolean = false
    ) {
        val cornerPx = InvStyleHelper.resolveTileCornerRadiusPx(
            context, config.tileShape, active, isWide, perTileSquare
        )
        val colorOs = config.cosTileBorder
        val dualSplit = !colorOs && isWide && config.dualTargetStyle && active &&
            !config.iconOnlyActiveColor && !config.tileStrokeStyle

        val colors = if (colorOs) {
            InvStyleHelper.resolveColorOsTileColors(
                context, active, isWide, unavailable, lottieSpec,
                translucent = config.translucentTiles
            )
        } else if (dualSplit) {
            InvStyleHelper.resolveTileSurfaceColors(context, config, active = false, unavailable = unavailable)
        } else {
            InvStyleHelper.resolveTileSurfaceColors(context, config, active = active, unavailable = unavailable)
        }

        bodyView.background = InvStyleHelper.buildTileDrawable(
            context, colors, cornerPx, config.gradientRotation
        )
        InvStyleHelper.applyCosBorder(bodyView, config.tileSpotlight, cornerPx)
        bodyView.alpha = if (unavailable) 0.55f else 1.0f

        val iconTint: Int
        val chipTarget = iconChipView ?: iconView
        if (colorOs) {
            if (isWide) {
                chipTarget.background = InvStyleHelper.colorOsChipDrawable(context, active, lottieSpec)
                val chipBasis = chipTarget.layoutParams?.width?.takeIf { it > 0 } ?: chipTarget.width
                val compactCos = config.cosTileBorder && config.compactStyle
                val pad = (chipBasis * (if (compactCos) 0.227f else 0.25f)).roundToInt()
                chipTarget.setPadding(pad, pad, pad, pad)
                if (iconChipView != null) {
                    iconView.background = null
                    iconView.setPadding(0, 0, 0, 0)
                }
            } else {
                chipTarget.background = null
                chipTarget.setPadding(0, 0, 0, 0)
            }
            iconTint = if (active && !unavailable && isAutoBrightness) 0xFFFF9F0A.toInt() else colors.iconColor
        } else if (dualSplit) {
            val accentColors = InvStyleHelper.resolveTileSurfaceColors(context, config, active = true, unavailable = false)
            val chipCorner = if (perTileSquare || config.tileShape == InvTileShape.ROUNDED_SQUARE) {
                InvStyleHelper.dp(context, 10f)
            } else {
                InvStyleHelper.dp(context, 999f)
            }
            chipTarget.background = InvStyleHelper.buildTileDrawable(
                context, accentColors, chipCorner, config.gradientRotation
            )
            val pad = 4.dp()
            chipTarget.setPadding(pad, pad, pad, pad)
            if (iconChipView != null) {
                iconView.background = null
                iconView.setPadding(0, 0, 0, 0)
            }
            iconTint = accentColors.iconColor
        } else {
            chipTarget.background = null
            chipTarget.setPadding(0, 0, 0, 0)
            if (iconChipView != null) {
                iconView.background = null
                iconView.setPadding(0, 0, 0, 0)
            }
            iconTint = colors.iconColor
        }

        if (iconDrawable != null) {
            val mutated = iconDrawable.mutate()
            mutated.setTintList(ColorStateList.valueOf(iconTint))
            iconView.setImageDrawable(mutated)
        }
        iconView.imageTintList = ColorStateList.valueOf(iconTint)

        val useCosIcons = colorOs
        val (lottieOffColor, resolvedLottieOn) = if (colorOs) {
            InvStyleHelper.resolveColorOsTileColors(
                context, active = false, isWide = isWide, tileSpec = lottieSpec,
                translucent = config.translucentTiles
            ).iconColor to InvStyleHelper.resolveColorOsTileColors(
                context, active = true, isWide = isWide, tileSpec = lottieSpec,
                translucent = config.translucentTiles
            ).iconColor
        } else {
            val offSurface = InvStyleHelper.resolveTileSurfaceColors(context, config, active = false)
            val onSurface = InvStyleHelper.resolveTileSurfaceColors(context, config, active = true)
            offSurface.iconColor to onSurface.iconColor
        }
        val lottieOnColor = if (colorOs && isAutoBrightness) 0xFFFF9F0A.toInt() else resolvedLottieOn
        InvTileLottie.bind(
            context = context,
            spec = lottieSpec,
            enabled = useCosIcons && !unavailable,
            active = active,
            offColor = lottieOffColor,
            onColor = lottieOnColor,
            fallbackIcon = iconView,
            lottieView = lottieView
        )

        val externalPrimary = ContextCompat.getColor(context, R.color.inv_text_primary)
        val externalSecondary = ContextCompat.getColor(context, R.color.inv_text_secondary)
        if (labelView != null) {
            labelView.setTextColor(
                when {
                    isWide -> colors.titleColor
                    colorOs -> when {
                        unavailable -> InvStyleHelper.withAlpha(externalSecondary, 0.45f)
                        active -> externalPrimary
                        else -> InvStyleHelper.withAlpha(externalPrimary, 0.85f)
                    }
                    active -> externalPrimary
                    else -> externalSecondary
                }
            )
        }
        if (summaryView != null) {
            summaryView.setTextColor(colors.subtitleColor)
        }
        if (dividerView != null) {
            dividerView.visibility = if (colorOs) View.GONE else View.VISIBLE
            if (!colorOs) {
                dividerView.setBackgroundColor(InvStyleHelper.withAlpha(colors.titleColor, if (dualSplit) 0.25f else 0.16f))
            }
        }
    }

    private fun bindToggleableControl(
        view: View,
        controlId: InvControlId,
        colSpan: Int,
        editMode: Boolean,
        tileSize: Int
    ) {
        val squareKey = InvPanelConfig.controlToken(controlId)
        val lottieSpec = when (controlId) {
            InvControlId.INTERNET -> "internet"
            InvControlId.BLUETOOTH -> "bt"
            else -> null
        }
        val surface = if (colSpan >= 2) {
            val root = view as LaunchableFrameLayout
            val body = root.findViewById<View>(R.id.pill_body)
            val icon = root.findViewById<ImageView>(R.id.pill_icon)
            val chipView = root.findViewById<View>(R.id.pill_icon_chip)
            val lottieView = root.findViewById<LottieAnimationView>(R.id.pill_lottie)
            val label = root.findViewById<TextView>(R.id.pill_label)
            val summary = root.findViewById<TextView>(R.id.pill_summary)
            val divider = root.findViewById<View>(R.id.pill_divider)
            val compactCos = config.cosTileBorder && config.compactStyle
            val chipPx = if (config.cosTileBorder) {
                (tileSize * (if (compactCos) 0.667f else 0.66f)).roundToInt()
            } else {
                (tileSize * 0.36f).roundToInt()
            }
            val padH = (tileSize * (if (compactCos) 0.16f else 0.17f)).roundToInt()
            body?.setPadding(padH, 0, padH, 0)
            (root.findViewById<View>(R.id.pill_text_stack)?.layoutParams as? ViewGroup.MarginLayoutParams)?.let { tlp ->
                tlp.marginStart = if (config.cosTileBorder) (tileSize * (if (compactCos) 0.125f else 0.14f)).roundToInt() else 0
            }
            val dmCtrl = context.resources.displayMetrics
            val shortSideCtrl = minOf(dmCtrl.widthPixels, dmCtrl.heightPixels).coerceAtLeast(1)
            label.typeface = android.graphics.Typeface.create("google-sans-medium", android.graphics.Typeface.NORMAL)
            label.setTextSize(
                TypedValue.COMPLEX_UNIT_PX,
                if (config.cosTileBorder) (shortSideCtrl * (14f / 392.7f)).coerceAtLeast(18f)
                else (tileSize * 0.205f).coerceAtLeast(18f)
            )
            summary.typeface = android.graphics.Typeface.create("google-sans", android.graphics.Typeface.NORMAL)
            summary.setTextSize(
                TypedValue.COMPLEX_UNIT_PX,
                if (config.cosTileBorder) (shortSideCtrl * (12f / 392.7f)).coerceAtLeast(15f)
                else (tileSize * 0.17f).coerceAtLeast(15f)
            )
            chipView?.layoutParams = chipView?.layoutParams?.apply {
                width = chipPx
                height = chipPx
            }
            if (chipView != null) {
                icon.layoutParams = icon.layoutParams.apply {
                    width = ViewGroup.LayoutParams.MATCH_PARENT
                    height = ViewGroup.LayoutParams.MATCH_PARENT
                }
                lottieView?.layoutParams = lottieView?.layoutParams?.apply {
                    width = ViewGroup.LayoutParams.MATCH_PARENT
                    height = ViewGroup.LayoutParams.MATCH_PARENT
                }
            }
            root.isClickable = !editMode
            root.isFocusable = !editMode
            body?.isClickable = false
            body?.isFocusable = false
            body?.isLongClickable = false
            ControlSurfaceBinding(
                pill = PillBinding(root, body, icon, chipView, lottieView, label, summary, divider),
                squareKey = squareKey,
                lottieSpec = lottieSpec
            )
        } else {
            val launchBody = view.findViewById<LaunchableFrameLayout>(R.id.circle_body)
            (launchBody.layoutParams as? FrameLayout.LayoutParams)?.let { clp ->
                clp.width = tileSize
                clp.height = tileSize
                clp.gravity = Gravity.CENTER
                launchBody.layoutParams = clp
            }
            val icon = view.findViewById<ImageView>(R.id.circle_icon)
            launchBody.isClickable = !editMode
            launchBody.isFocusable = !editMode
            launchBody.isLongClickable = !editMode
            ControlSurfaceBinding(circle = CircleBinding(launchBody, icon), squareKey = squareKey, lottieSpec = lottieSpec)
        }

        controlBindings[controlId] = surface
        val target = surface.actionView ?: return

        if (editMode) {
            surface.apply(
                active = false,
                iconRes = controlId.iconRes,
                title = controlId.title,
                subtitle = if (colSpan >= 2) "2×1" else "1×1",
                showSubtitle = false
            )
            target.setOnClickListener(null)
            target.setOnLongClickListener(null)
            return
        }

        when (controlId) {
            InvControlId.INTERNET -> {
                target.setOnClickListener {
                    val launchView = target as? LaunchableFrameLayout ?: target
                    try {
                        internetDialogFactory.create(
                            aboveStatusBar = true,
                            canConfigMobileData = true,
                            canConfigWifi = true,
                            view = launchView
                        )
                    } catch (_: Throwable) {
                        activityStarter.postStartActivityDismissingKeyguard(
                            Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY), 0
                        )
                    }
                }
                target.setOnLongClickListener {
                    activityStarter.postStartActivityDismissingKeyguard(
                        Intent(Settings.ACTION_WIFI_SETTINGS), 0
                    )
                    true
                }
            }
            InvControlId.BLUETOOTH -> {
                target.setOnClickListener { toggleBluetooth(target) }
                target.setOnLongClickListener {
                    try {
                        bluetoothDialogFactory.create(true, target)
                    } catch (_: Throwable) {
                        activityStarter.postStartActivityDismissingKeyguard(
                            Intent(Settings.ACTION_BLUETOOTH_SETTINGS), 0
                        )
                    }
                    true
                }
            }
            InvControlId.DATA_USAGE -> target.setOnClickListener {
                activityStarter.postStartActivityDismissingKeyguard(
                    Intent(Settings.ACTION_DATA_USAGE_SETTINGS), 0
                )
            }
            InvControlId.BATTERY_VIEW -> target.setOnClickListener {
                activityStarter.postStartActivityDismissingKeyguard(
                    Intent(Intent.ACTION_POWER_USAGE_SUMMARY), 0
                )
            }
            InvControlId.AUTO_BRIGHTNESS -> target.setOnClickListener { toggleAutoBrightness() }
            InvControlId.MUTE -> target.setOnClickListener { toggleMute() }
            InvControlId.RINGER -> target.setOnClickListener { cycleRingerMode() }
            InvControlId.FPS_INFO -> target.setOnClickListener { refreshFpsControl() }
            else -> {}
        }
    }

    private fun toggleBluetooth(anchorView: View) {
        val adapter = bluetoothManager?.adapter ?: BluetoothAdapter.getDefaultAdapter()
        val curEnabled = adapter?.isEnabled ?: bluetoothController.isBluetoothEnabled
        val nextEnabled = !curEnabled
        bluetoothTransientPending = nextEnabled

        val btTile = qsHost?.tiles?.firstOrNull { it.tileSpec == "bt" }
        if (btTile != null) {
            btTile.click(anchorView)
        } else {
            bluetoothController.setBluetoothEnabled(nextEnabled)
            try {
                if (nextEnabled) adapter?.enable() else adapter?.disable()
            } catch (_: SecurityException) {
            }
        }
        refreshBluetooth()
        handler.postDelayed({
            bluetoothTransientPending = null
            refreshBluetooth()
        }, 1500L)
    }

    private fun attachEditCapabilities(
        view: View,
        grid: GridLayout,
        item: InvGridPacker.PlacedItem<String>,
        cols: Int,
        cellHeight: Int,
        editMode: Boolean,
        scope: InvGridScope,
        onConfigChanged: () -> Unit
    ) {
        val isQqsScope = scope == InvGridScope.QQS
        val token = item.data
        val controlId = InvPanelConfig.parseControlId(token)
        val tileSpec = InvPanelConfig.parseTileSpec(token)
        val badge = view.findViewById<View>(R.id.badge)
        val mediaHandle = view.findViewById<View>(R.id.media_resize_handle)
        val tileHandle = view.findViewById<View>(R.id.tile_resize_handle)

        // Proportional icon & badge scaling relative to cell size
        val density = context.resources.displayMetrics.density
        val badgePx = (cellHeight * 0.31f).roundToInt().coerceIn((20 * density).roundToInt(), (24 * density).roundToInt())
        badge?.layoutParams?.let { blp ->
            if (blp.width != badgePx || blp.height != badgePx) {
                blp.width = badgePx
                blp.height = badgePx
                badge.layoutParams = blp
            }
        }
        val handleH = (cellHeight * 0.48f).roundToInt().coerceIn((28 * density).roundToInt(), (38 * density).roundToInt())
        tileHandle?.layoutParams?.let { hlp ->
            if (hlp.height != handleH) {
                hlp.height = handleH
                tileHandle.layoutParams = hlp
            }
        }
        val circleIcon = view.findViewById<ImageView>(R.id.circle_icon)
        val pillIconChip = view.findViewById<View>(R.id.pill_icon_chip)
        val pillIcon = if (pillIconChip == null) view.findViewById<ImageView>(R.id.pill_icon) else null
        val targetCtrlIconPx = (cellHeight * 0.40f).roundToInt()
        listOf(circleIcon, pillIcon).forEach { iv ->
            iv?.layoutParams?.let { ilp ->
                if (ilp.width != targetCtrlIconPx || ilp.height != targetCtrlIconPx) {
                    ilp.width = targetCtrlIconPx
                    ilp.height = targetCtrlIconPx
                    iv.layoutParams = ilp
                }
            }
        }

        val isToggleableControl = controlId != null &&
            controlId != InvControlId.MEDIA &&
            controlId != InvControlId.BRIGHTNESS_H &&
            controlId != InvControlId.VOLUME_H &&
            controlId != InvControlId.BRIGHTNESS_V &&
            controlId != InvControlId.VOLUME_V &&
            controlId != InvControlId.CUSTOM_IMAGE &&
            controlId != InvControlId.CUSTOM_NAME

        if (!editMode) {
            badge?.visibility = View.GONE
            mediaHandle?.visibility = View.GONE
            tileHandle?.visibility = View.GONE
            view.setOnDragListener(null)
            val usesRootInNormalMode = controlId == InvControlId.CUSTOM_NAME ||
                controlId == InvControlId.CUSTOM_IMAGE ||
                (item.colSpan >= 2 && (tileSpec != null || isToggleableControl))
            if (!usesRootInNormalMode) {
                view.setOnClickListener(null)
                view.isClickable = false
                view.setOnLongClickListener(null)
                view.isLongClickable = false
            }
            return
        }

        badge?.visibility = View.VISIBLE
        badge?.setOnClickListener {
            if (!config.removeScopeItem(scope, token)) {
                InvQsBanner.show(
                    view,
                    context.getString(R.string.inv_qs_err_min_one_item),
                    isError = true
                )
                return@setOnClickListener
            }
            onConfigChanged()
        }

        val dragStarter = View.OnLongClickListener { _ ->
            if (!view.isAttachedToWindow || view.width <= 0 || view.height <= 0) {
                return@OnLongClickListener false
            }
            try {
                view.startDragAndDrop(
                    ClipData.newPlainText("inv_unified", token),
                    View.DragShadowBuilder(view),
                    UnifiedDragPayload(token, scope),
                    0
                )
            } catch (_: Throwable) {
                InvQsBanner.show(
                    view,
                    context.getString(R.string.inv_qs_err_drag_failed),
                    isError = true
                )
                false
            }
        }
        view.setOnLongClickListener(dragStarter)

        // Ensure inner surface views don't intercept clicks or long clicks in edit mode
        // so long-press drag routes cleanly through `view`.
        listOf(
            R.id.pill_body,
            R.id.circle_body,
            R.id.tile_circle,
            R.id.slider_body,
            R.id.media_body,
            R.id.custom_image_body,
            R.id.custom_name_body,
            R.id.ringer_pill_body,
            R.id.ringer_slot_normal,
            R.id.ringer_slot_vibrate,
            R.id.ringer_slot_silent
        ).forEach { id ->
            view.findViewById<View>(id)?.apply {
                setOnClickListener(null)
                setOnLongClickListener(null)
                isClickable = false
                isLongClickable = false
                isFocusable = false
            }
        }

        view.setOnClickListener(null)
        view.isClickable = false

        if (controlId != null) {
            val allowedSizes = config.getAllowedControlSizes(controlId, cols)
            if (controlId == InvControlId.MEDIA || controlId == InvControlId.CUSTOM_IMAGE) {
                mediaHandle?.visibility = View.VISIBLE
                attachCardDragResize(mediaHandle, view, grid, token, controlId, cols, cellHeight, scope, onConfigChanged)
            } else if (allowedSizes.size > 1) {
                tileHandle?.visibility = View.VISIBLE
                attachControlDragResize(tileHandle, view, grid, token, controlId, item, cols, cellHeight, allowedSizes, scope, onConfigChanged)
            } else {
                tileHandle?.visibility = View.GONE
            }
        } else if (tileSpec != null && cols >= 2) {
            tileHandle?.visibility = View.VISIBLE
            attachTileDragResize(tileHandle, view, grid, token, tileSpec, item.colSpan, cols, cellHeight, scope, onConfigChanged)
        } else {
            tileHandle?.visibility = View.GONE
        }

        view.setOnDragListener { target, event ->
            when (event.action) {
                DragEvent.ACTION_DRAG_ENTERED -> {
                    InvGridAnimator.springScale(target, 0.94f, 0.94f, dampingRatio = 0.6f, stiffness = 460f)
                    target.alpha = 0.75f
                    true
                }
                DragEvent.ACTION_DRAG_EXITED, DragEvent.ACTION_DRAG_ENDED -> {
                    InvGridAnimator.springScale(target, 1f, 1f)
                    target.alpha = 1.0f
                    true
                }
                DragEvent.ACTION_DROP -> {
                    InvGridAnimator.springScale(target, 1f, 1f)
                    target.alpha = 1.0f
                    val payload = event.localState as? UnifiedDragPayload
                        ?: return@setOnDragListener false
                    if (payload.scope != scope) {
                        if (!config.canPlaceInScope(scope, payload.token)) {
                            InvQsBanner.show(
                                target,
                                config.scopeRejectionMessage(scope, payload.token),
                                isError = true
                            )
                        } else if (config.moveItemAcrossScopes(payload.scope, scope, payload.token, token)) {
                            onConfigChanged()
                        }
                    } else {
                        val list = config.getScopeItems(scope)
                        val fromIndex = list.indexOf(payload.token)
                        val toIndex = list.indexOf(token)
                        if (fromIndex != -1 && toIndex != -1 && fromIndex != toIndex) {
                            config.moveScopeItem(scope, fromIndex, toIndex)
                            onConfigChanged()
                        }
                    }
                    true
                }
                DragEvent.ACTION_DRAG_STARTED -> event.localState is UnifiedDragPayload
                else -> true
            }
        }
    }

    private fun fitsQqsAfterResize(cols: Int): Boolean {
        val rawHostSpecs = qsHost?.tiles?.map { it.tileSpec }.orEmpty()
        val hostTilesBySpec = resolveTilesBySpec(rawHostSpecs, qqsOnly = true)
        val items = config.getScopeItems(InvGridScope.QQS, rawHostSpecs).filter { t ->
            InvPanelConfig.parseControlId(t) != null || hostTilesBySpec.containsKey(InvPanelConfig.parseTileSpec(t))
        }
        return config.fitsInQqsRows(items, cols, config.qqsControlCount)
    }

    private fun showQqsRowLimitToast(anchor: View) {
        InvQsBanner.show(
            anchor,
            context.getString(R.string.inv_qs_err_qqs_max_rows, config.qqsControlCount),
            isError = true
        )
    }

    private fun attachTileDragResize(
        handle: View?,
        tileView: View,
        grid: GridLayout,
        token: String,
        tileSpec: String,
        currentColSpan: Int,
        maxCols: Int,
        cellHeight: Int,
        scope: InvGridScope,
        onConfigChanged: () -> Unit
    ) {
        val qqsMode = scope == InvGridScope.QQS
        if (handle == null) return
        val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        var downX = 0f
        var dragging = false
        var hitLimit = false
        var pendingSpan = currentColSpan
        var stepW = cellHeight.toFloat()

        handle.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    downX = event.rawX
                    dragging = false
                    hitLimit = false
                    pendingSpan = currentColSpan
                    stepW = (tileView.width.takeIf { it > 0 }?.toFloat()
                        ?.div(currentColSpan.coerceAtLeast(1)) ?: cellHeight.toFloat()).coerceAtLeast(48f)
                    tileView.pivotX = 0f
                    tileView.pivotY = tileView.height / 2f
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    if (!dragging && abs(dx) > touchSlop) {
                        dragging = true
                    }
                    if (dragging) {
                        val threshold = (stepW * 0.35f).coerceAtLeast(touchSlop * 2f)
                        val candidate = if (currentColSpan == 1) {
                            when {
                                dx >= threshold && maxCols >= 2 -> 2
                                dx < (threshold * 0.45f) -> 1
                                else -> pendingSpan
                            }
                        } else {
                            when {
                                dx <= -threshold -> 1
                                dx > -(threshold * 0.45f) -> 2
                                else -> pendingSpan
                            }
                        }
                        if (candidate != pendingSpan) {
                            val prevSpan = pendingSpan
                            config.setTileColSpan(tileSpec, candidate, qqs = qqsMode)
                            if (qqsMode && !fitsQqsAfterResize(maxCols)) {
                                config.setTileColSpan(tileSpec, prevSpan, qqs = qqsMode)
                                hitLimit = true
                            } else {
                                hitLimit = false
                                pendingSpan = candidate
                                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                reflowLiveItemsInPlace(grid, maxCols, cellHeight, scope)
                            }
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                    InvGridAnimator.springScale(tileView, 1f, 1f)
                    val nextSpan = if (!dragging) {
                        val toggled = config.toggleTileColSpan(tileSpec, maxCols, qqs = qqsMode)
                        if (qqsMode && !fitsQqsAfterResize(maxCols)) {
                            config.setTileColSpan(tileSpec, currentColSpan, qqs = qqsMode)
                            showQqsRowLimitToast(tileView)
                            currentColSpan
                        } else {
                            toggled
                        }
                    } else {
                        if (hitLimit) showQqsRowLimitToast(tileView)
                        pendingSpan
                    }
                    if (nextSpan != currentColSpan) {
                        lastResizedToken = token
                        onConfigChanged()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                    InvGridAnimator.springScale(tileView, 1f, 1f)
                    true
                }
                else -> false
            }
        }
    }

    private fun attachControlDragResize(
        handle: View?,
        controlView: View,
        grid: GridLayout,
        token: String,
        controlId: InvControlId,
        item: InvGridPacker.PlacedItem<String>,
        cols: Int,
        cellHeight: Int,
        allowedSizes: List<GridSize>,
        scope: InvGridScope,
        onConfigChanged: () -> Unit
    ) {
        val qqsMode = scope == InvGridScope.QQS
        if (handle == null) return
        val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        val minCols = allowedSizes.minOf { it.cols }
        val maxColsAllowed = allowedSizes.maxOf { it.cols }.coerceAtMost(cols)

        var downX = 0f
        var dragging = false
        var baseUnitW = cellHeight.toFloat()
        var startSize = GridSize(item.rowSpan, item.colSpan)
        var currentSize = startSize

        handle.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    downX = event.rawX
                    dragging = false
                    startSize = config.getControlSize(controlId, cols, qqs = qqsMode)
                    currentSize = startSize
                    baseUnitW = (controlView.width.takeIf { it > 0 }?.toFloat()
                        ?.div(startSize.cols.coerceAtLeast(1)) ?: cellHeight.toFloat()).coerceAtLeast(48f)
                    controlView.pivotX = 0f
                    controlView.pivotY = controlView.height / 2f
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    if (!dragging && abs(dx) > touchSlop) {
                        dragging = true
                    }
                    if (dragging) {
                        val targetCols = (startSize.cols + (dx / (baseUnitW * 0.45f)).roundToInt())
                            .coerceIn(minCols, maxColsAllowed)
                        val candidate = allowedSizes.minByOrNull { abs(it.cols - targetCols) } ?: startSize
                        if (candidate != currentSize) {
                            val prevSize = currentSize
                            config.setControlSize(controlId, candidate, qqs = qqsMode)
                            if (qqsMode && !fitsQqsAfterResize(cols)) {
                                config.setControlSize(controlId, prevSize, qqs = qqsMode)
                            } else {
                                currentSize = candidate
                                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                reflowLiveItemsInPlace(grid, cols, cellHeight, scope)
                            }
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                    InvGridAnimator.springScale(controlView, 1f, 1f)
                    val finalSize = if (!dragging) {
                        val cycled = config.cycleControlSize(controlId, cols, qqs = qqsMode)
                        if (qqsMode && !fitsQqsAfterResize(cols)) {
                            config.setControlSize(controlId, startSize, qqs = qqsMode)
                            showQqsRowLimitToast(controlView)
                            startSize
                        } else {
                            cycled
                        }
                    } else {
                        currentSize
                    }
                    if (finalSize != startSize) {
                        lastResizedToken = token
                        InvQsBanner.show(
                            controlView,
                            "${controlId.title}: ${finalSize.cols}×${finalSize.rows}",
                            isError = false
                        )
                        onConfigChanged()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                    InvGridAnimator.springScale(controlView, 1f, 1f)
                    true
                }
                else -> false
            }
        }
    }

    private fun attachCardDragResize(
        handle: View?,
        cardView: View,
        grid: GridLayout,
        token: String,
        controlId: InvControlId,
        cols: Int,
        cellHeight: Int,
        scope: InvGridScope,
        onConfigChanged: () -> Unit
    ) {
        val qqsMode = scope == InvGridScope.QQS
        if (handle == null) return
        val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        val maxCardCols = cols.coerceIn(2, 4)

        var downX = 0f
        var downY = 0f
        var dragging = false
        var baseStepW = cellHeight.toFloat()
        val baseStepH = cellHeight.toFloat().coerceAtLeast(48f)
        var startSize = config.getControlSize(controlId, maxCardCols, qqs = qqsMode)
        var currentSize = startSize

        handle.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    downX = event.rawX
                    downY = event.rawY
                    dragging = false
                    startSize = config.getControlSize(controlId, maxCardCols, qqs = qqsMode)
                    currentSize = startSize
                    baseStepW = (cardView.width.takeIf { it > 0 }?.toFloat()
                        ?.div(startSize.cols.coerceAtLeast(1)) ?: cellHeight.toFloat()).coerceAtLeast(48f)
                    cardView.pivotX = 0f
                    cardView.pivotY = 0f
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        dragging = true
                    }
                    if (dragging) {
                        val targetRows = (startSize.rows + (dy / (baseStepH * 0.6f)).roundToInt())
                            .coerceIn(1, 2)
                        val targetCols = (startSize.cols.coerceAtMost(maxCardCols) +
                            (dx / (baseStepW * 0.5f)).roundToInt()).coerceIn(2, maxCardCols)
                        val candidate = GridSize(targetRows, targetCols)
                        if (candidate != currentSize) {
                            val prevSize = currentSize
                            config.setControlSize(controlId, candidate, qqs = qqsMode)
                            if (qqsMode && !fitsQqsAfterResize(cols)) {
                                config.setControlSize(controlId, prevSize, qqs = qqsMode)
                            } else {
                                currentSize = candidate
                                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                reflowLiveItemsInPlace(grid, cols, cellHeight, scope)
                            }
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                    InvGridAnimator.springScale(cardView, 1f, 1f)
                    val appliedSize = if (!dragging) {
                        val cycled = config.cycleControlSize(controlId, maxCardCols, qqs = qqsMode)
                        if (qqsMode && !fitsQqsAfterResize(cols)) {
                            config.setControlSize(controlId, startSize, qqs = qqsMode)
                            showQqsRowLimitToast(cardView)
                            startSize
                        } else {
                            cycled
                        }
                    } else {
                        currentSize
                    }
                    if (appliedSize != startSize) {
                        lastResizedToken = token
                        InvQsBanner.show(
                            cardView,
                            "${controlId.title}: ${appliedSize.label}",
                            isError = false
                        )
                        onConfigChanged()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                    InvGridAnimator.springScale(cardView, 1f, 1f)
                    true
                }
                else -> false
            }
        }
    }

    private fun openCustomControlsSettings() {
        val intent = Intent().setClassName(
            "com.android.settings",
            "com.android.settings.Settings\$SharpenerQuickSettingsActivity"
        )
        activityStarter.postStartActivityDismissingKeyguard(intent, 0)
    }

    private fun refreshInternet() {
        val binding = controlBindings[InvControlId.INTERNET] ?: return
        val activeNetwork = connectivityManager?.activeNetwork
        val caps = activeNetwork?.let { connectivityManager.getNetworkCapabilities(it) }
        val isWifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        val isCell = caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
        val wifiEnabled = wifiManager?.isWifiEnabled == true
        val dataEnabled = try {
            telephonyManager?.isDataEnabled == true
        } catch (_: Throwable) {
            false
        }
        val connected = isWifi || isCell

        val title = when {
            isWifi -> {
                val clean = wifiManager?.connectionInfo?.ssid?.removeSurrounding("\"")
                if (!clean.isNullOrBlank() && clean != "<unknown ssid>") clean else "Wi-Fi"
            }
            isCell -> telephonyManager?.networkOperatorName?.takeIf { it.isNotBlank() } ?: "Mobile Data"
            else -> "Internet"
        }

        val baseSubtitle = when {
            isWifi -> "Connected"
            isCell -> "Mobile data"
            wifiEnabled || dataEnabled -> "Not connected"
            else -> ""
        }
        val subtitle = if (config.showDataUsage && connected &&
            cachedDataUsageSubtitle != "Unavailable"
        ) {
            cachedDataUsageSubtitle
        } else {
            baseSubtitle
        }

        val iconRes = when {
            isWifi -> R.drawable.inv_ic_wifi
            isCell -> R.drawable.inv_ic_mobile_signal
            else -> R.drawable.inv_ic_internet
        }
        val specOverride = if (isCell && !isWifi) "cell" else "internet"
        binding.apply(connected, iconRes, title, subtitle, lottieSpecOverride = specOverride)
        if (config.showDataUsage && connected && controlBindings[InvControlId.DATA_USAGE] == null) {
            queryNetworkUsageAsync()
        }
    }

    private fun refreshBluetooth() {
        val binding = controlBindings[InvControlId.BLUETOOTH] ?: return
        val adapter = bluetoothManager?.adapter ?: BluetoothAdapter.getDefaultAdapter()
        val realEnabled = adapter?.isEnabled ?: bluetoothController.isBluetoothEnabled
        val pending = bluetoothTransientPending
        val enabled = pending ?: realEnabled
        val connected = bluetoothController.isBluetoothConnected
        val deviceName = bluetoothController.connectedDeviceName
        val title = if (connected && !deviceName.isNullOrBlank()) deviceName else "Bluetooth"
        val subtitle = when {
            pending != null -> if (pending) "Turning on..." else "Turning off..."
            connected -> "Connected"
            else -> ""
        }
        binding.apply(enabled, R.drawable.inv_ic_bluetooth, title, subtitle)
    }

    private fun refreshDataUsage() {
        val binding = controlBindings[InvControlId.DATA_USAGE] ?: return
        binding.apply(cachedDataUsageActive, R.drawable.inv_ic_data_usage, "Data usage", cachedDataUsageSubtitle)
        queryNetworkUsageAsync()
    }

    private fun queryNetworkUsageAsync() {
        val now = System.currentTimeMillis()
        if (now - lastDataUsageQueryMs < 5000L) return
        lastDataUsageQueryMs = now

        bgExecutor.execute {
            val activeNetwork = connectivityManager?.activeNetwork
            val caps = activeNetwork?.let { connectivityManager.getNetworkCapabilities(it) }
            val isWifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            val info = try {
                if (isWifi) dataUsageController.wifiDataUsageInfo else dataUsageController.dailyDataUsageInfo
            } catch (_: Throwable) {
                null
            }
            val active = info != null
            val subtitle = if (info != null) {
                val prefix = if (isWifi) "Wi-Fi" else "Mobile"
                "$prefix · ${Formatter.formatShortFileSize(context, info.usageLevel)}"
            } else {
                "Unavailable"
            }
            cachedDataUsageActive = active
            cachedDataUsageSubtitle = subtitle
            handler.post {
                controlBindings[InvControlId.DATA_USAGE]?.apply(
                    active,
                    R.drawable.inv_ic_data_usage,
                    "Data usage",
                    subtitle
                )
                if (config.showDataUsage) {
                    refreshInternet()
                }
            }
        }
    }

    private fun refreshBatteryControl(intent: Intent) {
        val binding = controlBindings[InvControlId.BATTERY_VIEW] ?: return
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val pct = if (level >= 0) (level * 100f / scale).roundToInt() else -1
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        val iconRes = if (charging) R.drawable.inv_ic_battery_charging else R.drawable.inv_ic_battery_view
        val subtitle = when {
            pct >= 0 && charging -> "$pct% · Charging"
            pct >= 0 -> "$pct%"
            else -> "Battery"
        }
        binding.apply(charging, iconRes, "Battery", subtitle)
    }

    private fun refreshCustomBlocks() {
        val resolver = context.contentResolver
        customNameTitle?.let {
            val user = Settings.System.getStringForUser(
                resolver, "invos_qs_custom_username", UserHandle.USER_CURRENT
            )?.takeIf { s -> s.isNotBlank() } ?: "ArrowOS"
            it.text = user
        }
        customNameSubtitle?.let {
            val sub = Settings.System.getStringForUser(
                resolver, "invos_qs_custom_subtitle", UserHandle.USER_CURRENT
            )?.takeIf { s -> s.isNotBlank() }
            if (sub != null) {
                it.text = sub
                it.visibility = View.VISIBLE
            } else {
                it.visibility = View.GONE
            }
        }
        customImageView?.loadFromSettings()
    }

    private fun refreshExtraControls() {
        controlBindings[InvControlId.AUTO_BRIGHTNESS]?.let { binding ->
            val auto = Settings.System.getIntForUser(
                context.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL,
                UserHandle.USER_CURRENT
            ) == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
            binding.apply(
                auto,
                R.drawable.inv_ic_auto_brightness,
                InvControlId.AUTO_BRIGHTNESS.title,
                if (auto) "On" else "Off"
            )
        }
        ringerPillBinding?.update(animate = true)
        controlBindings[InvControlId.RINGER]?.let { binding ->
            val mode = audioManager.ringerMode
            val (iconRes, sub) = when (mode) {
                AudioManager.RINGER_MODE_VIBRATE -> R.drawable.inv_ic_vibrate to "Vibrate"
                AudioManager.RINGER_MODE_SILENT -> R.drawable.inv_ic_notifications to "Silent"
                else -> R.drawable.inv_ic_notifications to "Normal"
            }
            binding.apply(
                mode != AudioManager.RINGER_MODE_NORMAL,
                iconRes,
                InvControlId.RINGER.title,
                sub
            )
        }
        controlBindings[InvControlId.MUTE]?.let { binding ->
            val muted = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) == 0
            binding.apply(
                muted,
                R.drawable.inv_ic_volume_off,
                InvControlId.MUTE.title,
                if (muted) "Muted" else "Active"
            )
        }
    }

    private fun refreshFpsControl() {
        val binding = controlBindings[InvControlId.FPS_INFO] ?: return
        val measured = readMeasuredFps()
        binding.apply(
            measured != null,
            R.drawable.inv_ic_fps,
            InvControlId.FPS_INFO.title,
            measured ?: "Unavailable"
        )
    }

    private fun readMeasuredFps(): String? {
        val paths = listOf(
            "/sys/class/drm/sde-crtc-0/measured_fps",
            "/sys/class/graphics/fb0/measured_fps"
        )
        for (p in paths) {
            try {
                val f = File(p)
                if (f.canRead()) {
                    val text = f.readText().trim()
                    if (text.isNotEmpty()) return text
                }
            } catch (_: Throwable) {
            }
        }
        return null
    }

    private fun toggleAutoBrightness() {
        val cur = Settings.System.getIntForUser(
            context.contentResolver,
            Settings.System.SCREEN_BRIGHTNESS_MODE,
            Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL,
            UserHandle.USER_CURRENT
        )
        val next = if (cur == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC) {
            Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
        } else {
            Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
        }
        Settings.System.putIntForUser(
            context.contentResolver,
            Settings.System.SCREEN_BRIGHTNESS_MODE,
            next,
            UserHandle.USER_CURRENT
        )
        refreshExtraControls()
        sliders.refreshAll()
    }

    private fun bindRingerPill(view: View, square: Boolean, editMode: Boolean) {
        val root = view as LaunchableFrameLayout
        val body = root.findViewById<FrameLayout>(R.id.ringer_pill_body)
        val bubble = root.findViewById<View>(R.id.ringer_indicator_bubble)
        val slotNormal = root.findViewById<View>(R.id.ringer_slot_normal)
        val slotVibrate = root.findViewById<View>(R.id.ringer_slot_vibrate)
        val slotSilent = root.findViewById<View>(R.id.ringer_slot_silent)
        val iconNormal = root.findViewById<LottieAnimationView>(R.id.ringer_icon_normal)
        val iconVibrate = root.findViewById<LottieAnimationView>(R.id.ringer_icon_vibrate)
        val iconSilent = root.findViewById<LottieAnimationView>(R.id.ringer_icon_silent)

        val binding = RingerPillBinding(
            root = root,
            body = body,
            bubble = bubble,
            slots = listOf(slotNormal, slotVibrate, slotSilent),
            icons = listOf(iconNormal, iconVibrate, iconSilent),
            editMode = editMode
        )
        ringerPillBinding = binding
        binding.applySurfaceStyle(square)
        binding.update(animate = false)

        if (body.getTag(R.id.inv_ringer_state) == null) {
            val lcl = View.OnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                (v.getTag(R.id.inv_ringer_state) as? RingerPillBinding)?.update(animate = false)
            }
            body.addOnLayoutChangeListener(lcl)
        }
        body.setTag(R.id.inv_ringer_state, binding)

        val modes = listOf(
            AudioManager.RINGER_MODE_NORMAL,
            AudioManager.RINGER_MODE_VIBRATE,
            AudioManager.RINGER_MODE_SILENT
        )
        binding.slots.forEachIndexed { idx, slot ->
            slot.isClickable = !editMode
            slot.isFocusable = !editMode
            if (editMode) {
                slot.setOnClickListener(null)
            } else {
                val targetMode = modes[idx]
                slot.setOnClickListener { v ->
                    v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    try {
                        audioManager.ringerModeInternal = targetMode
                    } catch (_: Throwable) {
                    }
                    binding.update(animate = true)
                }
            }
        }
    }

    private fun cycleRingerMode() {
        try {
            val next = when (audioManager.ringerMode) {
                AudioManager.RINGER_MODE_NORMAL -> AudioManager.RINGER_MODE_VIBRATE
                AudioManager.RINGER_MODE_VIBRATE -> AudioManager.RINGER_MODE_SILENT
                else -> AudioManager.RINGER_MODE_NORMAL
            }
            audioManager.ringerModeInternal = next
            refreshExtraControls()
        } catch (_: Throwable) {
        }
    }

    private fun toggleMute() {
        try {
            val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val cur = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
            val target = if (cur == 0) (max / 3).coerceAtLeast(1) else 0
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
            refreshExtraControls()
            sliders.refreshAll()
        } catch (_: Throwable) {
        }
    }

    private fun circleCornerRadiusPx(active: Boolean, square: Boolean): Float = when {
        square -> InvStyleHelper.dp(context, 8f)
        active -> -1f
        else -> InvStyleHelper.dp(context, 18f)
    }

    private fun Int.dp(): Int = (this * context.resources.displayMetrics.density).roundToInt()
}
