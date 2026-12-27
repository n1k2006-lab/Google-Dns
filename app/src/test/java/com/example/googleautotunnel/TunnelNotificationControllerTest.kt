package com.example.googleautotunnel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Строки уведомления и списка серверов в шторке.
 *
 * Сам `TunnelVpnService` на JVM не поднять (Android API + libbox), поэтому сборка
 * содержимого шторки вынесена в чистую функцию [TunnelNotificationController.renderNotification]
 * и проверяется здесь: пинг печатается ровно один раз, «Google Auto-Tunnel» не
 * дублируется в компактных стилях, а метки «▶ / ⭐ / 🙈 / ⛔» совпадают с тем,
 * что видит пользователь в списке серверов.
 */
class TunnelNotificationControllerTest {

    // --- «Минимализм» (по умолчанию): страна + пинг + ✅, скорость только при трафике ---

    @Test
    fun compact_keepsOnePingAndEmptySpeedLineWhenIdle() {
        val idle = render(style = NotificationStyle.COMPACT, rx = 0L, tx = 0L, pingMs = 64)

        assertEquals(TunnelNotificationController.CHANNEL_ID_MIN, idle.channelId)
        assertEquals("🇩🇪 Германия · 64 мс · ✅", idle.title)
        assertEquals("в простое вторая строка пустая", "", idle.text)
        assertNull("BigText в компактном стиле не нужен", idle.bigText)
        assertFalse("название приложения не дублируется", idle.title.contains("Google Auto-Tunnel"))
        assertEquals("пинг печатается ровно один раз", 1, idle.title.countOf("64 мс"))
        assertEquals(
            "две кнопки: «Сменить» и «Стоп»",
            listOf(
                TunnelNotificationController.ActionKind.SWITCH_SERVER,
                TunnelNotificationController.ActionKind.STOP
            ),
            idle.actions
        )
    }

    @Test
    fun compact_showsSpeedOnlyWithTraffic() {
        val busy = render(
            style = NotificationStyle.COMPACT,
            rx = 1_572_864L,
            tx = 524_288L,
            pingMs = 64
        )

        assertEquals("↓ 1.5 МБ/с · ↑ 512 КБ/с", busy.text)
        assertEquals("🇩🇪 Германия · 64 мс · ✅", busy.title)
    }

    // --- «Невидимое»: без скорости даже при трафике, одна кнопка ---

    @Test
    fun minimal_neverShowsSpeedAndKeepsOnlyStop() {
        val minimal = render(
            style = NotificationStyle.MINIMAL,
            rx = 1_048_576L,
            tx = 1_048_576L,
            pingMs = 64
        )

        assertEquals(TunnelNotificationController.CHANNEL_ID_MIN, minimal.channelId)
        assertEquals("🇩🇪 Германия · 64 мс", minimal.title)
        assertEquals("Gemini ✅ · DE-12345678", minimal.text)
        assertFalse("скорости в «Невидимом» нет", minimal.text.contains("МБ/с"))
        assertNull(minimal.bigText)
        assertEquals(
            "одна кнопка «Остановить»",
            listOf(TunnelNotificationController.ActionKind.STOP),
            minimal.actions
        )
    }

    // --- «Подробное»: полный статус и три кнопки ---

    @Test
    fun detailed_showsFullStatusAndThreeActions() {
        val detailed = render(
            style = NotificationStyle.DETAILED,
            rx = 1_572_864L,
            tx = 524_288L,
            pingMs = 64
        )

        assertEquals(TunnelNotificationController.CHANNEL_ID_LOW, detailed.channelId)
        assertEquals("Google Auto-Tunnel", detailed.title)
        assertEquals(
            "Туннель активен (12 узлов)\n↓ 1.5 МБ/с · ↑ 512 КБ/с · 64 мс",
            detailed.text
        )
        assertEquals("BigText повторяет полный статус", detailed.text, detailed.bigText)
        assertEquals("пинг печатается ровно один раз", 1, detailed.text.countOf("64 мс"))
        assertEquals(
            "три кнопки в «Подробном»",
            listOf(
                TunnelNotificationController.ActionKind.PICK_SERVER,
                TunnelNotificationController.ActionKind.SWITCH_SERVER,
                TunnelNotificationController.ActionKind.STOP
            ),
            detailed.actions
        )
    }

    // --- Временные шаги: «Проверяю Gemini: 3/40» ---

    @Test
    fun transientTextReplacesStatusInAllStyles() {
        val transient = "Проверяю Gemini: 3/40"

        val minimal = render(style = NotificationStyle.MINIMAL, transientText = transient)
        assertEquals(transient, minimal.title)
        assertEquals("", minimal.text)
        assertEquals(1, minimal.actions.size)

        val compact = render(style = NotificationStyle.COMPACT, transientText = transient)
        assertEquals(transient, compact.title)
        assertEquals("", compact.text)
        assertEquals(2, compact.actions.size)

        val detailed = render(style = NotificationStyle.DETAILED, transientText = transient)
        assertEquals("Google Auto-Tunnel", detailed.title)
        assertEquals(transient, detailed.text)
        assertEquals(transient, detailed.bigText)
        assertEquals(3, detailed.actions.size)
    }

