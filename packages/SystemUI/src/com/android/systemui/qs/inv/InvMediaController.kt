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
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.text.format.DateUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.android.systemui.Dependency
import com.android.systemui.R
import com.android.systemui.animation.ActivityLaunchAnimator
import com.android.systemui.animation.LaunchableFrameLayout
import com.android.systemui.media.dialog.MediaOutputDialogFactory
import com.android.systemui.plugins.ActivityStarter
import com.android.systemui.statusbar.NotificationMediaManager
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/**
 * Binds `inv_item_media` dynamically across compact (1x2..1x4) and card (2x2..2x4) variants,
 * scaling controls/icons proportionally and blurring artwork off the main thread.
 */
class InvMediaController(private val context: Context) {

    private val mediaSessionManager = context.getSystemService(MediaSessionManager::class.java)
    private val notifMediaManager = Dependency.get(NotificationMediaManager::class.java)
    private val mediaOutputDialogFactory = Dependency.get(MediaOutputDialogFactory::class.java)
    private val activityStarter = Dependency.get(ActivityStarter::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val blurExecutor = Executors.newSingleThreadExecutor()

    private var rootView: View? = null
    private var currentRowSpan: Int = 2
    private var currentColSpan: Int = 2
    private var activeController: MediaController? = null
    private var lastArtwork: Bitmap? = null
    private var lastBlurredArt: Bitmap? = null
    private var lastBlurGeneration = 0
    private var lastRenderSignature: String? = null
    private var listening = false
    private var useSquareCorners = false
    private var mediaStyle: InvMediaStyle = InvMediaStyle.DEFAULT
    private var cosBorder: Boolean = false
    private var glassBlur: Boolean = false
    private var statusGlow: Boolean = false
    private var lastGlowColor: Int = 0
    private var lastGlowArtHash: Int = 0
    private var lastIsPlaying: Boolean = false
    private var wasGlowActive: Boolean = false
    private var lastLaidOutW: Int = 0
    private var lastLaidOutH: Int = 0
    private var expectedW: Int = 0
    private var expectedH: Int = 0
    private var pendingLayoutRunnable: Runnable? = null

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private var mediaBody: LaunchableFrameLayout? = null
    private var mediaContent: View? = null
    private var mediaBlurBg: ImageView? = null
    private var mediaScrim: View? = null
    private var mediaSurfaceFx: View? = null
    private var mediaArtHolder: FrameLayout? = null
    private var mediaArt: ImageView? = null
    private var mediaAppButton: View? = null
    private var mediaPlaceholderIcon: ImageView? = null
    private var mediaOutputBtn: View? = null
    private var mediaOutputIcon: ImageView? = null
    private var mediaOutputLabel: TextView? = null
    private var mediaInfo: LinearLayout? = null
    private var mediaTitle: TextView? = null
    private var mediaArtist: TextView? = null
    private var mediaTimeRow: View? = null
    private var mediaTimeStart: TextView? = null
    private var mediaTimeEnd: TextView? = null
    private var mediaSeekContainer: View? = null
    private var mediaSeekTrack: View? = null
    private var mediaSeekFill: View? = null
    private var mediaControls: FrameLayout? = null
    private var mediaPrev: ImageView? = null
    private var mediaPlay: ImageView? = null
    private var mediaNext: ImageView? = null

    private val sessionCallback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) {
            renderState()
        }

