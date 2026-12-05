/*
 * Copyright (C) 2026 ArrowOS-T
 * Copyright (C) 2024-2026 Lunaris AOSP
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

import android.animation.ValueAnimator
import android.app.Dialog
import android.content.Context
import android.content.res.Configuration
import android.database.ContentObserver
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.provider.Settings
import android.view.CrossWindowBlurListeners
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.animation.PathInterpolator
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import com.android.systemui.R
import com.android.systemui.common.ui.drawable.CosTileBorderDrawable
import com.android.systemui.qs.TileUtils
import java.lang.ref.WeakReference
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Shared visual & A13 frosted glass helper for Lunaris-ported QS features:
 *  - Cached A13 cross-window blur + scrim alpha bridge
 *  - ColorOS specular glass borders (`CosTileBorderDrawable`)
 *  - Dynamic tile shapes (`InvTileShape`)
 *  - Lunaris gradients (`RotatedGradientDrawable`) & inset strokes
 *  - Frosted glass surface fill tokens
 */
object InvStyleHelper {

    const val SYS_QS_GLASS_BLUR = "invos_qs_glass_blur"
    const val SYS_QS_BLUR_RADIUS = "invos_qs_blur_radius"
    const val SYS_QS_BLUR_SCRIM_ALPHA = "invos_qs_blur_scrim_alpha"
    const val SYS_QS_MIUI_ANIMATION = "invos_qs_miui_animation"

    @Volatile
    private var cachedGlassBlurEnabled: Boolean? = null

    @Volatile
    private var cachedInvQsEnabled: Boolean? = null

    @Volatile
    private var cachedBlurRadiusDp: Int = -1

    @Volatile
    private var cachedScrimAlphaPct: Int = -1

    @Volatile
    private var cachedMiuiAnimation: Boolean? = null

    @Volatile
    private var cachedCosTileBorder: Boolean? = null

    @Volatile
    private var cachedTranslucentTiles: Boolean? = null

    @Volatile
    private var cachedTileSpotlight: Boolean? = null

    @Volatile
    private var cachedCompactStyle: Boolean? = null

    @Volatile
    private var observerRegistered = false

    @Volatile
    private var invExpandedHeaderVisible = false

    @Volatile
    private var invEditMode = false

    @Volatile
    private var cosExpandedHeaderActive = false

    private val blurListeners = CopyOnWriteArrayList<Runnable>()
    private val headerVisibilityListeners = CopyOnWriteArrayList<Runnable>()
    private val dialogVisibilityListeners = CopyOnWriteArrayList<Runnable>()
    private val openDialogIds = HashSet<Int>()

    @Volatile
    private var invHeaderNormalRef: WeakReference<View>? = null

    @Volatile
    private var invAnchorBtnRef: WeakReference<View>? = null

    @Volatile
    private var invScrollViewRef: WeakReference<View>? = null

    @JvmStatic
    fun registerHeaderAnchor(headerNormal: View?, anchorBtn: View?, scrollView: View?) {
        invHeaderNormalRef = if (headerNormal != null) WeakReference(headerNormal) else null
        invAnchorBtnRef = if (anchorBtn != null) WeakReference(anchorBtn) else null
        invScrollViewRef = if (scrollView != null) WeakReference(scrollView) else null
    }

    @JvmStatic
    fun unregisterHeaderAnchor(headerNormal: View?) {
        if (headerNormal == null || invHeaderNormalRef?.get() === headerNormal) {
            invHeaderNormalRef = null
            invAnchorBtnRef = null
            invScrollViewRef = null
        }
    }

    @JvmStatic
    fun getInvHeaderNormalView(): View? = invHeaderNormalRef?.get()

    @JvmStatic
    fun getInvHeaderAnchorBtn(): View? = invAnchorBtnRef?.get()

    @JvmStatic
    fun getInvScrollView(): View? = invScrollViewRef?.get()

    @JvmStatic
    fun setInvDialogShowing(dialog: Dialog?, showing: Boolean) {
        if (dialog == null) return
        val id = System.identityHashCode(dialog)
        val changed = synchronized(openDialogIds) {
            if (showing) openDialogIds.add(id) else openDialogIds.remove(id)
        }
        if (changed) {
            dialogVisibilityListeners.forEach { it.run() }
        }
    }

    @JvmStatic
    fun isInvDialogOpen(): Boolean = synchronized(openDialogIds) { openDialogIds.isNotEmpty() }

    @JvmStatic
    fun registerDialogVisibilityListener(listener: Runnable) {
        dialogVisibilityListeners.addIfAbsent(listener)
    }

    @JvmStatic
    fun unregisterDialogVisibilityListener(listener: Runnable) {
        dialogVisibilityListeners.remove(listener)
    }

