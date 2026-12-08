package com.example.animastor.ui

import com.example.animastor.repository.AssetsStateResponse

// ═══════════════════════════════════════════════════════════════
//  «What is ready» line of the Generator (VBOOK_V5_API.md §4.5)
// ═══════════════════════════════════════════════════════════════
//  Only the server counters of GET /assets-state: scenes and pages apart,
//  counted by readiness (a placeholder is NOT ready). Nothing is counted on
//  the client. Web twin: frontends/app/src/features/generation/assetsSummary.ts.
// ═══════════════════════════════════════════════════════════════

/**
 * «Сцены 12: озвучено 5, картинки 3 · Страницы 10: озвучено 2 из 4,
 * картинки 6 · заглушки: 1»; null when there is nothing to say.
 */
fun assetsSummary(
    a: AssetsStateResponse?,
    countScenes: (total: Int, audioReady: Int, imageReady: Int) -> String,
    countPages: (total: Int, audioReady: Int, audioTotal: Int, imageReady: Int) -> String,
    placeholder: (count: Int) -> String
): String? {
    if (a == null) return null
    val parts = mutableListOf<String>()
    val scenes = a.scenes
    if (scenes != null && scenes.total > 0) {
        parts += countScenes(scenes.total, scenes.audio_ready, scenes.image_ready)
    }
    val pages = a.pages
    if (pages != null && pages.total > 0) {
        parts += countPages(pages.total, pages.audio_ready, pages.audio_total, pages.image_ready)
    }
    if (a.audio_placeholder > 0) parts += placeholder(a.audio_placeholder)
    return parts.joinToString(" · ").ifEmpty { null }
}
