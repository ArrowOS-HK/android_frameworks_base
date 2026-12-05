/*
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

package com.android.systemui.common.ui.drawable;

import android.graphics.BlendMode;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.RecordingCanvas;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RenderNode;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Arrays;

/**
 * Draws the ColorOS specular rim and inner glass edge glow aligned with
 * Evolution X's {@code kEffectSource_CosGlassEffect} shader.
 */
public final class CosTileBorderDrawable extends Drawable {
    private static final String COS_RIM_SHADER =
            "uniform float4 uBounds;\n"
            + "uniform float4 uRadii;\n"
            + "uniform float4 uLineBands;\n"
            + "uniform float4 uFade;\n"
            + "uniform float4 uEdgeParams;\n"
            + "uniform float3 uGlowParams;\n"
            + "uniform float uMasterAlpha;\n"
            + "\n"
            + "float rbox(float2 p, float2 b, float r) {\n"
            + "    float2 q = abs(p) - b + r;\n"
            + "    return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - r;\n"
            + "}\n"
            + "\n"
            + "float getDis(float2 pos, float2 halfSize) {\n"
            + "    float2 rect = abs(pos - halfSize);\n"
            + "    return rect.x + rect.y;\n"
            + "}\n"
            + "\n"
            + "half4 main(float2 xy) {\n"
            + "    float2 halfSize = (uBounds.zw - uBounds.xy) * 0.5;\n"
            + "    if (halfSize.x <= 0.5 || halfSize.y <= 0.5) {\n"
            + "        return half4(0.0);\n"
            + "    }\n"
            + "    float2 pos = xy - (uBounds.xy + halfSize);\n"
            + "    float corner = pos.x < 0.0\n"
            + "        ? (pos.y < 0.0 ? uRadii.x : uRadii.w)\n"
            + "        : (pos.y < 0.0 ? uRadii.y : uRadii.z);\n"
            + "    corner = min(corner, min(halfSize.x, halfSize.y));\n"
            + "    float d = rbox(pos, halfSize, corner);\n"
            + "    float shape = 1.0 - smoothstep(-1.0, 1.0, d);\n"
            + "    if (shape <= 0.001) {\n"
            + "        return half4(0.0);\n"
            + "    }\n"
            + "\n"
            + "    float glowAlpha = 0.0;\n"
            + "    if (uGlowParams.x > 0.0001 && uGlowParams.y > 0.001) {\n"
            + "        float fadeLine = -uGlowParams.y;\n"
            + "        float2 halfFade = halfSize * 1.3;\n"
            + "        float fadeCorner = min(min(halfFade.x, halfFade.y), max(uGlowParams.y * 1.2, corner));\n"
            + "        float fadeSdf = rbox(pos - float2(0.0, uGlowParams.z), halfFade, fadeCorner);\n"
            + "        float g = smoothstep(fadeLine, 0.0, fadeSdf) * smoothstep(fadeLine, 0.0, d);\n"
            + "        g = (g > 0.0 ? pow(g, 20.0) : 0.0) * 0.5 + 0.5 * g;\n"
            + "        glowAlpha = g * uGlowParams.x;\n"
            + "    }\n"
            + "\n"
            + "    float lineAlpha = 0.0;\n"
            + "    if (d >= -max(uLineBands.y, uLineBands.w)) {\n"
            + "        float distanceAll = (halfSize.x + halfSize.y) * 2.0;\n"
            + "        float ratio = mod(uEdgeParams.z + halfSize.x / distanceAll * 0.5 + 0.5, 1.0);\n"
            + "        float2 safePos = pos / max(length(pos), 0.0001);\n"
            + "        float2 dirAbs = abs(safePos);\n"
            + "        float2 posN = min(dirAbs.xy * halfSize.yx / max(float2(0.001), dirAbs.yx), halfSize)\n"
            + "                * sign(pos);\n"
            + "        float flag = mix(-1.0, 1.0, step(ratio, 0.5)) * dot(float2(-halfSize.y, halfSize.x), posN);\n"
            + "        float disPoint = distanceAll * min(ratio, 1.0 - ratio) * 2.0;\n"
            + "        float disPos = getDis(posN, halfSize);\n"
            + "        float near = mix(disPoint + disPos, abs(disPoint - disPos), step(0.0, flag));\n"
            + "        near = min(2.0 * distanceAll - near, near);\n"
            + "        float nearAlpha = uEdgeParams.x * (1.0 - smoothstep(uFade.x * distanceAll, uFade.y * distanceAll, near));\n"
            + "        float farAlpha = uEdgeParams.y * (1.0 - smoothstep(uFade.z * distanceAll, uFade.w * distanceAll, distanceAll - near));\n"
            + "        float nearSdf = smoothstep(-uLineBands.y, -uLineBands.x, d);\n"
            + "        float farSdf = smoothstep(-uLineBands.w, -uLineBands.z, d);\n"
            + "        float p = uEdgeParams.w;\n"
            + "        nearSdf = (nearSdf > 0.0 ? pow(nearSdf, p) : 0.0) * 0.5 + 0.5 * nearSdf;\n"
            + "        farSdf = (farSdf > 0.0 ? pow(farSdf, p) : 0.0) * 0.5 + 0.5 * farSdf;\n"
            + "        lineAlpha = clamp(nearAlpha * nearSdf + farAlpha * farSdf, 0.0, 1.0);\n"
            + "    }\n"
            + "\n"
            + "    float combined = clamp(glowAlpha + lineAlpha * (1.0 - glowAlpha), 0.0, 1.0);\n"
            + "    float outAlpha = combined * shape * uMasterAlpha;\n"
            + "    return half4(outAlpha, outAlpha, outAlpha, outAlpha);\n"
            + "}\n";

