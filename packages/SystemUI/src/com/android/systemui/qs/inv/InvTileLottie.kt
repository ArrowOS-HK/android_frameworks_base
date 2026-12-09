/*
 * Copyright (C) 2026 ArrowOS-T
 * Copyright (C) 2026 The PenguinOS Project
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

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.ImageView
import com.airbnb.lottie.LottieAnimationView
import com.airbnb.lottie.LottieComposition
import com.airbnb.lottie.LottieCompositionFactory
import com.airbnb.lottie.LottieProperty
import com.airbnb.lottie.model.KeyPath
import com.android.systemui.R
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Loads and drives ColorOS QS Lottie toggle animations from `assets/cos/qs/`.
 * Supports dual active/inactive state transitions with dynamic start/end fill & stroke colors.
 */
object InvTileLottie {

    private const val DIR = "cos/qs"

    private data class TileLottieState(
        val spec: String,
        val active: Boolean,
        val offColor: Int,
        val onColor: Int
    )

    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val cache = ConcurrentHashMap<String, LottieComposition>()
    private val missing = ConcurrentHashMap.newKeySet<String>()

    fun hasLottie(spec: String?): Boolean = prefixForSpec(spec) != null

    private fun prefixForSpec(spec: String?): String? = when (spec?.lowercase()) {
        "wifi", "internet" -> "qs_wifi_lottie"
        "bt" -> "qs_bluetooth_lottie"
        "cell" -> "qs_cellular_lottie"
        "airplane" -> "qs_airplane_lottie"
        "dnd" -> "qs_dnd_lottie"
        "location" -> "qs_location_lottie"
        "rotation" -> "qs_rotation_lottie"
        "flashlight" -> "qs_flashlight_lottie"
        "hotspot" -> "qs_hotspot_lottie"
        "nfc" -> "qs_nfc_lottie"
        "night" -> "qs_eyeprotect_lottie"
        "battery" -> "qs_battery_lottie"
        else -> null
    }

    /**
     * Tiles whose signal/icon bars reflect live metrics keep their vector icon at rest
     * and only display Lottie while animating a state toggle.
     */
    private fun keepsOwnIcon(spec: String): Boolean {
        val lower = spec.lowercase()
        return lower == "wifi" || lower == "internet" || lower == "cell"
    }

    private fun loadAsync(
        context: Context,
        assetName: String,
        onReady: (LottieComposition?) -> Unit
    ) {
        cache[assetName]?.let {
            onReady(it)
            return
        }
        if (missing.contains(assetName)) {
            onReady(null)
            return
        }
        val appCtx = context.applicationContext
        executor.execute {
            val loaded = try {
                val json = appCtx.assets.open("$DIR/$assetName").bufferedReader().use { it.readText() }
                val res = LottieCompositionFactory.fromJsonStringSync(json, assetName)
                res.value
            } catch (_: Throwable) {
                null
            }
            if (loaded != null) {
                cache[assetName] = loaded
            } else {
                missing.add(assetName)
            }
            mainHandler.post { onReady(loaded) }
        }
    }

    /**
     * Binds or clears the ColorOS Lottie overlay on [lottieView] relative to [fallbackIcon].
     * When [enabled] is false or [spec] has no Lottie asset, [fallbackIcon] stays visible.
     */
    fun bind(
        context: Context,
        spec: String?,
        enabled: Boolean,
        active: Boolean,
        offColor: Int,
        onColor: Int,
        fallbackIcon: ImageView,
        lottieView: LottieAnimationView?
    ) {
        if (lottieView == null || !enabled || spec.isNullOrBlank()) {
            resetToFallback(fallbackIcon, lottieView)
            return
        }
        val prefix = prefixForSpec(spec)
        if (prefix == null) {
            resetToFallback(fallbackIcon, lottieView)
            return
        }

        val prev = lottieView.getTag(R.id.inv_lottie_state) as? TileLottieState
        val newState = TileLottieState(spec, active, offColor, onColor)
        if (prev == newState) return
        lottieView.setTag(R.id.inv_lottie_state, newState)

        val changed = prev != null && prev.spec == spec && prev.active != active
        val animate = changed && lottieView.isShown
        val activeAsset = "${prefix}_active_sep_dual_light.json"
        val turnAsset = if (active) activeAsset else "${prefix}_inactive_sep_dual_light.json"

        val startColor = if (animate) {
            if (active) offColor else onColor
        } else {
            offColor
        }
        val endColor = if (animate) {
            if (active) onColor else offColor
        } else {
            onColor
        }

        val targetAsset = if (animate) turnAsset else activeAsset
        loadAsync(context, targetAsset) { composition ->
            val currentTag = lottieView.getTag(R.id.inv_lottie_state) as? TileLottieState
            if (currentTag != newState) return@loadAsync

            // Never leave an inactive turn-off asset frozen at progress=0f (startColor=onColor)
            // if the view is hidden before playback starts.
            if (animate && !lottieView.isShown && !active && !keepsOwnIcon(spec)) {
                loadAsync(context, activeAsset) { activeComp ->
                    if (lottieView.getTag(R.id.inv_lottie_state) == newState) {
                        applyLoadedComposition(
                            spec = spec,
                            comp = activeComp,
                            active = false,
                            changed = false,
                            startColor = offColor,
                            endColor = onColor,
                            fallbackIcon = fallbackIcon,
                            lottieView = lottieView
                        )
                    }
                }
                return@loadAsync
            }

            val resolvedComp = composition ?: if (animate && !active) {
                // Fallback for assets without an explicit inactive animation
                loadAsync(context, activeAsset) { activeComp ->
                    if (lottieView.getTag(R.id.inv_lottie_state) == newState) {
                        applyLoadedComposition(
                            spec = spec,
                            comp = activeComp,
                            active = false,
                            changed = false,
                            startColor = offColor,
                            endColor = onColor,
                            fallbackIcon = fallbackIcon,
                            lottieView = lottieView
                        )
                    }
                }
                return@loadAsync
            } else {
                null
            }

            applyLoadedComposition(
                spec = spec,
                comp = resolvedComp,
                active = active,
                changed = animate,
                startColor = startColor,
                endColor = endColor,
                fallbackIcon = fallbackIcon,
                lottieView = lottieView
            ) {
                // After an inactive-transition clip finishes, re-anchor at active comp progress=0
                if (animate && !active && !keepsOwnIcon(spec)) {
                    loadAsync(context, activeAsset) { baseComp ->
                        if (lottieView.getTag(R.id.inv_lottie_state) == newState && baseComp != null) {
                            lottieView.setComposition(baseComp)
                            applyColorCallbacks(lottieView, offColor, onColor)
                            lottieView.progress = 0f
                        }
                    }
                }
            }
        }
    }

