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
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Typeface
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.provider.Settings
import android.text.TextUtils
import android.util.AttributeSet
import android.util.Base64
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.roundToInt

/** TextView that keeps horizontal marquee active while visible without stealing focus. */
class InvMarqueeTextView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : TextView(context, attrs, defStyleAttr) {

    init {
        ellipsize = TextUtils.TruncateAt.END
        marqueeRepeatLimit = 0
        setSingleLine(true)
        isHorizontalFadingEdgeEnabled = false
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isSelected = false
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        isSelected = false
    }

    override fun isFocused(): Boolean = false
}

/** ImageView supporting static images and animated GIF/WebP from custom InvQs settings. */
class InvGifImageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : ImageView(context, attrs, defStyleAttr) {

    private var currentSpec: String? = null
    private var currentAnimate: Boolean = false
    private var activeAnimated: AnimatedImageDrawable? = null

    fun loadFromSettings(): Boolean {
        val resolver = context.contentResolver
        val spec = Settings.System.getStringForUser(
            resolver,
            "invos_qs_custom_image",
            UserHandle.USER_CURRENT
        )?.trim().orEmpty()
        val animate = Settings.System.getIntForUser(
            resolver,
            "invos_qs_custom_gif_animate",
            0,
            UserHandle.USER_CURRENT
        ) != 0
        val alphaInt = Settings.System.getIntForUser(
            resolver,
            "invos_qs_custom_image_alpha",
            255,
            UserHandle.USER_CURRENT
        ).coerceIn(0, 255)
        imageAlpha = alphaInt

        if (spec.isEmpty()) {
            clearImage()
            return false
        }
        if (spec == currentSpec && animate == currentAnimate && drawable != null) {
            updateAnimationState()
            return true
        }

        currentSpec = spec
        currentAnimate = animate
        stopAnimation()

        val loadedDrawable = decodeSpecDrawable(spec, animate)
        if (loadedDrawable != null) {
            setImageDrawable(loadedDrawable)
            if (loadedDrawable is AnimatedImageDrawable) {
                activeAnimated = loadedDrawable
                updateAnimationState()
            }
            return true
        }
        clearImage()
        return false
    }

    fun clearImage() {
        stopAnimation()
        currentSpec = null
        setImageDrawable(null)
        try {
            val cached = File(context.filesDir, CACHE_FILE_NAME)
            if (cached.exists()) cached.delete()
            context.getSharedPreferences(PREFS_CACHE, Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_CACHED_SPEC)
                .apply()
        } catch (_: Throwable) {
        }
    }

    private fun decodeSpecDrawable(spec: String, animate: Boolean): Drawable? {
        return try {
            if (spec.startsWith("data:image/")) {
                val b64 = spec.substringAfter("base64,", "")
                if (b64.isEmpty()) return null
                val bytes = Base64.decode(b64, Base64.DEFAULT)
                return if (animate) {
                    ImageDecoder.decodeDrawable(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
                        val maxDim = 720
                        val w = info.size.width
                        val h = info.size.height
                        if (w > maxDim || h > maxDim) {
                            decoder.setTargetSampleSize(maxOf(w / maxDim, h / maxDim, 1))
                        }
                    }
                } else {
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let {
                        android.graphics.drawable.BitmapDrawable(resources, it)
                    }
                }
            }

            val sourceFile = if (spec.startsWith("content://") || spec.startsWith("file://")) {
                cacheUriLocally(spec)
            } else {
                File(spec).takeIf { it.exists() }
            }

            val source = when {
                sourceFile != null && sourceFile.exists() -> ImageDecoder.createSource(sourceFile)
                spec.startsWith("content://") || spec.startsWith("file://") ->
                    ImageDecoder.createSource(context.contentResolver, Uri.parse(spec))
                else -> return null
            }
            if (animate) {
                ImageDecoder.decodeDrawable(source) { decoder, info, _ ->
                    val maxDim = 720
                    val w = info.size.width
                    val h = info.size.height
                    if (w > maxDim || h > maxDim) {
                        decoder.setTargetSampleSize(maxOf(w / maxDim, h / maxDim, 1))
                    } else {
                        decoder.setTargetSampleSize(1)
                    }
                }
            } else {
                val bitmap: Bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    val maxDim = 720
                    val w = info.size.width
                    val h = info.size.height
                    if (w > maxDim || h > maxDim) {
                        val scale = maxOf(w / maxDim, h / maxDim, 1)
                        decoder.setTargetSampleSize(scale)
                    }
                }
                android.graphics.drawable.BitmapDrawable(resources, bitmap)
            }
        } catch (_: Throwable) {
            try {
                val cached = File(context.filesDir, CACHE_FILE_NAME)
                val fallbackFile = if (cached.exists()) cached else File(spec)
                if (fallbackFile.exists()) {
                    BitmapFactory.decodeFile(fallbackFile.absolutePath)?.let {
                        android.graphics.drawable.BitmapDrawable(resources, it)
                    }
                } else {
                    null
                }
            } catch (_: Throwable) {
                null
            }
        }
    }

    private fun cacheUriLocally(spec: String): File? {
        val prefs = context.getSharedPreferences(PREFS_CACHE, Context.MODE_PRIVATE)
        val cachedFile = File(context.filesDir, CACHE_FILE_NAME)
        if (prefs.getString(KEY_CACHED_SPEC, null) == spec && cachedFile.exists() && cachedFile.length() > 0L) {
            return cachedFile
        }
        return try {
            val uri = Uri.parse(spec)
            val tmpFile = File(context.filesDir, "$CACHE_FILE_NAME.tmp")
            val copied = context.contentResolver.openInputStream(uri)?.use { input ->
                tmpFile.outputStream().use { output ->
                    input.copyTo(output)
                }
                true
            } ?: false
            if (copied && tmpFile.exists() && tmpFile.length() > 0L) {
                if (cachedFile.exists()) cachedFile.delete()
                tmpFile.renameTo(cachedFile)
                prefs.edit().putString(KEY_CACHED_SPEC, spec).apply()
                cachedFile
            } else {
                tmpFile.delete()
                cachedFile.takeIf { it.exists() }
            }
        } catch (_: Throwable) {
            cachedFile.takeIf { it.exists() }
        }
    }

    companion object {
        private const val PREFS_CACHE = "inv_custom_image_cache_prefs"
        private const val KEY_CACHED_SPEC = "cached_spec"
        private const val CACHE_FILE_NAME = "invqs_custom_image_cache"
    }

    private fun updateAnimationState() {
        val anim = activeAnimated ?: return
        if (isAttachedToWindow && isShown && currentAnimate) {
            if (!anim.isRunning) anim.start()
        } else {
            if (anim.isRunning) anim.stop()
        }
    }

    private fun stopAnimation() {
        activeAnimated?.let {
            if (it.isRunning) it.stop()
        }
        activeAnimated = null
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateAnimationState()
    }

    override fun onDetachedFromWindow() {
        stopAnimation()
        super.onDetachedFromWindow()
    }
}

