package com.example.googleautotunnel

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * Чистая логика [GeminiScanner]: кандидаты из Clash API, сводка проверок,
 * причина сетевой ошибки и текст отчёта о неудачном скане.
 *
 * Сам сканер на JVM не поднимается (Android Context + libbox), поэтому весь разбор
 * живёт в companion object и проверяется здесь без эмулятора.
 */
class GeminiScannerTest {

    private val now = 1_700_000_000_000L

    @Test
    fun buildCandidates_skipsAutoAndMapsCurrentDelayAndCacheStatus() {
        val proxies = JSONObject(
            """
            {
              "proxy": {"type":"Selector","now":"auto","all":["auto","DE-a1b2c3d4","RU-91ff0c2a","NL-0f3c9d21"]},
              "auto": {"type":"URLTest","now":"DE-a1b2c3d4"},
              "DE-a1b2c3d4": {"history":[{"delay":42}]},
              "RU-91ff0c2a": {"history":[{"delay":180}]},
              "NL-0f3c9d21": {"history":[]}
            }
            """.trimIndent()
        )
        val cache = mutableMapOf<String, NodeCountryCache.Entry>()
        NodeCountryCache.put(cache, "RU-91ff0c2a", "RU", now)

        val candidates = GeminiScanner.buildCandidates(proxies, cache, now)

        // Служебный «auto» пропущен, порядок списка сохранён.
        assertEquals(
            listOf("DE-a1b2c3d4", "RU-91ff0c2a", "NL-0f3c9d21"),
            candidates.map { it.name }
        )

        // Текущий узел вычисляется через «auto»: selector стоит на нём.
        val de = candidates.first { it.name == "DE-a1b2c3d4" }
        assertTrue(de.current)
        assertEquals(42, de.delay)
        assertEquals(GeminiRegions.Status.UNKNOWN, de.status)

        // Статус берётся из кэша стран: RU — закрытый регион.
        val ru = candidates.first { it.name == "RU-91ff0c2a" }
        assertEquals(GeminiRegions.Status.UNSUPPORTED, ru.status)
        assertEquals(180, ru.delay)
        assertTrue(!ru.current)

        // Без истории задержек Clash API отдаёт «не измерено».
        assertEquals(-1, candidates.first { it.name == "NL-0f3c9d21" }.delay)
    }

    @Test
    fun buildCandidates_returnsEmptyWithoutProxyGroup() {
        assertTrue(GeminiScanner.buildCandidates(JSONObject("{}"), emptyMap(), now).isEmpty())
        assertTrue(
            GeminiScanner.buildCandidates(
                JSONObject("""{"proxy":{"type":"Selector"}}"""),
                emptyMap(),
                now
            ).isEmpty()
        )
    }

    @Test
    fun formatVerificationSummary_formatsOkAndBlockedCounts() {
        assertEquals("", GeminiScanner.formatVerificationSummary(emptyMap(), now))

        val okOnly = mutableMapOf<String, NodeCountryCache.Entry>()
        NodeCountryCache.put(okOnly, "DE-a1b2c3d4", "DE", now)
        NodeCountryCache.put(okOnly, "NL-0f3c9d21", "NL", now)
        assertEquals("✅ 2/2", GeminiScanner.formatVerificationSummary(okOnly, now))

        // OK + закрытый регион + непроверенный узел: в сводке видны все три категории.
        val mixed = mutableMapOf<String, NodeCountryCache.Entry>()
        NodeCountryCache.put(mixed, "DE-a1b2c3d4", "DE", now)
        NodeCountryCache.put(mixed, "RU-91ff0c2a", "RU", now)
        NodeCountryCache.put(mixed, "US-5b8c11aa", null, now)
        assertEquals("✅ 1/3 · 🚫 1", GeminiScanner.formatVerificationSummary(mixed, now))
    }

    @Test
    fun describeProbeError_formatsKnownNetworkExceptions() {
        val url = "https://api.country.is/"
        assertEquals(
            "нет DNS для api.country.is через узел",
            GeminiScanner.describeProbeError(UnknownHostException("api.country.is"), url)
        )
        assertEquals(
            "таймаут ответа api.country.is",
            GeminiScanner.describeProbeError(SocketTimeoutException("timeout"), url)
        )
        assertEquals(
            "узел не принял соединение",
            GeminiScanner.describeProbeError(ConnectException("refused"), url)
        )
        // Незнакомая ошибка показывается классом и сообщением, а не «пусто».
        assertEquals(
            "IllegalStateException: boom",
            GeminiScanner.describeProbeError(IllegalStateException("boom"), url)
        )
    }