    private fun applyLoadedComposition(
        spec: String,
        comp: LottieComposition?,
        active: Boolean,
        changed: Boolean,
        startColor: Int,
        endColor: Int,
        fallbackIcon: ImageView,
        lottieView: LottieAnimationView,
        onAnimationFinished: (() -> Unit)? = null
    ) {
        if (comp == null) {
            resetToFallback(fallbackIcon, lottieView)
            return
        }

        val boundTag = lottieView.getTag(R.id.inv_lottie_state)
        lottieView.removeAllAnimatorListeners()
        lottieView.cancelAnimation()
        lottieView.setComposition(comp)
        applyColorCallbacks(lottieView, startColor, endColor)

        if (changed && lottieView.isShown) {
            fallbackIcon.visibility = View.INVISIBLE
            lottieView.visibility = View.VISIBLE
            lottieView.repeatCount = 0
            lottieView.progress = 0f
            lottieView.addAnimatorListener(object : AnimatorListenerAdapter() {
                private var cancelled = false

                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                    if (lottieView.getTag(R.id.inv_lottie_state) == boundTag && !keepsOwnIcon(spec)) {
                        lottieView.progress = if (active) 0.985f else 0f
                    }
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (cancelled && lottieView.getTag(R.id.inv_lottie_state) != boundTag) {
                        return
                    }
                    if (keepsOwnIcon(spec)) {
                        fallbackIcon.visibility = View.VISIBLE
                        lottieView.visibility = View.GONE
                    } else {
                        fallbackIcon.visibility = View.INVISIBLE
                        lottieView.visibility = View.VISIBLE
                        onAnimationFinished?.invoke()
                    }
                }
            })
            lottieView.playAnimation()
        } else if (keepsOwnIcon(spec)) {
            fallbackIcon.visibility = View.VISIBLE
            lottieView.visibility = View.GONE
        } else {
            fallbackIcon.visibility = View.INVISIBLE
            lottieView.visibility = View.VISIBLE
            lottieView.progress = if (active) 0.985f else 0f
        }
    }

    private fun applyColorCallbacks(
        lottieView: LottieAnimationView,
        startColor: Int,
        endColor: Int
    ) {
        lottieView.addValueCallback(KeyPath("**", "startFill", "**"), LottieProperty.COLOR) { startColor }
        lottieView.addValueCallback(KeyPath("**", "endFill", "**"), LottieProperty.COLOR) { endColor }
        lottieView.addValueCallback(KeyPath("**", "startStroke", "**"), LottieProperty.STROKE_COLOR) { startColor }
        lottieView.addValueCallback(KeyPath("**", "endStroke", "**"), LottieProperty.STROKE_COLOR) { endColor }
    }

    private fun resetToFallback(fallbackIcon: ImageView, lottieView: LottieAnimationView?) {
        fallbackIcon.visibility = View.VISIBLE
        if (lottieView != null) {
            lottieView.removeAllAnimatorListeners()
            lottieView.cancelAnimation()
            lottieView.setTag(R.id.inv_lottie_state, null)
            lottieView.visibility = View.GONE
        }
    }
}
