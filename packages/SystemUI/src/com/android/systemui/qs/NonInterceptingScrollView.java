/*
 * Copyright (C) 2016 The Android Open Source Project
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

import android.content.Context;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewParent;
import android.widget.ScrollView;

import com.android.systemui.qs.inv.InvStyleHelper;

/**
 * ScrollView that disallows intercepting for touches that can cause scrolling.
 */
public class NonInterceptingScrollView extends ScrollView {

    private final int mTouchSlop;

    private float mDownY;
    private boolean mScrollEnabled = true;
    private boolean mPreventingIntercept;

    private static final float LINEAR_STRETCH_INTENSITY = 0.016f;
    private static final float EXP_STRETCH_INTENSITY = 0.016f;
    private static final float SCROLL_DIST_AFFECTED_BY_EXP_STRETCH = 0.33f;

    public NonInterceptingScrollView(Context context, AttributeSet attrs) {
        super(context, attrs);
        mTouchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
    }

    /**
     * Computes vertical GPU EdgeEffect stretch displacement (in px) for a point located at
     * [anchorYInViewport] below this ScrollView's padded top, mirroring AOSP StretchEffect.
     */
    public float getStretchTranslationY(float anchorYInViewport) {
        int viewportH = getHeight() - getPaddingTop() - getPaddingBottom();
        if (viewportH <= 0) return 0f;
        float topDist = (mEdgeGlowTop != null && !mEdgeGlowTop.isFinished())
                ? mEdgeGlowTop.getDistance() : 0f;
        float botDist = (mEdgeGlowBottom != null && !mEdgeGlowBottom.isFinished())
                ? mEdgeGlowBottom.getDistance() : 0f;
        if (topDist == 0f && botDist == 0f) return 0f;

        float normY = Math.max(0f, Math.min(1f, anchorYInViewport / viewportH));
        float stretchedNorm = normY;
        if (topDist > 0f) {
            float ov = dampStretchVector(topDist);
            stretchedNorm = computeReverseOverscroll(ov, stretchedNorm);
        }
        if (botDist > 0f) {
            float ov = -dampStretchVector(botDist);
            stretchedNorm = computeReverseOverscroll(ov, stretchedNorm);
        }
        return (stretchedNorm - normY) * viewportH;
    }

    private static float dampStretchVector(float normalizedVec) {
        float sign = normalizedVec > 0f ? 1f : -1f;
        float overscroll = Math.abs(normalizedVec);
        float linearIntensity = LINEAR_STRETCH_INTENSITY * overscroll;
        double scalar = Math.E / SCROLL_DIST_AFFECTED_BY_EXP_STRETCH;
        double expIntensity = EXP_STRETCH_INTENSITY * (1.0 - Math.exp(-overscroll * scalar));
        return sign * (float) (linearIntensity + expIntensity);
    }

    private static float computeReverseOverscroll(float overscroll, float normalizedInput) {
        float distanceStretched = 1f / (1f + Math.abs(overscroll));
        float distanceDiff = distanceStretched - 1f;
        if (overscroll > 0f) {
            float num = (-normalizedInput * overscroll * overscroll)
                    - (2f * normalizedInput * overscroll) - normalizedInput;
            float den = 1f + (0.3f * overscroll)
                    + (0.7f * normalizedInput * overscroll * overscroll)
                    + (0.7f * normalizedInput * overscroll);
            float out = -(num / den);
            if (out <= 1f) return out;
            if (out >= distanceStretched) return out - distanceDiff;
        } else if (overscroll < 0f) {
            float num = (0.3f * overscroll * overscroll)
                    - (0.3f * normalizedInput * overscroll * overscroll)
                    + (1.3f * normalizedInput * overscroll) - overscroll - normalizedInput;
            float den = (0.7f * normalizedInput * overscroll * overscroll)
                    - (0.7f * normalizedInput * overscroll)
                    - (0.7f * overscroll * overscroll) + overscroll - 1f;
            float out = num / den;
            if (out >= 0f) return out;
            return out + distanceDiff;
        }
        return normalizedInput;
    }

    public boolean isPreventingIntercept() {
        return mPreventingIntercept;
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        int action = ev.getActionMasked();
        boolean inEditMode = InvStyleHelper.isInvEditMode();
        switch (action) {
            case MotionEvent.ACTION_DOWN:
                mPreventingIntercept = false;
                if (inEditMode || canScrollVertically(1)) {
                    // If we can scroll down (or in QS Edit Mode), keep parent shade from intercepting
                    mPreventingIntercept = true;
                    final ViewParent parent = getParent();
                    if (parent != null) {
                        parent.requestDisallowInterceptTouchEvent(true);
                    }
                } else if (!canScrollVertically(-1)) {
                    // Don't pass on the touch to the view, because scrolling will unconditionally
                    // disallow interception even if we can't scroll.
                    // if a user can't scroll at all, we should never listen to the touch.
                    return false;
                }
                break;
        }
        return super.onTouchEvent(ev);
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        // If there's a touch on this view and we can scroll down, we don't want to be intercepted
        int action = ev.getActionMasked();
        boolean inEditMode = InvStyleHelper.isInvEditMode();

        switch (action) {
            case MotionEvent.ACTION_DOWN:
                mPreventingIntercept = false;
                // If we can scroll down (or in QS Edit Mode), keep parent shade from intercepting.
                if (inEditMode || canScrollVertically(1)) {
                    mPreventingIntercept = true;
                    final ViewParent parent = getParent();
                    if (parent != null) {
                        parent.requestDisallowInterceptTouchEvent(true);
                    }
                }
                mDownY = ev.getY();
                break;
            case MotionEvent.ACTION_MOVE: {
                final int y = (int) ev.getY();
                final float yDiff = y - mDownY;
                if (!inEditMode && yDiff < -mTouchSlop && !canScrollVertically(1)) {
                    // Don't intercept touches that are overscrolling.
                    return false;
                }
                break;
            }
        }
        return super.onInterceptTouchEvent(ev);
    }

    @Override
    public boolean canScrollVertically(int direction) {
        return mScrollEnabled && super.canScrollVertically(direction);
    }

    @Override
    public boolean canScrollHorizontally(int direction) {
        return mScrollEnabled && super.canScrollHorizontally(direction);
    }

    public int getScrollRange() {
        int scrollRange = 0;
        if (getChildCount() > 0) {
            View child = getChildAt(0);
            scrollRange = Math.max(0,
                    child.getHeight() - (getHeight() - mPaddingBottom - mPaddingTop));
        }
        return scrollRange;
    }

    /**
     * Enable scrolling for this view. Needed because the view might be clipped but still intercepts
     * touches on the lockscreen.
     */
    public void setScrollingEnabled(boolean enabled) {
        mScrollEnabled = enabled;
    }
}