    private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mShaderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mLayerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mSpotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path mPath = new Path();
    private final Path mFillPath = new Path();
    private final RectF mStrokeBounds = new RectF();
    private final RectF mFillBounds = new RectF();
    private final float[] mCornerRadii = new float[8];
    private final float[] mStrokeRadii = new float[8];
    private final Matrix mSpotMatrix = new Matrix();
    private RadialGradient mSpotShader;
    @Nullable
    private RuntimeShader mRimShader;
    @Nullable
    private RenderNode mRimNode;
    private boolean mShaderInitAttempted;
    private float mDensity;
    private float mStrokeWidth;
    private float mFeatherWidth;
    private int mAlpha = 255;
    private boolean mPathDirty = true;
    private boolean mLightMode;
    private boolean mSpotEnabled;
    private float mSpotX;
    private float mSpotY;
    private float mSpotRadius;
    private float mSpotAlpha;

    public CosTileBorderDrawable(float density) {
        mDensity = density;
        mPaint.setStyle(Paint.Style.STROKE);
        mSpotPaint.setStyle(Paint.Style.FILL);
        mSpotPaint.setBlendMode(BlendMode.SRC_OVER);
    }

    public void setSpotLight(float x, float y, float radius, float alpha) {
        mSpotEnabled = alpha > 0.001f && radius > 0f;
        mSpotX = x;
        mSpotY = y;
        mSpotRadius = radius;
        mSpotAlpha = alpha;
        invalidateSelf();
    }

    public void clearSpotLight() {
        if (!mSpotEnabled) return;
        mSpotEnabled = false;
        mSpotAlpha = 0f;
        invalidateSelf();
    }

    public void setDensity(float density) {
        if (mDensity != density) {
            mDensity = density;
            mPathDirty = true;
            invalidateSelf();
        }
    }

    public void setLightMode(boolean lightMode) {
        if (mLightMode != lightMode) {
            mLightMode = lightMode;
            mPathDirty = true;
            invalidateSelf();
        }
    }

    public void setCornerRadii(float[] radii) {
        if (!Arrays.equals(mCornerRadii, radii)) {
            System.arraycopy(radii, 0, mCornerRadii, 0, mCornerRadii.length);
            mPathDirty = true;
            invalidateSelf();
        }
    }

    public void setCornerRadius(float radius) {
        boolean unchanged = true;
        for (float existing : mCornerRadii) {
            if (existing != radius) {
                unchanged = false;
                break;
            }
        }
        if (unchanged) {
            return;
        }
        Arrays.fill(mCornerRadii, radius);
        mPathDirty = true;
        invalidateSelf();
    }