    // --- Закрепление 🔒 и избранное ★ без дублей ---

    @Test
    fun pinAndStarMarksAreNotDuplicated() {
        val pinned = render(
            style = NotificationStyle.COMPACT,
            pingMs = 64,
            isPinMode = true,
            isStarred = true
        )
        assertEquals("★ 🇩🇪 Германия · 64 мс · ✅ 🔒", pinned.title)
        assertEquals("одна звезда", 1, pinned.title.countOf("★"))
        assertEquals("один замок", 1, pinned.title.countOf("🔒"))

        val detailed = render(
            style = NotificationStyle.DETAILED,
            pingMs = 64,
            isPinMode = true,
            detailedBaseLine = "Туннель активен (12 узлов) 🔒"
        )
        assertTrue(
            "базовая строка со своим 🔒 не получает второй",
            detailed.text.startsWith("Туннель активен (12 узлов) 🔒")
        )
        assertEquals(1, detailed.text.countOf("🔒"))

        val starred = render(
            style = NotificationStyle.DETAILED,
            pingMs = 64,
            isStarred = true,
            detailedBaseLine = "★ Туннель активен (12 узлов)"
        )
        assertTrue(starred.text.startsWith("★ Туннель активен (12 узлов)"))
        assertEquals("звезда не дублируется", 1, starred.text.countOf("★"))
    }

    // --- Список серверов в шторке ---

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

    /** Снимок живого туннеля: Германия, ✅ Gemini, пинг 64 мс. */
    private fun snapshot(): TunnelState.Snapshot = TunnelState.Snapshot(
        state = TunnelState.Phase.RUNNING,
        isReady = true,
        currentNode = "DE-12345678",
        countryCode = "DE",
        countryLabel = "🇩🇪 Германия",
        geminiStatus = GeminiRegions.Status.OK,
        pingMs = 64
    )

    /**
     * Режим «Только Smart DNS»: в заголовке имя сервера из каталога, а не адрес
     * `https://xbox-dns.ru/dns-query`, который нельзя разбирать как тег узла.
     */
    @Test
    fun smartDnsUsesServerLabelInAllCompactStyles() {
        val smartSnapshot = TunnelState.Snapshot(
            state = TunnelState.Phase.RUNNING,
            isReady = true,
            currentNode = "https://xbox-dns.ru/dns-query",
            geminiStatus = GeminiRegions.Status.OK,
            pingMs = 45,
            smartDnsMode = true,
            currentNodeLabel = "Xbox DNS (DoH)"
        )

        val compact = TunnelNotificationController.renderNotification(
            style = NotificationStyle.COMPACT,
            snapshot = smartSnapshot,
            isPinMode = false,
            isStarred = false,
            transientText = null,
            detailedBaseLine = "Xbox DNS (DoH)",
            rxBytesPerSec = -1L,
            txBytesPerSec = -1L,
            pingMs = -1
        )
        assertEquals("Xbox DNS (DoH) · 45 мс · ✅", compact.title)
        assertFalse("URL сервера в шторку не попадает", compact.title.contains("xbox-dns.ru"))
        assertEquals("пинг печатается ровно один раз", 1, compact.title.countOf("45 мс"))

        val minimal = TunnelNotificationController.renderNotification(
            style = NotificationStyle.MINIMAL,
            snapshot = smartSnapshot,
            isPinMode = false,
            isStarred = false,
            transientText = null,
            detailedBaseLine = "Xbox DNS (DoH)",
            rxBytesPerSec = -1L,
            txBytesPerSec = -1L,
            pingMs = -1
        )
        assertEquals("Xbox DNS (DoH) · 45 мс", minimal.title)
        assertEquals("Gemini ✅", minimal.text)
    }

    private fun render(
        style: String,
        rx: Long = -1L,
        tx: Long = -1L,
        pingMs: Int = -1,
        isPinMode: Boolean = false,
        isStarred: Boolean = false,
        transientText: String? = null,
        detailedBaseLine: String = "Туннель активен (12 узлов)"
    ) = TunnelNotificationController.renderNotification(
        style = style,
        snapshot = snapshot(),
        isPinMode = isPinMode,
        isStarred = isStarred,
        transientText = transientText,
        detailedBaseLine = detailedBaseLine,
        rxBytesPerSec = rx,
        txBytesPerSec = tx,
        pingMs = pingMs
    )

    /** Сколько раз подстрока встречается в строке (проверка «без дублей»). */
    private fun String.countOf(part: String): Int {
        var count = 0
        var index = indexOf(part)
        while (index >= 0) {
            count++
            index = indexOf(part, index + part.length)
        }
        return count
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
