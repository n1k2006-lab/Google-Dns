package com.example.googleautotunnel

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Компактная плашка статуса строки сервера.
 *
 * [ServerAdapter.badgeStyle] — чистая функция: текст без ведущего эмодзи и пара
 * цветов. JVM-тест фиксирует правила (скрытый → нейтральный, «🚫»/мёртвый →
 * заблокированный, «✅» → зелёный), не поднимая Android UI.
 */
class ServerAdapterTest {

    private fun row(
        badge: String,
        dead: Boolean = false,
        blacklisted: Boolean = false
    ) = ServerPickerModel.Row(
        name = "DE-0",
        label = "🇩🇪 Германия",
        delayMs = 80,
        badge = badge,
        dead = dead,
        isCurrent = false,
        isFavorite = false,
        isBlacklisted = blacklisted
    )

    @Test
    fun verifiedBadgeIsGreenAndKeepsText() {
        val style = ServerAdapter.badgeStyle(row("✅ Gemini"))

        assertEquals("Gemini", style.text)
        assertEquals(R.color.state_running_container, style.containerColorRes)
        assertEquals(R.color.state_running, style.textColorRes)
    }

    @Test
    fun geoVerifiedBadgeIsCapitalized() {
        val style = ServerAdapter.badgeStyle(row("✅ по гео-IP"))

        assertEquals("По гео-IP", style.text)
        assertEquals(R.color.state_running_container, style.containerColorRes)
    }

    @Test
    fun unverifiedBadgeIsNeutral() {
        val style = ServerAdapter.badgeStyle(row("❔ не проверен"))

        assertEquals("Не проверен", style.text)
        assertEquals(R.color.state_stopped_container, style.containerColorRes)
        assertEquals(R.color.state_stopped, style.textColorRes)
    }

    @Test
    fun deadNodeUsesBlockedColors() {
        val style = ServerAdapter.badgeStyle(row("⛔ не отвечает", dead = true))

        assertEquals("Не отвечает", style.text)
        assertEquals(R.color.state_blocked_container, style.containerColorRes)
        assertEquals(R.color.state_blocked, style.textColorRes)
    }

    @Test
    fun blockedGeminiBadgeReadsNaturally() {
        val style = ServerAdapter.badgeStyle(row("🚫 Gemini нет"))

        assertEquals("Нет Gemini", style.text)
        assertEquals(R.color.state_blocked_container, style.containerColorRes)
        assertEquals(R.color.state_blocked, style.textColorRes)
    }

    @Test
    fun hiddenNodeIsNeutralEvenWhenVerified() {
        val style = ServerAdapter.badgeStyle(
            row(ServerPickerModel.HIDDEN_BADGE, blacklisted = true)
        )

        assertEquals("Скрыт", style.text)
        assertEquals(R.color.state_stopped_container, style.containerColorRes)
        assertEquals(R.color.state_stopped, style.textColorRes)

        // Скрытый узел важнее вердикта Gemini: плашка остаётся нейтральной.
        val verifiedButHidden = ServerAdapter.badgeStyle(
            row("✅ Gemini", blacklisted = true)
        )
        assertEquals(R.color.state_stopped_container, verifiedButHidden.containerColorRes)
    }
}