    @JvmStatic
    fun ensureSystemObserver(context: Context) {
        if (observerRegistered) return
        synchronized(this) {
            if (observerRegistered) return
            observerRegistered = true
            val appCtx = context.applicationContext
            refreshSystemCaches(appCtx)
            val resolver = appCtx.contentResolver
            val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean, uri: Uri?) {
                    refreshSystemCaches(appCtx)
                    blurListeners.forEach { it.run() }
                    headerVisibilityListeners.forEach { it.run() }
                }
            }
            listOf(
                SYS_QS_GLASS_BLUR,
                SYS_QS_BLUR_RADIUS,
                SYS_QS_BLUR_SCRIM_ALPHA,
                SYS_QS_MIUI_ANIMATION,
                "qs_invqs_enabled"
            ).forEach { key ->
                resolver.registerContentObserver(
                    Settings.System.getUriFor(key),
                    false,
                    observer,
                    UserHandle.USER_ALL
                )
            }
        }
    }

    private fun refreshSystemCaches(context: Context) {
        val resolver = context.contentResolver
        cachedInvQsEnabled = TileUtils.isInvQsEnabled(context)
        cachedGlassBlurEnabled = Settings.System.getIntForUser(
            resolver, SYS_QS_GLASS_BLUR, 0, UserHandle.USER_CURRENT
        ) != 0
        cachedBlurRadiusDp = Settings.System.getIntForUser(
            resolver, SYS_QS_BLUR_RADIUS, 36, UserHandle.USER_CURRENT
        ).coerceIn(12, 56)
        cachedScrimAlphaPct = Settings.System.getIntForUser(
            resolver, SYS_QS_BLUR_SCRIM_ALPHA, 30, UserHandle.USER_CURRENT
        ).coerceIn(0, 85)
        cachedMiuiAnimation = Settings.System.getIntForUser(
            resolver, SYS_QS_MIUI_ANIMATION, 1, UserHandle.USER_CURRENT
        ) != 0
    }

    @JvmStatic
    fun registerBlurListener(listener: Runnable) {
        blurListeners.addIfAbsent(listener)
    }

    @JvmStatic
    fun unregisterBlurListener(listener: Runnable) {
        blurListeners.remove(listener)
    }

    @JvmStatic
    fun isInvExpandedHeaderVisible(): Boolean = invExpandedHeaderVisible

    @JvmStatic
    fun setInvExpandedHeaderVisible(visible: Boolean) {
        if (invExpandedHeaderVisible == visible) return
        invExpandedHeaderVisible = visible
        headerVisibilityListeners.forEach { it.run() }
    }

    @JvmStatic
    fun isInvEditMode(): Boolean = invEditMode

    @JvmStatic
    fun setInvEditMode(editing: Boolean) {
        if (invEditMode == editing) return
        invEditMode = editing
        headerVisibilityListeners.forEach { it.run() }
    }

    @JvmStatic
    fun isCosExpandedHeaderActive(): Boolean = cosExpandedHeaderActive

    @JvmStatic
    fun setCosExpandedHeaderActive(active: Boolean) {
        if (cosExpandedHeaderActive == active) return
        cosExpandedHeaderActive = active
        headerVisibilityListeners.forEach { it.run() }
    }

    @JvmStatic
    fun registerHeaderVisibilityListener(listener: Runnable) {
        headerVisibilityListeners.addIfAbsent(listener)
    }

    @JvmStatic
    fun unregisterHeaderVisibilityListener(listener: Runnable) {
        headerVisibilityListeners.remove(listener)
    }

    @JvmStatic
    fun updateBlurCache(
        enabled: Boolean,
        radiusDp: Int,
        scrimAlphaPct: Int = cachedScrimAlphaPct.coerceAtLeast(0)
    ) {
        cachedGlassBlurEnabled = enabled
        cachedBlurRadiusDp = radiusDp.coerceIn(12, 56)
        if (scrimAlphaPct >= 0) {
            cachedScrimAlphaPct = scrimAlphaPct.coerceIn(0, 85)
        }
        blurListeners.forEach { it.run() }
    }

    @JvmStatic
    fun updateCosBorderCache(enabled: Boolean) {
        cachedCosTileBorder = enabled
        blurListeners.forEach { it.run() }
        headerVisibilityListeners.forEach { it.run() }
    }

    @JvmStatic
    fun updateTranslucentTilesCache(enabled: Boolean) {
        cachedTranslucentTiles = enabled
        blurListeners.forEach { it.run() }
    }

    @JvmStatic
    fun updateTileSpotlightCache(enabled: Boolean) {
        cachedTileSpotlight = enabled
        blurListeners.forEach { it.run() }
    }

    @JvmStatic
    fun isTranslucentTilesActive(context: Context): Boolean {
        ensureSystemObserver(context)
        val invEnabled = cachedInvQsEnabled ?: TileUtils.isInvQsEnabled(context)
        if (!invEnabled) return false
        cachedTranslucentTiles?.let { return it }
        val prefs = context.getSharedPreferences("inv_extended_qs_prefs", Context.MODE_PRIVATE)
        if (prefs.contains("translucent_tiles")) {
            val enabled = prefs.getBoolean("translucent_tiles", false)
            cachedTranslucentTiles = enabled
            return enabled
        }
        return cachedGlassBlurEnabled ?: false
    }

    @JvmStatic
    fun isTileSpotlightActive(context: Context): Boolean {
        ensureSystemObserver(context)
        val invEnabled = cachedInvQsEnabled ?: TileUtils.isInvQsEnabled(context)
        if (!invEnabled) return false
        cachedTileSpotlight?.let { return it }
        val prefs = context.getSharedPreferences("inv_extended_qs_prefs", Context.MODE_PRIVATE)
        val enabled = prefs.getBoolean("tile_spotlight", false)
        cachedTileSpotlight = enabled
        return enabled
    }

    @JvmStatic
    fun updateCompactStyleCache(enabled: Boolean) {
        cachedCompactStyle = enabled
        blurListeners.forEach { it.run() }
    }

    @JvmStatic
    fun isCompactStyleActive(context: Context): Boolean {
        ensureSystemObserver(context)
        val invEnabled = cachedInvQsEnabled ?: TileUtils.isInvQsEnabled(context)
        if (!invEnabled) return false
        cachedCompactStyle?.let { return it }
        val prefs = context.getSharedPreferences("inv_extended_qs_prefs", Context.MODE_PRIVATE)
        val enabled = prefs.getBoolean("compact_style", false)
        cachedCompactStyle = enabled
        return enabled
    }

    @JvmStatic
    fun isCosThemeActive(context: Context): Boolean {
        ensureSystemObserver(context)
        val invEnabled = cachedInvQsEnabled ?: TileUtils.isInvQsEnabled(context)
        if (!invEnabled) return false
        val cached = cachedCosTileBorder
        if (cached != null) return cached
        val prefs = context.getSharedPreferences("inv_extended_qs_prefs", Context.MODE_PRIVATE)
        val enabled = prefs.getBoolean("cos_tile_border", true)
        cachedCosTileBorder = enabled
        return enabled
    }

    @JvmStatic
    fun isEffectiveNightMode(context: Context): Boolean =
        isNightMode(context)

    fun resolveQsPrimaryInk(context: Context, forceDarkStyle: Boolean = false): Int =
        ContextCompat.getColor(context, R.color.inv_text_primary)

    fun resolveQsSecondaryInk(context: Context, forceDarkStyle: Boolean = false): Int =
        ContextCompat.getColor(context, R.color.inv_text_secondary)

    private fun resolveColorOsSemanticAccent(night: Boolean, tileSpec: String?): Int {
        val spec = tileSpec?.lowercase().orEmpty()
        return when {
            spec == "cell" || spec == "mobile_data" || spec == "mobiledata" -> 0xFF16A34A.toInt()
            spec == "rotation" -> 0xFFF2453D.toInt()
            night && (spec == "dnd" || spec == "dark" || spec == "night") -> 0xFF1C1C1E.toInt()
            else -> 0xFF0068FF.toInt()
        }
    }

    @JvmStatic
    fun isGlassBlurActive(context: Context): Boolean {
        ensureSystemObserver(context)
        val invEnabled = cachedInvQsEnabled ?: TileUtils.isInvQsEnabled(context)
        return invEnabled && (cachedGlassBlurEnabled ?: false)
    }

    @JvmStatic
    fun getGlassBlurMaxRadiusPx(context: Context): Int {
        ensureSystemObserver(context)
        val dpVal = cachedBlurRadiusDp.takeIf { it > 0 } ?: 36
        val maxWindowBlur = context.resources
            .getDimensionPixelSize(R.dimen.max_window_blur_radius)
            .coerceAtLeast(16)
        // Map user preset (20..52dp -> Soft/Balanced/Strong) proportionally within hardware
        // ceiling so levels remain distinct while avoiding GPU banding/artifact over-blur.
        val fraction = (dpVal / 52f).coerceIn(0.45f, 1.0f)
        return (maxWindowBlur * fraction).roundToInt().coerceIn(1, maxWindowBlur)
    }

    @JvmStatic
    fun getGlassScrimAlpha(context: Context): Float {
        ensureSystemObserver(context)
        val pct = cachedScrimAlphaPct.takeIf { it >= 0 } ?: 30
        val base = (pct / 100f).coerceIn(0f, 0.85f)
        if (isNightMode(context)) return base
        return if (isCosThemeActive(context)) {
            if (pct == 30) 0.35f else base
        } else {
            (base * 0.82f).coerceIn(0f, 0.85f)
        }
    }

    @JvmStatic
    fun isMiuiAnimationActive(context: Context): Boolean {
        return true
    }

    fun applyCosBorder(view: View?, enabled: Boolean, cornerRadiusPx: Float = -1f) {
        if (view == null) return
        if (!enabled) {
            if (view.foreground is CosTileBorderDrawable) {
                view.foreground = null
            }
            view.setTag(R.id.inv_cos_border_listener, null)
            return
        }

        val density = view.resources.displayMetrics.density
        val existing = view.foreground as? CosTileBorderDrawable
        val drawable = existing ?: CosTileBorderDrawable(density).also { view.foreground = it }
        drawable.setDensity(density)
        drawable.setLightMode(!isNightMode(view.context))

        val r = if (cornerRadiusPx >= 0f) {
            cornerRadiusPx
        } else {
            val minSide = minOf(view.width, view.height)
            if (minSide > 0) minSide / 2f else 999f * density
        }
        drawable.setCornerRadius(r)

        if (cornerRadiusPx < 0f && view.getTag(R.id.inv_cos_border_listener) == null) {
            val l = View.OnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                (v.foreground as? CosTileBorderDrawable)?.let { d ->
                    if (v.getTag(R.id.inv_cos_border_listener) != null) {
                        val minSide = minOf(v.width, v.height)
                        if (minSide > 0) {
                            d.setCornerRadius(minSide / 2f)
                        }
                    }
                }
            }
            view.setTag(R.id.inv_cos_border_listener, l)
            view.addOnLayoutChangeListener(l)
        } else if (cornerRadiusPx >= 0f) {
            view.setTag(R.id.inv_cos_border_listener, null)
        }
    }

    /**
     * Resolves corner radius in px (`-1f` means pill / full-circle half-min-dimension).
     */
    fun attachCosSpotLight(clickTarget: View?, body: View?, enabled: Boolean) {
        if (clickTarget == null) return
        val marker = R.id.inv_spot_listener
        if (!enabled) {
            if (clickTarget.getTag(marker) != null) {
                clickTarget.setOnTouchListener(null)
                clickTarget.setTag(marker, null)
            }
            (body?.foreground as? CosTileBorderDrawable)?.clearSpotLight()
            return
        }
        if (clickTarget.getTag(marker) != null) return
        val density = clickTarget.resources.displayMetrics.density
        val startR = 28f * density
        val endR = 140f * density
        val state = FloatArray(3)
        val update = {
            val d = body?.foreground as? CosTileBorderDrawable
            val r = startR + (endR - startR) * state[2]
            d?.setSpotLight(state[0], state[1], r, state[2])
        }
        val listener = View.OnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    state[0] = event.x
                    state[1] = event.y
                    ValueAnimator.ofFloat(state[2], 1f).apply {
                        duration = 220L
                        interpolator = PathInterpolator(0.2f, 0.9f, 0.25f, 1f)
                        addUpdateListener { state[2] = it.animatedValue as Float; update() }
                        start()
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    state[0] = event.x
                    state[1] = event.y
                    update()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    ValueAnimator.ofFloat(state[2], 0f).apply {
                        duration = 300L
                        interpolator = PathInterpolator(0.2f, 0.9f, 0.25f, 1f)
                        addUpdateListener { state[2] = it.animatedValue as Float; update() }
                        start()
                    }
                }
            }
            false
        }
        clickTarget.setOnTouchListener(listener)
        clickTarget.setTag(marker, listener)
    }

    fun resolveTileCornerRadiusPx(
        context: Context,
        shape: InvTileShape,
        active: Boolean,
        isWide: Boolean,
        perTileSquare: Boolean
    ): Float {
        if (perTileSquare) {
            return dp(context, if (isWide) 14f else 8f)
        }
        return when (shape) {
            InvTileShape.PILL -> -1f
            InvTileShape.ROUNDED_SQUARE -> dp(context, 14f)
            InvTileShape.DYNAMIC -> if (active) -1f else dp(context, 14f)
            InvTileShape.DYNAMIC_INVERTED -> if (active) dp(context, 14f) else -1f
        }
    }

    fun resolveSolidTileOffColor(context: Context): Int {
        if (isNightMode(context)) {
            return ContextCompat.getColor(context, R.color.inv_tile_bg_off)
        }
        // In light mode without blur/translucent/edge-light, solid tiles sit on #E6EAF0 or
        // colorSurfaceHeader (#E1E3E5), whereas inv_tile_bg_off (neutral1_50) blends in; use
        // crisp white so tiles and tracks remain clearly visible.
        return Color.WHITE
    }

    fun resolveTileSurfaceColors(
        context: Context,
        config: InvPanelConfig,
        active: Boolean,
        unavailable: Boolean = false
    ): TileVisualColors {
        val night = isNightMode(context)
        val glass = config.translucentTiles
        val accent = ContextCompat.getColor(context, R.color.inv_tile_bg_on)
        val onAccent = ContextCompat.getColor(context, R.color.inv_text_on_accent)
        val primaryText = ContextCompat.getColor(context, R.color.inv_text_primary)
        val secondaryText = ContextCompat.getColor(context, R.color.inv_text_secondary)
        val solidOff = resolveSolidTileOffColor(context)

        val inactiveBg = when {
            glass && night -> if (config.cosTileBorder || config.tileSpotlight) 0x24FFFFFF else 0x2EFFFFFF
            glass && !night -> if (config.cosTileBorder || config.tileSpotlight) 0x66FFFFFF else 0x99FFFFFF.toInt()
            else -> solidOff
        }

        if (unavailable) {
            return TileVisualColors(
                fillStart = inactiveBg,
                fillEnd = inactiveBg,
                isGradient = false,
                strokeOnly = false,
                strokeColor = 0,
                iconColor = ContextCompat.getColor(context, R.color.inv_icon_unavailable),
                titleColor = secondaryText,
                subtitleColor = secondaryText
            )
        }

        if (!active) {
            return TileVisualColors(
                fillStart = inactiveBg,
                fillEnd = inactiveBg,
                isGradient = false,
                strokeOnly = false,
                strokeColor = 0,
                iconColor = ContextCompat.getColor(context, R.color.inv_icon_primary),
                titleColor = primaryText,
                subtitleColor = secondaryText
            )
        }

        val useGradient = config.gradientEnabled && !config.gradientSliderOnly
        val (gStart, gEnd) = if (useGradient) resolveGradientPair(context, config) else (accent to accent)

        if (config.iconOnlyActiveColor) {
            return TileVisualColors(
                fillStart = inactiveBg,
                fillEnd = inactiveBg,
                isGradient = false,
                strokeOnly = false,
                strokeColor = 0,
                iconColor = gStart,
                titleColor = primaryText,
                subtitleColor = secondaryText
            )
        }

        if (config.tileStrokeStyle) {
            return TileVisualColors(
                fillStart = inactiveBg,
                fillEnd = inactiveBg,
                isGradient = false,
                strokeOnly = true,
                strokeColor = gStart,
                strokeEndColor = gEnd,
                iconColor = primaryText,
                titleColor = primaryText,
                subtitleColor = secondaryText
            )
        }

        val contentColor = if (useGradient) pickContrastForeground(gStart, gEnd) else onAccent
        return TileVisualColors(
            fillStart = gStart,
            fillEnd = gEnd,
            isGradient = useGradient,
            strokeOnly = false,
            strokeColor = 0,
            iconColor = contentColor,
            titleColor = contentColor,
            subtitleColor = withAlpha(contentColor, 0.85f)
        )
    }

    fun dynamicPaletteSignature(context: Context): String {
        val accent = ContextCompat.getColor(context, R.color.inv_tile_bg_on)
        val primary = ContextCompat.getColor(context, R.color.inv_text_primary)
        return "$accent:$primary:${isNightMode(context)}"
    }

    /**
     * ColorOS frosted glass tile colors:
     * - Dark mode: active small circle is frosted white with accent icon; wide pill stays glass
     *   with a solid white icon chip + accent icon.
     * - Light mode: active small circle and active wide-pill chip fill with dynamic Monet accent
     *   and a crisp white icon, while inactive surfaces stay frosted light glass with dynamic ink.
     */
    fun resolveColorOsTileColors(
        context: Context,
        active: Boolean,
        isWide: Boolean,
        unavailable: Boolean = false,
        tileSpec: String? = null,
        translucent: Boolean = isGlassBlurActive(context)
    ): TileVisualColors {
        val night = isNightMode(context)
        val fgOff = ContextCompat.getColor(context, R.color.inv_text_primary)
        val subOff = ContextCompat.getColor(context, R.color.inv_text_secondary)
        val accent = resolveColorOsSemanticAccent(night, tileSpec)
        val glass = if (translucent) {
            if (night) 0x24FFFFFF else 0x66FFFFFF
        } else {
            resolveSolidTileOffColor(context)
        }
        if (unavailable) {
            return TileVisualColors(
                fillStart = glass,
                fillEnd = glass,
                isGradient = false,
                strokeOnly = false,
                strokeColor = 0,
                iconColor = withAlpha(fgOff, 0.45f),
                titleColor = withAlpha(fgOff, 0.50f),
                subtitleColor = withAlpha(subOff, 0.45f)
            )
        }
        if (isWide) {
            val activeChipIcon = if (night) accent else Color.WHITE
            return TileVisualColors(
                fillStart = glass,
                fillEnd = glass,
                isGradient = false,
                strokeOnly = false,
                strokeColor = 0,
                iconColor = if (active) activeChipIcon else fgOff,
                titleColor = fgOff,
                subtitleColor = subOff
            )
        }
        return if (active) {
            val circleFill = if (night) 0xF2FFFFFF.toInt() else accent
            val circleIcon = if (night) accent else Color.WHITE
            TileVisualColors(
                fillStart = circleFill,
                fillEnd = circleFill,
                isGradient = false,
                strokeOnly = false,
                strokeColor = 0,
                iconColor = circleIcon,
                titleColor = fgOff,
                subtitleColor = subOff
            )
        } else {
            TileVisualColors(
                fillStart = glass,
                fillEnd = glass,
                isGradient = false,
                strokeOnly = false,
                strokeColor = 0,
                iconColor = fgOff,
                titleColor = fgOff,
                subtitleColor = subOff
            )
        }
    }

    /** Circular icon chip for ColorOS wide pills: white/accent when active, subtle disc when off. */
    fun colorOsChipDrawable(context: Context, active: Boolean, tileSpec: String? = null): Drawable {
        val night = isNightMode(context)
        val fill = when {
            active && night -> 0xFFFFFFFF.toInt()
            active -> resolveColorOsSemanticAccent(night, tileSpec)
            night -> 0x47FFFFFF
            else -> 0x0F000000
        }
        return GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(fill)
        }
    }

    fun resolveGradientPair(context: Context, config: InvPanelConfig): Pair<Int, Int> {
        val primary = ContextCompat.getColor(context, R.color.inv_tile_bg_on)
        if (config.gradientAutoStyle == 1) {
            val secondary = ContextCompat.getColor(
                context,
                if (isNightMode(context)) android.R.color.system_accent2_200
                else android.R.color.system_accent2_600
            )
            return primary to secondary
        }
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(primary, hsl)
        val light = hsl.copyOf().also { it[2] = (it[2] + 0.16f).coerceIn(0f, 1f) }
        val dark = hsl.copyOf().also { it[2] = (it[2] - 0.16f).coerceIn(0f, 1f) }
        return ColorUtils.HSLToColor(light) to ColorUtils.HSLToColor(dark)
    }

    fun pickContrastForeground(startColor: Int, endColor: Int): Int {
        val samples = (0..4).map { ColorUtils.blendARGB(startColor, endColor, it / 4f) }
        val blackContrast = samples.minOf { ColorUtils.calculateContrast(Color.BLACK, it) }
        val whiteContrast = samples.minOf { ColorUtils.calculateContrast(Color.WHITE, it) }
        return if (whiteContrast >= blackContrast) Color.WHITE else Color.BLACK
    }

    fun buildTileDrawable(
        context: Context,
        colors: TileVisualColors,
        cornerRadiusPx: Float,
        rotationDeg: Int
    ): Drawable {
        return InvTileDrawable(
            fillStart = colors.fillStart,
            fillEnd = colors.fillEnd,
            isGradient = colors.isGradient,
            strokeWidthPx = if (colors.strokeOnly) dp(context, 2.0f) else 0f,
            strokeStart = colors.strokeColor,
            strokeEnd = colors.strokeEndColor,
            cornerRadiusPx = cornerRadiusPx,
            rotationDeg = rotationDeg
        )
    }

    fun buildFlatSliderTrackDrawable(
        context: Context,
        config: InvPanelConfig,
        cornerRadiusPx: Float
    ): Drawable {
        val night = isNightMode(context)
        val trackColor = when {
            config.translucentTiles && night -> if (config.cosTileBorder || config.tileSpotlight) 0x24FFFFFF else 0x2EFFFFFF
            config.translucentTiles && !night -> if (config.cosTileBorder || config.tileSpotlight) 0x66FFFFFF else 0x99FFFFFF.toInt()
            !night && config.cosTileBorder -> 0xFFD5DCE8.toInt()
            else -> resolveSolidTileOffColor(context)
        }
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(trackColor)
            cornerRadius = if (cornerRadiusPx < 0f) dp(context, 999f) else cornerRadiusPx
        }
    }

    fun buildSliderFillDrawable(
        context: Context,
        config: InvPanelConfig,
        vertical: Boolean,
        cornerRadiusPx: Float,
        flatCut: Boolean
    ): Drawable {
        val colorOs = config.cosTileBorder
        val accent = ContextCompat.getColor(context, R.color.inv_tile_bg_on)
        val useGradient = !colorOs && config.gradientEnabled
        val (gStart, gEnd) = if (useGradient) {
            resolveGradientPair(context, config)
        } else {
            accent to accent
        }
        val fillStart = if (colorOs) 0xF7FFFFFF.toInt() else gStart
        val fillEnd = if (colorOs) 0xF7FFFFFF.toInt() else gEnd
        val rot = (config.gradientRotation + if (vertical) 90 else 0) % 360
        val effectiveCorner = if (flatCut) 0f else cornerRadiusPx
        val radii = when {
            flatCut -> floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)
            vertical -> {
                val r = if (effectiveCorner < 0f) dp(context, 999f) else effectiveCorner
                if (colorOs) {
                    floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
                } else {
                    floatArrayOf(0f, 0f, 0f, 0f, r, r, r, r)
                }
            }
            else -> {
                val r = if (effectiveCorner < 0f) dp(context, 999f) else effectiveCorner
                floatArrayOf(r, r, 0f, 0f, 0f, 0f, r, r)
            }
        }
        return InvTileDrawable(
            fillStart = fillStart,
            fillEnd = fillEnd,
            isGradient = useGradient,
            strokeWidthPx = if (config.sliderStrokeStyle) dp(context, 2f) else 0f,
            strokeStart = gStart,
            strokeEnd = gEnd,
            cornerRadiusPx = if (flatCut) 0f else effectiveCorner,
            rotationDeg = rot,
            explicitRadii = radii,
            strokeOnlyFillTransparent = false
        )
    }

    fun dp(context: Context, dpValue: Float): Float =
        dpValue * context.resources.displayMetrics.density

    /**
     * Styles SystemUI dialogs (Internet, Bluetooth, etc.) with a frosted surface and ColorOS
     * specular border that integrates cleanly with DialogLaunchAnimator.
     */
    @JvmStatic
    fun applyDialogSurface(dialog: Dialog) {
        val context = dialog.context
        if (!TileUtils.isInvQsEnabled(context)) return
        val window = dialog.window ?: return
        val attrs = window.attributes
        if (dialog.javaClass.name.contains("GlobalActions")
            || (attrs.width == WindowManager.LayoutParams.MATCH_PARENT
                && attrs.height == WindowManager.LayoutParams.MATCH_PARENT)
        ) {
            return
        }
        val night = isNightMode(context)
        val config = InvPanelConfig(context)
        window.setDimAmount(if (night) 0.44f else 0.32f)
        if (config.qsGlassBlur && CrossWindowBlurListeners.getInstance().isCrossWindowBlurEnabled()) {
            val blurPx = getGlassBlurMaxRadiusPx(context)
            window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
            window.attributes = window.attributes.apply {
                blurBehindRadius = blurPx
            }
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
        }
        // Clear DecorView background blur so DialogLaunchAnimator's MATCH_PARENT DecorView
        // does not render a secondary rectangular blur frame behind the dialog card.
        window.setBackgroundBlurRadius(0)

        val cornerPx = dp(context, 28f)
        val fillColor = if (config.translucentTiles) {
            if (night) 0xAA191B20.toInt() else 0xCCF5F7FA.toInt()
        } else {
            ContextCompat.getColor(context, R.color.inv_panel_settings_sheet_background)
        }
        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(fillColor)
            cornerRadius = cornerPx
        }
        // Keep DecorView's default ViewOutlineProvider.BACKGROUND without clipping DecorView:
        // DialogLaunchAnimator transfers decorView.background to dialogContentWithBackground
        // and expands DecorView to MATCH_PARENT, so a custom Outline on DecorView would cast
        // a fullscreen rectangular shadow/border frame around the screen edges.
        window.decorView.outlineProvider = ViewOutlineProvider.BACKGROUND
        window.decorView.clipToOutline = false
        window.decorView.background = if (config.tileSpotlight) {
            val rim = CosTileBorderDrawable(context.resources.displayMetrics.density).apply {
                setLightMode(!night)
                setCornerRadius(cornerPx)
            }
            LayerDrawable(arrayOf(bg, rim))
        } else {
            bg
        }
    }

    /** Refines SystemUI dialog header dividers into subtle translucent hairlines. */
    @JvmStatic
    fun applyDialogDivider(context: Context, divider: View?) {
        if (divider == null || !TileUtils.isInvQsEnabled(context)) return
        divider.layoutParams = divider.layoutParams.apply {
            height = dp(context, 1.5f).roundToInt().coerceAtLeast(2)
        }
        divider.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(if (isNightMode(context)) 0x26FFFFFF else 0x1A000000)
            cornerRadius = dp(context, 1f)
        }
    }

    @JvmStatic
    fun isNightMode(context: Context): Boolean {
        val uiMode = context.resources.configuration.uiMode
        return (uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
    }

    fun withAlpha(color: Int, alphaFraction: Float): Int {
        val alpha = (alphaFraction.coerceIn(0f, 1f) * 255f).toInt()
        return (color and 0x00FFFFFF) or (alpha shl 24)
    }

    fun blendColors(from: Int, to: Int, ratio: Float): Int {
        val r = ratio.coerceIn(0f, 1f)
        val inv = 1f - r
        val a = (Color.alpha(from) * inv + Color.alpha(to) * r).toInt()
        val red = (Color.red(from) * inv + Color.red(to) * r).toInt()
        val g = (Color.green(from) * inv + Color.green(to) * r).toInt()
        val b = (Color.blue(from) * inv + Color.blue(to) * r).toInt()
        return Color.argb(a, red, g, b)
    }

    data class TileVisualColors(
        val fillStart: Int,
        val fillEnd: Int,
        val isGradient: Boolean,
        val strokeOnly: Boolean,
        val strokeColor: Int,
        val strokeEndColor: Int = strokeColor,
        val iconColor: Int,
        val titleColor: Int,
        val subtitleColor: Int
    )

    /**
     * Drawable rendering rounded-rect fills (solid or arbitrarily rotated linear gradient),
     * optional crisp inset accent/gradient stroke, and exact Outline for `clipToOutline`.
     */
    class InvTileDrawable(
        private val fillStart: Int,
        private val fillEnd: Int,
        private val isGradient: Boolean,
        private val strokeWidthPx: Float,
        private val strokeStart: Int,
        private val strokeEnd: Int,
        private val cornerRadiusPx: Float,
        private val rotationDeg: Int,
        private val explicitRadii: FloatArray? = null,
        private val strokeOnlyFillTransparent: Boolean = false
    ) : Drawable() {

        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val path = Path()
        private val strokePath = Path()
        private val rectF = RectF()
        private var dirty = true
        private var resolvedRadius = 0f
        private var drawableAlpha = 255

        override fun onBoundsChange(bounds: Rect) {
            dirty = true
        }

        private fun applyPaintAlphas() {
            fillPaint.alpha = if (isGradient) {
                drawableAlpha
            } else {
                (Color.alpha(fillStart) * drawableAlpha / 255f).roundToInt().coerceIn(0, 255)
            }
            if (strokeWidthPx > 0f) {
                strokePaint.alpha = if (strokeStart != strokeEnd) {
                    drawableAlpha
                } else {
                    (Color.alpha(strokeStart) * drawableAlpha / 255f).roundToInt().coerceIn(0, 255)
                }
            }
        }

        private fun rebuild(bounds: Rect) {
            val w = bounds.width().toFloat()
            val h = bounds.height().toFloat()
            resolvedRadius = if (cornerRadiusPx < 0f) minOf(w, h) / 2f else cornerRadiusPx
            rectF.set(bounds)
            path.reset()
            if (explicitRadii != null) {
                path.addRoundRect(rectF, explicitRadii, Path.Direction.CW)
            } else {
                path.addRoundRect(rectF, resolvedRadius, resolvedRadius, Path.Direction.CW)
            }
            if (isGradient) {
                fillPaint.shader = buildShader(w, h, fillStart, fillEnd, rotationDeg, bounds.left.toFloat(), bounds.top.toFloat())
            } else {
                fillPaint.shader = null
                fillPaint.color = fillStart
            }
            if (strokeWidthPx > 0f) {
                val inset = strokeWidthPx / 2f
                val sRect = RectF(rectF).apply { inset(inset, inset) }
                strokePath.reset()
                if (explicitRadii != null) {
                    val insetRadii = FloatArray(8) { idx -> (explicitRadii[idx] - inset).coerceAtLeast(0f) }
                    strokePath.addRoundRect(sRect, insetRadii, Path.Direction.CW)
                } else {
                    val sr = (resolvedRadius - inset).coerceAtLeast(0f)
                    strokePath.addRoundRect(sRect, sr, sr, Path.Direction.CW)
                }
                strokePaint.strokeWidth = strokeWidthPx
                if (strokeStart != strokeEnd) {
                    strokePaint.shader = buildShader(w, h, strokeStart, strokeEnd, rotationDeg, bounds.left.toFloat(), bounds.top.toFloat())
                } else {
                    strokePaint.shader = null
                    strokePaint.color = strokeStart
                }
            }
            applyPaintAlphas()
            dirty = false
        }

        private fun buildShader(
            w: Float,
            h: Float,
            c0: Int,
            c1: Int,
            deg: Int,
            ox: Float,
            oy: Float
        ): LinearGradient {
            val rad = Math.toRadians(deg.toDouble())
            val dx = cos(rad).toFloat()
            val dy = sin(rad).toFloat()
            val extent = (abs(w * dx) + abs(h * dy)).coerceAtLeast(1f)
            val cx = ox + w / 2f
            val cy = oy + h / 2f
            val half = extent / 2f
            return LinearGradient(
                cx - dx * half, cy - dy * half,
                cx + dx * half, cy + dy * half,
                c0, c1, Shader.TileMode.CLAMP
            )
        }

        override fun draw(canvas: Canvas) {
            val b = bounds
            if (b.isEmpty) return
            if (dirty) rebuild(b)
            if (!strokeOnlyFillTransparent) {
                canvas.drawPath(path, fillPaint)
            }
            if (strokeWidthPx > 0f) {
                canvas.drawPath(strokePath, strokePaint)
            }
        }

        override fun getOutline(outline: Outline) {
            val b = bounds
            if (b.isEmpty) return
            val r = if (cornerRadiusPx < 0f) minOf(b.width(), b.height()) / 2f else cornerRadiusPx
            outline.setRoundRect(b, r)
        }

        override fun setAlpha(alpha: Int) {
            val clamped = alpha.coerceIn(0, 255)
            if (drawableAlpha != clamped) {
                drawableAlpha = clamped
                applyPaintAlphas()
                invalidateSelf()
            }
        }

        override fun getAlpha(): Int = drawableAlpha

        override fun setColorFilter(colorFilter: ColorFilter?) {
            fillPaint.colorFilter = colorFilter
            strokePaint.colorFilter = colorFilter
            invalidateSelf()
        }

        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }
}
