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
import android.content.SharedPreferences
import android.content.res.Configuration
import android.os.UserHandle
import android.provider.Settings
import com.android.systemui.R
import kotlin.math.floor

enum class InvControlId(
    val title: String,
    val iconRes: Int,
    val defaultWidthSpan: Int,
    val defaultHeightSpan: Int
) {
    INTERNET("Internet", R.drawable.inv_ic_internet, 2, 1),
    BLUETOOTH("Bluetooth", R.drawable.inv_ic_bluetooth, 2, 1),
    MEDIA("Media player", R.drawable.inv_ic_music, 2, 2),
    BRIGHTNESS_V("Vertical brightness", R.drawable.inv_ic_brightness, 1, 2),
    VOLUME_V("Vertical volume", R.drawable.inv_ic_volume, 1, 2),
    BRIGHTNESS_H("Horizontal brightness", R.drawable.inv_ic_brightness, 4, 1),
    VOLUME_H("Horizontal volume", R.drawable.inv_ic_volume, 4, 1),
    AUTO_BRIGHTNESS("Auto brightness", R.drawable.inv_ic_auto_brightness, 1, 1),
    MUTE("Mute volume", R.drawable.inv_ic_volume_off, 1, 1),
    RINGER("Ringer mode", R.drawable.ic_volume_ringer, 2, 1),
    DATA_USAGE("Data usage", R.drawable.inv_ic_data_usage, 2, 1),
    BATTERY_VIEW("Battery", R.drawable.inv_ic_battery_view, 2, 1),
    FPS_INFO("FPS info", R.drawable.inv_ic_fps, 1, 1),
    CUSTOM_NAME("Custom Name", R.drawable.inv_ic_arrow_logo, 2, 1),
    CUSTOM_IMAGE("Custom image", R.drawable.inv_ic_image, 4, 2);

    companion object {
        fun fromName(name: String): InvControlId? = values().firstOrNull { it.name == name }
    }
}

data class GridSize(val rows: Int, val cols: Int) {
    val label: String get() = "${rows}×${cols}"
}

enum class InvSliderStyle(val prefValue: Int) {
    DEFAULT(0),
    COLOROS_PILL_FLAT(1),
    COLOROS_ROUNDED_FLAT(2);

    companion object {
        fun fromPref(value: Int): InvSliderStyle =
            values().firstOrNull { it.prefValue == value } ?: DEFAULT
    }
}

enum class InvMediaStyle(val prefValue: Int) {
    DEFAULT(0),
    COLOROS(1);

    companion object {
        fun fromPref(value: Int): InvMediaStyle =
            values().firstOrNull { it.prefValue == value } ?: DEFAULT
    }
}

enum class InvTileShape(val prefValue: Int) {
    PILL(0),
    ROUNDED_SQUARE(1),
    DYNAMIC(2),
    DYNAMIC_INVERTED(3);

    companion object {
        fun fromPref(value: Int): InvTileShape =
            values().firstOrNull { it.prefValue == value } ?: PILL
    }
}

enum class InvGridScope {
    QS_PINNED,
    QS_TILES,
    QQS
}

/**
 * Persists Extended QS customization (per-tile 1x1 / 2x1 sizes, control ordering,
 * resizable card spans, and label toggle) while computing grid dimensions automatically
 * from screen width, density, and orientation.
 */
