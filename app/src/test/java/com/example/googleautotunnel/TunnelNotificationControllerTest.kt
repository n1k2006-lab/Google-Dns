package com.example.googleautotunnel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Строки уведомления и списка серверов в шторке.
 *
 * Сам `TunnelVpnService` на JVM не поднять (Android API + libbox), поэтому сборка
 * текста статуса и строк списка вынесена в чистые функции [TunnelNotificationController]
 * и проверяется здесь: базовая строка не должна затираться строкой скорости, а метки
 * «▶ / ⭐ / 🙈 / ⛔» должны совпадать с тем, что видит пользователь в шторке.
 */
class TunnelNotificationControllerTest {

    @Test
    fun composeStatsNotification_preservesBaseLineAcrossTicks() {
        val base = "Активен · 🇩🇪 Германия"

        val first = TunnelNotificationController.composeStatsNotification(
            previousBaseLine = "Туннель активен",
            currentNotifText = base,
            rxBytesPerSec = 1_572_864,
            txBytesPerSec = 524_288,
            pingMs = 64
        )

        assertEquals("базой становится строка статуса, а не «Подключение...»", base, first.first)
        assertEquals("$base\n↓ 1.5 МБ/с ↑ 512 КБ/с | 64 мс", first.second)

        // Второй тик монитора: в тексте уже две строки, статус берём из первой.
        val second = TunnelNotificationController.composeStatsNotification(
            previousBaseLine = first.first,
            currentNotifText = first.second,
            rxBytesPerSec = 1_048_576,
            txBytesPerSec = 1_024,
            pingMs = -1
        )

        assertEquals("строка скорости не должна затирать статус", base, second.first)
        assertEquals("$base\n↓ 1.0 МБ/с ↑ 1 КБ/с", second.second)
        assertFalse("при неизвестном пинге «| … мс» не пишем", second.second.contains(" | "))
    }

    @Test
    fun composeStatsNotification_ignoresSpeedOnlyCurrentText() {
        val previousBase = "Активен · 🇩🇪 Германия"

        val result = TunnelNotificationController.composeStatsNotification(
            previousBaseLine = previousBase,
            // Так выглядит текст, если базовую строку уже потеряли: начинается со скорости.
            currentNotifText = "↓ 1.5 МБ/с ↑ 512 КБ/с",
            rxBytesPerSec = 2_048,
            txBytesPerSec = 1_024,
            pingMs = 32
        )

        assertEquals("сохраняем прежнюю базовую строку", previousBase, result.first)
        assertEquals("$previousBase\n↓ 2 КБ/с ↑ 1 КБ/с | 32 мс", result.second)
    }

    @Test
    fun formatPickerRowText_handlesCurrentFavoriteDeadAndBlacklisted() {
        val currentFavorite = TunnelNotificationController.formatPickerRowText(
            entry(current = true, favorite = true)
        )
        assertTrue("текущий избранный помечается «▶ ⭐ »", currentFavorite.startsWith("▶ ⭐ "))
        assertTrue(currentFavorite.contains("✅ Gemini"))
        assertTrue("живой узел показывает задержку", currentFavorite.endsWith(" · 64 мс"))

        val hidden = TunnelNotificationController.formatPickerRowText(
            entry(blacklisted = true)
        )
        assertTrue("скрытый узел начинается с 🙈", hidden.startsWith("🙈 "))
        assertTrue(hidden.contains(ServerPickerModel.HIDDEN_BADGE))
        assertFalse("метка Gemini скрытому узлу не нужна", hidden.contains("✅ Gemini"))

        val dead = TunnelNotificationController.formatPickerRowText(
            entry(dead = true, delay = 420)
        )
        assertTrue("мёртвый узел получает «⛔ не отвечает»", dead.contains(TunnelUi.DEAD_BADGE))
        assertFalse("мёртвому узлу задержку не показываем", dead.contains(" мс"))
        assertFalse(dead.contains("✅ Gemini"))
    }

    private fun entry(
        name: String = "DE-1a2b3c4d",
        label: String = "🇩🇪 Германия",
        badge: String = "✅ Gemini",
        delay: Int = 64,
        current: Boolean = false,
        favorite: Boolean = false,
        blacklisted: Boolean = false,
        dead: Boolean = false
    ) = TunnelNotificationController.PickerEntry(
        name = name,
        label = label,
        badge = badge,
        delay = delay,
        current = current,
        favorite = favorite,
        blacklisted = blacklisted,
        rank = 0,
        dead = dead
    )
}
