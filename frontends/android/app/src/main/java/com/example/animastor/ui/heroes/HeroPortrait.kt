package com.example.animastor.ui.heroes

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.example.animastor.R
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

/** Whole figures of the block «Одежда» by the sha of the file, no wider than [OUTFIT_DP]. */
internal val outfitPictures = LruCache<String, Bitmap>(16)
private const val OUTFIT_DP = 240

internal fun outfitPicture(ctx: Context, bytes: ByteArray): Bitmap {
    val bmp = MediaDecoder.decodeBitmap(bytes)
    val max = ctx.dp(OUTFIT_DP)
    return if (bmp.width > max) Bitmap.createScaledBitmap(bmp, max, (bmp.height.toLong() * max / bmp.width).toInt().coerceAtLeast(1), true) else bmp
}

/** A stale picture (IMAGE_REFERENCES.md §7.1), web `.hero-ref-stale`: opacity 0.45, grayscale 0.7. */
internal fun ImageView.mute() {
    alpha = 0.45f
    colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0.3f) })
}

internal fun ImageView.unmute() {
    alpha = 1f
    colorFilter = null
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
        loadPortrait(hero, load, faceThumbs, ::faceThumb, { picture.mute() }, ::show)
    }

    private fun show(bmp: Bitmap) {
        picture.setImageBitmap(bmp)
        picture.visibility = View.VISIBLE
        mono.visibility = View.GONE
    }
}

/** The portrait as the tile of the grid shows it, by the sha of the file. */
private val framePictures = LruCache<String, Bitmap>(64)

/** The middle 3:4 of the picture, no bigger than the frame needs. */
private fun framePicture(ctx: Context, bytes: ByteArray): Bitmap {
    val bmp = MediaDecoder.decodeBitmap(bytes)
    val (x, y, w, h) = HeroCardLogic.portraitCrop(bmp.width, bmp.height)
    val crop = Bitmap.createBitmap(bmp, x, y, w, h)
    val max = ctx.dp(HeroFrameView.WIDTH)
    return if (w > max) Bitmap.createScaledBitmap(crop, max, max * 4 / 3, true) else crop
}

/** Shows the portrait of the hero from [cache], else reads it while the view is on screen; without one — nothing. */
private fun View.loadPortrait(hero: Hero, load: LoadPortrait, cache: LruCache<String, Bitmap>, cut: (Context, ByteArray) -> Bitmap, stale: () -> Unit, show: (Bitmap) -> Unit) {
    val index = HeroModel.portraitIndex(hero)
    val ref = hero.image_refs?.getOrNull(index)
    val sha = HeroCardLogic.shownSha(ref, ref?.state) ?: return
    if (ref?.state == "outdated") stale()
    val ready = cache.get(sha)
    if (ready != null) show(ready) else whileAttached {
        try {
            val bytes = load(hero.id, index)
            show(withContext(Dispatchers.Default) { cut(context, bytes) }.also { cache.put(sha, it) })
        } catch (e: CancellationException) { throw e } catch (_: Exception) { /* the monogram stays */ }
    }
}

/**
 * The portrait 3:4 in the frame of a tile (HERO_CARD.md §2): the monogram, or the
 * speaker of the narrator, only while / when there is no picture; a hero with
 * nothing but a voice has a dashed frame. Web twin: `.hero-portrait--grid`.
 */
@SuppressLint("ViewConstructor")
internal class HeroFrameView(ctx: Context, hero: Hero, load: LoadPortrait) : FrameLayout(ctx) {
    private val picture = ImageView(ctx).apply { scaleType = ImageView.ScaleType.CENTER_CROP; visibility = View.GONE }
    private val blank: View

    init {
        fun color(attr: Int) = MaterialColors.getColor(ctx, attr, 0xFF808080.toInt())
        val kind = HeroModel.heroKind(hero)
        val accent = color(com.google.android.material.R.attr.colorSecondary)
        val round = ctx.dp(8).toFloat()
        layoutParams = LinearLayout.LayoutParams(ctx.dp(WIDTH), ctx.dp(WIDTH * 4 / 3))
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS // the tile says the name
        clipToOutline = true
        background = GradientDrawable().apply { cornerRadius = round; setColor(color(com.google.android.material.R.attr.colorSurfaceVariant)) }
        foreground = GradientDrawable().apply {
            cornerRadius = round
            val line = if (kind == HeroModel.HeroKind.NARRATOR) color(com.google.android.material.R.attr.colorPrimary) else accent
            if (kind == HeroModel.HeroKind.VOICE_ONLY) setStroke(ctx.dp(2), line, ctx.dp(6).toFloat(), ctx.dp(4).toFloat()) else setStroke(ctx.dp(2), line)
        }
        blank = if (kind == HeroModel.HeroKind.NARRATOR) ImageView(ctx).apply {
            setImageResource(R.drawable.ic_volume_up)
            imageTintList = ColorStateList.valueOf(accent)
            layoutParams = LayoutParams(ctx.dp(32), ctx.dp(32), Gravity.CENTER)
        } else TextView(ctx).apply {
            text = HeroModel.heroMonogram(hero)
            textSize = 24f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(accent)
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER)
        }
        addView(blank)
        addView(picture, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        loadPortrait(hero, load, framePictures, ::framePicture, { picture.mute() }) {
            picture.setImageBitmap(it)
            picture.visibility = View.VISIBLE
            blank.visibility = View.GONE
        }
    }

    companion object { const val WIDTH = 84 }
}
