/*
 * Copyright (C) 2017 The Android Open Source Project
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

package com.android.systemui.qs;

import static android.app.StatusBarManager.DISABLE2_QUICK_SETTINGS;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.util.AttributeSet;
import android.util.MathUtils;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import com.android.systemui.R;
import com.android.systemui.util.LargeScreenUtils;
import com.android.systemui.qs.TouchAnimator;
import com.android.systemui.qs.TouchAnimator.Builder;
import com.android.systemui.qs.inv.InvControlGridBinder;
import com.android.systemui.qs.inv.InvPanelConfig;
import com.android.systemui.qs.inv.InvStyleHelper;

import kotlin.Unit;

/**
 * View that contains the top-most bits of the QS panel (primarily the status bar with date, time,
 * battery, carrier info and privacy icons) and also contains the {@link QuickQSPanel}.
 */
public class QuickStatusBarHeader extends FrameLayout {

    private boolean mExpanded;
    private boolean mQsDisabled;

    protected QuickQSPanel mHeaderQsPanel;

    public TouchAnimator mQQSContainerAnimator;

    private ViewGroup mQSControlLayout;
    private LinearLayout mInvQqsControlsHost;
    private InvPanelConfig mInvConfig;
    private InvControlGridBinder mInvControlsBinder;
    private boolean mInvControlsListening;
    private boolean mInvControlsDirty = true;
    private int mLastInvControlsCount = -1;
    private boolean mInvPrefRegistered;
    private boolean mInvBlurRegistered;
    private QSHost mInvQsHost;
    private boolean mInvHostCallbackRegistered;

    private final QSHost.Callback mInvHostCallback = () -> {
        mInvControlsDirty = true;
        if (mInvQqsControlsHost != null && isAttachedToWindow()) {
            mInvQqsControlsHost.post(() -> rebuildInvQuickControls(true));
        }
    };

    private final SharedPreferences.OnSharedPreferenceChangeListener mInvPrefListener =
            (prefs, key) -> {
                mInvControlsDirty = true;
                if (mInvQqsControlsHost != null && isAttachedToWindow()) {
                    mInvQqsControlsHost.post(() -> rebuildInvQuickControls(true));
                }
            };

    private final Runnable mInvBlurListener = () -> {
        mInvControlsDirty = true;
        if (mInvQqsControlsHost != null && isAttachedToWindow()) {
            mInvQqsControlsHost.post(() -> rebuildInvQuickControls(true));
        }
    };