        override fun onMetadataChanged(metadata: MediaMetadata?) {
            renderState()
        }
    }

    private val activeSessionsListener =
        MediaSessionManager.OnActiveSessionsChangedListener { refreshActiveController() }

    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            renderState()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            renderState()
        }
    }

    private val periodicSyncRunnable = object : Runnable {
        override fun run() {
            if (listening) {
                refreshActiveController()
                handler.postDelayed(this, 15000L)
            }
        }
    }

    fun bind(
        view: View,
        rowSpan: Int,
        colSpan: Int,
        editMode: Boolean = false,
        square: Boolean = false,
        mediaStyle: InvMediaStyle = InvMediaStyle.DEFAULT,
        cosBorder: Boolean = false,
        glassBlur: Boolean = false,
        statusGlow: Boolean = false,
        expectedWidth: Int = 0,
        expectedHeight: Int = 0
    ) {
        rootView = view
        currentRowSpan = rowSpan
        currentColSpan = colSpan
        useSquareCorners = square
        this.mediaStyle = mediaStyle
        this.cosBorder = cosBorder
        this.glassBlur = glassBlur
        this.statusGlow = statusGlow
        expectedW = expectedWidth
        expectedH = expectedHeight
        pendingLayoutRunnable?.let { r ->
            mediaBody?.removeCallbacks(r)
            handler.removeCallbacks(r)
        }
        pendingLayoutRunnable = null
        // Views are recreated on rebind, so drop cached state to force a fresh render.
        lastArtwork = null
        lastBlurredArt = null
        lastGlowColor = 0
        lastGlowArtHash = 0
        lastIsPlaying = false
        wasGlowActive = false
        lastLaidOutW = 0
        lastLaidOutH = 0
        lastRenderSignature = null

        mediaBody = view.findViewById(R.id.media_body)
        mediaContent = view.findViewById(R.id.media_content)
        mediaBlurBg = view.findViewById(R.id.media_blur_bg)
        mediaScrim = view.findViewById(R.id.media_scrim)
        mediaSurfaceFx = view.findViewById(R.id.media_surface_fx)
        mediaArtHolder = view.findViewById(R.id.media_art_holder)
        mediaArt = view.findViewById(R.id.media_art)
        mediaAppButton = view.findViewById(R.id.media_app_button)
        mediaPlaceholderIcon = view.findViewById(R.id.media_placeholder_icon)
        mediaOutputBtn = view.findViewById(R.id.media_output_button)
        mediaOutputIcon = view.findViewById(R.id.media_output)
        mediaOutputLabel = view.findViewById(R.id.media_output_label)
        mediaInfo = view.findViewById(R.id.media_info)
        mediaTitle = view.findViewById(R.id.media_title)
        mediaArtist = view.findViewById(R.id.media_artist)
        mediaTimeRow = view.findViewById(R.id.media_time_row)
        mediaTimeStart = view.findViewById(R.id.media_time_start)
        mediaTimeEnd = view.findViewById(R.id.media_time_end)
        mediaSeekContainer = view.findViewById(R.id.media_seek_container)
        mediaSeekTrack = view.findViewById(R.id.media_seek_track)
        mediaSeekFill = view.findViewById(R.id.media_seek_fill)
        mediaControls = view.findViewById(R.id.media_controls)
        mediaPrev = view.findViewById(R.id.media_prev)
        mediaPlay = view.findViewById(R.id.media_play)
        mediaNext = view.findViewById(R.id.media_next)

        mediaBody?.let { mb ->
            if (mb.getTag(R.id.media_body) == null) {
                val lcl = View.OnLayoutChangeListener { v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
                    val w = right - left
                    val h = bottom - top
                    val ow = oldRight - oldLeft
                    val oh = oldBottom - oldTop
                    if (w > 0 && h > 0 && (w != ow || h != oh) && (w != lastLaidOutW || h != lastLaidOutH)) {
                        lastLaidOutW = w
                        lastLaidOutH = h
                        pendingLayoutRunnable?.let { v.removeCallbacks(it) }
                        val task = Runnable {
                            pendingLayoutRunnable = null
                            val targetW = expectedW.takeIf { it > 0 } ?: w
                            val targetH = expectedH.takeIf { it > 0 } ?: h
                            applyLayoutVariant(currentRowSpan, currentColSpan, targetW, targetH)
                            lastRenderSignature = null
                            renderState()
                        }
                        pendingLayoutRunnable = task
                        v.post(task)
                    }
                }
                mb.addOnLayoutChangeListener(lcl)
                mb.setTag(R.id.media_body, true)
            }
        }

        applyLayoutVariant(rowSpan, colSpan)
        if (editMode) {
            freezeForEdit()
        } else {
            wireClickListeners()
        }
        refreshActiveController()
    }

    fun startListening() {
        if (listening) return
        listening = true
        try {
            mediaSessionManager?.addOnActiveSessionsChangedListener(activeSessionsListener, null)
        } catch (_: SecurityException) {
        }
        try {
            audioManager.registerAudioDeviceCallback(audioDeviceCallback, handler)
        } catch (_: Throwable) {
        }
        refreshActiveController()
        handler.removeCallbacks(periodicSyncRunnable)
        handler.postDelayed(periodicSyncRunnable, 5000L)
    }

    fun stopListening() {
        if (!listening) return
        listening = false
        handler.removeCallbacks(periodicSyncRunnable)
        try {
            audioManager.unregisterAudioDeviceCallback(audioDeviceCallback)
        } catch (_: Throwable) {
        }
        try {
            mediaSessionManager?.removeOnActiveSessionsChangedListener(activeSessionsListener)
        } catch (_: Throwable) {
        }
        try {
            activeController?.unregisterCallback(sessionCallback)
        } catch (_: Throwable) {
        }
        activeController = null
    }

    private fun applyLayoutVariant(
        rowSpan: Int,
        colSpan: Int,
        targetW: Int = expectedW,
        targetH: Int = expectedH
    ) {
        val compactBar = rowSpan <= 1
        val isCosCard = !compactBar && mediaStyle == InvMediaStyle.COLOROS
        val compactLand = context.resources.configuration.orientation ==
            android.content.res.Configuration.ORIENTATION_LANDSCAPE

        val artLp = mediaArtHolder?.layoutParams as? FrameLayout.LayoutParams
        val infoLp = mediaInfo?.layoutParams as? FrameLayout.LayoutParams
        val artistLp = mediaArtist?.layoutParams as? LinearLayout.LayoutParams
        val ctrlLp = mediaControls?.layoutParams as? FrameLayout.LayoutParams
        val outLp = mediaOutputBtn?.layoutParams as? FrameLayout.LayoutParams
        val seekLp = mediaSeekContainer?.layoutParams as? FrameLayout.LayoutParams
        val timeLp = mediaTimeRow?.layoutParams as? FrameLayout.LayoutParams

        // Reset shared defaults before applying variant overrides.
        mediaArtHolder?.visibility = View.VISIBLE
        mediaArtist?.visibility = View.VISIBLE
        mediaTimeRow?.visibility = View.GONE
        mediaSeekContainer?.visibility = View.GONE
        mediaTitle?.setCompoundDrawablesRelative(null, null, null, null)

        artLp?.marginStart = 0
        artLp?.marginEnd = 0
        artLp?.topMargin = 0
        artLp?.bottomMargin = 0
        infoLp?.width = ViewGroup.LayoutParams.MATCH_PARENT
        infoLp?.height = ViewGroup.LayoutParams.WRAP_CONTENT
        infoLp?.gravity = Gravity.START or Gravity.TOP
        infoLp?.marginStart = 0
        infoLp?.marginEnd = 0
        infoLp?.topMargin = 0
        infoLp?.bottomMargin = 0
        artistLp?.topMargin = 0
        ctrlLp?.width = ViewGroup.LayoutParams.MATCH_PARENT
        ctrlLp?.gravity = Gravity.BOTTOM
        ctrlLp?.marginStart = 0
        ctrlLp?.marginEnd = 0
        ctrlLp?.topMargin = 0
        ctrlLp?.bottomMargin = 0
        outLp?.marginStart = 0
        outLp?.marginEnd = 0
        outLp?.topMargin = 0
        outLp?.bottomMargin = 0
        seekLp?.bottomMargin = 0
        timeLp?.bottomMargin = 0
        val cardW = targetW.takeIf { it > 0 } ?: mediaBody?.width?.takeIf { it > 0 } ?: 0
        val cardH = targetH.takeIf { it > 0 } ?: mediaBody?.height?.takeIf { it > 0 } ?: 0
        val tightBar = cardH in 1 until 64.dp()
        val tightHeight = compactLand || (cardH in 1 until 156.dp())

        if (!isCosCard) {
            mediaPlaceholderIcon?.alpha = 0.35f
            mediaAppButton?.layoutParams?.let { blp ->
                val defaultSz = if (tightBar || tightHeight) 22.dp() else 30.dp()
                blp.width = defaultSz
                blp.height = defaultSz
            }
        }
        if (compactBar) {
            val padV = if (tightBar) 6.dp() else 8.dp()
            mediaContent?.setPadding(14.dp(), padV, 14.dp(), padV)
            val maxInline = (cardH - padV * 2).takeIf { cardH > 0 } ?: 42.dp()
            val inlineSize = (if (colSpan <= 2) 36.dp() else 42.dp())
                .coerceAtMost(maxInline)
                .coerceAtLeast(28.dp())
            artLp?.apply {
                width = inlineSize
                height = inlineSize
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                topMargin = 0
            }
            val showSideTransport = colSpan >= 3
            val showOutput = colSpan >= 4
            val btnSize = if (tightBar) 28.dp() else 30.dp()
            val playSize = if (tightBar) 32.dp() else 36.dp()
            val controlGap = if (showOutput) 6.dp() else 8.dp()
            val controlsWidth = if (showSideTransport) {
                playSize + 2 * controlGap + 2 * btnSize
            } else {
                playSize
            }
            val outBtnSize = if (tightBar) 28.dp() else 32.dp()
            val outMarginEnd = 6.dp()
            val controlsMarginEnd = if (showOutput) outBtnSize + outMarginEnd + 6.dp() else 8.dp()
            infoLp?.apply {
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                marginStart = inlineSize + 12.dp()
                marginEnd = controlsWidth + controlsMarginEnd + 10.dp()
                topMargin = 0
                bottomMargin = 0
            }
            artistLp?.topMargin = if (tightBar) 1.dp() else 2.dp()
            mediaTitle?.textSize = if (colSpan <= 2 || tightBar) 13f else 14f
            mediaArtist?.textSize = if (tightBar) 11.5f else 12f
            mediaPrev?.visibility = if (showSideTransport) View.VISIBLE else View.GONE
            mediaNext?.visibility = if (showSideTransport) View.VISIBLE else View.GONE
            mediaOutputBtn?.visibility = if (showOutput) View.VISIBLE else View.GONE
            mediaOutputLabel?.visibility = View.GONE
            mediaOutputBtn?.setPadding(5.dp(), 5.dp(), 5.dp(), 5.dp())
            outLp?.apply {
                width = outBtnSize
                height = outBtnSize
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                marginEnd = outMarginEnd
                topMargin = 0
            }
            mediaOutputIcon?.layoutParams?.let { iconLp ->
                val outIcon = if (tightBar) 19.dp() else 22.dp()
                iconLp.width = outIcon
                iconLp.height = outIcon
            }

            ctrlLp?.apply {
                width = controlsWidth
                height = if (tightBar) 34.dp() else 38.dp()
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                marginEnd = controlsMarginEnd
            }
            positionCompactControls(showSideTransport, btnSize, playSize, controlGap)
        } else if (isCosCard) {
            val dm = context.resources.displayMetrics
            val shortSide = minOf(dm.widthPixels, dm.heightPixels).coerceAtLeast(1)
            val estMin = shortSide / 2
            val cardW = targetW.takeIf { it > 0 } ?: mediaBody?.width?.takeIf { it > 0 } ?: estMin
            val cardH = targetH.takeIf { it > 0 } ?: mediaBody?.height?.takeIf { it > 0 } ?: estMin
            val cardMin = minOf(cardW, cardH).coerceAtLeast(160)

            // ColorOS media card layout insets: padding(top = 14dp, bottom = 3dp),
            // per-item start=16dp for art & info, 5dp for 44dp transport & output boxes.
            val topPad = (cardMin * 0.084f).roundToInt()
            val botPad = (cardMin * 0.018f).roundToInt()
            mediaContent?.setPadding(0, topPad, 0, botPad)

            val hInset = (cardMin * 0.092f).roundToInt()
            val endInset = (cardMin * 0.068f).roundToInt()
            val sideEdge = (cardMin * 0.029f).roundToInt()

            val artSize = (cardMin * 0.295f).roundToInt()
            artLp?.apply {
                width = artSize
                height = artSize
                gravity = Gravity.START or Gravity.TOP
                marginStart = hInset
                topMargin = 0
            }
            val noteSize = (cardMin * 0.145f).roundToInt().coerceAtLeast(18)
            mediaAppButton?.layoutParams?.let { blp ->
                blp.width = noteSize
                blp.height = noteSize
            }
            mediaPlaceholderIcon?.alpha = 1f

            mediaOutputBtn?.visibility = View.VISIBLE
            mediaOutputLabel?.visibility = View.GONE
            val btnSize = (cardMin * 0.255f).roundToInt().coerceAtLeast(38.dp())
            val headphones = hasHeadphonesConnected()
            val outIconSize = if (headphones) 32.dp().coerceAtMost(btnSize - 6.dp()) else 24.dp()
            val outPad = ((btnSize - outIconSize) / 2f).roundToInt().coerceAtLeast(4)
            mediaOutputBtn?.setPadding(outPad, outPad, outPad, outPad)
            outLp?.apply {
                width = btnSize
                height = btnSize
                gravity = Gravity.END or Gravity.TOP
                marginEnd = sideEdge
                topMargin = ((cardMin * 0.024f).roundToInt() - topPad).coerceAtLeast(-topPad)
            }
            mediaOutputIcon?.layoutParams?.let { iconLp ->
                iconLp.width = outIconSize
                iconLp.height = outIconSize
            }

            ctrlLp?.apply {
                width = ViewGroup.LayoutParams.MATCH_PARENT
                height = btnSize
                gravity = Gravity.BOTTOM
                marginStart = sideEdge
                marginEnd = sideEdge
            }
            val sideIcon = (cardMin * 0.126f).roundToInt()
            val playIcon = (cardMin * 0.149f).roundToInt()
            positionColorOsControls(btnSize, sideIcon, playIcon)

            val wideInlineInfo = cardH < (artSize + btnSize + (cardMin * 0.22f).roundToInt()) && cardW > cardH * 1.35f
            infoLp?.apply {
                if (wideInlineInfo) {
                    gravity = Gravity.START or Gravity.TOP
                    marginStart = hInset + artSize + (cardMin * 0.045f).roundToInt()
                    marginEnd = sideEdge + btnSize + (cardMin * 0.02f).roundToInt()
                    topMargin = (cardMin * 0.01f).roundToInt()
                    bottomMargin = 0
                } else {
                    gravity = Gravity.START or Gravity.BOTTOM
                    marginStart = hInset
                    marginEnd = endInset
                    topMargin = 0
                    bottomMargin = btnSize + (cardMin * 0.014f).roundToInt()
                }
            }
            val hasPlayingMeta = !mediaTitle?.text.isNullOrBlank() && mediaTitle?.visibility == View.VISIBLE
            artistLp?.topMargin = if (hasPlayingMeta) (cardMin * 0.008f).roundToInt() else 0
            mediaTitle?.setTextSize(
                TypedValue.COMPLEX_UNIT_PX,
                (cardMin * 0.082f).coerceAtLeast(shortSide * 0.032f).coerceAtLeast(18f)
            )
            mediaArtist?.typeface = if (hasPlayingMeta) {
                Typeface.DEFAULT
            } else {
                Typeface.create("google-sans-medium", Typeface.NORMAL)
            }
            mediaArtist?.setTextSize(
                TypedValue.COMPLEX_UNIT_PX,
                (cardMin * (if (hasPlayingMeta) 0.068f else 0.095f))
                    .coerceAtLeast(shortSide * (if (hasPlayingMeta) 0.026f else 0.034f))
                    .coerceAtLeast(16f)
            )
            mediaPrev?.visibility = View.VISIBLE
            mediaNext?.visibility = View.VISIBLE
        } else {
            if (colSpan <= 2 && tightHeight) {
                val veryTight = cardH in 1 until 136.dp()
                val padV = if (veryTight) 8.dp() else 9.dp()
                mediaContent?.setPadding(12.dp(), padV, 12.dp(), padV)
                val artSize = if (veryTight) 30.dp() else 34.dp()
                artLp?.apply {
                    width = artSize
                    height = artSize
                    gravity = Gravity.START or Gravity.TOP
                    topMargin = 0
                }
                mediaAppButton?.layoutParams?.let { blp ->
                    val iconSz = if (veryTight) 20.dp() else 22.dp()
                    blp.width = iconSz
                    blp.height = iconSz
                }
                mediaOutputBtn?.visibility = View.VISIBLE
                mediaOutputLabel?.visibility = View.GONE
                mediaOutputBtn?.setPadding(4.dp(), 4.dp(), 4.dp(), 4.dp())
                val outSz = if (veryTight) 28.dp() else 30.dp()
                outLp?.apply {
                    width = outSz
                    height = outSz
                    gravity = Gravity.END or Gravity.TOP
                }
                mediaOutputIcon?.layoutParams?.let { iconLp ->
                    val icSz = if (veryTight) 18.dp() else 19.dp()
                    iconLp.width = icSz
                    iconLp.height = icSz
                }
                infoLp?.apply {
                    gravity = Gravity.START or Gravity.TOP
                    marginStart = 0
                    marginEnd = 0
                    topMargin = artSize + (if (veryTight) 4.dp() else 5.dp())
                }
                artistLp?.topMargin = 1.dp()
                mediaTitle?.textSize = if (veryTight) 12.5f else 13f
                mediaArtist?.textSize = if (veryTight) 11f else 11.5f
                mediaPrev?.visibility = View.VISIBLE
                mediaNext?.visibility = View.VISIBLE

                val playSize = if (veryTight) 32.dp() else 34.dp()
                val sideSize = if (veryTight) 26.dp() else 28.dp()
                val offset = if (cardW in 1 until 156.dp()) 36.dp() else 40.dp()
                ctrlLp?.apply {
                    width = ViewGroup.LayoutParams.MATCH_PARENT
                    height = playSize
                    gravity = Gravity.BOTTOM
                    marginEnd = 0
                }
                positionCardControls(sideSize, playSize, offset)
            } else {
                val padV = if (tightHeight) 10.dp() else if (colSpan <= 2) 12.dp() else 14.dp()
                mediaContent?.setPadding(14.dp(), padV, 14.dp(), padV)
                val artSize = when {
                    tightHeight && colSpan >= 4 -> 44.dp()
                    tightHeight && colSpan == 3 -> 40.dp()
                    colSpan >= 4 -> 60.dp()
                    colSpan == 3 -> 54.dp()
                    else -> 46.dp()
                }
                artLp?.apply {
                    width = artSize
                    height = artSize
                    gravity = Gravity.START or Gravity.TOP
                    topMargin = 0
                }
                mediaOutputBtn?.visibility = View.VISIBLE
                val wideOut = colSpan >= 4
                mediaOutputLabel?.visibility = if (wideOut) View.VISIBLE else View.GONE
                mediaOutputBtn?.setPadding(8.dp(), 0, 8.dp(), 0)
                outLp?.apply {
                    width = if (wideOut) ViewGroup.LayoutParams.WRAP_CONTENT else 34.dp()
                    height = if (tightHeight) 30.dp() else 32.dp()
                    gravity = Gravity.END or Gravity.TOP
                }
                mediaOutputIcon?.layoutParams?.let { iconLp ->
                    val sz = if (tightHeight) 19.dp() else if (colSpan >= 3) 22.dp() else 20.dp()
                    iconLp.width = sz
                    iconLp.height = sz
                }

                infoLp?.apply {
                    gravity = Gravity.START or Gravity.TOP
                    if (colSpan >= 3) {
                        marginStart = artSize + (if (tightHeight) 10.dp() else 12.dp())
                        marginEnd = if (wideOut) 118.dp() else 40.dp()
                        topMargin = if (tightHeight) 4.dp() else if (colSpan >= 4) 12.dp() else 10.dp()
                    } else {
                        marginStart = 0
                        marginEnd = 0
                        topMargin = artSize + 6.dp()
                    }
                }
                artistLp?.topMargin = if (colSpan >= 3 && !tightHeight) 3.dp() else 2.dp()
                mediaTitle?.textSize = when {
                    tightHeight && colSpan >= 4 -> 14f
                    tightHeight && colSpan == 3 -> 13.5f
                    colSpan >= 4 -> 15f
                    else -> 14f
                }
                mediaArtist?.textSize = when {
                    tightHeight && colSpan >= 4 -> 12.5f
                    tightHeight -> 12f
                    colSpan >= 4 -> 13.5f
                    colSpan == 3 -> 12.5f
                    else -> 12f
                }
                mediaPrev?.visibility = View.VISIBLE
                mediaNext?.visibility = View.VISIBLE

                val playSize = when {
                    tightHeight && colSpan >= 4 -> 40.dp()
                    tightHeight -> 36.dp()
                    colSpan >= 4 -> 50.dp()
                    colSpan == 3 -> 46.dp()
                    else -> 38.dp()
                }
                val sideSize = when {
                    tightHeight && colSpan >= 4 -> 32.dp()
                    tightHeight -> 30.dp()
                    colSpan >= 4 -> 42.dp()
                    colSpan == 3 -> 38.dp()
                    else -> 32.dp()
                }
                val offset = when {
                    tightHeight && colSpan >= 4 -> 64.dp()
                    tightHeight && colSpan == 3 -> 52.dp()
                    colSpan >= 4 -> 72.dp()
                    colSpan == 3 -> 60.dp()
                    else -> 44.dp()
                }

                ctrlLp?.apply {
                    width = ViewGroup.LayoutParams.MATCH_PARENT
                    height = playSize
                    gravity = Gravity.BOTTOM
                    marginEnd = 0
                }
                positionCardControls(sideSize, playSize, offset)
            }
        }
        mediaContent?.requestLayout()
        mediaArtHolder?.requestLayout()
        mediaAppButton?.requestLayout()
        mediaInfo?.requestLayout()
        mediaTitle?.requestLayout()
        mediaArtist?.requestLayout()
        mediaTimeRow?.requestLayout()
        mediaSeekContainer?.requestLayout()
        mediaControls?.requestLayout()
        mediaPrev?.requestLayout()
        mediaPlay?.requestLayout()
        mediaNext?.requestLayout()
        mediaOutputBtn?.requestLayout()
        mediaOutputIcon?.requestLayout()
        mediaOutputLabel?.requestLayout()
    }

    private fun positionColorOsControls(btnSize: Int, sideIconSize: Int, playIconSize: Int) {
        val sidePad = ((btnSize - sideIconSize) / 2f).roundToInt().coerceAtLeast(4)
        val playPad = ((btnSize - playIconSize) / 2f).roundToInt().coerceAtLeast(4)
        mediaPrev?.setPadding(sidePad, sidePad, sidePad, sidePad)
        mediaPlay?.setPadding(playPad, playPad, playPad, playPad)
        mediaNext?.setPadding(sidePad, sidePad, sidePad, sidePad)

        (mediaPrev?.layoutParams as? FrameLayout.LayoutParams)?.apply {
            width = btnSize
            height = btnSize
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            marginStart = 0
            marginEnd = 0
        }
        (mediaPlay?.layoutParams as? FrameLayout.LayoutParams)?.apply {
            width = btnSize
            height = btnSize
            gravity = Gravity.CENTER
            marginStart = 0
            marginEnd = 0
        }
        (mediaNext?.layoutParams as? FrameLayout.LayoutParams)?.apply {
            width = btnSize
            height = btnSize
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            marginStart = 0
            marginEnd = 0
        }
    }

    private fun positionCardControls(
        btnSize: Int,
        playSize: Int,
        offset: Int,
        compactCosIcons: Boolean = false
    ) {
        val sidePad = (btnSize * if (compactCosIcons) 0.16f else 0.18f).roundToInt().coerceAtLeast(4)
        val playPad = (playSize * if (compactCosIcons) 0.13f else 0.21f).roundToInt().coerceAtLeast(4)
        mediaPrev?.setPadding(sidePad, sidePad, sidePad, sidePad)
        mediaPlay?.setPadding(playPad, playPad, playPad, playPad)
        mediaNext?.setPadding(sidePad, sidePad, sidePad, sidePad)

        (mediaPrev?.layoutParams as? FrameLayout.LayoutParams)?.apply {
            width = btnSize
            height = btnSize
            gravity = Gravity.CENTER
            marginEnd = offset
            marginStart = 0
        }
        (mediaPlay?.layoutParams as? FrameLayout.LayoutParams)?.apply {
            width = playSize
            height = playSize
            gravity = Gravity.CENTER
            marginStart = 0
            marginEnd = 0
        }
        (mediaNext?.layoutParams as? FrameLayout.LayoutParams)?.apply {
            width = btnSize
            height = btnSize
            gravity = Gravity.CENTER
            marginStart = offset
            marginEnd = 0
        }
    }

    private fun positionCompactControls(
        showSides: Boolean,
        btnSize: Int,
        playSize: Int,
        gap: Int
    ) {
        val sidePad = 5.dp()
        val playPad = 7.dp()
        mediaPrev?.setPadding(sidePad, sidePad, sidePad, sidePad)
        mediaPlay?.setPadding(playPad, playPad, playPad, playPad)
        mediaNext?.setPadding(sidePad, sidePad, sidePad, sidePad)

        // Keep the three controls inside the container with a real gap between them instead of
        // letting the side buttons overflow the wrap-content bounds (which clipped/tightened
        // the controls against the card edge in the 1-row layout).
        val sideOffset = playSize / 2 + gap + btnSize / 2

        (mediaPrev?.layoutParams as? FrameLayout.LayoutParams)?.apply {
            width = btnSize
            height = btnSize
            gravity = Gravity.CENTER
            marginEnd = if (showSides) sideOffset else 0
            marginStart = 0
        }
        (mediaPlay?.layoutParams as? FrameLayout.LayoutParams)?.apply {
            width = playSize
            height = playSize
            gravity = Gravity.CENTER
            marginStart = 0
            marginEnd = 0
        }
        (mediaNext?.layoutParams as? FrameLayout.LayoutParams)?.apply {
            width = btnSize
            height = btnSize
            gravity = Gravity.CENTER
            marginStart = if (showSides) sideOffset else 0
            marginEnd = 0
        }
    }

    private fun freezeForEdit() {
        val appButton = rootView?.findViewById<View>(R.id.media_app_button)
        listOf<View?>(
            mediaBody, mediaOutputBtn, mediaPrev, mediaPlay, mediaNext, appButton, mediaSeekContainer
        ).forEach { v ->
            v?.setOnClickListener(null)
            v?.setOnLongClickListener(null)
            v?.setOnTouchListener(null)
            v?.isClickable = false
            v?.isLongClickable = false
            v?.isFocusable = false
        }
    }

    private fun wireClickListeners() {
        mediaBody?.isClickable = true
        mediaBody?.isFocusable = true
        mediaOutputBtn?.isClickable = true
        mediaPrev?.isClickable = true
        mediaPlay?.isClickable = true
        mediaNext?.isClickable = true
        mediaBody?.setOnClickListener {
            val pending = activeController?.sessionActivity
            if (pending != null) {
                val controller = mediaBody?.let {
                    ActivityLaunchAnimator.Controller.fromView(it)
                }
                activityStarter.postStartActivityDismissingKeyguard(pending, controller)
            }
        }
        mediaOutputBtn?.setOnClickListener { v ->
            val pkg = activeController?.packageName.orEmpty()
            mediaOutputDialogFactory.create(pkg, true, v)
        }
        mediaPrev?.setOnClickListener {
            activeController?.transportControls?.skipToPrevious()
            handler.postDelayed({ renderState() }, 180L)
        }
        mediaPlay?.setOnClickListener {
            val ctrl = activeController ?: return@setOnClickListener
            val isPlaying = ctrl.playbackState?.state == PlaybackState.STATE_PLAYING
            if (isPlaying) {
                ctrl.transportControls.pause()
            } else {
                ctrl.transportControls.play()
            }
            handler.postDelayed({ renderState() }, 180L)
        }
        mediaNext?.setOnClickListener {
            activeController?.transportControls?.skipToNext()
            handler.postDelayed({ renderState() }, 180L)
        }
    }

    private fun refreshActiveController() {
        val next = findActiveController()
        if (next?.sessionToken != activeController?.sessionToken) {
            try {
                activeController?.unregisterCallback(sessionCallback)
            } catch (_: Throwable) {
            }
            activeController = next
            try {
                activeController?.registerCallback(sessionCallback)
            } catch (_: Throwable) {
            }
        }
        renderState()
    }

    private fun findActiveController(): MediaController? {
        return try {
            val sessions = mediaSessionManager?.getActiveSessions(null).orEmpty()
            sessions.firstOrNull {
                it.playbackState?.state == PlaybackState.STATE_PLAYING
            } ?: sessions.firstOrNull()
        } catch (_: Throwable) {
            null
        }
    }

    private fun renderState() {
        val ctrl = activeController
        val meta = ctrl?.metadata ?: notifMediaManager.mediaMetadata
        val state = ctrl?.playbackState?.state
        val isPlaying = state == PlaybackState.STATE_PLAYING
        val hasSession = ctrl != null && !TextUtils.isEmpty(ctrl.packageName)

        val title = meta?.getText(MediaMetadata.METADATA_KEY_TITLE)?.toString()?.takeIf { it.isNotBlank() }
        val artist = meta?.getText(MediaMetadata.METADATA_KEY_ARTIST)?.toString()?.takeIf { it.isNotBlank() }
        val art = meta?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: meta?.getBitmap(MediaMetadata.METADATA_KEY_ART)
        val validArt = art?.takeIf { !it.isRecycled && it.width > 0 && it.height > 0 }

        val titleText = title ?: "Not Playing"
        val artistText = artist ?: if (hasSession) "" else "No active media"

        // Skip the render entirely when nothing visible changed. The periodic 5s sync otherwise
        // re-applies backgrounds and resources on every tick, forcing a relayout of the media
        // card and restarting the artist marquee, which shows up as a stutter.
        val liveCtx = mediaBody?.context ?: rootView?.context ?: context
        val nightMode = liveCtx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        val headphones = hasHeadphonesConnected()
        val signature = "$titleText\u0000$artistText\u0000$isPlaying\u0000$hasSession\u0000$nightMode\u0000$headphones\u0000" +
            "${mediaStyle.prefValue}\u0000$cosBorder\u0000$glassBlur\u0000$statusGlow\u0000$useSquareCorners\u0000$currentRowSpan\u0000" +
            (validArt?.let { System.identityHashCode(it) } ?: 0)
        if (signature == lastRenderSignature) {
            return
        }
        lastRenderSignature = signature

        val isCosStyle = mediaStyle == InvMediaStyle.COLOROS
        val night = InvStyleHelper.isNightMode(liveCtx)
        val primaryText = if (night) {
            ContextCompat.getColor(liveCtx, R.color.inv_text_primary)
        } else {
            0xFF1C1C1E.toInt()
        }
        val secondaryText = if (night) {
            ContextCompat.getColor(liveCtx, R.color.inv_text_secondary)
        } else {
            0xFF525866.toInt()
        }
        val white = ContextCompat.getColor(liveCtx, R.color.inv_media_full_art_control_foreground)

        // Re-assigning the same text restarts the marquee, so only touch it when it changed.
        if (mediaTitle?.text?.toString() != titleText) {
            mediaTitle?.text = titleText
        }
        if (mediaArtist?.text?.toString() != artistText) {
            mediaArtist?.text = artistText
        }
        mediaPrev?.setImageResource(
            if (isCosStyle) R.drawable.ic_coloros_media_previous else R.drawable.inv_ic_skip_previous
        )
        mediaNext?.setImageResource(
            if (isCosStyle) R.drawable.ic_coloros_media_next else R.drawable.inv_ic_skip_next
        )
        mediaPlay?.setImageResource(
            when {
                isCosStyle && isPlaying -> R.drawable.ic_coloros_media_pause
                isCosStyle -> R.drawable.ic_coloros_media_play
                isPlaying -> R.drawable.inv_ic_pause
                else -> R.drawable.inv_ic_play
            }
        )

        val bodyCornerPx = when {
            useSquareCorners -> InvStyleHelper.dp(context, 14f)
            isCosStyle && currentRowSpan <= 1 -> InvStyleHelper.dp(context, 24f)
            currentRowSpan <= 1 -> -1f
            isCosStyle -> InvStyleHelper.dp(context, 32f)
            else -> InvStyleHelper.dp(context, 28f)
        }
        InvStyleHelper.applyCosBorder(mediaBody, cosBorder, bodyCornerPx)
        val artChanged = validArt != null && validArt !== lastArtwork
        val startedPlaying = isPlaying && !lastIsPlaying
        lastIsPlaying = isPlaying
        updateStatusGlow(validArt, isPlaying, bodyCornerPx, triggerRipple = artChanged || startedPlaying)

        if (isCosStyle) {
            // ColorOS style: surface card background with crisp rounded square artwork + output icon
            if (glassBlur || !night) {
                applyEmptyCardSurfaceBackground(bodyCornerPx)
            } else {
                val cardBg = when {
                    useSquareCorners -> R.drawable.inv_bg_media_empty_square
                    currentRowSpan <= 1 -> R.drawable.inv_bg_media_empty
                    else -> R.drawable.inv_bg_media_empty
                }
                mediaBody?.setBackgroundResource(cardBg)
            }
            mediaBlurBg?.visibility = View.GONE
            mediaScrim?.visibility = View.GONE
            if (currentRowSpan >= 2) {
                val cardMin = minOf(
                    mediaBody?.width?.takeIf { it > 0 } ?: 160,
                    mediaBody?.height?.takeIf { it > 0 } ?: 160
                ).coerceAtLeast(160)
                val btnSize = (cardMin * 0.255f).roundToInt().coerceAtLeast(38.dp())
                val outIconSize = if (headphones) 32.dp().coerceAtMost(btnSize - 6.dp()) else 24.dp()
                val outPad = ((btnSize - outIconSize) / 2f).roundToInt().coerceAtLeast(4)
                mediaOutputBtn?.setPadding(outPad, outPad, outPad, outPad)
                mediaOutputIcon?.layoutParams?.let { iconLp ->
                    if (iconLp.width != outIconSize || iconLp.height != outIconSize) {
                        iconLp.width = outIconSize
                        iconLp.height = outIconSize
                        mediaOutputIcon?.layoutParams = iconLp
                    }
                }
            }
            mediaOutputIcon?.setImageResource(
                if (headphones) R.drawable.ic_coloros_volume_headphones else R.drawable.ic_coloros_media_output
            )

            if (validArt != null) {
                if (lastArtwork !== validArt) {
                    lastArtwork = validArt
                    mediaArt?.setImageBitmap(validArt)
                }
                mediaArt?.visibility = View.VISIBLE
                mediaPlaceholderIcon?.visibility = View.GONE
                mediaArtHolder?.setBackgroundResource(R.drawable.inv_bg_media_cos_art)
            } else {
                lastArtwork = null
                mediaArt?.visibility = View.GONE
                mediaPlaceholderIcon?.visibility = View.VISIBLE
                if (glassBlur) {
                    mediaArtHolder?.background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        setColor(if (night) 0x1FFFFFFF else 0x14000000)
                        cornerRadius = InvStyleHelper.dp(context, 10f)
                    }
                } else {
                    mediaArtHolder?.setBackgroundResource(R.drawable.inv_bg_media_cos_art)
                }
            }

            val colorOsText = primaryText
            val colorOsSub = if (night) 0x80FFFFFF.toInt() else InvStyleHelper.withAlpha(primaryText, 0.50f)
            val colorOsDimCtrl = InvStyleHelper.withAlpha(primaryText, 0.35f)
            val colorOsActiveSub = if (night) 0xBFFFFFFF.toInt() else secondaryText
            mediaPlaceholderIcon?.alpha = 1f
            mediaPlaceholderIcon?.imageTintMode = PorterDuff.Mode.SRC_IN
            mediaPlaceholderIcon?.imageTintList = ColorStateList.valueOf(colorOsSub)
            val isIdleCos = title == null
            if (isIdleCos) {
                mediaTitle?.visibility = View.GONE
                if (mediaArtist?.text?.toString() != "Not playing") {
                    mediaArtist?.text = "Not playing"
                }
                mediaArtist?.visibility = View.VISIBLE
                mediaArtist?.typeface = Typeface.create("google-sans-medium", Typeface.NORMAL)
                mediaArtist?.setTextColor(colorOsSub)
            } else {
                mediaTitle?.visibility = View.VISIBLE
                mediaTitle?.setTextColor(colorOsText)
                mediaArtist?.visibility = if (artistText.isBlank()) View.GONE else View.VISIBLE
                mediaArtist?.typeface = Typeface.DEFAULT
                mediaArtist?.setTextColor(colorOsActiveSub)
            }
            if (currentRowSpan >= 2) {
                val dm = context.resources.displayMetrics
                val shortSide = minOf(dm.widthPixels, dm.heightPixels).coerceAtLeast(1)
                val estMin = shortSide / 2
                val cardMin = minOf(
                    mediaBody?.width?.takeIf { it > 0 } ?: estMin,
                    mediaBody?.height?.takeIf { it > 0 } ?: estMin
                ).coerceAtLeast(160)
                mediaArtist?.setTextSize(
                    TypedValue.COMPLEX_UNIT_PX,
                    (cardMin * (if (isIdleCos) 0.095f else 0.068f))
                        .coerceAtLeast(shortSide * (if (isIdleCos) 0.034f else 0.026f))
                        .coerceAtLeast(16f)
                )
                (mediaArtist?.layoutParams as? LinearLayout.LayoutParams)?.topMargin =
                    if (isIdleCos) 0 else (cardMin * 0.008f).roundToInt()
            } else {
                mediaArtist?.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isIdleCos) 13.5f else 12f)
                (mediaArtist?.layoutParams as? LinearLayout.LayoutParams)?.topMargin = if (isIdleCos) 0 else 2.dp()
            }
            val iconColor = if (hasSession) colorOsText else colorOsDimCtrl
            tintMediaControls(iconColor)
            mediaOutputIcon?.imageTintMode = PorterDuff.Mode.SRC_IN
            mediaOutputIcon?.imageTintList = ColorStateList.valueOf(colorOsText)
            mediaPlay?.background = null
            return
        }

        if (mediaStyle != InvMediaStyle.COLOROS) {
            mediaTitle?.visibility = View.VISIBLE
            mediaArtist?.typeface = Typeface.DEFAULT
        }

        // Default Extended QS style
        mediaOutputIcon?.setImageResource(R.drawable.inv_ic_speaker)
        if (validArt != null) {
            if (lastArtwork !== validArt) {
                lastArtwork = validArt
                mediaArt?.setImageBitmap(validArt)
            }
            mediaArt?.visibility = View.VISIBLE
            mediaPlaceholderIcon?.visibility = View.GONE
            mediaArtHolder?.setBackgroundResource(R.drawable.inv_bg_media_art)
        } else {
            lastArtwork = null
            lastBlurredArt = null
            mediaArt?.visibility = View.GONE
            mediaPlaceholderIcon?.visibility = View.VISIBLE
            mediaArtHolder?.setBackgroundResource(R.drawable.inv_bg_media_art_empty)
        }

        val showAlbumArtBg = statusGlow && validArt != null
        if (showAlbumArtBg) {
            val artBmp = validArt!!
            mediaBody?.setBackgroundResource(
                when {
                    useSquareCorners -> R.drawable.inv_bg_media_square
                    currentRowSpan <= 1 -> R.drawable.inv_bg_media_pill
                    else -> R.drawable.inv_bg_media
                }
            )
            mediaBlurBg?.visibility = View.VISIBLE
            mediaScrim?.setBackgroundResource(
                if (useSquareCorners) R.drawable.inv_bg_media_scrim_square else R.drawable.inv_bg_media_scrim
            )
            mediaScrim?.visibility = View.VISIBLE
            if (lastBlurredArt !== artBmp) {
                lastBlurredArt = artBmp
                val gen = ++lastBlurGeneration
                blurExecutor.execute {
                    val blurred = blurBitmap(artBmp)
                    handler.post {
                        if (gen == lastBlurGeneration && mediaBlurBg != null) {
                            mediaBlurBg?.setImageBitmap(blurred ?: artBmp)
                        }
                    }
                }
            }

            mediaTitle?.setTextColor(white)
            mediaArtist?.setTextColor(white)
            tintMediaControls(white)
            mediaPlay?.setBackgroundResource(R.drawable.inv_bg_media_play_button)
        } else {
            lastBlurredArt = null
            if (glassBlur || !night) {
                applyEmptyCardSurfaceBackground(bodyCornerPx)
            } else {
                mediaBody?.setBackgroundResource(
                    when {
                        useSquareCorners -> R.drawable.inv_bg_media_empty_square
                        currentRowSpan <= 1 -> R.drawable.inv_bg_media_empty_pill
                        else -> R.drawable.inv_bg_media_empty
                    }
                )
            }
            mediaBlurBg?.setImageDrawable(null)
            mediaBlurBg?.visibility = View.GONE
            mediaScrim?.visibility = View.GONE

            val iconColor = if (hasSession) primaryText else ContextCompat.getColor(context, R.color.inv_icon_muted)
            mediaTitle?.setTextColor(primaryText)
            mediaArtist?.setTextColor(secondaryText)
            tintMediaControls(iconColor)
            mediaPlay?.setBackgroundResource(R.drawable.inv_bg_media_empty_pill)
        }
    }

    private fun hasHeadphonesConnected(): Boolean {
        return try {
            val devices = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            devices.any {
                it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    it.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                    it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                    it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun resolveOutputDeviceName(): String {
        val playbackInfo = activeController?.playbackInfo
        if (playbackInfo?.playbackType == MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE) {
            return "Cast"
        }
        return try {
            val devices = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            val preferred = devices.firstOrNull {
                it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                    it.type == AudioDeviceInfo.TYPE_BLE_SPEAKER ||
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    it.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                    it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                    it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES
            }
            preferred?.productName?.toString()?.takeIf { it.isNotBlank() } ?: "Speaker"
        } catch (_: Throwable) {
            "Speaker"
        }
    }

    private fun applyEmptyCardSurfaceBackground(cornerRadiusPx: Float) {
        val liveCtx = mediaBody?.context ?: rootView?.context ?: context
        val night = InvStyleHelper.isNightMode(liveCtx)
        val fillColor = when {
            glassBlur && night -> if (cosBorder) 0x24FFFFFF else 0x2EFFFFFF
            glassBlur && !night -> if (cosBorder) 0x66FFFFFF else 0x99FFFFFF.toInt()
            else -> InvStyleHelper.resolveSolidTileOffColor(liveCtx)
        }
        val radius = if (cornerRadiusPx < 0f) InvStyleHelper.dp(liveCtx, 999f) else cornerRadiusPx
        mediaBody?.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(fillColor)
            cornerRadius = radius
        }
    }

    private fun updateStatusGlow(
        art: Bitmap?,
        isPlaying: Boolean,
        cornerRadiusPx: Float,
        triggerRipple: Boolean = false
    ) {
        val fx = mediaSurfaceFx ?: return
        val enabled = statusGlow && isPlaying && art != null && !art.isRecycled
        if (!enabled) {
            wasGlowActive = false
            (fx.background as? InvCosCardLightDrawable)?.clear()
            if (fx.layerType != View.LAYER_TYPE_NONE) {
                fx.setLayerType(View.LAYER_TYPE_NONE, null)
            }
            fx.visibility = View.GONE
            return
        }
        val shouldRipple = triggerRipple || !wasGlowActive
        wasGlowActive = true
        val radius = if (cornerRadiusPx < 0f) InvStyleHelper.dp(context, 32f) else cornerRadiusPx
        val night = InvStyleHelper.isNightMode(context)
        val artHash = System.identityHashCode(art)
        if (artHash == lastGlowArtHash && lastGlowColor != 0) {
            val light = (fx.background as? InvCosCardLightDrawable)
                ?: InvCosCardLightDrawable().also {
                    fx.background = it
                }
            if (fx.layerType != View.LAYER_TYPE_NONE) {
                fx.setLayerType(View.LAYER_TYPE_NONE, null)
            }
            light.setCornerRadius(radius)
            light.setColor(lastGlowColor, night)
            fx.visibility = View.VISIBLE
            if (shouldRipple && fx.width > 0 && fx.height > 0) {
                val artCenterX = mediaArtHolder?.let { it.left + it.width * 0.5f - fx.width * 0.5f } ?: 0f
                val artCenterY = mediaArtHolder?.let { it.top + it.height * 0.5f - fx.height * 0.5f } ?: 0f
                light.playRipple(artCenterX, artCenterY)
            }
            return
        }
        val gen = lastBlurGeneration
        blurExecutor.execute {
            val dominant = extractDominantColor(art!!)
            handler.post {
                if (gen == lastBlurGeneration && mediaSurfaceFx != null) {
                    lastGlowArtHash = artHash
                    lastGlowColor = dominant
                    val light = (fx.background as? InvCosCardLightDrawable)
                        ?: InvCosCardLightDrawable().also {
                            fx.background = it
                        }
                    if (fx.layerType != View.LAYER_TYPE_NONE) {
                        fx.setLayerType(View.LAYER_TYPE_NONE, null)
                    }
                    light.setCornerRadius(radius)
                    light.setColor(dominant, night)
                    fx.visibility = View.VISIBLE
                    if (shouldRipple && fx.width > 0 && fx.height > 0) {
                        val artCenterX = mediaArtHolder?.let { it.left + it.width * 0.5f - fx.width * 0.5f } ?: 0f
                        val artCenterY = mediaArtHolder?.let { it.top + it.height * 0.5f - fx.height * 0.5f } ?: 0f
                        light.playRipple(artCenterX, artCenterY)
                    }
                }
            }
        }
    }

    private fun extractDominantColor(bitmap: Bitmap): Int {
        return try {
            val swSource = if (bitmap.config == Bitmap.Config.HARDWARE) {
                bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return 0xFF7B9CFF.toInt()
            } else {
                bitmap
            }
            val scaled = Bitmap.createScaledBitmap(swSource, 12, 12, true)
            if (swSource !== bitmap) swSource.recycle()
            var rSum = 0L
            var gSum = 0L
            var bSum = 0L
            var count = 0
            for (y in 0 until scaled.height) {
                for (x in 0 until scaled.width) {
                    val px = scaled.getPixel(x, y)
                    val r = (px ushr 16) and 0xFF
                    val g = (px ushr 8) and 0xFF
                    val b = px and 0xFF
                    val max = maxOf(r, g, b)
                    val min = minOf(r, g, b)
                    if (max > 32 && min < 235) {
                        rSum += r
                        gSum += g
                        bSum += b
                        count++
                    }
                }
            }
            if (scaled !== bitmap) scaled.recycle()
            if (count == 0) 0xFF7B9CFF.toInt()
            else Color.rgb((rSum / count).toInt(), (gSum / count).toInt(), (bSum / count).toInt())
        } catch (_: Throwable) {
            0xFF7B9CFF.toInt()
        }
    }

    private fun tintMediaControls(color: Int) {
        val csl = ColorStateList.valueOf(color)
        listOf(mediaPrev, mediaPlay, mediaNext, mediaOutputIcon).forEach { iv ->
            iv?.imageTintMode = PorterDuff.Mode.SRC_IN
            iv?.imageTintList = csl
        }
    }

    private fun blurBitmap(source: Bitmap): Bitmap? {
        return try {
            if (source.isRecycled || source.width <= 0 || source.height <= 0) return null
            val swSource = if (source.config == Bitmap.Config.HARDWARE) {
                source.copy(Bitmap.Config.ARGB_8888, false) ?: return null
            } else {
                source
            }
            val targetW = 36
            val targetH = ((swSource.height.toFloat() / swSource.width.coerceAtLeast(1)) * targetW)
                .roundToInt().coerceAtLeast(1)
            val scaled = Bitmap.createScaledBitmap(swSource, targetW, targetH, true)
            val copy = if (scaled.config == Bitmap.Config.ARGB_8888) {
                scaled
            } else {
                val argb = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
                Canvas(argb).drawBitmap(scaled, 0f, 0f, null)
                if (scaled !== swSource) scaled.recycle()
                argb
            }
            if (swSource !== source) swSource.recycle()
            applyBoxBlur(copy, 2)
        } catch (_: Throwable) {
            null
        }
    }

    private fun applyBoxBlur(bmp: Bitmap, radius: Int): Bitmap {
        val w = bmp.width
        val h = bmp.height
        val src = IntArray(w * h)
        val dst = IntArray(w * h)
        bmp.getPixels(src, 0, w, 0, 0, w, h)
        for (pass in 0..1) {
            for (y in 0 until h) {
                for (x in 0 until w) {
                    var r = 0
                    var g = 0
                    var b = 0
                    var count = 0
                    for (dy in -radius..radius) {
                        val yy = (y + dy).coerceIn(0, h - 1)
                        for (dx in -radius..radius) {
                            val xx = (x + dx).coerceIn(0, w - 1)
                            val c = src[yy * w + xx]
                            r += (c ushr 16) and 0xFF
                            g += (c ushr 8) and 0xFF
                            b += c and 0xFF
                            count++
                        }
                    }
                    dst[y * w + x] = Color.argb(0xFF, r / count, g / count, b / count)
                }
            }
            System.arraycopy(dst, 0, src, 0, src.size)
        }
        bmp.setPixels(dst, 0, w, 0, 0, w, h)
        return bmp
    }

    private fun Int.dp(): Int = (this * context.resources.displayMetrics.density).roundToInt()
}
