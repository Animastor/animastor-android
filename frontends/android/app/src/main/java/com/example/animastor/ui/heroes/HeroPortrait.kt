package com.example.animastor.ui.heroes

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.example.animastor.repository.Hero
import com.example.animastor.repository.HeroModel
import com.example.animastor.ui.editor.whileAttached
import com.example.animastor.util.MediaDecoder
import com.google.android.material.color.MaterialColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// The face of a hero. Web twin: Portrait in features/heroes/HeroCard.tsx.

/** Reads the file of image_refs[index] of a hero (a READ). */
internal typealias LoadPortrait = suspend (heroId: String, index: Int) -> ByteArray

/** Square face crops by the sha of the file (the same content is the same picture): the 3 s poll of the card and a
 *  move along the tape draw again, the files are not downloaded again. */
internal val faceThumbs = LruCache<String, Bitmap>(64)

internal fun faceThumb(ctx: Context, bytes: ByteArray): Bitmap {
    val bmp = MediaDecoder.decodeBitmap(bytes)
    val (x, y, side) = HeroCardLogic.squareFaceCrop(bmp.width, bmp.height)
    val crop = Bitmap.createBitmap(bmp, x, y, side, side)
    val max = ctx.dp(96)
    return if (side > max) Bitmap.createScaledBitmap(crop, max, max, true) else crop
}

/** A stale picture (IMAGE_REFERENCES.md §7.1), web `.hero-ref-stale`: opacity 0.45, grayscale 0.7. */
internal fun ImageView.mute() {
    alpha = 0.45f
    colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0.3f) })
}

internal fun heroMonogramView(ctx: Context, hero: Hero, size: Int, textSp: Float): TextView = TextView(ctx).apply {
    val kind = HeroModel.heroKind(hero)
    text = if (kind == HeroModel.HeroKind.NARRATOR) "🔊" else HeroModel.heroMonogram(hero)
    textSize = textSp
    gravity = Gravity.CENTER
    val (bg, fg) = when (kind) {
        HeroModel.HeroKind.NARRATOR -> com.google.android.material.R.attr.colorTertiaryContainer to com.google.android.material.R.attr.colorOnTertiaryContainer
        HeroModel.HeroKind.VOICE_ONLY -> com.google.android.material.R.attr.colorSecondaryContainer to com.google.android.material.R.attr.colorOnSecondaryContainer
        HeroModel.HeroKind.CHARACTER -> com.google.android.material.R.attr.colorPrimaryContainer to com.google.android.material.R.attr.colorOnPrimaryContainer
    }
    background = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(MaterialColors.getColor(ctx, bg, 0xFFDDDDDD.toInt()))
    }
    setTextColor(MaterialColors.getColor(ctx, fg, 0xFF222222.toInt()))
    layoutParams = LinearLayout.LayoutParams(ctx.dp(size), ctx.dp(size))
}

/** A round portrait of the hero card; the monogram stays only while / when there is no picture. */
@SuppressLint("ViewConstructor")
internal class HeroPortraitView(ctx: Context, hero: Hero, size: Int, load: LoadPortrait) : FrameLayout(ctx) {
    private val picture = ImageView(ctx).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        visibility = View.GONE
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) = outline.setOval(0, 0, view.width, view.height)
        }
    }
    private val mono = heroMonogramView(ctx, hero, size, size * 0.4f)

    init {
        val px = ctx.dp(size)
        layoutParams = LinearLayout.LayoutParams(px, px)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS // the chip and the tile say the name
        addView(mono, LayoutParams(px, px))
        addView(picture, LayoutParams(px, px))
        val index = HeroModel.portraitIndex(hero)
        val ref = hero.image_refs?.getOrNull(index)
        val sha = HeroCardLogic.shownSha(ref, ref?.state)
        if (sha != null) {
            if (ref?.state == "outdated") picture.mute()
            val ready = faceThumbs.get(sha)
            if (ready != null) show(ready) else whileAttached {
                try {
                    val bytes = load(hero.id, index)
                    show(withContext(Dispatchers.Default) { faceThumb(ctx, bytes) }.also { faceThumbs.put(sha, it) })
                } catch (e: CancellationException) { throw e } catch (_: Exception) { /* the monogram stays */ }
            }
        }
    }

    private fun show(bmp: Bitmap) {
        picture.setImageBitmap(bmp)
        picture.visibility = View.VISIBLE
        mono.visibility = View.GONE
    }
}