class InvPanelConfig(private val context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var showLabels: Boolean
        get() = prefs.getBoolean(KEY_SHOW_LABELS, true)
        set(value) { prefs.edit().putBoolean(KEY_SHOW_LABELS, value).apply() }

    /** Fixed number of Quick QS rows shown on notification shade pulldown (always 4). */
    var qqsControlCount: Int
        get() = 4
        set(_) {
            if (prefs.getInt(KEY_QQS_CONTROL_COUNT, 4) != 4) {
                prefs.edit().putInt(KEY_QQS_CONTROL_COUNT, 4).apply()
            }
        }

    var cosTileBorder: Boolean
        get() = prefs.getBoolean(KEY_COS_TILE_BORDER, true)
        set(value) {
            prefs.edit().putBoolean(KEY_COS_TILE_BORDER, value).apply()
            InvStyleHelper.updateCosBorderCache(value)
        }

    var tileSpotlight: Boolean
        get() = prefs.getBoolean(KEY_TILE_SPOTLIGHT, false)
        set(value) {
            prefs.edit().putBoolean(KEY_TILE_SPOTLIGHT, value).apply()
            InvStyleHelper.updateTileSpotlightCache(value)
        }

    var translucentTiles: Boolean
        get() = if (prefs.contains(KEY_TRANSLUCENT_TILES)) {
            prefs.getBoolean(KEY_TRANSLUCENT_TILES, false)
        } else {
            qsGlassBlur
        }
        set(value) {
            prefs.edit().putBoolean(KEY_TRANSLUCENT_TILES, value).apply()
            InvStyleHelper.updateTranslucentTilesCache(value)
        }

    var sliderStyle: InvSliderStyle
        get() = InvSliderStyle.fromPref(prefs.getInt(KEY_SLIDER_STYLE, InvSliderStyle.COLOROS_PILL_FLAT.prefValue))
        set(value) { prefs.edit().putInt(KEY_SLIDER_STYLE, value.prefValue).apply() }

    var mediaStyle: InvMediaStyle
        get() = InvMediaStyle.fromPref(prefs.getInt(KEY_MEDIA_STYLE, InvMediaStyle.COLOROS.prefValue))
        set(value) { prefs.edit().putInt(KEY_MEDIA_STYLE, value.prefValue).apply() }

    var qsGlassBlur: Boolean
        get() = Settings.System.getIntForUser(
            context.contentResolver,
            InvStyleHelper.SYS_QS_GLASS_BLUR,
            0,
            UserHandle.USER_CURRENT
        ) != 0
        set(value) {
            Settings.System.putIntForUser(
                context.contentResolver,
                InvStyleHelper.SYS_QS_GLASS_BLUR,
                if (value) 1 else 0,
                UserHandle.USER_CURRENT
            )
            if (value) {
                try {
                    Settings.Global.putInt(
                        context.contentResolver,
                        Settings.Global.DISABLE_WINDOW_BLURS,
                        0
                    )
                } catch (_: Throwable) {
                }
            }
            InvStyleHelper.updateBlurCache(value, qsBlurRadiusDp, qsScrimAlphaPct)
        }

    var qsBlurRadiusDp: Int
        get() = Settings.System.getIntForUser(
            context.contentResolver,
            InvStyleHelper.SYS_QS_BLUR_RADIUS,
            36,
            UserHandle.USER_CURRENT
        ).coerceIn(12, 56)
        set(value) {
            val clamped = value.coerceIn(12, 56)
            Settings.System.putIntForUser(
                context.contentResolver,
                InvStyleHelper.SYS_QS_BLUR_RADIUS,
                clamped,
                UserHandle.USER_CURRENT
            )
            InvStyleHelper.updateBlurCache(qsGlassBlur, clamped, qsScrimAlphaPct)
        }

    var qsScrimAlphaPct: Int
        get() = Settings.System.getIntForUser(
            context.contentResolver,
            InvStyleHelper.SYS_QS_BLUR_SCRIM_ALPHA,
            30,
            UserHandle.USER_CURRENT
        ).coerceIn(0, 85)
        set(value) {
            val clamped = value.coerceIn(0, 85)
            Settings.System.putIntForUser(
                context.contentResolver,
                InvStyleHelper.SYS_QS_BLUR_SCRIM_ALPHA,
                clamped,
                UserHandle.USER_CURRENT
            )
            InvStyleHelper.updateBlurCache(qsGlassBlur, qsBlurRadiusDp, clamped)
        }

    var miuiQsAnimation: Boolean
        get() = Settings.System.getIntForUser(
            context.contentResolver,
            InvStyleHelper.SYS_QS_MIUI_ANIMATION,
            1,
            UserHandle.USER_CURRENT
        ) != 0
        set(value) {
            Settings.System.putIntForUser(
                context.contentResolver,
                InvStyleHelper.SYS_QS_MIUI_ANIMATION,
                if (value) 1 else 0,
                UserHandle.USER_CURRENT
            )
        }

    var tileShape: InvTileShape
        get() = InvTileShape.fromPref(prefs.getInt(KEY_TILE_SHAPE, InvTileShape.PILL.prefValue))
        set(value) { prefs.edit().putInt(KEY_TILE_SHAPE, value.prefValue).apply() }

    var iconOnlyActiveColor: Boolean
        get() = prefs.getBoolean(KEY_ICON_ONLY_ACTIVE, false)
        set(value) { prefs.edit().putBoolean(KEY_ICON_ONLY_ACTIVE, value).apply() }

    var tileStrokeStyle: Boolean
        get() = prefs.getBoolean(KEY_TILE_STROKE, false)
        set(value) { prefs.edit().putBoolean(KEY_TILE_STROKE, value).apply() }

    var sliderStrokeStyle: Boolean
        get() = prefs.getBoolean(KEY_SLIDER_STROKE, false)
        set(value) { prefs.edit().putBoolean(KEY_SLIDER_STROKE, value).apply() }

    var dualTargetStyle: Boolean
        get() = prefs.getBoolean(KEY_DUAL_TARGET_STYLE, false)
        set(value) { prefs.edit().putBoolean(KEY_DUAL_TARGET_STYLE, value).apply() }

    var showSliderPercentage: Boolean
        get() = prefs.getBoolean(KEY_SHOW_SLIDER_PCT, false)
        set(value) { prefs.edit().putBoolean(KEY_SHOW_SLIDER_PCT, value).apply() }

    var compactStyle: Boolean
        get() = prefs.getBoolean(KEY_COMPACT_STYLE, false)
        set(value) {
            prefs.edit().putBoolean(KEY_COMPACT_STYLE, value).apply()
            InvStyleHelper.updateCompactStyleCache(value)
        }

    var showDataUsage: Boolean
        get() = prefs.getBoolean(KEY_SHOW_DATA_USAGE, false)
        set(value) { prefs.edit().putBoolean(KEY_SHOW_DATA_USAGE, value).apply() }

    var mediaStatusGlow: Boolean
        get() = prefs.getBoolean(KEY_MEDIA_STATUS_GLOW, true)
        set(value) { prefs.edit().putBoolean(KEY_MEDIA_STATUS_GLOW, value).apply() }

    var gradientEnabled: Boolean
        get() = prefs.getBoolean(KEY_GRADIENT_ENABLED, false)
        set(value) { prefs.edit().putBoolean(KEY_GRADIENT_ENABLED, value).apply() }

    var gradientSliderOnly: Boolean
        get() = prefs.getBoolean(KEY_GRADIENT_SLIDER_ONLY, false)
        set(value) { prefs.edit().putBoolean(KEY_GRADIENT_SLIDER_ONLY, value).apply() }

    var gradientAutoStyle: Int
        get() = prefs.getInt(KEY_GRADIENT_AUTO_STYLE, 0).coerceIn(0, 1)
        set(value) { prefs.edit().putInt(KEY_GRADIENT_AUTO_STYLE, value.coerceIn(0, 1)).apply() }

    var gradientRotation: Int
        get() = prefs.getInt(KEY_GRADIENT_ROTATION, 0).coerceIn(0, 360)
        set(value) { prefs.edit().putInt(KEY_GRADIENT_ROTATION, value.coerceIn(0, 360)).apply() }

    var tileGapDp: Int
        get() = prefs.getInt(KEY_TILE_GAP_DP, 16).coerceIn(8, 24)
        set(value) { prefs.edit().putInt(KEY_TILE_GAP_DP, value.coerceIn(8, 24)).apply() }

    var sidePaddingDp: Int
        get() = prefs.getInt(KEY_SIDE_PADDING_DP, 8).coerceIn(6, 24)
        set(value) { prefs.edit().putInt(KEY_SIDE_PADDING_DP, value.coerceIn(6, 24)).apply() }

    fun visualStyleSignature(): String =
        "$cosTileBorder:$tileSpotlight:$translucentTiles:${sliderStyle.prefValue}:${mediaStyle.prefValue}:" +
            "$qsGlassBlur:${tileShape.prefValue}:$iconOnlyActiveColor:" +
            "$tileStrokeStyle:$sliderStrokeStyle:$dualTargetStyle:" +
            "$showSliderPercentage:$compactStyle:$showDataUsage:$mediaStatusGlow:" +
            "$gradientEnabled:$gradientSliderOnly:$gradientAutoStyle:$gradientRotation:" +
            InvStyleHelper.dynamicPaletteSignature(context)

    var mediaSizeIndex: Int
        get() = prefs.getInt(KEY_MEDIA_SIZE, 1).coerceIn(0, MEDIA_SIZES.lastIndex)
        set(value) { prefs.edit().putInt(KEY_MEDIA_SIZE, value.coerceIn(0, MEDIA_SIZES.lastIndex)).apply() }

    var customImageSizeIndex: Int
        get() = prefs.getInt(KEY_CUSTOM_IMAGE_SIZE, 5).coerceIn(0, MEDIA_SIZES.lastIndex)
        set(value) { prefs.edit().putInt(KEY_CUSTOM_IMAGE_SIZE, value.coerceIn(0, MEDIA_SIZES.lastIndex)).apply() }

    /**
     * Computes grid columns from physical panel width in pixels so manual DPI overrides
     * never distort tile counts or proportions across phones, foldables, and tablets.
     */
    fun computeAutoColumns(availableWidthPx: Int = 0): Int {
        val dm = context.resources.displayMetrics
        val shortSidePx = minOf(dm.widthPixels, dm.heightPixels).coerceAtLeast(1)
        val longSidePx = maxOf(dm.widthPixels, dm.heightPixels).coerceAtLeast(1)
        val isLandscape = context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        if (compactStyle && !isLandscape) {
            return 4
        }
        val effectiveWidthPx = if (availableWidthPx > 0) {
            availableWidthPx
        } else {
            val fullW = dm.widthPixels - computeSidePaddingPx() * 2
            if (isLandscape) fullW else fullW
        }
        if (isLandscape && (longSidePx.toFloat() / shortSidePx.toFloat()) >= 1.55f && effectiveWidthPx >= shortSidePx) {
            return 8
        }
        val targetCellPx = (shortSidePx / 4f).coerceIn(140f, 340f)
        return kotlin.math.round(effectiveWidthPx / targetCellPx).toInt().coerceIn(4, 8)
    }

    /** Computes grid gap in physical px from screen width so manual DPI never bloats/shrinks gaps. */
    fun computeGridGapPx(hostWidthPx: Int = 0, cols: Int = 4): Int {
        val dm = context.resources.displayMetrics
        val shortSidePx = minOf(dm.widthPixels, dm.heightPixels).coerceAtLeast(1)
        val isLandscape = context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        if (compactStyle && !isLandscape) {
            val evoxGap = (shortSidePx * (17f / 392.7f)).toInt()
            val maxReasonable = if (hostWidthPx > 0 && cols > 1) hostWidthPx / (cols * 3) else evoxGap
            return evoxGap.coerceIn((shortSidePx * 0.020f).toInt().coerceAtLeast(10), maxReasonable.coerceAtLeast(10))
        }
        val divisor = if (isLandscape) 450f else 390f
        val raw = (shortSidePx * (tileGapDp / divisor)).toInt()
        val maxReasonable = if (hostWidthPx > 0 && cols > 1) hostWidthPx / (cols * 3) else raw
        return raw.coerceIn((shortSidePx * 0.018f).toInt().coerceAtLeast(8), maxReasonable.coerceAtLeast(8))
    }

    /** Computes horizontal panel margin in physical px, invariant across manual DPI changes. */
    fun computeSidePaddingPx(): Int {
        val dm = context.resources.displayMetrics
        val shortSidePx = minOf(dm.widthPixels, dm.heightPixels).coerceAtLeast(1)
        val portraitPad = (shortSidePx * (sidePaddingDp / 400f)).toInt().coerceIn(12, 120)
        val isLandscape = context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        return if (isLandscape) {
            (dm.widthPixels * 0.022f).toInt().coerceAtLeast(portraitPad).coerceIn(16, 120)
        } else if (compactStyle) {
            // Match Evolution-X ColorOSQuickSettings horizontal margin (~39dp on ~393dp phone).
            (shortSidePx * (39f / 392.7f)).toInt().coerceIn(24, 160)
        } else {
            portraitPad
        }
    }

    fun getMediaSize(): GridSize = MEDIA_SIZES[mediaSizeIndex]

    fun getCustomImageSize(): GridSize = MEDIA_SIZES[customImageSizeIndex]

    fun setMediaSize(size: GridSize) {
        val idx = MEDIA_SIZES.indexOf(size)
        if (idx != -1) mediaSizeIndex = idx
    }

    fun setCustomImageSize(size: GridSize) {
        val idx = MEDIA_SIZES.indexOf(size)
        if (idx != -1) customImageSizeIndex = idx
    }

    fun cycleMediaSize(): GridSize {
        mediaSizeIndex = (mediaSizeIndex + 1) % MEDIA_SIZES.size
        return getMediaSize()
    }

    fun cycleCustomImageSize(): GridSize {
        customImageSizeIndex = (customImageSizeIndex + 1) % MEDIA_SIZES.size
        return getCustomImageSize()
    }

    /** Returns allowed (rows, cols) sizes for any control block inside [maxCols] grid columns. */
    fun getAllowedControlSizes(id: InvControlId, maxCols: Int = 4): List<GridSize> {
        val safeMax = maxCols.coerceAtLeast(1)
        return when (id) {
            InvControlId.MEDIA,
            InvControlId.CUSTOM_IMAGE -> MEDIA_SIZES.map {
                GridSize(it.rows, it.cols.coerceAtMost(safeMax))
            }.distinct()
            InvControlId.INTERNET,
            InvControlId.BLUETOOTH,
            InvControlId.DATA_USAGE,
            InvControlId.BATTERY_VIEW,
            InvControlId.AUTO_BRIGHTNESS,
            InvControlId.MUTE,
            InvControlId.RINGER,
            InvControlId.FPS_INFO -> if (safeMax >= 2) {
                listOf(GridSize(1, 1), GridSize(1, 2))
            } else {
                listOf(GridSize(1, 1))
            }
            InvControlId.BRIGHTNESS_H,
            InvControlId.VOLUME_H,
            InvControlId.CUSTOM_NAME -> (2..safeMax.coerceIn(2, 6)).map { c -> GridSize(1, c) }
            InvControlId.BRIGHTNESS_V,
            InvControlId.VOLUME_V -> if (safeMax >= 2) {
                listOf(GridSize(2, 1), GridSize(2, 2))
            } else {
                listOf(GridSize(2, 1))
            }
        }
    }

    /** Current (rows, cols) size for [id], respecting per-control overrides and screen width. */
    fun getControlSize(id: InvControlId, maxCols: Int = 4, qqs: Boolean = false): GridSize {
        if (id == InvControlId.MEDIA) {
            val sz = getMediaSize()
            return GridSize(sz.rows.coerceIn(1, 2), sz.cols.coerceAtMost(maxCols.coerceAtLeast(1)))
        }
        if (id == InvControlId.CUSTOM_IMAGE) {
            val sz = getCustomImageSize()
            return GridSize(sz.rows.coerceIn(1, 2), sz.cols.coerceAtMost(maxCols.coerceAtLeast(1)))
        }
        val allowed = getAllowedControlSizes(id, maxCols)
        val saved = getControlSpanMap(qqs)[id.name]
        if (saved != null) {
            val exact = allowed.firstOrNull { it == saved }
            if (exact != null) return exact
            return allowed.minByOrNull { kotlin.math.abs(it.cols - saved.cols) + kotlin.math.abs(it.rows - saved.rows) }
                ?: allowed.first()
        }
        val defaultCols = when (id) {
            InvControlId.BRIGHTNESS_H,
            InvControlId.VOLUME_H -> maxCols
            else -> id.defaultWidthSpan
        }.coerceIn(1, maxCols.coerceAtLeast(1))
        val desired = GridSize(id.defaultHeightSpan, defaultCols)
        return allowed.firstOrNull { it == desired } ?: allowed.last()
    }

    fun setControlSize(id: InvControlId, size: GridSize, qqs: Boolean = false) {
        if (id == InvControlId.MEDIA) {
            setMediaSize(size)
            return
        }
        if (id == InvControlId.CUSTOM_IMAGE) {
            setCustomImageSize(size)
            return
        }
        val map = getControlSpanMap(qqs).toMutableMap()
        map[id.name] = size
        saveControlSpanMap(map, qqs)
    }

    fun cycleControlSize(id: InvControlId, maxCols: Int = 4, qqs: Boolean = false): GridSize {
        val allowed = getAllowedControlSizes(id, maxCols)
        val cur = getControlSize(id, maxCols, qqs)
        val idx = allowed.indexOf(cur)
        val next = allowed[(idx + 1) % allowed.size]
        setControlSize(id, next, qqs)
        return next
    }

    private fun getControlSpanMap(qqs: Boolean = false): Map<String, GridSize> {
        val key = if (qqs) KEY_QQS_CONTROL_SPANS else KEY_CONTROL_SPANS
        val raw = prefs.getString(key, "") ?: ""
        if (raw.isBlank()) return emptyMap()
        val result = mutableMapOf<String, GridSize>()
        raw.split(";").forEach { entry ->
            val parts = entry.split("=")
            if (parts.size == 2) {
                val dims = parts[1].split("x")
                val r = dims.getOrNull(0)?.toIntOrNull()
                val c = dims.getOrNull(1)?.toIntOrNull()
                if (parts[0].isNotBlank() && r != null && c != null) {
                    result[parts[0]] = GridSize(r.coerceIn(1, 4), c.coerceIn(1, 8))
                }
            }
        }
        return result
    }

    private fun saveControlSpanMap(map: Map<String, GridSize>, qqs: Boolean = false) {
        val key = if (qqs) KEY_QQS_CONTROL_SPANS else KEY_CONTROL_SPANS
        val encoded = map.entries.joinToString(";") { "${it.key}=${it.value.rows}x${it.value.cols}" }
        prefs.edit().putString(key, encoded).apply()
    }

    /** Per-tile A16/17 sizing: returns colSpan (1 or 2) for [spec]. Default is 1 (1x1). */
    fun getTileColSpan(spec: String, maxCols: Int = 4, qqs: Boolean = false): Int {
        val saved = getTileSpanMap(qqs)[spec] ?: 1
        return saved.coerceIn(1, maxCols.coerceAtMost(2))
    }

    fun setTileColSpan(spec: String, colSpan: Int, qqs: Boolean = false) {
        val clamped = colSpan.coerceIn(1, 2)
        val map = getTileSpanMap(qqs).toMutableMap()
        if (clamped == 1) {
            map.remove(spec)
        } else {
            map[spec] = clamped
        }
        saveTileSpanMap(map, qqs)
    }

    fun toggleTileColSpan(spec: String, maxCols: Int = 4, qqs: Boolean = false): Int {
        val next = if (getTileColSpan(spec, maxCols, qqs) == 1 && maxCols >= 2) 2 else 1
        setTileColSpan(spec, next, qqs)
        return next
    }

    private fun getTileSpanMap(qqs: Boolean = false): Map<String, Int> {
        val key = if (qqs) KEY_QQS_TILE_SPANS else KEY_TILE_SPANS
        val raw = prefs.getString(key, "") ?: ""
        if (raw.isBlank()) return emptyMap()
        val result = mutableMapOf<String, Int>()
        raw.split(";").forEach { entry ->
            val parts = entry.split("=")
            if (parts.size == 2) {
                val span = parts[1].toIntOrNull()
                if (parts[0].isNotBlank() && span != null) {
                    result[parts[0]] = span.coerceIn(1, 2)
                }
            }
        }
        return result
    }

    private fun saveTileSpanMap(map: Map<String, Int>, qqs: Boolean = false) {
        val key = if (qqs) KEY_QQS_TILE_SPANS else KEY_TILE_SPANS
        val encoded = map.entries.joinToString(";") { "${it.key}=${it.value}" }
        prefs.edit().putString(key, encoded).apply()
    }

    /** Per-tile double-tap square override removed; always follow panel tileShape. */
    fun isTileSquare(spec: String): Boolean = false

    fun setTileSquare(spec: String, square: Boolean) {
        if (spec.isBlank()) return
        val specs = getTileSquareSpecs().toMutableSet()
        if (square) specs.add(spec) else specs.remove(spec)
        saveTileSquareSpecs(specs)
    }

    /** Toggles the corner style of [spec] and returns the new "square" state. */
    fun toggleTileSquare(spec: String): Boolean {
        val next = !isTileSquare(spec)
        setTileSquare(spec, next)
        return next
    }

    private fun getTileSquareSpecs(): Set<String> {
        val raw = prefs.getString(KEY_TILE_SQUARES, "") ?: ""
        if (raw.isBlank()) return emptySet()
        return raw.split(";").map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    }

    private fun saveTileSquareSpecs(specs: Set<String>) {
        prefs.edit().putString(KEY_TILE_SQUARES, specs.joinToString(";")).apply()
    }

    fun getControls(): List<InvControlId> {
        val raw = prefs.getString(KEY_CONTROLS, DEFAULT_CONTROLS) ?: DEFAULT_CONTROLS
        val parsed = raw.split(",").mapNotNull { InvControlId.fromName(it.trim()) }
        return if (parsed.isEmpty()) listOf(
            InvControlId.INTERNET,
            InvControlId.MEDIA,
            InvControlId.BLUETOOTH,
            InvControlId.BRIGHTNESS_V,
            InvControlId.VOLUME_V
        ) else parsed
    }

    fun setControls(list: List<InvControlId>) {
        prefs.edit().putString(KEY_CONTROLS, list.joinToString(",") { it.name }).apply()
    }

    /**
     * Returns the unified ordered list of grid tokens (`ctrl:<ID>` and `tile:<SPEC>`),
     * automatically migrating legacy controls + [fallbackTileSpecs] on first run and
     * filtering out duplicate `internet` / `bt` / `wifi` tile specs.
     */
    fun canPlaceInScope(scope: InvGridScope, token: String): Boolean {
        val normalized = normalizeUnifiedToken(token) ?: return false
        val isControl = parseControlId(normalized) != null
        return when (scope) {
            InvGridScope.QS_PINNED -> isControl
            InvGridScope.QS_TILES -> !isControl
            InvGridScope.QQS -> true
        }
    }

    fun scopeRejectionMessage(scope: InvGridScope, token: String): String {
        val normalized = normalizeUnifiedToken(token) ?: token
        val isControl = parseControlId(normalized) != null
        return when {
            scope == InvGridScope.QS_PINNED && !isControl ->
                context.getString(R.string.inv_qs_err_tile_only_in_tiles)
            scope == InvGridScope.QS_TILES && isControl ->
                context.getString(R.string.inv_qs_err_control_only_in_pinned)
            else -> context.getString(R.string.inv_qs_err_invalid_category)
        }
    }

    private fun sanitizeSplitQsScopes(): Pair<List<String>, List<String>> {
        val rawPinned = parseUnifiedTokens(prefs.getString(KEY_PINNED_ITEMS, "") ?: "")
        val rawTiles = parseUnifiedTokens(prefs.getString(KEY_QS_TILES, "") ?: "")
        val strayTiles = rawPinned.filter { parseControlId(it) == null }
        val strayControls = rawTiles.filter { parseControlId(it) != null }
        if (strayTiles.isEmpty() && strayControls.isEmpty()) {
            return rawPinned to rawTiles
        }
        val cleanPinned = (rawPinned.filter { parseControlId(it) != null } + strayControls).distinct()
        val cleanTiles = (strayTiles + rawTiles.filter { parseControlId(it) == null }).distinct()
        prefs.edit()
            .putString(KEY_PINNED_ITEMS, cleanPinned.joinToString(","))
            .putString(KEY_QS_TILES, cleanTiles.joinToString(","))
            .apply()
        syncUnifiedLegacySnapshot()
        return cleanPinned to cleanTiles
    }

    fun hasMigratedScopes(): Boolean =
        prefs.contains(KEY_PINNED_ITEMS) && prefs.contains(KEY_QS_TILES)

    fun getScopeItems(scope: InvGridScope, fallbackTileSpecs: List<String> = emptyList()): List<String> {
        if (scope == InvGridScope.QQS) {
            return getUnifiedItems(fallbackTileSpecs, qqs = true)
        }
        if (!ensureSplitQsScopesMigrated(fallbackTileSpecs)) {
            val transient = getUnifiedItems(emptyList(), qqs = false)
            return if (scope == InvGridScope.QS_PINNED) {
                transient.filter { parseControlId(it) != null }
            } else {
                transient.filter { parseControlId(it) == null }
            }
        }
        val (cleanPinned, cleanTiles) = sanitizeSplitQsScopes()
        return if (scope == InvGridScope.QS_PINNED) cleanPinned else cleanTiles
    }

    fun setScopeItems(scope: InvGridScope, items: List<String>) {
        if (scope == InvGridScope.QQS) {
            setUnifiedItems(items, qqs = true)
            return
        }
        ensureSplitQsScopesMigrated()
        val cleaned = items.mapNotNull { normalizeUnifiedToken(it) }
            .filter { canPlaceInScope(scope, it) }
            .distinct()
        val key = if (scope == InvGridScope.QS_PINNED) KEY_PINNED_ITEMS else KEY_QS_TILES
        prefs.edit().putString(key, cleaned.joinToString(",")).apply()
        syncUnifiedLegacySnapshot()
    }

    fun moveScopeItem(scope: InvGridScope, fromIndex: Int, toIndex: Int) {
        val cur = getScopeItems(scope).toMutableList()
        if (fromIndex !in cur.indices || toIndex !in cur.indices || fromIndex == toIndex) return
        val moved = cur.removeAt(fromIndex)
        cur.add(toIndex, moved)
        setScopeItems(scope, cur)
    }

    fun moveItemAcrossScopes(
        fromScope: InvGridScope,
        toScope: InvGridScope,
        token: String,
        targetToken: String? = null
    ): Boolean {
        if (fromScope == toScope) return false
        val normalized = normalizeUnifiedToken(token) ?: return false
        if (!canPlaceInScope(toScope, normalized)) return false
        val fromList = getScopeItems(fromScope).toMutableList()
        if (!fromList.remove(normalized)) return false
        val toList = getScopeItems(toScope).toMutableList()
        toList.remove(normalized)
        val insertIdx = targetToken?.let { normalizeUnifiedToken(it) }?.let { toList.indexOf(it) } ?: -1
        if (insertIdx in toList.indices) {
            toList.add(insertIdx, normalized)
        } else {
            toList.add(normalized)
        }
        setScopeItems(fromScope, fromList)
        setScopeItems(toScope, toList)
        return true
    }

    fun removeScopeItem(scope: InvGridScope, token: String): Boolean {
        if (scope == InvGridScope.QQS) return removeUnifiedItem(token, qqs = true)
        val normalized = normalizeUnifiedToken(token) ?: return false
        val pinned = getScopeItems(InvGridScope.QS_PINNED).toMutableList()
        val tiles = getScopeItems(InvGridScope.QS_TILES).toMutableList()
        if (pinned.size + tiles.size <= 1) return false
        val targetList = if (scope == InvGridScope.QS_PINNED) pinned else tiles
        if (!targetList.remove(normalized)) return false
        if (parseControlId(normalized) == InvControlId.CUSTOM_IMAGE) {
            prefs.edit().putBoolean(KEY_CUSTOM_IMAGE_HIDDEN, true).apply()
        }
        setScopeItems(scope, targetList)
        return true
    }

    fun addScopeItem(
        scope: InvGridScope,
        token: String,
        hostTilesFallback: List<String> = emptyList()
    ): Boolean {
        if (scope == InvGridScope.QQS) return addUnifiedItem(token, hostTilesFallback, qqs = true)
        val normalized = normalizeUnifiedToken(token) ?: return false
        if (!canPlaceInScope(scope, normalized)) return false
        ensureSplitQsScopesMigrated(hostTilesFallback)
        val otherScope = if (scope == InvGridScope.QS_PINNED) InvGridScope.QS_TILES else InvGridScope.QS_PINNED
        val targetList = getScopeItems(scope, hostTilesFallback).toMutableList()
        if (targetList.contains(normalized)) return false
        val otherList = getScopeItems(otherScope, hostTilesFallback).toMutableList()
        if (otherList.remove(normalized)) {
            setScopeItems(otherScope, otherList)
        }
        if (parseControlId(normalized) == InvControlId.CUSTOM_IMAGE) {
            prefs.edit().putBoolean(KEY_CUSTOM_IMAGE_HIDDEN, false).apply()
        }
        targetList.add(normalized)
        setScopeItems(scope, targetList)
        return true
    }

    private fun ensureSplitQsScopesMigrated(fallbackTileSpecs: List<String> = emptyList()): Boolean {
        if (hasMigratedScopes()) return true
        // Wait until QSTileHost populates default/user tiles before persisting split scopes,
        // otherwise pre-host layout passes lock KEY_QS_TILES to empty and wipe AOSP default tiles.
        if (!prefs.contains(KEY_UNIFIED_ITEMS) && fallbackTileSpecs.isEmpty()) {
            return false
        }
        val all = getUnifiedItems(fallbackTileSpecs, qqs = false)
        val pinned = all.filter { parseControlId(it) != null }
        val tiles = all.filter { parseControlId(it) == null }
        prefs.edit()
            .putString(KEY_PINNED_ITEMS, pinned.joinToString(","))
            .putString(KEY_QS_TILES, tiles.joinToString(","))
            .apply()
        return true
    }

    private fun syncUnifiedLegacySnapshot() {
        val pinned = parseUnifiedTokens(prefs.getString(KEY_PINNED_ITEMS, "") ?: "")
        val tiles = parseUnifiedTokens(prefs.getString(KEY_QS_TILES, "") ?: "")
        val merged = (pinned + tiles).distinct()
        val ctrls = merged.mapNotNull { parseControlId(it)?.name }
        prefs.edit()
            .putString(KEY_UNIFIED_ITEMS, merged.joinToString(","))
            .apply {
                if (ctrls.isNotEmpty()) putString(KEY_CONTROLS, ctrls.joinToString(","))
            }
            .apply()
    }

    fun fitsInQqsRows(
        items: List<String>,
        cols: Int,
        maxRows: Int = qqsControlCount
    ): Boolean {
        if (items.isEmpty()) return true
        val safeCols = cols.coerceAtLeast(1)
        val clampedMax = maxRows.coerceIn(2, 4)
        val packed = InvGridPacker.pack(
            items = items,
            cols = safeCols,
            maxRows = clampedMax,
            shrinkHeightToFit = false
        ) { token ->
            val sz = getUnifiedItemSize(token, safeCols, qqs = true)
            sz.rows to sz.cols.coerceIn(1, safeCols)
        }
        return packed.size == items.size
    }

    fun getUnifiedItems(fallbackTileSpecs: List<String> = emptyList(), qqs: Boolean = false): List<String> {
        if (qqs) {
            if (prefs.contains(KEY_QQS_ITEMS)) {
                val raw = prefs.getString(KEY_QQS_ITEMS, "") ?: ""
                val parsed = parseUnifiedTokens(raw)
                if (parsed.isNotEmpty()) return parsed
            }
            val defaults = ArrayList<String>().apply {
                add(controlToken(InvControlId.INTERNET))
                add(controlToken(InvControlId.BLUETOOTH))
            }
            val tileCandidates = if (fallbackTileSpecs.isNotEmpty()) {
                fallbackTileSpecs
            } else {
                getUnifiedItems().mapNotNull { parseTileSpec(it) }
            }
            val cleanedTiles = tileCandidates.asSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !isDuplicateSystemTileSpec(it) }
                .distinct()
                .toList()
            val preferredQqs = listOf("flashlight", "dnd", "alarm", "airplane")
            val orderedTiles = (preferredQqs.filter { cleanedTiles.contains(it) } + cleanedTiles)
                .distinct()
                .map { tileToken(it) }
                .take(4)
            orderedTiles.forEach { if (!defaults.contains(it)) defaults.add(it) }
            if (fallbackTileSpecs.isNotEmpty()) {
                setUnifiedItems(defaults, qqs = true)
            }
            return defaults
        }
        if (prefs.contains(KEY_UNIFIED_ITEMS)) {
            val raw = prefs.getString(KEY_UNIFIED_ITEMS, "") ?: ""
            val parsed = parseUnifiedTokens(raw)
            if (parsed.isNotEmpty()) return parsed
        }
        val migrated = ArrayList<String>()
        getControls().forEach { id ->
            val token = controlToken(id)
            if (!migrated.contains(token)) migrated.add(token)
        }
        fallbackTileSpecs.forEach { spec ->
            val trimmed = spec.trim()
            if (trimmed.isNotEmpty() && !isDuplicateSystemTileSpec(trimmed)) {
                val token = tileToken(trimmed)
                if (!migrated.contains(token)) migrated.add(token)
            }
        }
        if (fallbackTileSpecs.isNotEmpty()) {
            setUnifiedItems(migrated)
        }
        return if (migrated.isEmpty()) {
            listOf(
                controlToken(InvControlId.INTERNET),
                controlToken(InvControlId.MEDIA),
                controlToken(InvControlId.BLUETOOTH)
            )
        } else {
            migrated
        }
    }

    fun setUnifiedItems(items: List<String>, qqs: Boolean = false) {
        val cleaned = items.mapNotNull { normalizeUnifiedToken(it) }.distinct()
        if (qqs) {
            prefs.edit().putString(KEY_QQS_ITEMS, cleaned.joinToString(",")).apply()
            return
        }
        val ctrls = cleaned.mapNotNull { parseControlId(it)?.name }
        prefs.edit()
            .putString(KEY_UNIFIED_ITEMS, cleaned.joinToString(","))
            .apply {
                if (ctrls.isNotEmpty()) putString(KEY_CONTROLS, ctrls.joinToString(","))
            }
            .apply()
    }

    fun moveUnifiedItem(fromIndex: Int, toIndex: Int, qqs: Boolean = false) {
        val cur = getUnifiedItems(qqs = qqs).toMutableList()
        if (fromIndex !in cur.indices || toIndex !in cur.indices || fromIndex == toIndex) return
        val moved = cur.removeAt(fromIndex)
        cur.add(toIndex, moved)
        setUnifiedItems(cur, qqs = qqs)
    }

    fun removeUnifiedItem(token: String, qqs: Boolean = false): Boolean {
        val normalized = normalizeUnifiedToken(token) ?: return false
        val cur = getUnifiedItems(qqs = qqs).toMutableList()
        if (cur.size <= 1) return false
        val removed = cur.remove(normalized)
        if (removed) {
            if (!qqs && parseControlId(normalized) == InvControlId.CUSTOM_IMAGE) {
                prefs.edit().putBoolean(KEY_CUSTOM_IMAGE_HIDDEN, true).apply()
            }
            setUnifiedItems(cur, qqs = qqs)
        }
        return removed
    }

    fun addUnifiedItem(token: String, hostTilesFallback: List<String> = emptyList(), qqs: Boolean = false): Boolean {
        val normalized = normalizeUnifiedToken(token) ?: return false
        val cur = getUnifiedItems(hostTilesFallback, qqs = qqs).toMutableList()
        if (cur.contains(normalized)) return false
        if (!qqs && parseControlId(normalized) == InvControlId.CUSTOM_IMAGE) {
            prefs.edit().putBoolean(KEY_CUSTOM_IMAGE_HIDDEN, false).apply()
        }
        cur.add(normalized)
        setUnifiedItems(cur, qqs = qqs)
        return true
    }

    fun toggleUnifiedControl(id: InvControlId): Boolean {
        val token = controlToken(id)
        val cur = getUnifiedItems().toMutableList()
        val added = if (cur.contains(token)) {
            if (cur.size > 1) {
                cur.remove(token)
                if (id == InvControlId.CUSTOM_IMAGE) {
                    prefs.edit().putBoolean(KEY_CUSTOM_IMAGE_HIDDEN, true).apply()
                }
            }
            false
        } else {
            if (id == InvControlId.CUSTOM_IMAGE) {
                prefs.edit().putBoolean(KEY_CUSTOM_IMAGE_HIDDEN, false).apply()
            }
            cur.add(token)
            true
        }
        setUnifiedItems(cur)
        return added
    }

    /**
     * Merges external [QSHost] additions/removals (e.g. 3rd-party tile additions) into
     * the unified list without duplicating `internet`/`bt`/`wifi`.
     */
    fun syncExternalHostTiles(hostSpecs: List<String>): Boolean {
        ensureSplitQsScopesMigrated(hostSpecs)
        val cleanHost = hostSpecs.map { it.trim() }
            .filter { it.isNotEmpty() && !isDuplicateSystemTileSpec(it) }
        val pinned = getScopeItems(InvGridScope.QS_PINNED)
        val tiles = getScopeItems(InvGridScope.QS_TILES).toMutableList()
        val existingTileSpecs = (pinned + tiles).mapNotNull { parseTileSpec(it) }.toSet()
        var changed = false
        cleanHost.forEach { spec ->
            if (!existingTileSpecs.contains(spec)) {
                tiles.add(tileToken(spec))
                changed = true
            }
        }
        if (changed) {
            setScopeItems(InvGridScope.QS_TILES, tiles)
        }
        return changed
    }

    /**
     * Builds the `QSHost` tile spec list matching the unified order so stock QS
     * and system listeners stay synchronized if Extended QS is toggled off.
     */
    fun buildHostTileSpecsForUnified(
        unifiedItems: List<String> = (
            getScopeItems(InvGridScope.QS_PINNED) +
                getScopeItems(InvGridScope.QS_TILES) +
                getScopeItems(InvGridScope.QQS)
            ).distinct()
    ): List<String> {
        val result = ArrayList<String>()
        unifiedItems.forEach { token ->
            val ctrl = parseControlId(token)
            when {
                ctrl == InvControlId.INTERNET -> if (!result.contains("internet")) result.add("internet")
                ctrl == InvControlId.BLUETOOTH -> if (!result.contains("bt")) result.add("bt")
                else -> {
                    val spec = parseTileSpec(token)
                    if (!spec.isNullOrBlank() && !isDuplicateSystemTileSpec(spec) && !result.contains(spec)) {
                        result.add(spec)
                    }
                }
            }
        }
        return result
    }

    fun getUnifiedItemSize(token: String, maxCols: Int = 4, qqs: Boolean = false): GridSize {
        val ctrl = parseControlId(token)
        if (ctrl != null) return getControlSize(ctrl, maxCols, qqs)
        val spec = parseTileSpec(token) ?: return GridSize(1, 1)
        return GridSize(1, getTileColSpan(spec, maxCols, qqs))
    }

    fun getAllowedUnifiedSizes(token: String, maxCols: Int = 4): List<GridSize> {
        val ctrl = parseControlId(token)
        if (ctrl != null) return getAllowedControlSizes(ctrl, maxCols)
        return if (maxCols >= 2) listOf(GridSize(1, 1), GridSize(1, 2)) else listOf(GridSize(1, 1))
    }

    fun toggleControl(id: InvControlId): Boolean = toggleUnifiedControl(id)

    fun removeControl(id: InvControlId) {
        removeUnifiedItem(controlToken(id))
    }

    fun ensureControl(id: InvControlId, forceShow: Boolean = false): Boolean {
        if (id == InvControlId.CUSTOM_IMAGE) {
            if (forceShow) {
                prefs.edit().putBoolean(KEY_CUSTOM_IMAGE_HIDDEN, false).apply()
            } else if (prefs.getBoolean(KEY_CUSTOM_IMAGE_HIDDEN, false)) {
                return false
            }
        }
        val token = controlToken(id)
        if (getScopeItems(InvGridScope.QS_PINNED).contains(token) ||
            getScopeItems(InvGridScope.QS_TILES).contains(token)
        ) {
            return false
        }
        return addScopeItem(InvGridScope.QS_PINNED, token)
    }

    fun registerListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.registerOnSharedPreferenceChangeListener(listener)
    }

    fun unregisterListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
    }

    fun moveControl(fromIndex: Int, toIndex: Int) {
        moveUnifiedItem(fromIndex, toIndex)
    }

    fun resetDefaults(defaultTileSpecs: List<String> = emptyList()) {
        val baseControls = listOf(
            controlToken(InvControlId.INTERNET),
            controlToken(InvControlId.BLUETOOTH),
            controlToken(InvControlId.MEDIA),
            controlToken(InvControlId.BRIGHTNESS_V),
            controlToken(InvControlId.VOLUME_V),
            controlToken(InvControlId.CUSTOM_NAME),
            controlToken(InvControlId.RINGER)
        )
        val extraTiles = defaultTileSpecs
            .map { it.trim() }
            .filter { it.isNotEmpty() && !isDuplicateSystemTileSpec(it) }
            .map { tileToken(it) }
        val unified = (baseControls + extraTiles).distinct()
        prefs.edit()
            .putString(KEY_CONTROLS, DEFAULT_CONTROLS)
            .putString(KEY_UNIFIED_ITEMS, unified.joinToString(","))
            .putString(KEY_PINNED_ITEMS, baseControls.joinToString(","))
            .putString(KEY_QS_TILES, extraTiles.distinct().joinToString(","))
            .remove(KEY_QQS_ITEMS)
            .remove(KEY_CONTROL_SPANS)
            .remove(KEY_QQS_CONTROL_SPANS)
            .remove(KEY_TILE_SPANS)
            .remove(KEY_QQS_TILE_SPANS)
            .remove(KEY_TILE_SQUARES)
            .putBoolean(KEY_SHOW_LABELS, true)
            .putBoolean(KEY_CUSTOM_IMAGE_HIDDEN, false)
            .putInt(KEY_QQS_CONTROL_COUNT, 4)
            .putBoolean(KEY_COS_TILE_BORDER, true)
            .putBoolean(KEY_TILE_SPOTLIGHT, false)
            .remove(KEY_TRANSLUCENT_TILES)
            .putInt(KEY_SLIDER_STYLE, InvSliderStyle.COLOROS_PILL_FLAT.prefValue)
            .putInt(KEY_MEDIA_STYLE, InvMediaStyle.COLOROS.prefValue)
            .putBoolean(KEY_QS_GLASS_BLUR, false)
            .putInt(KEY_QS_BLUR_RADIUS_DP, 24)
            .putInt(KEY_TILE_SHAPE, InvTileShape.PILL.prefValue)
            .putBoolean(KEY_ICON_ONLY_ACTIVE, false)
            .putBoolean(KEY_TILE_STROKE, false)
            .putBoolean(KEY_SLIDER_STROKE, false)
            .putBoolean(KEY_DUAL_TARGET_STYLE, false)
            .putBoolean(KEY_SHOW_SLIDER_PCT, false)
            .putBoolean(KEY_COMPACT_STYLE, false)
            .putBoolean(KEY_SHOW_DATA_USAGE, false)
            .putBoolean(KEY_MEDIA_STATUS_GLOW, true)
            .putBoolean(KEY_GRADIENT_ENABLED, false)
            .putBoolean(KEY_GRADIENT_SLIDER_ONLY, false)
            .putInt(KEY_GRADIENT_AUTO_STYLE, 0)
            .putInt(KEY_GRADIENT_ROTATION, 0)
            .putInt(KEY_TILE_GAP_DP, 16)
            .putInt(KEY_SIDE_PADDING_DP, 8)
            .putInt(KEY_MEDIA_SIZE, 1) // 2x2
            .putInt(KEY_CUSTOM_IMAGE_SIZE, 5) // 2x4
            .apply()
        Settings.System.putIntForUser(
            context.contentResolver, InvStyleHelper.SYS_QS_GLASS_BLUR, 0, UserHandle.USER_CURRENT
        )
        Settings.System.putIntForUser(
            context.contentResolver, InvStyleHelper.SYS_QS_BLUR_RADIUS, 36, UserHandle.USER_CURRENT
        )
        Settings.System.putIntForUser(
            context.contentResolver, InvStyleHelper.SYS_QS_BLUR_SCRIM_ALPHA, 30, UserHandle.USER_CURRENT
        )
        Settings.System.putIntForUser(
            context.contentResolver, InvStyleHelper.SYS_QS_MIUI_ANIMATION, 1, UserHandle.USER_CURRENT
        )
        InvStyleHelper.updateBlurCache(false, 36, 30)
        InvStyleHelper.updateCosBorderCache(true)
        InvStyleHelper.updateTileSpotlightCache(false)
        InvStyleHelper.updateTranslucentTilesCache(false)
        InvStyleHelper.updateCompactStyleCache(false)
    }

    private fun parseUnifiedTokens(raw: String): List<String> {
        if (raw.isBlank()) return emptyList()
        return raw.split(",")
            .mapNotNull { normalizeUnifiedToken(it) }
            .distinct()
    }

    private fun normalizeUnifiedToken(raw: String): String? {
        val t = raw.trim()
        if (t.isEmpty()) return null
        if (t.startsWith(PREFIX_CTRL)) {
            val id = InvControlId.fromName(t.removePrefix(PREFIX_CTRL)) ?: return null
            return controlToken(id)
        }
        if (t.startsWith(PREFIX_TILE)) {
            val spec = t.removePrefix(PREFIX_TILE).trim()
            if (spec.isEmpty() || isDuplicateSystemTileSpec(spec)) return null
            return tileToken(spec)
        }
        val legacyCtrl = InvControlId.fromName(t)
        return if (legacyCtrl != null) controlToken(legacyCtrl) else null
    }

    companion object {
        private const val PREFS_NAME = "inv_extended_qs_prefs"
        private const val KEY_CONTROLS = "controls"
        private const val KEY_UNIFIED_ITEMS = "unified_items"
        private const val KEY_PINNED_ITEMS = "qs_pinned_items_v1"
        private const val KEY_QS_TILES = "qs_tile_items_v1"
        private const val KEY_QQS_ITEMS = "qqs_items_v1"
        private const val KEY_CONTROL_SPANS = "control_spans"
        private const val KEY_QQS_CONTROL_SPANS = "qqs_control_spans_v1"
        private const val KEY_TILE_SPANS = "tile_spans"
        private const val KEY_QQS_TILE_SPANS = "qqs_tile_spans_v1"
        private const val KEY_TILE_SQUARES = "tile_squares"
        private const val KEY_SHOW_LABELS = "show_labels"
        private const val KEY_QQS_CONTROL_COUNT = "qqs_control_rows"
        private const val KEY_COS_TILE_BORDER = "cos_tile_border"
        private const val KEY_TILE_SPOTLIGHT = "tile_spotlight"
        private const val KEY_TRANSLUCENT_TILES = "translucent_tiles"
        private const val KEY_SLIDER_STYLE = "slider_style"
        private const val KEY_MEDIA_STYLE = "media_style"
        private const val KEY_QS_GLASS_BLUR = "qs_glass_blur"
        private const val KEY_QS_BLUR_RADIUS_DP = "qs_blur_radius_dp"
        private const val KEY_TILE_SHAPE = "tile_shape"
        private const val KEY_ICON_ONLY_ACTIVE = "icon_only_active_color"
        private const val KEY_TILE_STROKE = "tile_stroke_style"
        private const val KEY_SLIDER_STROKE = "slider_stroke_style"
        private const val KEY_DUAL_TARGET_STYLE = "dual_target_style"
        private const val KEY_SHOW_SLIDER_PCT = "show_slider_percentage"
        private const val KEY_COMPACT_STYLE = "compact_style"
        private const val KEY_SHOW_DATA_USAGE = "show_data_usage"
        private const val KEY_MEDIA_STATUS_GLOW = "media_status_glow"
        private const val KEY_GRADIENT_ENABLED = "gradient_enabled"
        private const val KEY_GRADIENT_SLIDER_ONLY = "gradient_slider_only"
        private const val KEY_GRADIENT_AUTO_STYLE = "gradient_auto_style"
        private const val KEY_GRADIENT_ROTATION = "gradient_rotation"
        private const val KEY_TILE_GAP_DP = "tile_gap_dp"
        private const val KEY_SIDE_PADDING_DP = "side_padding_dp_v3"
        private const val KEY_CUSTOM_IMAGE_HIDDEN = "custom_image_hidden"
        private const val KEY_MEDIA_SIZE = "media_size"
        private const val KEY_CUSTOM_IMAGE_SIZE = "custom_image_size"

        const val PREFIX_CTRL = "ctrl:"
        const val PREFIX_TILE = "tile:"

        private const val DEFAULT_CONTROLS =
            "INTERNET,BLUETOOTH,MEDIA,BRIGHTNESS_V,VOLUME_V,CUSTOM_NAME,RINGER"

        val MEDIA_SIZES = listOf(
            GridSize(1, 2),
            GridSize(2, 2),
            GridSize(2, 3),
            GridSize(1, 3),
            GridSize(1, 4),
            GridSize(2, 4)
        )

        fun defaultSidePaddingPx(context: Context): Int {
            val dm = context.resources.displayMetrics
            val shortSidePx = minOf(dm.widthPixels, dm.heightPixels).coerceAtLeast(1)
            return (shortSidePx * (16f / 400f)).toInt().coerceIn(8, 72)
        }

        fun controlToken(id: InvControlId): String = "$PREFIX_CTRL${id.name}"

        fun tileToken(spec: String): String = "$PREFIX_TILE$spec"

        fun parseControlId(token: String): InvControlId? {
            if (!token.startsWith(PREFIX_CTRL)) return null
            return InvControlId.fromName(token.removePrefix(PREFIX_CTRL))
        }

        fun parseTileSpec(token: String): String? {
            if (!token.startsWith(PREFIX_TILE)) return null
            return token.removePrefix(PREFIX_TILE).takeIf { it.isNotBlank() }
        }

        fun isDuplicateSystemTileSpec(spec: String): Boolean {
            val clean = spec.trim()
            return clean == "internet" || clean == "bt" || clean == "wifi"
        }
    }
}