    @Test
    fun formatFailureMessage_coversAllBranches() {
        // 1. Проверять нечего: все узлы уже помечены как закрытые регионы.
        val nothingToCheck = GeminiScanner.formatFailureMessage(
            aliveCount = 0,
            checked = 0,
            closedCountries = emptySet(),
            probeBlocked = false,
            nothingToCheck = true,
            lastProbeError = null
        )
        assertTrue(nothingToCheck.contains("узлы только из закрытых регионов"))
        for (code in GeminiRegions.UNSUPPORTED) {
            assertTrue("$code должен быть в отчёте: $nothingToCheck", code in nothingToCheck)
        }

        // 2. Живых узлов нет вовсе (подписка пустая или все пинги провалились).
        assertEquals(
            "⚠️ Gemini: нет живых узлов — проверьте подписку",
            GeminiScanner.formatFailureMessage(
                aliveCount = 0,
                checked = 0,
                closedCountries = emptySet(),
                probeBlocked = false,
                nothingToCheck = false,
                lastProbeError = null
            )
        )

        // 3. Ни страну, ни страницу определить не удалось — в отчёте есть причина
        //    и подсказка про кнопку «Gemini здесь работает».
        val blocked = GeminiScanner.formatFailureMessage(
            aliveCount = 5,
            checked = 3,
            closedCountries = emptySet(),
            probeBlocked = true,
            nothingToCheck = false,
            lastProbeError = "таймаут ответа api.country.is"
        )
        assertTrue(blocked.contains("не удалось определить страну: таймаут ответа api.country.is"))
        assertTrue(blocked.contains("«GEMINI ЗДЕСЬ РАБОТАЕТ»"))

        // Без причины текст остаётся понятным (без «: null»).
        val blockedNoReason = GeminiScanner.formatFailureMessage(
            aliveCount = 2,
            checked = 2,
            closedCountries = emptySet(),
            probeBlocked = true,
            nothingToCheck = false,
            lastProbeError = null
        )
        assertTrue(blockedNoReason.contains("не удалось определить страну."))

        // 4. Нашлись только закрытые регионы — перечисляем их.
        assertEquals(
            "⚠️ Gemini: проверено 5 из 7 — закрытые регионы: RU, BY, CN",
            GeminiScanner.formatFailureMessage(
                aliveCount = 7,
                checked = 5,
                closedCountries = linkedSetOf("RU", "BY", "CN"),
                probeBlocked = false,
                nothingToCheck = false,
                lastProbeError = null
            )
        )

        // 5. Подходящий регион просто не найден.
        assertEquals(
            "⚠️ Gemini: подходящий регион не найден (проверено 4 из 9)",
            GeminiScanner.formatFailureMessage(
                aliveCount = 9,
                checked = 4,
                closedCountries = emptySet(),
                probeBlocked = false,
                nothingToCheck = false,
                lastProbeError = null
            )
        )
    }

    // --- Слоты параллельных проб ---

    /**
     * Новый конфиг: в Clash API есть все четыре `probe`-селектора, значит пробы можно
     * развести по четырём портам 2080..2083.
     */
    @Test
    fun availableProbeSlots_detectsAllFourSlots() {
        val proxies = JSONObject(
            """
            {
              "proxy": {"type":"Selector","all":["auto","DE-a1b2c3d4"]},
              "auto": {"type":"URLTest"},
              "probe": {"type":"Selector","all":["auto","DE-a1b2c3d4"]},
              "probe-1": {"type":"Selector","all":["auto","DE-a1b2c3d4"]},
              "probe-2": {"type":"Selector","all":["auto","DE-a1b2c3d4"]},
              "probe-3": {"type":"Selector","all":["auto","DE-a1b2c3d4"]},
              "DE-a1b2c3d4": {"history":[]}
            }
            """.trimIndent()
        )

        val slots = GeminiScanner.availableProbeSlots(proxies)

        assertEquals(SubscriptionParser.PROBE_SLOT_COUNT, slots.size)
        assertEquals(
            listOf("probe", "probe-1", "probe-2", "probe-3"),
            slots.map { it.outboundTag }
        )
        assertEquals(listOf(2080, 2081, 2082, 2083), slots.map { it.proxyPort })
        // Слот 0 — те же `probe`/`http-in`, которыми пользуются одиночные пробы.
        assertEquals(DEFAULT_PROBE_SLOT, slots.first())
    }

    /**
     * Старый кэш конфига: в нём только один `probe`. Порты 2081..2083 закрыты, поэтому
     * сканер обязан видеть один слот, а не пытаться достучаться до остальных.
     */
    @Test
    fun availableProbeSlots_fallsBackToSingleSlotForOldConfig() {
        val proxies = JSONObject(
            """
            {
              "proxy": {"type":"Selector","all":["auto","DE-a1b2c3d4"]},
              "probe": {"type":"Selector","all":["auto","DE-a1b2c3d4"]}
            }
            """.trimIndent()
        )

        val slots = GeminiScanner.availableProbeSlots(proxies)

        assertEquals(1, slots.size)
        assertEquals(DEFAULT_PROBE_SLOT, slots.single())
        assertEquals(SubscriptionParser.LOCAL_PROXY_PORT, slots.single().proxyPort)
    }

    /** Конфиг без probe-групп (например, Smart DNS): слотов нет вовсе. */
    @Test
    fun availableProbeSlots_returnsEmptyWithoutProbeGroup() {
        assertTrue(GeminiScanner.availableProbeSlots(JSONObject("{}")).isEmpty())
        assertTrue(
            GeminiScanner.availableProbeSlots(
                JSONObject("""{"proxy":{"type":"Selector","all":["auto"]}}""")
            ).isEmpty()
        )
    }
}
