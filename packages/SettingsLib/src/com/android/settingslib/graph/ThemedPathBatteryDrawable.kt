/*
 * Copyright (C) 2026 ArrowOS
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file
 * except in compliance with the License. You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software distributed under the
 * License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied. See the License for the specific language governing
 * permissions and limitations under the License.
 */

package com.android.settingslib.graph

import android.content.Context
import android.content.res.Resources
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.util.PathParser
import android.util.TypedValue
import com.android.settingslib.R
import com.android.settingslib.Utils

/**
 * Shared path-driven dual-tone battery drawable backing Evolution X custom battery styles
 * (One UI 7, Heart, Smiley, FaintUI, Battery Inverter).
 */
class ThemedPathBatteryDrawable(
    private val context: Context,
    frameColor: Int,
    private val style: Style,
) : Drawable() {

    enum class Style(
        val viewportWidth: Float,
        val viewportHeight: Float,
        val offsetX: Float,
        val offsetY: Float,
        val horizontalFill: Boolean,
        val drawInsidePercent: Boolean,
        val perimeterPathData: String,
        val boltPathData: String,
    ) {
        ONEUI7(
            viewportWidth = 24f,
            viewportHeight = 12f,
            offsetX = 0f,
            offsetY = 0f,
            horizontalFill = true,
            drawInsidePercent = true,
            perimeterPathData =
                "M6,0 C2.69,0 0,2.69 0,6 C0,9.31 2.69,12 6,12 L18,12 C21.31,12 24,9.31 24,6 C24,2.69 21.31,0 18,0 L6,0 Z",
            boltPathData =
                "M19.96,5.25L21.91,5.25Q22.43,5.31,22.10,5.77L18.69,9.77C18.39,10.06,17.81,9.87,18.10,9.18L19.04,6.75L17.09,6.75Q16.57,6.69,16.90,6.23L20.31,2.23C20.61,1.94,21.19,2.13,20.90,2.82L19.96,5.25z",
        ),
        HEART(
            viewportWidth = 12f,
            viewportHeight = 12f,
            offsetX = -6f,
            offsetY = 0.14f,
            horizontalFill = false,
            drawInsidePercent = false,
            perimeterPathData =
                "M12.00,11.38Q11.65,11.38,11.43,11.15L8.10,7.80C7.30,6.96,6.72,6.41,6.72,4.78C6.99,1.36,10.13,0.34,12.00,2.89C13.87,0.34,17.01,1.36,17.28,4.78C17.28,6.41,16.70,6.96,15.90,7.80L12.57,11.15Q12.35,11.38,12.00,11.38z",
            boltPathData =
                "M12.00,7.67Q12.09,7.67,12.14,7.61L12.98,6.77C13.18,6.55,13.32,6.42,13.33,6.01C13.26,5.15,12.47,4.89,12.00,5.53C11.53,4.89,10.74,5.15,10.67,6.01C10.68,6.42,10.82,6.55,11.02,6.77L11.86,7.61Q11.91,7.67,12.00,7.67z",
        ),
        SMILEY(
            viewportWidth = 24f,
            viewportHeight = 13f,
            offsetX = 0f,
            offsetY = 0f,
            horizontalFill = true,
            drawInsidePercent = false,
            perimeterPathData =
                "M2.94079,0L18.23685,0A2.94079,3.31678,0,0,1,21.17763,3.31678L21.17763,9.68322A2.94079,3.31678,0,0,1,18.23685,13L2.94079,13A2.94079,3.31678,0,0,1,0,9.68322L0,3.31678A2.94079,3.31678,0,0,1,2.94079,0ZM0.96711,3.31678L0.96711,9.72774A1.97368,2.22603,0,0,0,2.94079,11.95377L18.23685,11.95377A1.97368,2.22603,0,0,0,20.23027,9.72774L20.23027,3.31678A1.97368,2.22603,0,0,0,18.23685,1.09075L2.94079,1.09075A1.97368,2.22603,0,0,0,0.96711,3.31678ZM22.12499,8.65925C24,8.52568,24,4.47432,22.12499,4.34075L22.12499,8.65925ZM1.93423,3.80651L1.93423,9.17123A1.48025,1.66952,0,0,0,3.41448,10.84075L17.76315,10.84075A1.48025,1.66952,0,0,0,19.22368,9.17123L19.22368,3.80651A1.48025,1.66952,0,0,0,17.76315,2.13699L3.41448,2.13699A1.48025,1.66952,0,0,0,1.93423,3.80651ZM5.72368,5.43151C6.25657,5.43151,6.69079,5.89897,6.69079,6.5C6.69079,7.10103,6.25657,7.59075,5.72368,7.59075C5.19079,7.59075,4.75657,7.10103,4.75657,6.5C4.75657,5.89897,5.19079,5.43151,5.72368,5.43151ZM15.33552,5.43151C15.86841,5.43151,16.30264,5.89897,16.30264,6.5C16.30264,7.10103,15.86841,7.59075,15.33552,7.59075C14.80264,7.59075,14.36841,7.10103,14.36841,6.5C14.36841,5.89897,14.80264,5.43151,15.33552,5.43151ZM11.98025,6.5C11.80264,8.68151,9.25657,8.68151,9.07895,6.5C9.13816,5.78767,9.98685,5.78767,10.04607,6.5C10.00657,7.23459,11.05264,7.23459,11.01315,6.5C11.07237,5.78767,11.92105,5.78767,11.98025,6.5Z",
            boltPathData =
                "M9.25657,5.76541L6.92763,5.74315C6.47368,5.72089,6.35527,6.41096,6.92763,6.76712L10.38159,8.85959C11.09209,9.23801,11.80264,8.52568,11.80264,7.23459L14.13159,7.25685C14.58552,7.27911,14.70393,6.58904,14.13159,6.23288L10.67763,4.14041C9.96711,3.76199,9.25657,4.47432,9.25657,5.76541",
        ),
        FAINTUI(
            viewportWidth = 24f,
            viewportHeight = 15f,
            offsetX = 0f,
            offsetY = 0f,
            horizontalFill = true,
            drawInsidePercent = false,
            perimeterPathData =
                "M3.6,0L17.9,0A3.6,3,0,0,1,21.5,3L21.5,12A3.6,3,0,0,1,17.9,15L3.6,15A3.6,3,0,0,1,0,12L0,3A3.6,3,0,0,1,3.6,0ZM12.08,3L12.08,12A0.6,0.5,0,0,0,12.68,12.5L13.48,12.5A0.6,0.5,0,0,0,14.08,12L14.08,3A0.6,0.5,0,0,0,13.48,2.5L12.68,2.5A0.6,0.5,0,0,0,12.08,3ZM8.58,3L8.58,12A0.6,0.5,0,0,0,9.18,12.5L9.98,12.5A0.6,0.5,0,0,0,10.58,12L10.58,3A0.6,0.5,0,0,0,9.98,2.5L9.18,2.5A0.6,0.5,0,0,0,8.58,3ZM4.66,3L4.66,12A0.6,0.5,0,0,0,5.26,12.5L6.06,12.5A0.6,0.5,0,0,0,6.66,12L6.66,3A0.6,0.5,0,0,0,6.06,2.5L5.26,2.5A0.6,0.5,0,0,0,4.66,3ZM21.5,10.83333L21.5,9.46667L22,9.46667Q22.5,9.46667,22.5,9.05L22.5,5.95Q22.5,5.53333,22,5.53333L21.5,5.53333L21.5,4.16667L22.5,4.16667Q24,4.16667,24,5.41667L24,9.58333Q24,10.83333,22.5,10.83333L21.5,10.83333ZM1.84,3.43333L1.84,11.56667A2.28,1.9,0,0,0,4.12,13.46667L17.22,13.46667A2.28,1.9,0,0,0,19.5,11.56667L19.5,3.43333A2.28,1.9,0,0,0,17.22,1.53333L4.12,1.53333A2.28,1.9,0,0,0,1.84,3.43333Z",
            boltPathData =
                "M12.84,6.96667L13.74,5.11667C14.12,4.46667,12.92,4.03333,12.62,4.63333L11.16,7.13333C10.8,7.76667,11.32,8.03333,12.14,8.03333L13.66,8.03333L12.76,9.88333C12.38,10.53333,13.58,10.96667,13.88,10.36667L15.34,7.86667C15.7,7.23333,15.18,6.96667,14.36,6.96667L12.84,6.96667",
        ),
        BATTERY_INVERTER(
            viewportWidth = 12f,
            viewportHeight = 12f,
            offsetX = 0f,
            offsetY = -3.4f,
            horizontalFill = false,
            drawInsidePercent = false,
            perimeterPathData =
                "M1.82,5.31L10.18,5.31A1.82 1.82 0 0 1 12.00,7.13L12.00,13.18A1.82 1.82 0 0 1 10.18,15.00L1.82,15.00A1.82 1.82 0 0 1 0.00,13.18L0.00,7.13A1.82 1.82 0 0 1 1.82,5.31zM3.62,10.76L4.27,10.76C5.00,10.76,5.00,9.55,4.27,9.55L3.62,9.55L3.62,8.88C3.62,8.12,2.44,8.12,2.44,8.88L2.44,9.55L1.79,9.55C1.06,9.55,1.06,10.76,1.79,10.76L2.44,10.76L2.44,11.43C2.44,12.18,3.62,12.18,3.62,11.43L3.62,10.76M7.18,10.15L7.18,10.15A0.61 0.61 0 0 0 7.78,10.76L10.10,10.76A0.61 0.61 0 0 0 10.71,10.15L10.71,10.15A0.61 0.61 0 0 0 10.10,9.55L7.78,9.55A0.61 0.61 0 0 0 7.18,10.15zM9.53,5.31L9.53,5.01C9.53,3.80,7.76,3.80,7.76,5.01L7.76,5.31M4.24,5.31L4.24,5.01C4.24,3.80,2.47,3.80,2.47,5.01L2.47,5.31",
            boltPathData =
                "M2.59,11.01L2.59,12.45C2.56,12.74,2.95,12.81,3.15,12.45L4.30,10.30C4.51,9.85,4.12,9.42,3.41,9.41L3.41,7.97C3.44,7.68,3.05,7.61,2.85,7.96L1.70,10.12C1.49,10.56,1.88,11.00,2.59,11.01M9.41,11.01C10.12,11.00,10.51,10.56,10.30,10.12L9.15,7.96C8.95,7.61,8.56,7.68,8.59,7.97L8.59,9.41C7.88,9.42,7.49,9.85,7.70,10.30L8.85,12.45C9.05,12.81,9.44,12.74,9.41,12.45L9.41,11.01",
        ),
    }

    private val perimeterPath = Path()
    private val scaledPerimeter = Path()
    private val perimeterBounds = RectF()
    private val boltPath = Path()
    private val scaledBolt = Path()
    private val unifiedPath = Path()
    private val textPath = Path()
    private val transformMatrix = Matrix()

    private var colorLevels: IntArray
    private var fillColor: Int = Color.WHITE
    private var levelColor: Int = Color.WHITE
    private var backgroundAlpha: Int = DEFAULT_TRACK_ALPHA
    private var batteryLevel: Int = 0
    private var intrinsicWidth: Int
    private var intrinsicHeight: Int

    var charging: Boolean = false
        set(value) {
            field = value
            levelColor = batteryColorForLevel(batteryLevel)
            postInvalidate()
        }

    var powerSaveEnabled: Boolean = false
        set(value) {
            field = value
            levelColor = batteryColorForLevel(batteryLevel)
            postInvalidate()
        }

    var showPercent: Boolean = false
        set(value) {
            field = value
            postInvalidate()
        }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = frameColor
        alpha = 255
        isDither = true
        style = Paint.Style.FILL
    }

    private val backgroundFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = frameColor
        alpha = DEFAULT_TRACK_ALPHA
        isDither = true
        style = Paint.Style.FILL
    }

    private val knockoutPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        isDither = true
        style = Paint.Style.FILL
        blendMode = BlendMode.CLEAR
    }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        isDither = true
        isSubpixelText = true
        textAlign = Paint.Align.CENTER
        typeface = getHeadlineTypeface()
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
    }

    private val invalidateRunnable = Runnable { invalidateSelf() }

    init {
        val res = context.resources
        val density = res.displayMetrics.density
        intrinsicWidth = (style.viewportWidth * density).toInt()
        intrinsicHeight = (style.viewportHeight * density).toInt()

        val levels = res.obtainTypedArray(R.array.batterymeter_color_levels)
        val colors = res.obtainTypedArray(R.array.batterymeter_color_values)
        val count = levels.length()
        colorLevels = IntArray(2 * count)
        for (i in 0 until count) {
            colorLevels[2 * i] = levels.getInt(i, 0)
            if (colors.getType(i) == TypedValue.TYPE_ATTRIBUTE) {
                colorLevels[2 * i + 1] =
                    Utils.getColorAttrDefaultColor(context, colors.getThemeAttributeId(i, 0))
            } else {
                colorLevels[2 * i + 1] = colors.getColor(i, 0)
            }
        }
        levels.recycle()
        colors.recycle()

        perimeterPath.set(PathParser.createPathFromPathData(style.perimeterPathData))
        boltPath.set(PathParser.createPathFromPathData(style.boltPathData))
        if (style.offsetX != 0f || style.offsetY != 0f) {
            perimeterPath.offset(style.offsetX, style.offsetY)
            boltPath.offset(style.offsetX, style.offsetY)
        }
    }

    private fun getHeadlineTypeface(): Typeface? {
        val sysRes = Resources.getSystem()
        val id = sysRes.getIdentifier("config_headlineFontFamilyMedium", "string", "android")
        return if (id != 0) Typeface.create(sysRes.getString(id), Typeface.BOLD) else null
    }

    override fun draw(canvas: Canvas) {
        if (bounds.isEmpty) return
        canvas.saveLayer(null, null)

        unifiedPath.set(scaledPerimeter)
        if (charging) {
            unifiedPath.op(scaledBolt, Path.Op.DIFFERENCE)
        }

        val wantsInsideText =
            style.drawInsidePercent && showPercent && (!charging || batteryLevel < 100)
        if (wantsInsideText) {
            textPath.reset()
            textPaint.textSize = bounds.height() * 0.72f
            val fm = textPaint.fontMetrics
            val cy = bounds.exactCenterY() - (fm.ascent + fm.descent) / 2f
            val cx = if (charging) bounds.width() * 0.41f else bounds.exactCenterX()
            val label = batteryLevel.toString()
            textPaint.getTextPath(label, 0, label.length, cx, cy, textPath)
            unifiedPath.op(textPath, Path.Op.DIFFERENCE)
        }

        canvas.drawPath(unifiedPath, backgroundFillPaint)

        val fillFraction =
            if (batteryLevel >= FULL_LEVEL_THRESHOLD) 1f else (batteryLevel.coerceIn(0, 100) / 100f)
        fillPaint.color = levelColor
        canvas.save()
        if (style.horizontalFill) {
            val right = perimeterBounds.left + perimeterBounds.width() * fillFraction
            canvas.clipRect(perimeterBounds.left, perimeterBounds.top, right, perimeterBounds.bottom)
        } else {
            val top = perimeterBounds.bottom - perimeterBounds.height() * fillFraction
            canvas.clipRect(perimeterBounds.left, top, perimeterBounds.right, perimeterBounds.bottom)
        }
        canvas.drawPath(unifiedPath, fillPaint)
        canvas.restore()

        if (charging) {
            canvas.drawPath(scaledBolt, knockoutPaint)
        }
        if (wantsInsideText) {
            canvas.drawPath(textPath, knockoutPaint)
        }

        canvas.restore()
    }

    private fun batteryColorForLevel(level: Int): Int {
        return when {
            charging -> CHARGING_FILL_COLOR
            powerSaveEnabled -> POWERSAVE_FILL_COLOR
            level <= CRITICAL_LEVEL -> CRITICAL_FILL_COLOR
            else -> getColorForLevel(level)
        }
    }

    private fun getColorForLevel(level: Int): Int {
        var i = 0
        while (i + 1 < colorLevels.size) {
            val thresh = colorLevels[i]
            val color = colorLevels[i + 1]
            if (level <= thresh) {
                return if (i == colorLevels.size - 2) fillColor else color
            }
            i += 2
        }
        return fillColor
    }

    fun setBatteryLevel(level: Int) {
        batteryLevel = level
        levelColor = batteryColorForLevel(level)
        invalidateSelf()
    }

    fun setColors(fgColor: Int, bgColor: Int, singleToneColor: Int) {
        fillColor = fgColor
        fillPaint.color = fillColor
        // ShadeHeaderController passes opaque/bright textColorSecondary for bgColor;
        // derive a translucent track from fgColor so unfilled portion keeps clear contrast.
        val trackColor = if (Color.alpha(bgColor) > 100) {
            (fgColor and 0x00FFFFFF) or (DEFAULT_TRACK_ALPHA shl 24)
        } else {
            bgColor
        }
        backgroundAlpha = Color.alpha(trackColor)
        backgroundFillPaint.color = trackColor
        levelColor = batteryColorForLevel(batteryLevel)
        invalidateSelf()
    }

    private fun postInvalidate() {
        unscheduleSelf(invalidateRunnable)
        scheduleSelf(invalidateRunnable, 0)
    }

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        if (bounds.isEmpty) {
            transformMatrix.setScale(1f, 1f)
        } else {
            transformMatrix.setScale(
                bounds.width() / style.viewportWidth,
                bounds.height() / style.viewportHeight,
            )
            transformMatrix.postTranslate(bounds.left.toFloat(), bounds.top.toFloat())
        }
        perimeterPath.transform(transformMatrix, scaledPerimeter)
        scaledPerimeter.computeBounds(perimeterBounds, true)
        boltPath.transform(transformMatrix, scaledBolt)
        invalidateSelf()
    }

    override fun setAlpha(alpha: Int) {
        fillPaint.alpha = alpha
        backgroundFillPaint.alpha = (alpha * backgroundAlpha) / 255
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fillPaint.colorFilter = colorFilter
        backgroundFillPaint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    override fun getIntrinsicWidth(): Int = intrinsicWidth

    override fun getIntrinsicHeight(): Int = intrinsicHeight

    companion object {
        private const val CHARGING_FILL_COLOR = 0xFF34C759.toInt()
        private const val POWERSAVE_FILL_COLOR = 0xFFFFCC0A.toInt()
        private const val CRITICAL_FILL_COLOR = 0xFFFF3B30.toInt()
        private const val CRITICAL_LEVEL = 15
        private const val FULL_LEVEL_THRESHOLD = 95
        private const val DEFAULT_TRACK_ALPHA = 85
    }
}
