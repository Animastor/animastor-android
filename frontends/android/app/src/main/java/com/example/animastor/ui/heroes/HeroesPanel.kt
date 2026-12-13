package com.example.animastor.ui.heroes

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.example.animastor.R
import com.example.animastor.repository.Hero
import com.example.animastor.repository.HeroIssue
import com.example.animastor.repository.HeroModel
import com.example.animastor.ui.editor.rippled
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors

// ======================================================
// «Герои» tab — the grid of hero tiles (HERO_CARD.md §2)
// ======================================================
// As many tiles in a row as fit (HeroGrid). Web twin: features/heroes/HeroesPanel.tsx. The tab replaces «Персонажи» /
// «Голоса» / «Поведение»: one hero = one tile = one card. Building the grid
// calls NO API (HeroesPanel.test.tsx «opening the grid calls no API at all»):
// it only reads the GET /book data it is given and the portrait files. Broken hero files (blocking
// hero_issues) are their own tiles with «delete file».

object HeroesPanel {

    fun build(
        ctx: Context,
        parent: ViewGroup,
        heroes: List<Hero>,
        issues: List<HeroIssue>,
        portrait: LoadPortrait,
        onOpen: (Hero) -> Unit,
        onAdd: () -> Unit,
        onDeleteBroken: (HeroIssue) -> Unit,
    ) {
        val root = column(ctx)
        val broken = HeroModel.blockingIssues(issues)
        if (heroes.isEmpty() && broken.isEmpty()) {
            root.addView(hint(ctx, ctx.heroStr("heroes_empty")).apply { setPadding(0, ctx.dp(8), 0, ctx.dp(8)) })
        }
        val tiles = mutableListOf<View>()
        heroes.forEach { h -> tiles += heroTile(ctx, h, portrait) { onOpen(h) } }
        broken.forEach { issue -> tiles += brokenTile(ctx, issue, onDeleteBroken) }
        tiles += addTile(ctx, onAdd)
        root.addView(HeroGrid(ctx).apply { tiles.forEach(::addView) })
        parent.addView(root)
    }

    /** The "characteristics" line of a tile (web HeroTile pips, in words). */
    fun statsLine(ctx: Context, hero: Hero): String {
        val s = HeroModel.heroStats(hero)
        val parts = mutableListOf<String>()
        s.passport?.let { parts += ctx.heroStr("hero_stat_passport", it) }
        s.voice?.let { parts += ctx.heroStr("hero_stat_voice", it) + " · " + ctx.heroStr(s.reference.key) }
        if (s.rulesTotal > 0) parts += ctx.heroStr("hero_stat_rules", s.rulesOn, s.rulesTotal)
        return parts.joinToString(" · ")
    }

    private fun tileCard(ctx: Context): Pair<MaterialCardView, LinearLayout> {
        val card = MaterialCardView(ctx).apply {
            radius = ctx.dp(12).toFloat()
            cardElevation = ctx.dp(1).toFloat()
            isClickable = true
            isFocusable = true
        }
        val body = column(ctx).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(ctx.dp(10), ctx.dp(10), ctx.dp(10), ctx.dp(10))
        }
        card.addView(body)
        return card to body
    }

    private fun heroTile(ctx: Context, hero: Hero, portrait: LoadPortrait, onOpen: () -> Unit): View {
        val (card, body) = tileCard(ctx)
        val kind = HeroModel.heroKind(hero)
        body.addView(HeroFrameView(ctx, hero, portrait).apply { (layoutParams as LinearLayout.LayoutParams).bottomMargin = ctx.dp(6) })
        val name = (hero.name ?: "").trim().ifEmpty { if (HeroModel.isNarrator(hero)) ctx.heroStr("hero_kind_narrator") else hero.id }
        body.addView(label(ctx, name, 15f, bold = true).apply { gravity = Gravity.CENTER; maxLines = 2 })
        val role = (hero.role ?: "").trim().takeIf { it.isNotEmpty() && kind != HeroModel.HeroKind.NARRATOR }
        body.addView(hint(ctx, role ?: ctx.heroStr(kind.key)).apply { gravity = Gravity.CENTER })
        statsLine(ctx, hero).takeIf { it.isNotEmpty() }?.let { body.addView(hint(ctx, it).apply { gravity = Gravity.CENTER }) }
        // AUTO_VOICE_REFERENCE.md В10: a dot for an automatic voice (yellow — «прослушайте»), as on web
        HeroCardLogic.autoVoiceMark(hero)?.let { mark ->
            body.addView(TextView(ctx).apply {
                text = "●"
                textSize = 14f
                gravity = Gravity.CENTER
                setTextColor(ctx.getColor(if (mark == "review") R.color.cinema_warning else R.color.cinema_accent))
                contentDescription = ctx.heroStr(if (mark == "review") "hero_voice_auto_review" else "hero_voice_auto")
                tag = "hero-tile-auto-" + mark
            })
        }
        card.contentDescription = name
        card.setOnClickListener { onOpen() }
        return card
    }

    private fun brokenTile(ctx: Context, issue: HeroIssue, onDelete: (HeroIssue) -> Unit): View {
        val (card, body) = tileCard(ctx)
        card.strokeWidth = ctx.dp(1)
        card.strokeColor = MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorError, 0xFFB00020.toInt())
        body.addView(label(ctx, issue.hero_id ?: issue.file ?: "?", 14f, bold = true).apply { gravity = Gravity.CENTER })
        body.addView(hint(ctx, ctx.heroStr("hero_broken_title")).apply { gravity = Gravity.CENTER })
        body.addView(hint(ctx, issue.message ?: issue.code).apply { gravity = Gravity.CENTER; maxLines = 3 })
        val target = HeroModel.brokenFileTarget(issue)
        if (target != null) {
            if (target is com.example.animastor.repository.BrokenFileTarget.ByFile) body.addView(hint(ctx, ctx.heroStr("hero_broken_file_hint")))
            body.addView(textButton(ctx, ctx.heroStr("hero_broken_delete"), danger = true) { onDelete(issue) })
        }
        return card
    }

    private fun addTile(ctx: Context, onAdd: () -> Unit): View {
        val body = column(ctx).apply {
            gravity = Gravity.CENTER
            minimumHeight = ctx.dp(144)
            setPadding(ctx.dp(10), ctx.dp(10), ctx.dp(10), ctx.dp(10))
            background = GradientDrawable().apply {
                cornerRadius = ctx.dp(12).toFloat()
                setStroke(ctx.dp(1), MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorOutline, 0xFF808080.toInt()), ctx.dp(5).toFloat(), ctx.dp(4).toFloat())
            }
            rippled()
        }
        body.addView(label(ctx, "+", 28f).apply { gravity = Gravity.CENTER })
        body.addView(label(ctx, ctx.heroStr("heroes_add"), 14f).apply { gravity = Gravity.CENTER })
        body.contentDescription = ctx.heroStr("heroes_add")
        body.setOnClickListener { onAdd() }
        return body
    }
}
