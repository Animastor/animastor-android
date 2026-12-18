package com.example.animastor.ui.heroes

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.content.Context
import android.graphics.Typeface
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.LinearLayout
import android.widget.TextView

// «Создаётся» + three dots that grow one after another — the same placeholder
// as the web hero card (hero-creating). With the system animator scale at 0
// (the Android counterpart of prefers-reduced-motion) the dots stay still.
internal object HeroCreatingDots {
    /** The system animator duration scale; 0 means animations are turned off. */
    fun shouldAnimate(animatorDurationScale: Float): Boolean = animatorDurationScale > 0f

    fun animatorScale(ctx: Context): Float =
        runCatching { Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) }.getOrDefault(1f)

    fun create(ctx: Context, squareDp: Int? = null, matchWidth: Boolean = false): View {
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            tag = "hero-creating"
            if (squareDp != null) {
                layoutParams = LinearLayout.LayoutParams(ctx.dp(squareDp), ctx.dp(squareDp))
                setBackgroundColor(ctx.attrColor(com.google.android.material.R.attr.colorSurfaceVariant, this))
            } else if (matchWidth) {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ctx.dp(96))
                setBackgroundColor(ctx.attrColor(com.google.android.material.R.attr.colorSurfaceVariant, this))
            }
        }
        val color = ctx.attrColor(com.google.android.material.R.attr.colorOnSurfaceVariant, box)
        val title = TextView(ctx).apply {
            text = ctx.heroStr("hero_img_cand_creating")
            textSize = 10f
            setTextColor(color)
            setTypeface(typeface, Typeface.NORMAL)
            includeFontPadding = false
        }
        box.addView(title)
        val animate = shouldAnimate(animatorScale(ctx))
        val dots = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        repeat(3) { i ->
            val dot = TextView(ctx).apply {
                text = "."
                textSize = 10f
                setTextColor(color)
                setTypeface(typeface, Typeface.BOLD)
                includeFontPadding = false
                gravity = Gravity.CENTER
            }
            dots.addView(dot)
            if (animate) {
                val grow = PropertyValuesHolder.ofFloat(View.SCALE_X, 0.7f, 1.35f, 0.7f)
                val growY = PropertyValuesHolder.ofFloat(View.SCALE_Y, 0.7f, 1.35f, 0.7f)
                val fade = PropertyValuesHolder.ofFloat(View.ALPHA, 0.55f, 1f, 0.55f)
                val anim = ObjectAnimator.ofPropertyValuesHolder(dot, grow, growY, fade).apply {
                    duration = 1200L
                    startDelay = i * 200L
                    repeatCount = ObjectAnimator.INFINITE
                    repeatMode = ObjectAnimator.RESTART
                    interpolator = AccelerateDecelerateInterpolator()
                    start()
                }
                dot.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                    override fun onViewAttachedToWindow(v: View) { if (!anim.isStarted) anim.start() }
                    override fun onViewDetachedFromWindow(v: View) { anim.cancel() }
                })
            }
        }
        box.addView(dots)
        return box
    }
}