/**
 * Displays floating pill feedback inside NotificationShadeWindowView (above QS scrim/tiles)
 * so system TYPE_TOAST windows are never hidden behind the expanded notification shade.
 */
internal object InvQsBanner {
    private const val BANNER_TAG = "inv_qs_inline_banner"
    private const val DISMISS_DELAY_MS = 2300L
    private val mainHandler = Handler(Looper.getMainLooper())
    private var hideRunnable: Runnable? = null

    fun show(anchor: View?, message: CharSequence, isError: Boolean = true) {
        if (anchor == null) return
        val host = anchor.rootView as? ViewGroup
        if (host == null || !anchor.isAttachedToWindow) {
            Toast.makeText(anchor.context, message, Toast.LENGTH_SHORT).show()
            return
        }

        hideRunnable?.let { mainHandler.removeCallbacks(it) }
        val ctx = anchor.context
        val density = ctx.resources.displayMetrics.density
        val isDark = (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

        val existing = host.findViewWithTag<TextView>(BANNER_TAG)
        val banner = existing ?: TextView(ctx).apply {
            tag = BANNER_TAG
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create("google-sans-medium", Typeface.NORMAL)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            val padH = (18f * density).roundToInt()
            val padV = (10f * density).roundToInt()
            setPadding(padH, padV, padH, padV)
            elevation = 28f * density
        }

        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 24f * density
            if (isError) {
                setColor(if (isDark) Color.argb(238, 153, 27, 27) else Color.argb(242, 185, 28, 28))
                setStroke((1.1f * density).roundToInt().coerceAtLeast(1), Color.argb(145, 252, 165, 165))
            } else {
                setColor(if (isDark) Color.argb(236, 38, 41, 50) else Color.argb(244, 255, 255, 255))
                setStroke(
                    (1f * density).roundToInt().coerceAtLeast(1),
                    if (isDark) Color.argb(82, 255, 255, 255) else Color.argb(38, 0, 0, 0)
                )
            }
        }
        banner.background = bg
        banner.setTextColor(
            if (isError || isDark) Color.WHITE else Color.rgb(17, 24, 39)
        )
        banner.text = message

        val topInset = host.rootWindowInsets
            ?.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout())
            ?.top
            ?: (28f * density).roundToInt()
        val lp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL
        ).apply {
            val horizMargin = (20f * density).roundToInt()
            topMargin = topInset + (14f * density).roundToInt()
            marginStart = horizMargin
            marginEnd = horizMargin
        }
        if (banner.parent !== host) {
            (banner.parent as? ViewGroup)?.removeView(banner)
            host.addView(banner, lp)
        } else {
            banner.layoutParams = lp
            banner.bringToFront()
        }

        banner.animate().cancel()
        if (existing == null) {
            banner.alpha = 0f
            banner.translationY = -10f * density
            banner.scaleX = 0.95f
            banner.scaleY = 0.95f
        }
        banner.animate()
            .alpha(1f)
            .translationY(0f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(180L)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction(null)
            .start()

        val dismissTask = Runnable {
            banner.animate().cancel()
            banner.animate()
                .alpha(0f)
                .translationY(-8f * density)
                .setDuration(180L)
                .withEndAction {
                    (banner.parent as? ViewGroup)?.removeView(banner)
                }
                .start()
        }
        hideRunnable = dismissTask
        mainHandler.postDelayed(dismissTask, DISMISS_DELAY_MS)
    }

    fun dismiss(anchor: View?) {
        hideRunnable?.let { mainHandler.removeCallbacks(it) }
        hideRunnable = null
        val host = anchor?.rootView as? ViewGroup ?: return
        val existing = host.findViewWithTag<View>(BANNER_TAG) ?: return
        existing.animate().cancel()
        host.removeView(existing)
    }
}