    @Override
    protected void onBoundsChange(@NonNull Rect bounds) {
        mPathDirty = true;
    }

    private static float cosRimRatio(float w, float h, float radius) {
        if (w <= 0f || h <= 0f) return 0.5f;
        float shortSide = Math.min(w, h);
        float corner = Math.min(radius, shortSide * 0.5f);
        float side = (w * h - shortSide * shortSide) / (2f * shortSide);
        float pos = w >= h ? side + h * 0.5f : h * 0.5f - side;
        float longSide = Math.max(w, h);
        float stretch = radius >= shortSide * 0.5f
                ? Math.max(0f, Math.min(1f, (longSide - shortSide) / (shortSide * 0.25f)))
                : 1.0f;
        pos -= corner * 0.5f * stretch;
        return pos * 0.5f / (w + h) + 0.5f;
    }

    @Nullable
    private RuntimeShader ensureRimShader() {
        if (!mShaderInitAttempted) {
            mShaderInitAttempted = true;
            try {
                RuntimeShader shader = new RuntimeShader(COS_RIM_SHADER);
                mRimShader = shader;
                mShaderPaint.setShader(shader);
            } catch (Throwable ignored) {
                mRimShader = null;
            }
        }
        return mRimShader;
    }

    @Override
    public void draw(@NonNull Canvas canvas) {
        Rect bounds = getBounds();
        if (bounds.isEmpty() || mAlpha == 0) {
            return;
        }
        RuntimeShader rimShader = canvas.isHardwareAccelerated() ? ensureRimShader() : null;
        boolean needRimRebuild = rimShader != null && (mRimNode == null || !mRimNode.hasDisplayList());
        if (mPathDirty || needRimRebuild) {
            float minDimension = Math.min(bounds.width(), bounds.height());
            float w = bounds.width();
            float h = bounds.height();
            if (mPathDirty) {
                mFillBounds.set(bounds);
                mFillPath.reset();
                mFillPath.addRoundRect(mFillBounds, mCornerRadii, Path.Direction.CW);
            }

            if (rimShader != null) {
                // Evolution X px scale: 0.875 on 440dpi (density 2.75) -> scales linearly with density.
                float px = mDensity * (0.875f / 2.75f);
                float nearWidth = 7f;
                float farWidth = 4f;
                float alphaNear = mLightMode ? 0.25f : 0.35f;
                float alphaFar = mLightMode ? 0.60f : 0.40f;
                float glowAlpha = mLightMode ? 0.15f : 0.07f;
                float glowOffset = mLightMode ? 36f : 25f;
                float baseCorner = Math.max(mCornerRadii[0], Math.max(mCornerRadii[2],
                        Math.max(mCornerRadii[4], mCornerRadii[6])));

                rimShader.setFloatUniform("uBounds", 0f, 0f, w, h);
                rimShader.setFloatUniform("uRadii",
                        mCornerRadii[0], mCornerRadii[2], mCornerRadii[4], mCornerRadii[6]);
                rimShader.setFloatUniform("uLineBands",
                        nearWidth * px, nearWidth * px * 2f,
                        farWidth * px, farWidth * px * 2f);
                rimShader.setFloatUniform("uFade", 0.25f, 0.60f, 0.15f, 0.50f);
                rimShader.setFloatUniform("uEdgeParams",
                        alphaNear, alphaFar, cosRimRatio(w, h, baseCorner), 10f);
                rimShader.setFloatUniform("uGlowParams",
                        glowAlpha, 40f * px, glowOffset * px);
                rimShader.setFloatUniform("uMasterAlpha", 1f);

                if (mRimNode == null) {
                    mRimNode = new RenderNode("CosTileBorder");
                }
                int iw = bounds.width();
                int ih = bounds.height();
                mRimNode.setPosition(0, 0, iw, ih);
                mRimNode.setUseCompositingLayer(true, mLayerPaint);
                RecordingCanvas rc = mRimNode.beginRecording(iw, ih);
                rc.drawRect(0f, 0f, iw, ih, mShaderPaint);
                mRimNode.endRecording();
            }

            if (mPathDirty) {
                // Software fallback path
                mStrokeWidth = Math.min(1.25f * mDensity, minDimension);
                mFeatherWidth = Math.min(mStrokeWidth + 1.40f * mDensity, minDimension);
                float inset = mStrokeWidth / 2f;
                mStrokeBounds.set(bounds);
                mStrokeBounds.inset(inset, inset);
                for (int i = 0; i < mStrokeRadii.length; i++) {
                    mStrokeRadii[i] = Math.max(0f, mCornerRadii[i] - inset);
                }
                mPath.reset();
                mPath.addRoundRect(mStrokeBounds, mStrokeRadii, Path.Direction.CW);

                float cx = bounds.exactCenterX();
                float cy = bounds.exactCenterY();
                float w2 = w * w;
                float h2 = h * h;
                float denom = Math.max(1f, w2 + h2);
                float dx = (w * h2) / denom;
                float dy = (h * w2) / denom;
                float startX = cx + dx;
                float startY = cy - dy;
                float endX = cx - dx;
                float endY = cy + dy;

                mPaint.setColor(0xFFFFFFFF);
                if (mLightMode) {
                    mPaint.setShader(new LinearGradient(
                            startX, startY, endX, endY,
                            new int[] {0xF5FFFFFF, 0xCCFFFFFF, 0x9EFFFFFF, 0x38FFFFFF, 0x92FFFFFF, 0xC4FFFFFF, 0xEBFFFFFF},
                            new float[] {0f, 0.15f, 0.25f, 0.50f, 0.75f, 0.85f, 1f},
                            Shader.TileMode.CLAMP));
                } else {
                    mPaint.setShader(new LinearGradient(
                            startX, startY, endX, endY,
                            new int[] {0xBAFFFFFF, 0x8CFFFFFF, 0x5AFFFFFF, 0x0EFFFFFF, 0x4EFFFFFF, 0x82FFFFFF, 0xAEFFFFFF},
                            new float[] {0f, 0.15f, 0.25f, 0.50f, 0.75f, 0.85f, 1f},
                            Shader.TileMode.CLAMP));
                }
                mPathDirty = false;
            }
        }

        if (rimShader != null && mRimNode != null && mRimNode.hasDisplayList()) {
            mRimNode.setAlpha(mAlpha / 255f);
            int save = canvas.save();
            canvas.translate(bounds.left, bounds.top);
            canvas.drawRenderNode(mRimNode);
            canvas.restoreToCount(save);
        } else {
            mPaint.setStrokeWidth(mFeatherWidth);
            mPaint.setAlpha(Math.round(mAlpha * (mLightMode ? 0.14f : 0.22f)));
            canvas.drawPath(mPath, mPaint);
            mPaint.setStrokeWidth(mStrokeWidth);
            mPaint.setAlpha(mAlpha);
            canvas.drawPath(mPath, mPaint);
        }

        if (mSpotEnabled && mSpotRadius > 0f) {
            if (mSpotShader == null) {
                mSpotShader = new RadialGradient(0f, 0f, 1f,
                        new int[] {0x38FFFFFF, 0x18FFFFFF, 0x00FFFFFF},
                        new float[] {0f, 0.55f, 1f}, Shader.TileMode.CLAMP);
            }
            mSpotMatrix.setScale(mSpotRadius, mSpotRadius);
            mSpotMatrix.postTranslate(mSpotX, mSpotY);
            mSpotShader.setLocalMatrix(mSpotMatrix);
            mSpotPaint.setShader(mSpotShader);
            int save = canvas.save();
            canvas.clipPath(mFillPath);
            mSpotPaint.setAlpha(Math.round(mAlpha * mSpotAlpha));
            canvas.drawRect(bounds, mSpotPaint);
            canvas.restoreToCount(save);
        }
    }

    @Override
    public void setAlpha(int alpha) {
        if (mAlpha != alpha) {
            mAlpha = alpha;
            invalidateSelf();
        }
    }

    @Override
    public int getAlpha() {
        return mAlpha;
    }

    @Override
    public void setColorFilter(@Nullable ColorFilter colorFilter) {
        mPaint.setColorFilter(colorFilter);
        mLayerPaint.setColorFilter(colorFilter);
        if (mRimNode != null) {
            mRimNode.setUseCompositingLayer(true, mLayerPaint);
        }
        invalidateSelf();
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
