/*
 * Copyright (C) 2021 The Android Open Source Project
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

package com.android.systemui.shade

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.annotation.IdRes
import android.app.StatusBarManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.os.Trace
import android.os.Trace.TRACE_TAG_APP
import android.os.UserHandle;
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.Settings
import android.util.Pair
import android.view.DisplayCutout
import android.view.Gravity
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.widget.TextView
import androidx.annotation.VisibleForTesting
import androidx.constraintlayout.motion.widget.MotionLayout
import androidx.constraintlayout.widget.ConstraintSet
import com.android.internal.policy.SystemBarUtils
import com.android.settingslib.Utils
import com.android.systemui.Dumpable
import com.android.systemui.R
import com.android.systemui.animation.Interpolators
import com.android.systemui.animation.ShadeInterpolation
import com.android.systemui.battery.BatteryMeterView
import com.android.systemui.battery.BatteryMeterViewController
import com.android.systemui.demomode.DemoMode
import com.android.systemui.demomode.DemoModeController
import com.android.systemui.dump.DumpManager
import com.android.systemui.plugins.ActivityStarter
import com.android.systemui.qs.ChipVisibilityListener
import com.android.systemui.qs.HeaderPrivacyIconsController
import com.android.systemui.qs.TileUtils
import com.android.systemui.qs.carrier.QSCarrierGroup
import com.android.systemui.qs.carrier.QSCarrierGroupController
import com.android.systemui.qs.inv.InvStyleHelper
import com.android.systemui.shade.ShadeHeaderController.Companion.HEADER_TRANSITION_ID
import com.android.systemui.shade.ShadeHeaderController.Companion.LARGE_SCREEN_HEADER_CONSTRAINT
import com.android.systemui.shade.ShadeHeaderController.Companion.LARGE_SCREEN_HEADER_TRANSITION_ID
import com.android.systemui.shade.ShadeHeaderController.Companion.QQS_HEADER_CONSTRAINT
import com.android.systemui.shade.ShadeHeaderController.Companion.QS_HEADER_CONSTRAINT
import com.android.systemui.statusbar.phone.StatusBarContentInsetsProvider
import com.android.systemui.statusbar.phone.StatusBarIconController
import com.android.systemui.statusbar.phone.StatusBarLocation
import com.android.systemui.statusbar.phone.StatusIconContainer
import com.android.systemui.statusbar.phone.dagger.CentralSurfacesComponent.CentralSurfacesScope
import com.android.systemui.statusbar.phone.dagger.StatusBarViewModule.SHADE_HEADER
import com.android.systemui.statusbar.policy.Clock
import com.android.systemui.statusbar.policy.ConfigurationController
import com.android.systemui.statusbar.policy.VariableDateView
import com.android.systemui.statusbar.policy.VariableDateViewController
import com.android.systemui.tuner.TunerService
import com.android.systemui.tuner.TunerService.Tunable
import com.android.systemui.util.ViewController
import java.io.PrintWriter
import javax.inject.Inject
import javax.inject.Named
import kotlin.math.roundToInt

import com.android.systemui.flags.FeatureFlags
import com.android.systemui.flags.Flags

/**
 * Controller for QS header.
 *
 * [header] is a [MotionLayout] that has two transitions:
 * * [HEADER_TRANSITION_ID]: [QQS_HEADER_CONSTRAINT] <-> [QS_HEADER_CONSTRAINT] for portrait
 *   handheld device configuration.
 * * [LARGE_SCREEN_HEADER_TRANSITION_ID]: [LARGE_SCREEN_HEADER_CONSTRAINT] for all other
 *   configurations
 */