    public QuickStatusBarHeader(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    @Override
    protected void onFinishInflate() {
        super.onFinishInflate();
        mHeaderQsPanel = findViewById(R.id.quick_qs_panel);
        mQSControlLayout = findViewById(R.id.qs_controls);
        mInvQqsControlsHost = findViewById(R.id.inv_qqs_controls_host);

        updateResources();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        InvStyleHelper.ensureSystemObserver(mContext);
        if (mInvConfig != null && !mInvPrefRegistered) {
            mInvConfig.registerListener(mInvPrefListener);
            mInvPrefRegistered = true;
        }
        if (!mInvBlurRegistered) {
            InvStyleHelper.registerBlurListener(mInvBlurListener);
            mInvBlurRegistered = true;
        }
        if (mInvQsHost != null && !mInvHostCallbackRegistered) {
            mInvQsHost.addCallback(mInvHostCallback);
            mInvHostCallbackRegistered = true;
        }
        if (mInvQqsControlsHost != null && (mInvControlsDirty
                || (mInvControlsBinder != null && mInvControlsBinder.needsVisualRebuild()))) {
            mInvQqsControlsHost.post(() -> rebuildInvQuickControls(true));
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        if (mInvConfig != null && mInvPrefRegistered) {
            mInvConfig.unregisterListener(mInvPrefListener);
            mInvPrefRegistered = false;
        }
        if (mInvBlurRegistered) {
            InvStyleHelper.unregisterBlurListener(mInvBlurListener);
            mInvBlurRegistered = false;
        }
        if (mInvQsHost != null && mInvHostCallbackRegistered) {
            mInvQsHost.removeCallback(mInvHostCallback);
            mInvHostCallbackRegistered = false;
        }
        setInvControlsListening(false);
        if (mInvControlsBinder != null) {
            mInvControlsBinder.releaseExtraTiles();
        }
        super.onDetachedFromWindow();
    }

    @Override
    protected void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        mInvControlsDirty = true;
        updateResources();
        if (mInvQqsControlsHost != null && isAttachedToWindow()) {
            mInvQqsControlsHost.post(() -> rebuildInvQuickControls(true));
        }
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (TileUtils.isInvQsEnabled(mContext)) {
            if (mExpanded || mInvQqsControlsHost == null
                    || mInvQqsControlsHost.getVisibility() != View.VISIBLE
                    || mInvQqsControlsHost.getAlpha() <= 0.05f) {
                return false;
            }
        }
        return super.dispatchTouchEvent(ev);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        View target = (mInvQqsControlsHost != null && mInvQqsControlsHost.getVisibility() == View.VISIBLE)
                ? mInvQqsControlsHost : mHeaderQsPanel;
        if (target != null && event.getY() > target.getTop()) {
            return super.onTouchEvent(event);
        } else {
            return false;
        }
    }

    void updateResources() {
        Resources resources = mContext.getResources();
        boolean largeScreenHeaderActive =
                LargeScreenUtils.shouldUseLargeScreenShadeHeader(resources);

        ViewGroup.LayoutParams lp = getLayoutParams();
        if (mQsDisabled) {
            lp.height = 0;
        } else {
            lp.height = WRAP_CONTENT;
        }
        setLayoutParams(lp);

        boolean mQsWidgetsEnabled = TileUtils.canShowQsWidgets(mContext);
        boolean invQs = TileUtils.isInvQsEnabled(mContext);
        boolean splitMode = TileUtils.isExtendedQsSplitMode(mContext);
        boolean showInvQuickControls = invQs && !splitMode && !mQsDisabled;

        MarginLayoutParams qqsLP = (MarginLayoutParams) mHeaderQsPanel.getLayoutParams();
        int qqsTopMargin = mContext.getResources()
                    .getDimensionPixelSize(largeScreenHeaderActive 
                    ? R.dimen.qqs_layout_margin_top 
                    : R.dimen.large_screen_shade_header_min_height);
        qqsLP.topMargin = mQsWidgetsEnabled ? 0 : qqsTopMargin;
        mHeaderQsPanel.setLayoutParams(qqsLP);
        if (invQs) {
            mHeaderQsPanel.setVisibility(View.GONE);
        } else if (mHeaderQsPanel.getVisibility() == View.GONE) {
            mHeaderQsPanel.setVisibility(mExpanded ? View.INVISIBLE : View.VISIBLE);
        }

        if (mInvQqsControlsHost != null) {
            if (showInvQuickControls) {
                ensureInvControlsBinder();
                syncInvQqsMargins(true);
            } else {
                syncInvQqsMargins(false);
            }
            mInvQqsControlsHost.setVisibility(showInvQuickControls ? View.VISIBLE : View.GONE);
            if (showInvQuickControls) {
                rebuildInvQuickControls(true);
            } else {
                setInvControlsListening(false);
            }
        }

        if (mQsWidgetsEnabled && !mQsDisabled) {
            mQSControlLayout.setVisibility(View.VISIBLE);
            MarginLayoutParams qsControlsLp = (MarginLayoutParams) mQSControlLayout.getLayoutParams();
            int qqsMarginTop = resources.getDimensionPixelSize(largeScreenHeaderActive ?
                                R.dimen.qqs_layout_margin_top : R.dimen.large_screen_shade_header_min_height);
            qsControlsLp.topMargin = qqsMarginTop;
            mQSControlLayout.setLayoutParams(qsControlsLp);

            float qqsExpandY = resources.getDimensionPixelSize(R.dimen.qs_header_height)
                                + resources.getDimensionPixelSize(R.dimen.qs_controls_top_margin)
                                - qqsMarginTop;
            TouchAnimator.Builder builderP = new TouchAnimator.Builder()
                .addFloat(mQSControlLayout, "translationY", 0, qqsExpandY);
            mQQSContainerAnimator = builderP.build();
        } else {
            mQSControlLayout.setVisibility(View.GONE);
        }
    }

    public void setExpanded(boolean expanded, QuickQSPanelController quickQSPanelController) {
        boolean invQs = TileUtils.isInvQsEnabled(mContext);
        boolean splitMode = TileUtils.isExtendedQsSplitMode(mContext);
        if (mHeaderQsPanel != null) {
            if (invQs) {
                mHeaderQsPanel.setVisibility(View.GONE);
            } else if (mHeaderQsPanel.getVisibility() == View.GONE) {
                mHeaderQsPanel.setVisibility(expanded ? View.INVISIBLE : View.VISIBLE);
            }
        }
        if (mInvQqsControlsHost != null) {
            boolean showInvQuickControls = invQs && !splitMode && !mQsDisabled;
            if (!showInvQuickControls) {
                mInvQqsControlsHost.setVisibility(View.GONE);
            } else if (expanded) {
                mInvQqsControlsHost.setVisibility(View.INVISIBLE);
            } else {
                mInvQqsControlsHost.setVisibility(View.VISIBLE);
                if (mInvControlsDirty
                        || (mInvControlsBinder != null && mInvControlsBinder.needsVisualRebuild())) {
                    rebuildInvQuickControls(true);
                }
            }
        }
        if (mExpanded == expanded) return;
        mExpanded = expanded;
        quickQSPanelController.setExpanded(expanded);
    }

    public void setExpansion(boolean forceExpanded, float expansionFraction, float panelTranslationY) {
        if (mInvQqsControlsHost != null && TileUtils.isInvQsEnabled(mContext)
                && !TileUtils.isExtendedQsSplitMode(mContext) && !mQsDisabled) {
            float safeFraction = Float.isFinite(expansionFraction) ? expansionFraction : 0f;
            boolean miuiAnim = InvStyleHelper.isMiuiAnimationActive(mContext);
            float fade;
            if (miuiAnim) {
                float t = forceExpanded ? 1f : MathUtils.constrain(safeFraction / 0.34f, 0f, 1f);
                if (!Float.isFinite(t)) t = 0f;
                // Smooth ease-out-in handoff so QQS clears cleanly before Full QS rows peak.
                float eased = t * t * (3f - 2f * t);
                fade = 1f - eased;
                float density = mContext.getResources().getDisplayMetrics().density;
                float scale = 1f - 0.04f * eased;
                int desiredLayer = (fade > 0.005f && fade < 0.995f)
                        ? View.LAYER_TYPE_HARDWARE : View.LAYER_TYPE_NONE;
                if (mInvQqsControlsHost.getLayerType() != desiredLayer) {
                    mInvQqsControlsHost.setLayerType(desiredLayer, null);
                }
                float px = mInvQqsControlsHost.getWidth() * 0.5f;
                if (mInvQqsControlsHost.getPivotX() != px) mInvQqsControlsHost.setPivotX(px);
                if (mInvQqsControlsHost.getPivotY() != 0f) mInvQqsControlsHost.setPivotY(0f);
                mInvQqsControlsHost.setAlpha(fade);
                mInvQqsControlsHost.setScaleX(scale);
                mInvQqsControlsHost.setScaleY(scale);
                mInvQqsControlsHost.setTranslationY(-eased * 10f * density);
            } else {
                fade = forceExpanded ? 0f : Math.max(0f, 1f - safeFraction * 2.2f);
                mInvQqsControlsHost.setAlpha(fade);
                mInvQqsControlsHost.setScaleX(1f);
                mInvQqsControlsHost.setScaleY(1f);
                mInvQqsControlsHost.setTranslationY(-safeFraction * 24f);
            }
            int targetVis = fade <= 0.02f ? View.INVISIBLE : View.VISIBLE;
            if (mInvQqsControlsHost.getVisibility() != targetVis) {
                mInvQqsControlsHost.setVisibility(targetVis);
            }
            if (targetVis == View.VISIBLE && (mInvControlsDirty
                    || (mInvControlsBinder != null && mInvControlsBinder.needsVisualRebuild()))) {
                rebuildInvQuickControls(true);
            }
        }
        if (!TileUtils.canShowQsWidgets(mContext)) return;
        if (mQQSContainerAnimator != null) {
            mQQSContainerAnimator.setPosition(forceExpanded ? 1f : expansionFraction);
        }
        setAlpha(forceExpanded ? expansionFraction : 1);
    }

    void setInvControlsListening(boolean listening) {
        if (mInvControlsListening == listening) return;
        mInvControlsListening = listening;
        if (mInvControlsBinder != null) {
            if (listening && mInvQqsControlsHost != null
                    && mInvQqsControlsHost.getVisibility() == View.VISIBLE) {
                if (mInvControlsDirty || mInvControlsBinder.needsVisualRebuild()) {
                    rebuildInvQuickControls(true);
                }
                mInvControlsBinder.startListening();
            } else {
                mInvControlsBinder.stopListening();
            }
        }
    }

    void setInvQsHost(QSHost host) {
        if (mInvQsHost == host) return;
        if (mInvQsHost != null && mInvHostCallbackRegistered) {
            mInvQsHost.removeCallback(mInvHostCallback);
            mInvHostCallbackRegistered = false;
        }
        mInvQsHost = host;
        if (mInvControlsBinder != null) {
            mInvControlsBinder.bindHost(host);
        }
        if (mInvQsHost != null && isAttachedToWindow() && !mInvHostCallbackRegistered) {
            mInvQsHost.addCallback(mInvHostCallback);
            mInvHostCallbackRegistered = true;
        }
        mInvControlsDirty = true;
        if (mInvQqsControlsHost != null && isAttachedToWindow()) {
            rebuildInvQuickControls(true);
        }
    }

    private void ensureInvControlsBinder() {
        if (mInvConfig == null) {
            mInvConfig = new InvPanelConfig(mContext);
        }
        if (isAttachedToWindow() && !mInvPrefRegistered) {
            mInvConfig.registerListener(mInvPrefListener);
            mInvPrefRegistered = true;
        }
        InvStyleHelper.ensureSystemObserver(mContext);
        if (isAttachedToWindow() && !mInvBlurRegistered) {
            InvStyleHelper.registerBlurListener(mInvBlurListener);
            mInvBlurRegistered = true;
        }
        if (mInvControlsBinder == null) {
            mInvControlsBinder = new InvControlGridBinder(mContext, mInvConfig);
        }
        if (mInvQsHost != null) {
            mInvControlsBinder.bindHost(mInvQsHost);
        }
    }

    private void syncInvQqsMargins(boolean applySidePad) {
        if (mInvQqsControlsHost == null) return;
        Resources resources = mContext.getResources();
        boolean largeScreenHeaderActive =
                LargeScreenUtils.shouldUseLargeScreenShadeHeader(resources);
        int qqsTopMargin = resources.getDimensionPixelSize(largeScreenHeaderActive
                ? R.dimen.qqs_layout_margin_top
                : R.dimen.large_screen_shade_header_min_height);
        boolean invQs = TileUtils.isInvQsEnabled(mContext);
        int shadeHeaderTopPad = invQs
                ? resources.getDimensionPixelSize(R.dimen.inv_shade_header_top_padding)
                : 0;
        int targetInvTopMargin = qqsTopMargin + shadeHeaderTopPad;
        MarginLayoutParams invLp = (MarginLayoutParams) mInvQqsControlsHost.getLayoutParams();
        if (applySidePad && mInvConfig != null) {
            int sidePad = mInvConfig.computeSidePaddingPx();
            if (invLp.topMargin != targetInvTopMargin
                    || invLp.getMarginStart() != sidePad
                    || invLp.getMarginEnd() != sidePad) {
                invLp.topMargin = targetInvTopMargin;
                invLp.setMarginStart(sidePad);
                invLp.setMarginEnd(sidePad);
                mInvQqsControlsHost.setLayoutParams(invLp);
                mInvQqsControlsHost.requestLayout();
                requestLayout();
            }
        } else if (invLp.topMargin != targetInvTopMargin) {
            invLp.topMargin = targetInvTopMargin;
            mInvQqsControlsHost.setLayoutParams(invLp);
        }
    }

    private void rebuildInvQuickControls(boolean force) {
        if (!isAttachedToWindow() && !force) return;
        if (mInvQqsControlsHost == null || mInvControlsBinder == null || mInvConfig == null) return;
        syncInvQqsMargins(true);
        int targetCount = mInvConfig.getQqsControlCount();
        if (mContext.getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_LANDSCAPE) {
            targetCount = Math.min(targetCount, 2);
        }
        if (!force && !mInvControlsDirty && mLastInvControlsCount == targetCount
                && mInvQqsControlsHost.getChildCount() > 0) {
            return;
        }
        mInvControlsDirty = false;
        mLastInvControlsCount = targetCount;
        mInvControlsBinder.rebuild(mInvQqsControlsHost, false, targetCount, Integer.MAX_VALUE, false, true, () -> {
            rebuildInvQuickControls(true);
            return Unit.INSTANCE;
        });
        if (mInvControlsListening) {
            mInvControlsBinder.refreshDynamicValues();
        }
        mInvQqsControlsHost.requestLayout();
        requestLayout();
    }

    public void disable(int state1, int state2, boolean animate) {
        final boolean disabled = (state2 & DISABLE2_QUICK_SETTINGS) != 0;
        if (disabled == mQsDisabled) return;
        mQsDisabled = disabled;
        mHeaderQsPanel.setDisabledByPolicy(disabled);
        updateResources();
    }

    private void setContentMargins(View view, int marginStart, int marginEnd) {
        MarginLayoutParams lp = (MarginLayoutParams) view.getLayoutParams();
        lp.setMarginStart(marginStart);
        lp.setMarginEnd(marginEnd);
        view.setLayoutParams(lp);
    }
}
