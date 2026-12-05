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
import android.graphics.Canvas
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.core.content.ContextCompat
import androidx.viewpager.widget.PagerAdapter
import androidx.viewpager.widget.ViewPager
import com.android.systemui.R
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Horizontal swipeable ViewPager + ColorOS indicator dots for paginated 1x1 QS tiles.
 * Disallows parent vertical scroll interception during horizontal drags and measures dynamically
 * to fit the tallest page cleanly at any screen size or manual DPI.
 */
class InvTilePager(context: Context) : LinearLayout(context) {

    private class WrappingViewPager(context: Context) : ViewPager(context) {
        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.x
                    downY = ev.y
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = abs(ev.x - downX)
                    val dy = abs(ev.y - downY)
                    if (dx > touchSlop && dx > dy * 1.15f) {
                        parent?.requestDisallowInterceptTouchEvent(true)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    parent?.requestDisallowInterceptTouchEvent(false)
                }
            }
            return try {
                super.onInterceptTouchEvent(ev)
            } catch (_: IllegalArgumentException) {
                false
            }
        }

        override fun onTouchEvent(ev: MotionEvent): Boolean {
            if (ev.actionMasked == MotionEvent.ACTION_MOVE) {
                val dx = abs(ev.x - downX)
                val dy = abs(ev.y - downY)
                if (dx > touchSlop && dx > dy) {
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
            } else if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                parent?.requestDisallowInterceptTouchEvent(false)
            }
            return try {
                super.onTouchEvent(ev)
            } catch (_: IllegalArgumentException) {
                false
            }
        }

        override fun dispatchDraw(canvas: Canvas) {
            val save = canvas.save()
            canvas.clipRect(scrollX, scrollY - 4096, scrollX + width, scrollY + height + 4096)
            super.dispatchDraw(canvas)
            canvas.restoreToCount(save)
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            // ViewPager populates its child pages inside super.onMeasure(); measure before
            // calling super results in childCount == 0 and collapses height to 0px in landscape.
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            var maxH = 0
            for (i in 0 until childCount) {
                val child = getChildAt(i)
                child.measure(
                    widthMeasureSpec,
                    MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
                )
                if (child.measuredHeight > maxH) {
                    maxH = child.measuredHeight
                }
            }
            if (maxH > 0) {
                super.onMeasure(
                    widthMeasureSpec,
                    MeasureSpec.makeMeasureSpec(maxH, MeasureSpec.EXACTLY)
                )
            }
        }
    }

    private inner class PagesAdapter(private val pages: List<View>) : PagerAdapter() {
        override fun getCount(): Int = pages.size

        override fun isViewFromObject(view: View, obj: Any): Boolean = view === obj

        override fun instantiateItem(container: ViewGroup, position: Int): Any {
            val page = pages[position]
            (page.parent as? ViewGroup)?.removeView(page)
            container.addView(
                page,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
            return page
        }

        override fun destroyItem(container: ViewGroup, position: Int, obj: Any) {
            container.removeView(obj as View)
        }
    }

    private val pager = WrappingViewPager(context)
    private val dots = LinearLayout(context)
    private var pageList: List<View> = emptyList()
    private var currentPage = 0
    private var pageListener: ((Int) -> Unit)? = null

    init {
        orientation = VERTICAL
        clipChildren = false
        clipToPadding = false

        pager.overScrollMode = OVER_SCROLL_NEVER
        pager.clipChildren = false
        pager.clipToPadding = false
        pager.offscreenPageLimit = 3
        pager.addOnPageChangeListener(object : ViewPager.SimpleOnPageChangeListener() {
            override fun onPageSelected(position: Int) {
                currentPage = position
                ensurePageVisible(pageList.getOrNull(position))
                rebuildDots()
                pageListener?.invoke(position)
            }
        })
        addView(
            pager,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        )

        dots.orientation = HORIZONTAL
        dots.gravity = Gravity.CENTER
        val dm = resources.displayMetrics
        val shortSide = minOf(dm.widthPixels, dm.heightPixels).coerceAtLeast(1)
        addView(
            dots,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = (shortSide * 0.012f).roundToInt().coerceAtLeast(6)
            }
        )
    }

    fun submitPages(
        pages: List<View>,
        @Suppress("UNUSED_PARAMETER") width: Int,
        gap: Int,
        initialPage: Int = 0,
        onPageChanged: ((Int) -> Unit)? = null
    ) {
        pageListener = onPageChanged
        pageList = pages
        pager.pageMargin = gap.coerceAtLeast(0)
        pager.adapter = PagesAdapter(pages)
        currentPage = initialPage.coerceIn(0, (pages.size - 1).coerceAtLeast(0))
        pager.setCurrentItem(currentPage, false)
        rebuildDots()
    }

    fun resetToFirstPage() {
        pageList.forEach { ensurePageVisible(it) }
        if (currentPage == 0 && pager.currentItem == 0) return
        currentPage = 0
        pager.setCurrentItem(0, false)
        rebuildDots()
    }

    fun getCurrentPageView(): View? = pageList.getOrNull(currentPage)

    fun getAllPageViews(): List<View> = pageList

    private fun ensurePageVisible(pageView: View?) {
        val vg = pageView as? ViewGroup ?: return
        for (i in 0 until vg.childCount) {
            val child = vg.getChildAt(i)
            if (child.layerType != View.LAYER_TYPE_NONE) {
                child.setLayerType(View.LAYER_TYPE_NONE, null)
            }
            if (child.visibility != View.VISIBLE) child.visibility = View.VISIBLE
            if (child.alpha != 1f) child.alpha = 1f
            if (child.scaleX != 1f) child.scaleX = 1f
            if (child.scaleY != 1f) child.scaleY = 1f
            if (child.translationY != 0f) child.translationY = 0f
        }
    }

    fun getDotsView(): View = dots

    private fun rebuildDots() {
        dots.removeAllViews()
        val pageCount = pageList.size
        dots.visibility = if (pageCount > 1) VISIBLE else GONE
        if (pageCount <= 1) return

        val dm = resources.displayMetrics
        val shortSide = minOf(dm.widthPixels, dm.heightPixels).coerceAtLeast(1)
        val dotSize = (shortSide * 0.020f).roundToInt().coerceIn(10, 28)
        val dotMargin = (dotSize * 0.55f).roundToInt().coerceAtLeast(5)
        val primaryInk = ContextCompat.getColor(context, R.color.inv_text_primary)
        val night = InvStyleHelper.isNightMode(context)
        val activeColor = InvStyleHelper.withAlpha(primaryInk, if (night) 0.92f else 0.85f)
        val inactiveColor = InvStyleHelper.withAlpha(primaryInk, if (night) 0.32f else 0.24f)

        for (i in 0 until pageCount) {
            val dot = View(context)
            dot.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (i == currentPage) activeColor else inactiveColor)
            }
            dots.addView(
                dot,
                LayoutParams(dotSize, dotSize).apply {
                    marginStart = dotMargin
                    marginEnd = dotMargin
                }
            )
        }
    }
}