@CentralSurfacesScope
class ShadeHeaderController
@Inject
constructor(
    @Named(SHADE_HEADER) private val header: MotionLayout,
    private val statusBarIconController: StatusBarIconController,
    private val tintedIconManagerFactory: StatusBarIconController.TintedIconManager.Factory,
    private val privacyIconsController: HeaderPrivacyIconsController,
    private val insetsProvider: StatusBarContentInsetsProvider,
    private val configurationController: ConfigurationController,
    private val context: Context,
    private val tunerService: TunerService,
    private val variableDateViewControllerFactory: VariableDateViewController.Factory,
    @Named(SHADE_HEADER) private val batteryMeterViewController: BatteryMeterViewController,
    private val dumpManager: DumpManager,
    private val qsCarrierGroupControllerBuilder: QSCarrierGroupController.Builder,
    private val combinedShadeHeadersConstraintManager: CombinedShadeHeadersConstraintManager,
    private val demoModeController: DemoModeController,
    private val qsBatteryModeController: QsBatteryModeController,
    private val activityStarter: ActivityStarter,
    private val featureFlags: FeatureFlags
) : ViewController<View>(header), Dumpable, View.OnClickListener, View.OnLongClickListener {

    companion object {
        /** IDs for transitions and constraints for the [MotionLayout]. */
        @VisibleForTesting internal val HEADER_TRANSITION_ID = R.id.header_transition
        @VisibleForTesting
        internal val LARGE_SCREEN_HEADER_TRANSITION_ID = R.id.large_screen_header_transition
        @VisibleForTesting internal val QQS_HEADER_CONSTRAINT = R.id.qqs_header_constraint
        @VisibleForTesting internal val QS_HEADER_CONSTRAINT = R.id.qs_header_constraint
        @VisibleForTesting
        internal val LARGE_SCREEN_HEADER_CONSTRAINT = R.id.large_screen_header_constraint

        internal val QS_BATTERY_STYLE =
            "system:" + Settings.System.QS_BATTERY_STYLE

        internal val STATUS_BAR_BATTERY_STYLE =
            "system:" + Settings.System.STATUS_BAR_BATTERY_STYLE

        internal val QS_SHOW_BATTERY_PERCENT =
            "system:" + Settings.System.QS_SHOW_BATTERY_PERCENT

        private fun Int.stateToString() =
            when (this) {
                QQS_HEADER_CONSTRAINT -> "QQS Header"
                QS_HEADER_CONSTRAINT -> "QS Header"
                LARGE_SCREEN_HEADER_CONSTRAINT -> "Large Screen Header"
                else -> "Unknown state $this"
            }
    }

    private var qsBatteryPercent = Settings.System.getIntForUser(
             context.contentResolver, Settings.System.QS_SHOW_BATTERY_PERCENT, 2, UserHandle.USER_CURRENT)
    private var batteryStyle = Settings.System.getIntForUser(
             context.contentResolver, Settings.System.STATUS_BAR_BATTERY_STYLE, 0, UserHandle.USER_CURRENT)
    private var qsBatteryStyle = Settings.System.getIntForUser(
             context.contentResolver, Settings.System.QS_BATTERY_STYLE, -1, UserHandle.USER_CURRENT)
    private val cosClipRect = Rect()

    private lateinit var iconManager: StatusBarIconController.TintedIconManager
    private lateinit var carrierIconSlots: List<String>
    private lateinit var qsCarrierGroupController: QSCarrierGroupController

    private val batteryIcon: BatteryMeterView = header.findViewById(R.id.batteryRemainingIcon)
    private val clock: Clock = header.findViewById(R.id.clock)
    private val date: TextView = header.findViewById(R.id.date)
    private val iconContainer: StatusIconContainer = header.findViewById(R.id.statusIcons)
    private val qsCarrierGroup: QSCarrierGroup = header.findViewById(R.id.carrier_group)
    private val vibrator: Vibrator = header.context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator

    private var sbPaddingLeft = 0
    private var sbPaddingRight = 0
    private var roundedCorners = 0
    private var cutout: DisplayCutout? = null
    private var lastInsets: WindowInsets? = null
    private var textColorPrimary = Color.TRANSPARENT

    private var privacyChipVisible = false
    private var cosHeaderConstraintsApplied = false
    private var invTopHeaderConstraintModesApplied = false
    private var lastInvQsActive = TileUtils.isInvQsEnabled(context)
    private val tmpParentLoc = IntArray(2)
    private val tmpAnchorLoc = IntArray(2)
    private val tmpSvLoc = IntArray(2)
    private var cosPreDrawRegistered = false
    private val cosPreDrawListener = ViewTreeObserver.OnPreDrawListener {
        if (visible && TileUtils.isInvQsEnabled(context)) {
            applyInvTopHeaderVisibility()
            if (isCosExpandedHeaderMode()) {
                syncCosHeaderPosition(qsExpandedFraction.coerceIn(0f, 1f))
            }
        }
        true
    }
    private var qsDisabled = false
    private var visible = false
        set(value) {
            if (field == value) {
                return
            }
            field = value
            updateListeners()
        }

    private var customizing = false
        set(value) {
            if (field != value) {
                field = value
                updateVisibility()
            }
        }

    /**
     * Whether the QQS/QS part of the shade is visible. This is particularly important in
     * Lockscreen, as the shade is visible but QS is not.
     */
    var qsVisible = false
        set(value) {
            if (field == value) {
                return
            }
            field = value
            onShadeExpandedChanged()
        }

    /**
     * Whether we are in a configuration with large screen width. In this case, the header is a
     * single line.
     */
    var largeScreenActive = false
        set(value) {
            if (field == value) {
                return
            }
            field = value
            onHeaderStateChanged()
        }

    /** Expansion fraction of the QQS/QS shade. This is not the expansion between QQS <-> QS. */
    var shadeExpandedFraction = -1f
        set(value) {
            if (field != value) {
                field = value
                if (qsVisible) {
                    header.alpha = ShadeInterpolation.getContentAlpha(value)
                }
            }
        }

    /** Expansion fraction of the QQS <-> QS animation. */
    var qsExpandedFraction = -1f
        set(value) {
            if (field != value) {
                field = value
                if (visible) {
                    updatePosition()
                }
            }
        }

    /** Current scroll of QS. */
    var qsScrollY = 0
        set(value) {
            if (field != value) {
                field = value
                updateScrollY()
            }
        }

    private val insetListener =
        View.OnApplyWindowInsetsListener { view, insets ->
            updateConstraintsForInsets(view as MotionLayout, insets)
            lastInsets = WindowInsets(insets)

            view.onApplyWindowInsets(insets)
        }

    private val demoModeReceiver =
        object : DemoMode {
            override fun demoCommands() = listOf(DemoMode.COMMAND_CLOCK)
            override fun dispatchDemoCommand(command: String, args: Bundle) =
                clock.dispatchDemoCommand(command, args)
            override fun onDemoModeStarted() = clock.onDemoModeStarted()
            override fun onDemoModeFinished() = clock.onDemoModeFinished()
        }

    private val chipVisibilityListener: ChipVisibilityListener =
        object : ChipVisibilityListener {
            override fun onChipVisibilityRefreshed(visible: Boolean) {
                // If the privacy chip is visible, we hide the status icons and battery remaining
                // icon, only in QQS.
                privacyChipVisible = visible
                val update =
                    combinedShadeHeadersConstraintManager.privacyChipVisibilityConstraints(visible)
                header.updateAllConstraints(update)
                setBatteryClickable(qsExpandedFraction == 1f || !visible)
                updatePosition()
            }
        }

    private val invHeaderVisibilityListener = Runnable {
        val invQsNow = TileUtils.isInvQsEnabled(context)
        val invChanged = invQsNow != lastInvQsActive
        lastInvQsActive = invQsNow
        if (invChanged) {
            if (!invQsNow) {
                (date as? VariableDateView)?.freezeSwitching = false
                updateInvTopHeaderConstraintModes(false)
                clock.alpha = 1f
                date.alpha = 1f
                qsCarrierGroup.alpha = 1f
                clock.visibility = View.VISIBLE
                date.visibility = View.VISIBLE
                qsCarrierGroup.visibility = View.VISIBLE
                updateTransition()
            }
            updateResources()
            updateScrollY()
        }
        updateHeaderInkColors()
        updatePosition()
    }

    private val configurationControllerListener =
        object : ConfigurationController.ConfigurationListener {
            override fun onConfigChanged(newConfig: Configuration?) {
                val left =
                    header.resources.getDimensionPixelSize(
                        R.dimen.large_screen_shade_header_left_padding
                    )
                header.setPadding(
                    left,
                    header.paddingTop,
                    header.paddingRight,
                    header.paddingBottom
                )
            }

            override fun onDensityOrFontScaleChanged() {
                loadConstraints()
                header.minHeight =
                    resources.getDimensionPixelSize(R.dimen.large_screen_shade_header_min_height)
                lastInsets?.let { updateConstraintsForInsets(header, it) }
                onThemeChanged()
            }

            override fun onUiModeChanged() {
                context.theme.applyStyle(R.style.QSHeaderTheme, true)
                updateResources()
            }

            override fun onThemeChanged() {
                clock.setTextAppearance(R.style.TextAppearance_QS_Status)
                date.setTextAppearance(R.style.TextAppearance_QS_Status)
                qsCarrierGroup.updateTextAppearance(R.style.TextAppearance_QS_Status_Carriers)
                updateResources()
            }
        }

    fun updateQsBatteryStyle() {
        if (qsBatteryStyle >= 0)  {
            batteryIcon.setBatteryStyle(qsBatteryStyle)
        } else {
            batteryIcon.setBatteryStyle(batteryStyle)
        }
        batteryIcon.setBatteryPercent(qsBatteryPercent)
    }

    override fun onInit() {
        val tunable = Tunable { key: String?, value: String? ->
            when (key) {
                QS_SHOW_BATTERY_PERCENT ->
                    qsBatteryPercent = TunerService.parseInteger(value, 1)
                STATUS_BAR_BATTERY_STYLE ->
                    batteryStyle = TunerService.parseInteger(value, 0)
                QS_BATTERY_STYLE ->
                    qsBatteryStyle = TunerService.parseInteger(value, -1)
            }
        }

        tunerService.addTunable(tunable,
                QS_BATTERY_STYLE,
                STATUS_BAR_BATTERY_STYLE,
                QS_SHOW_BATTERY_PERCENT)

        variableDateViewControllerFactory.create(date as VariableDateView).init()
        batteryMeterViewController.init()
        updateQsBatteryStyle()

        iconManager = tintedIconManagerFactory.create(iconContainer, StatusBarLocation.QS)
        iconManager.setTint(
            Utils.getColorAttrDefaultColor(header.context, android.R.attr.textColorPrimary)
        )

        carrierIconSlots = if (featureFlags.isEnabled(Flags.COMBINED_STATUS_BAR_SIGNAL_ICONS)) {
            listOf(
                header.context.getString(com.android.internal.R.string.status_bar_no_calling),
                header.context.getString(com.android.internal.R.string.status_bar_call_strength)
            )
        } else {
            listOf(header.context.getString(com.android.internal.R.string.status_bar_mobile))
        }
        qsCarrierGroupController =
            qsCarrierGroupControllerBuilder.setQSCarrierGroup(qsCarrierGroup).build()

        privacyIconsController.onParentVisible()

        // click actions
        clock.setOnClickListener(this)
        date.setOnClickListener(this)
        setBatteryClickable(true)
    }

    override fun onClick(v: View) {
        if (v == clock) {
            activityStarter.postStartActivityDismissingKeyguard(Intent(
                    AlarmClock.ACTION_SHOW_ALARMS), 0)
        } else if (v == date) {
            val builder: Uri.Builder = CalendarContract.CONTENT_URI.buildUpon()
            builder.appendPath("time")
            builder.appendPath(System.currentTimeMillis().toString())
            val todayIntent: Intent = Intent(Intent.ACTION_VIEW, builder.build())
            activityStarter.postStartActivityDismissingKeyguard(todayIntent, 0)
        } else if (v == batteryIcon) {
            activityStarter.postStartActivityDismissingKeyguard(Intent(
                    Intent.ACTION_POWER_USAGE_SUMMARY), 0)
        }
    }

    override fun onLongClick(v: View): Boolean {
        if (v == clock || v == date) {
            val nIntent: Intent = Intent(Intent.ACTION_MAIN)
            nIntent.setClassName("com.android.settings",
                    "com.android.settings.Settings\$DateTimeSettingsActivity")
            activityStarter.startActivity(nIntent, true /* dismissShade */)
            vibrator.vibrate(VibrationEffect.createOneShot(50, VibrationEffect.DEFAULT_AMPLITUDE))
            return true
        }
        return false
    }

    override fun onViewAttached() {
        privacyIconsController.chipVisibilityListener = chipVisibilityListener
        updateVisibility()
        updateTransition()
        updateResources()

        header.setOnApplyWindowInsetsListener(insetListener)

        clock.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            val newPivot = if (v.isLayoutRtl) v.width.toFloat() else 0f
            v.pivotX = newPivot
            v.pivotY = v.height.toFloat() / 2

            val cosExpanded = isCosExpandedHeaderMode()
            val carrierStartPad = if (largeScreenActive || cosExpanded) 0 else (v.width * v.scaleX).toInt()
            if (qsCarrierGroup.paddingStart != carrierStartPad) {
                qsCarrierGroup.setPaddingRelative(carrierStartPad, 0, 0, 0)
            }
        }

        dumpManager.registerDumpable(this)
        configurationController.addCallback(configurationControllerListener)
        demoModeController.addCallback(demoModeReceiver)
        statusBarIconController.addIconGroup(iconManager)
        InvStyleHelper.registerHeaderVisibilityListener(invHeaderVisibilityListener)
    }

    override fun onViewDetached() {
        updateCosPreDrawListener(false)
        InvStyleHelper.unregisterHeaderVisibilityListener(invHeaderVisibilityListener)
        privacyIconsController.chipVisibilityListener = null
        dumpManager.unregisterDumpable(this::class.java.simpleName)
        configurationController.removeCallback(configurationControllerListener)
        demoModeController.removeCallback(demoModeReceiver)
        statusBarIconController.removeIconGroup(iconManager)
    }

    fun disable(state1: Int, state2: Int, animate: Boolean) {
        val disabled = state2 and StatusBarManager.DISABLE2_QUICK_SETTINGS != 0
        if (disabled == qsDisabled) return
        qsDisabled = disabled
        updateVisibility()
    }

    fun startCustomizingAnimation(show: Boolean, duration: Long) {
        header
            .animate()
            .setDuration(duration)
            .alpha(if (show) 0f else 1f)
            .setInterpolator(if (show) Interpolators.ALPHA_OUT else Interpolators.ALPHA_IN)
            .setListener(CustomizerAnimationListener(show))
            .start()
    }

    private fun loadConstraints() {
        cosHeaderConstraintsApplied = false
        invTopHeaderConstraintModesApplied = false
        // Use resources.getXml instead of passing the resource id due to bug b/205018300
        header
            .getConstraintSet(QQS_HEADER_CONSTRAINT)
            .load(context, resources.getXml(R.xml.qqs_header))
        header
            .getConstraintSet(QS_HEADER_CONSTRAINT)
            .load(context, resources.getXml(R.xml.qs_header))
        header
            .getConstraintSet(LARGE_SCREEN_HEADER_CONSTRAINT)
            .load(context, resources.getXml(R.xml.large_screen_shade_header))
    }

    private fun updateConstraintsForInsets(view: MotionLayout, insets: WindowInsets) {
        val cutout = insets.displayCutout.also { this.cutout = it }

        val sbInsets: Pair<Int, Int> = insetsProvider.getStatusBarContentInsetsForCurrentRotation()
        val cutoutLeft = sbInsets.first + sbPaddingLeft
        val cutoutRight = sbInsets.second + sbPaddingRight
        val hasCornerCutout: Boolean = insetsProvider.currentRotationHasCornerCutout()
        updateQQSPaddings()
        // Set these guides as the left/right limits for content that lives in the top row, using
        // cutoutLeft and cutoutRight
        var changes =
            combinedShadeHeadersConstraintManager.edgesGuidelinesConstraints(
                if (view.isLayoutRtl) cutoutRight else cutoutLeft,
                header.paddingStart,
                if (view.isLayoutRtl) cutoutLeft else cutoutRight,
                header.paddingEnd
            )

        if (cutout != null) {
            val topCutout = cutout.boundingRectTop
            if (topCutout.isEmpty || hasCornerCutout) {
                changes += combinedShadeHeadersConstraintManager.emptyCutoutConstraints()
            } else {
                changes +=
                    combinedShadeHeadersConstraintManager.centerCutoutConstraints(
                        view.isLayoutRtl,
                        (view.width - view.paddingLeft - view.paddingRight - topCutout.width()) / 2
                    )
            }
        } else {
            changes += combinedShadeHeadersConstraintManager.emptyCutoutConstraints()
        }

        view.updateAllConstraints(changes)
        updateBatteryMode()
        updatePosition()
    }

    private fun updateBatteryMode() {
        qsBatteryModeController.getBatteryMode(cutout, qsExpandedFraction)?.let {
            batteryIcon.setPercentShowMode(it)
        }
        updateQsBatteryStyle()
    }

    private fun updateScrollY() {
        val invQs = TileUtils.isInvQsEnabled(context)
        if (!largeScreenActive && !invQs && qsExpandedFraction > 0f) {
            header.scrollY = qsScrollY
        } else if (header.scrollY != 0) {
            header.scrollY = 0
        }
        if (invQs) {
            updatePosition()
        }
    }

    private fun onShadeExpandedChanged() {
        if (qsVisible) {
            privacyIconsController.startListening()
        } else {
            privacyIconsController.stopListening()
        }
        updateVisibility()
        updatePosition()
    }

    private fun onHeaderStateChanged() {
        updateTransition()
    }

    /**
     * If not using [combinedHeaders] this should only be visible on large screen. Else, it should
     * be visible any time the QQS/QS shade is open.
     */
    private fun updateVisibility() {
        val visibility =
            if (qsDisabled) {
                View.GONE
            } else if (qsVisible && !customizing) {
                View.VISIBLE
            } else {
                View.INVISIBLE
            }
        if (header.visibility != visibility) {
            header.visibility = visibility
            visible = visibility == View.VISIBLE
        }
        if (!visible) {
            updateCosPreDrawListener(false)
        } else if (TileUtils.isInvQsEnabled(context)) {
            updateCosPreDrawListener(true)
            applyInvTopHeaderVisibility()
        }
        if (qsVisible && shadeExpandedFraction >= 0f) {
            header.alpha = ShadeInterpolation.getContentAlpha(shadeExpandedFraction)
        }
        updateQsBatteryStyle()
    }

    private fun updateTransition() {
        if (largeScreenActive) {
            logInstantEvent("Large screen constraints set")
            header.setTransition(LARGE_SCREEN_HEADER_TRANSITION_ID)
        } else {
            logInstantEvent("Small screen constraints set")
            header.setTransition(HEADER_TRANSITION_ID)
        }
        header.jumpToState(header.startState)
        updatePosition()
        updateScrollY()
    }

    private fun isCosExpandedHeaderMode(): Boolean =
        TileUtils.isInvQsEnabled(context) &&
            !largeScreenActive &&
            !customizing &&
            !InvStyleHelper.isInvEditMode() &&
            InvStyleHelper.isCosExpandedHeaderActive()

    private fun updateQQSConstraintsForCos(cosActive: Boolean) {
        if (cosHeaderConstraintsApplied == cosActive) return
        cosHeaderConstraintsApplied = cosActive
        val minHeight = resources.getDimensionPixelSize(R.dimen.large_screen_shade_header_min_height)
        header.updateConstraints(QQS_HEADER_CONSTRAINT) {
            clear(R.id.carrier_group, ConstraintSet.START)
            clear(R.id.carrier_group, ConstraintSet.END)
            clear(R.id.carrier_group, ConstraintSet.TOP)
            clear(R.id.carrier_group, ConstraintSet.BOTTOM)
            constrainHeight(R.id.carrier_group, minHeight)
            constrainWidth(R.id.carrier_group, ConstraintSet.WRAP_CONTENT)
            if (cosActive) {
                constrainedWidth(R.id.carrier_group, true)
                connect(R.id.carrier_group, ConstraintSet.START, R.id.begin_guide, ConstraintSet.START)
                connect(R.id.carrier_group, ConstraintSet.END, R.id.barrier, ConstraintSet.START)
                connect(R.id.carrier_group, ConstraintSet.TOP, ConstraintSet.PARENT_ID, ConstraintSet.TOP)
                connect(R.id.carrier_group, ConstraintSet.BOTTOM, ConstraintSet.PARENT_ID, ConstraintSet.BOTTOM)
                setHorizontalBias(R.id.carrier_group, 0f)
                setVisibilityMode(R.id.carrier_group, ConstraintSet.VISIBILITY_MODE_IGNORE)
                setAlpha(R.id.carrier_group, 1f)
            } else {
                constrainedWidth(R.id.carrier_group, false)
                connect(R.id.carrier_group, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END)
                connect(R.id.carrier_group, ConstraintSet.TOP, ConstraintSet.PARENT_ID, ConstraintSet.TOP)
                setVisibilityMode(R.id.carrier_group, ConstraintSet.VISIBILITY_MODE_NORMAL)
                setAlpha(R.id.carrier_group, 0f)
            }
        }
    }

    private fun updateInvTopHeaderConstraintModes(invQs: Boolean) {
        if (invTopHeaderConstraintModesApplied == invQs) return
        invTopHeaderConstraintModesApplied = invQs
        val mode = if (invQs) {
            ConstraintSet.VISIBILITY_MODE_IGNORE
        } else {
            ConstraintSet.VISIBILITY_MODE_NORMAL
        }
        val applyMode: ConstraintChange = {
            setVisibilityMode(R.id.clock, mode)
            setVisibilityMode(R.id.date, mode)
            if (!invQs) {
                setAlpha(R.id.clock, 1f)
                setAlpha(R.id.date, 1f)
                setVisibility(R.id.clock, View.VISIBLE)
                setVisibility(R.id.date, View.VISIBLE)
            }
        }
        header.updateConstraints(QQS_HEADER_CONSTRAINT, applyMode)
        header.updateConstraints(LARGE_SCREEN_HEADER_CONSTRAINT, applyMode)
    }

    private fun applyInvTopHeaderVisibility() {
        val clampedQs = qsExpandedFraction.coerceIn(0f, 1f)
        val invExpanded = clampedQs > 0.05f &&
            InvStyleHelper.isInvExpandedHeaderVisible() &&
            !InvStyleHelper.isInvEditMode()
        val hideTopClock = largeScreenActive || customizing || invExpanded
        val topClockAlpha = if (hideTopClock) {
            0f
        } else {
            (1f - clampedQs * 8f).coerceIn(0f, 1f)
        }
        (date as? VariableDateView)?.freezeSwitching = clampedQs > 0.01f
        if (clock.alpha != topClockAlpha) {
            clock.alpha = topClockAlpha
        }
        if (date.alpha != topClockAlpha) {
            date.alpha = topClockAlpha
        }
        // MotionLayout keeps re-applying scene alpha/visibility on layout passes, so enforce both
        // visibility and alpha here and in pre-draw to avoid flickering while expanding QS.
        val topHeaderVisibility = if (topClockAlpha <= 0.05f) View.INVISIBLE else View.VISIBLE
        if (clock.visibility != topHeaderVisibility) {
            clock.visibility = topHeaderVisibility
        }
        if (date.visibility != topHeaderVisibility) {
            date.visibility = topHeaderVisibility
        }
    }

    private fun updatePosition() {
        val invQs = TileUtils.isInvQsEnabled(context)
        val cosExpanded = isCosExpandedHeaderMode()
        updateInvTopHeaderConstraintModes(invQs)
        updateQQSConstraintsForCos(cosExpanded)

        if (!largeScreenActive && visible) {
            logInstantEvent("updatePosition: $qsExpandedFraction")
            val targetProgress = if (invQs) 0f else qsExpandedFraction
            if (header.progress != targetProgress) {
                header.progress = targetProgress
            }
            updateBatteryMode()
        }
        val carrierStartPad = if (largeScreenActive || cosExpanded) 0 else (clock.width * clock.scaleX).toInt()
        if (qsCarrierGroup.paddingStart != carrierStartPad) {
            qsCarrierGroup.setPaddingRelative(carrierStartPad, 0, 0, 0)
        }
        val targetCarrierGravity = if (cosExpanded) {
            Gravity.START or Gravity.CENTER_VERTICAL
        } else {
            Gravity.END or Gravity.CENTER_VERTICAL
        }
        if (qsCarrierGroup.gravity != targetCarrierGravity) {
            qsCarrierGroup.gravity = targetCarrierGravity
        }
        if (invQs) {
            updateCosPreDrawListener(visible)
            applyInvTopHeaderVisibility()
            val clampedQs = qsExpandedFraction.coerceIn(0f, 1f)

            if (cosExpanded) {
                val cosRowT = ((clampedQs - 0.14f) / 0.50f).coerceIn(0f, 1f)
                syncCosHeaderPosition(clampedQs)
                if (qsVisible && shadeExpandedFraction >= 0f) {
                    header.alpha = ShadeInterpolation.getContentAlpha(shadeExpandedFraction)
                }
                qsCarrierGroup.alpha = cosRowT
                val carrierVis = if (cosRowT <= 0.02f) View.INVISIBLE else View.VISIBLE
                if (qsCarrierGroup.visibility != carrierVis) {
                    qsCarrierGroup.visibility = carrierVis
                }
                val invConfig = com.android.systemui.qs.inv.InvPanelConfig(context)
                val targetSidePad = if (invConfig.compactStyle) invConfig.computeSidePaddingPx() else 0
                val baseSidePad = maxOf(sbPaddingLeft, header.paddingStart)
                val extraSidePad = (targetSidePad - baseSidePad).coerceAtLeast(0)
                val shiftPxRef = (resources.getDimensionPixelSize(R.dimen.inv_header_normal_padding_top) +
                    resources.getDimensionPixelSize(R.dimen.inv_qs_header_button_size)).toFloat().coerceAtLeast(1f)
                val dockT = if (qsScrollY > 0) {
                    (header.translationY / shiftPxRef).coerceIn(0f, 1f)
                } else {
                    1f
                }
                val sideShift = extraSidePad * cosRowT * dockT
                val rtlSign = if (header.isLayoutRtl) -1f else 1f
                qsCarrierGroup.translationX = rtlSign * sideShift
                iconContainer.translationX = -rtlSign * sideShift
                batteryIcon.translationX = -rtlSign * sideShift
            } else {
                if (qsCarrierGroup.translationX != 0f) qsCarrierGroup.translationX = 0f
                if (iconContainer.translationX != 0f) iconContainer.translationX = 0f
                if (batteryIcon.translationX != 0f) batteryIcon.translationX = 0f
                if (header.translationY != 0f) {
                    header.translationY = 0f
                }
                if (header.clipBounds != null) {
                    header.clipBounds = null
                }
                if (qsVisible && shadeExpandedFraction >= 0f) {
                    header.alpha = ShadeInterpolation.getContentAlpha(shadeExpandedFraction)
                }
                if (qsCarrierGroup.alpha != 0f) {
                    qsCarrierGroup.alpha = 0f
                }
                if (qsCarrierGroup.visibility != View.INVISIBLE) {
                    qsCarrierGroup.visibility = View.INVISIBLE
                }
            }
        } else {
            (date as? VariableDateView)?.freezeSwitching = false
            updateCosPreDrawListener(false)
            if (qsCarrierGroup.translationX != 0f) qsCarrierGroup.translationX = 0f
            if (iconContainer.translationX != 0f) iconContainer.translationX = 0f
            if (batteryIcon.translationX != 0f) batteryIcon.translationX = 0f
            if (header.translationY != 0f) {
                header.translationY = 0f
            }
            if (header.clipBounds != null) {
                header.clipBounds = null
            }
        }
        setBatteryClickable(qsExpandedFraction == 1f || !privacyChipVisible)
    }

    private fun updateCosPreDrawListener(shouldAttach: Boolean) {
        if (shouldAttach == cosPreDrawRegistered) return
        val vto = header.viewTreeObserver
        if (!vto.isAlive) return
        if (shouldAttach) {
            vto.addOnPreDrawListener(cosPreDrawListener)
            cosPreDrawRegistered = true
        } else {
            vto.removeOnPreDrawListener(cosPreDrawListener)
            cosPreDrawRegistered = false
        }
    }

    private fun syncCosHeaderPosition(clampedQs: Float) {
        val cosRowT = ((clampedQs - 0.14f) / 0.50f).coerceIn(0f, 1f)
        val sbH = maxOf(
            SystemBarUtils.getStatusBarHeight(context),
            (24f * resources.displayMetrics.density).toInt()
        )
        val cosTopPad = sbH + resources.getDimensionPixelSize(R.dimen.inv_header_normal_padding_top)
        val headerParent = header.parent as? View
        val headerNormal = InvStyleHelper.getInvHeaderNormalView()
        val anchorBtn = InvStyleHelper.getInvHeaderAnchorBtn()
            ?.takeIf { it.visibility != View.GONE && it.height > 0 }
            ?: headerNormal
        val scrollView = InvStyleHelper.getInvScrollView() as? com.android.systemui.qs.NonInterceptingScrollView

        val rowCenterInHeader = if (qsCarrierGroup.height > 0) {
            qsCarrierGroup.top + qsCarrierGroup.height * 0.5f
        } else {
            header.paddingTop +
                resources.getDimensionPixelSize(R.dimen.large_screen_shade_header_min_height) * 0.5f
        }
        val minDockedY = (sbH * 0.48f) - rowCenterInHeader
        val targetY: Float
        if (headerParent != null && headerParent.isAttachedToWindow &&
            headerNormal != null && headerNormal.isAttachedToWindow &&
            anchorBtn != null && anchorBtn.isAttachedToWindow && anchorBtn.height > 0
        ) {
            headerParent.getLocationInWindow(tmpParentLoc)
            anchorBtn.getLocationInWindow(tmpAnchorLoc)
            val scaleY = headerNormal.scaleY.takeIf { it.isFinite() && it > 0.1f } ?: 1f
            val anchorBottomWinY = tmpAnchorLoc[1] + anchorBtn.height * scaleY
            var stretchDeltaY = 0f
            if (scrollView != null && scrollView.isAttachedToWindow && scrollView.height > 0) {
                scrollView.getLocationInWindow(tmpSvLoc)
                val stretchOriginWinY = tmpSvLoc[1] + scrollView.paddingTop
                val anchorInViewport = anchorBottomWinY - stretchOriginWinY
                stretchDeltaY = scrollView.getStretchTranslationY(anchorInViewport)
            }
            val gapCenterInParent =
                (anchorBottomWinY - tmpParentLoc[1]) +
                    stretchDeltaY +
                    (headerNormal.paddingBottom * scaleY * 0.5f)
            val expandedHeaderY = gapCenterInParent - rowCenterInHeader
            val boundedY = if (qsScrollY > 0) maxOf(minDockedY, expandedHeaderY) else expandedHeaderY
            targetY = cosRowT * boundedY
        } else {
            val shiftPx = (cosTopPad -
                resources.getDimensionPixelSize(R.dimen.inv_shade_header_top_padding) +
                resources.getDimensionPixelSize(R.dimen.inv_qs_header_button_size)).toFloat()
            val scrollOffset = qsScrollY.coerceAtLeast(0).toFloat()
            targetY = maxOf(minDockedY, cosRowT * shiftPx - scrollOffset)
        }

        if (kotlin.math.abs(header.translationY - targetY) > 0.1f) {
            header.translationY = targetY
        }
        if (header.clipBounds != null) {
            header.clipBounds = null
        }
    }

    private fun logInstantEvent(message: String) {
        Trace.instantForTrack(TRACE_TAG_APP, "LargeScreenHeaderController", message)
    }

    private fun updateListeners() {
        qsCarrierGroupController.setListening(visible)
        if (visible) {
            updateSingleCarrier(qsCarrierGroupController.isSingleCarrier)
            qsCarrierGroupController.setOnSingleCarrierChangedListener { updateSingleCarrier(it) }
        } else {
            qsCarrierGroupController.setOnSingleCarrierChangedListener(null)
        }
    }

    private fun updateSingleCarrier(singleCarrier: Boolean) {
        if (singleCarrier) {
            iconContainer.removeIgnoredSlots(carrierIconSlots)
        } else {
            iconContainer.addIgnoredSlots(carrierIconSlots)
        }
    }

    private fun updateResources() {
        roundedCorners = resources.getDimensionPixelSize(R.dimen.rounded_corner_content_padding)
        sbPaddingLeft = resources.getDimensionPixelSize(R.dimen.status_bar_padding_start)
        sbPaddingRight = resources.getDimensionPixelSize(R.dimen.status_bar_padding_end)
        val padding = resources.getDimensionPixelSize(R.dimen.qs_panel_padding)
        val topPad = if (TileUtils.isInvQsEnabled(context)) {
            resources.getDimensionPixelSize(R.dimen.inv_shade_header_top_padding)
        } else {
            0
        }
        header.setPadding(padding, topPad, padding, header.paddingBottom)
        updateQQSPaddings()

        updateHeaderInkColors()
        qsBatteryModeController.updateResources()
        updateQsBatteryStyle()
    }

    private fun updateHeaderInkColors() {
        val fillColor = Utils.getColorAttrDefaultColor(context, android.R.attr.textColorPrimary)
        iconManager.setTint(fillColor)
        val textColor = Utils.getColorAttrDefaultColor(context, android.R.attr.textColorPrimary)
        val colorStateList = Utils.getColorAttr(context, android.R.attr.textColorPrimary)
        if (textColor != textColorPrimary) {
            val textColorSecondary = Utils.getColorAttrDefaultColor(context,
                    android.R.attr.textColorSecondary)
            textColorPrimary = textColor
            if (iconManager != null) {
                iconManager.setTint(textColor)
            }
            clock.setTextColor(textColorPrimary)
            date.setTextColor(textColorPrimary)
            qsCarrierGroup.updateColors(textColorPrimary, colorStateList)
            batteryIcon.updateColors(textColorPrimary, textColorSecondary, textColorPrimary)
        }
    }

    private fun updateQQSPaddings() {
        val clockPaddingStart =
            resources.getDimensionPixelSize(R.dimen.status_bar_left_clock_starting_padding)
        val clockPaddingEnd =
            resources.getDimensionPixelSize(R.dimen.status_bar_left_clock_end_padding)
        clock.setPaddingRelative(
            clockPaddingStart,
            clock.paddingTop,
            clockPaddingEnd,
            clock.paddingBottom
        )
    }

    private fun setBatteryClickable(clickable: Boolean) {
        batteryIcon.setOnClickListener(if (clickable) this else null)
        batteryIcon.setClickable(clickable)
    }

    override fun dump(pw: PrintWriter, args: Array<out String>) {
        pw.println("visible: $visible")
        pw.println("shadeExpanded: $qsVisible")
        pw.println("shadeExpandedFraction: $shadeExpandedFraction")
        pw.println("active: $largeScreenActive")
        pw.println("qsExpandedFraction: $qsExpandedFraction")
        pw.println("qsScrollY: $qsScrollY")
        pw.println("currentState: ${header.currentState.stateToString()}")
    }

    private fun MotionLayout.updateConstraints(@IdRes state: Int, update: ConstraintChange) {
        val constraints = getConstraintSet(state)
        constraints.update()
        updateState(state, constraints)
    }

    /**
     * Updates the [ConstraintSet] for the case of combined headers.
     *
     * Only non-`null` changes are applied to reduce the number of rebuilding in the [MotionLayout].
     */
    private fun MotionLayout.updateAllConstraints(updates: ConstraintsChanges) {
        if (updates.qqsConstraintsChanges != null) {
            updateConstraints(QQS_HEADER_CONSTRAINT, updates.qqsConstraintsChanges)
        }
        if (updates.qsConstraintsChanges != null) {
            updateConstraints(QS_HEADER_CONSTRAINT, updates.qsConstraintsChanges)
        }
        if (updates.largeScreenConstraintsChanges != null) {
            updateConstraints(LARGE_SCREEN_HEADER_CONSTRAINT, updates.largeScreenConstraintsChanges)
        }
    }

    @VisibleForTesting internal fun simulateViewDetached() = this.onViewDetached()

    inner class CustomizerAnimationListener(
        private val enteringCustomizing: Boolean,
    ) : AnimatorListenerAdapter() {
        override fun onAnimationEnd(animation: Animator?) {
            super.onAnimationEnd(animation)
            header.animate().setListener(null)
            if (enteringCustomizing) {
                customizing = true
            }
        }

        override fun onAnimationStart(animation: Animator?) {
            super.onAnimationStart(animation)
            if (!enteringCustomizing) {
                customizing = false
            }
        }
    }
}
