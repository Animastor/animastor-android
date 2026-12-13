package com.example.animastor.ui.editor

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import kotlin.math.roundToInt

/**
 * The three cards of the editor: previous, current, next, each in the middle of
 * its slot ([CarouselSizes]); a horizontal swipe moves the cards with the finger
 * and steps along the tape ([CarouselSwipe]). Vertical movement belongs to the
 * page, the edges of the screen — to the system «Назад».
 */
class CarouselLayout @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : ViewGroup(ctx, attrs) {
    var hasPrev = false
    var hasNext = false
    var onStep: (Int) -> Unit = {}
    /** The share of the visible height is counted from this, px. */
    var viewport = resources.displayMetrics.heightPixels
        set(value) { if (field != value) { field = value; requestLayout() } }

    private val density = resources.displayMetrics.density
    private val ratios = arrayOfNulls<Float>(3)
    /** Between the middles of the slots, px. */
    private var step = 0
    private var downX = 0f
    private var downY = 0f
    private var tracking = false
    private var swiping = false
    private var velocity: VelocityTracker? = null
    private var settling: ValueAnimator? = null

    /** Height / width of the picture on a card; null — there is none. */
    fun setRatio(card: View, ratio: Float?) {
        val i = indexOfChild(card)
        if (i !in ratios.indices || ratios[i] == ratio) return
        ratios[i] = ratio
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val window = resources.configuration
        val wide = EditorLayout.isWide(window.screenWidthDp, window.screenHeightDp, window.smallestScreenWidthDp)
        val row = CarouselSizes.of(width / density, viewport * CarouselSizes.MAX_PART / density, ratios.toList(),
            CarouselSizes.part(window.screenWidthDp, wide), CarouselSizes.gap(window.screenWidthDp))
        step = (row.step * density).roundToInt()
        var height = 0
        for (i in 0 until minOf(childCount, 3)) {
            val (w, h) = row.cards[i]
            getChildAt(i).measure(
                MeasureSpec.makeMeasureSpec((w * density).roundToInt(), MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec((h * density).roundToInt(), MeasureSpec.EXACTLY),
            )
            height = maxOf(height, getChildAt(i).measuredHeight)
        }
        setMeasuredDimension(width, height)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        if (childCount < 3) return
        for (i in 0..2) {
            val v = getChildAt(i)
            val left = (r - l - v.measuredWidth) / 2 + (i - 1) * step
            val top = (b - t - v.measuredHeight) / 2
            v.layout(left, top, left + v.measuredWidth, top + v.measuredHeight)
        }
    }

    override fun generateDefaultLayoutParams() = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)

    // ── The swipe ────────────────────────────────────────────────────────

    private fun shift(x: Float) { for (i in 0 until childCount) getChildAt(i).translationX = x }

    /** Moves the cards to [x], then [then], and they stand where they belong. */
    private fun settle(x: Float, then: () -> Unit = {}) {
        settling?.end()
        settling = ValueAnimator.ofFloat(getChildAt(1)?.translationX ?: 0f, x).apply {
            duration = SETTLE_MS
            interpolator = DecelerateInterpolator()
            addUpdateListener { shift(it.animatedValue as Float) }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) { settling = null; shift(0f); then() }
            })
            start()
        }
    }

    private fun begin(e: MotionEvent) {
        settling?.end() // the next swipe does not wait for the last one
        tracking = CarouselSwipe.canStart(e.rawX / density, resources.displayMetrics.widthPixels / density)
        swiping = false
        downX = e.rawX
        downY = e.rawY
        velocity?.recycle()
        velocity = VelocityTracker.obtain().also { it.addMovement(e) }
    }

    private fun drop() {
        if (swiping) settle(0f)
        tracking = false
        swiping = false
    }

    /** The finger moved; true — it is a swipe. */
    private fun move(e: MotionEvent): Boolean {
        if (!tracking) return false
        velocity?.addMovement(e)
        val dx = (e.rawX - downX) / density
        if (!swiping) {
            when (CarouselSwipe.isSwipe(dx, (e.rawY - downY) / density)) {
                null -> return false
                false -> { tracking = false; return false }
                true -> { swiping = true; parent?.requestDisallowInterceptTouchEvent(true) }
            }
        }
        shift(CarouselSwipe.offset(dx, hasPrev, hasNext) * density)
        return true
    }

    private fun release(e: MotionEvent) {
        if (!swiping) { tracking = false; return }
        velocity?.addMovement(e)
        velocity?.computeCurrentVelocity(1)
        val card = getChildAt(1)
        val delta = CarouselSwipe.step((e.rawX - downX) / density, (velocity?.xVelocity ?: 0f) / density, card.width / density, hasPrev, hasNext)
        tracking = false
        swiping = false
        if (delta == 0) settle(0f) else settle(-delta * step.toFloat()) { onStep(delta) }
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean = when (e.actionMasked) {
        MotionEvent.ACTION_DOWN -> { begin(e); false }
        MotionEvent.ACTION_POINTER_DOWN -> { drop(); false }
        MotionEvent.ACTION_MOVE -> move(e)
        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { drop(); false }
        else -> false
    }

    @SuppressLint("ClickableViewAccessibility") // the cards are buttons of their own: a tap does the same step
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> return tracking
            MotionEvent.ACTION_MOVE -> move(e)
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> drop()
            MotionEvent.ACTION_UP -> release(e)
        }
        return true
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        settling?.removeAllListeners()
        settling?.cancel()
        settling = null
        shift(0f)
        velocity?.recycle()
        velocity = null
    }

    private companion object { const val SETTLE_MS = 180L }
}
