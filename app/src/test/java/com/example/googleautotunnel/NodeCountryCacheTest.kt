package com.example.googleautotunnel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Кэш состояния узла: страна, страница Gemini, доверие и TTL. */
class NodeCountryCacheTest {

    private val now = 1_700_000_000_000L

    @Test
    fun roundTripKeepsFreshEntries() {
        val entries = mutableMapOf<String, NodeCountryCache.Entry>()
        NodeCountryCache.put(entries, "DE-0", "de", now)
        NodeCountryCache.put(entries, "RU-1", "RU", now, pageOk = true)

        val parsed = NodeCountryCache.parse(NodeCountryCache.serialize(entries, now))

        assertEquals("DE", parsed["DE-0"]?.country)
        assertEquals("RU", parsed["RU-1"]?.country)
        assertTrue(parsed["RU-1"]?.pageOk == true)
        assertEquals(now, parsed["DE-0"]?.checkedAt)
    }

    @Test
    fun dropsExpiredEntriesOnSerialize() {
        val entries = mutableMapOf<String, NodeCountryCache.Entry>()
        NodeCountryCache.put(entries, "DE-0", "DE", now - NodeCountryCache.TTL_MS - 1)

        assertTrue(NodeCountryCache.parse(NodeCountryCache.serialize(entries, now)).isEmpty())
    }

    @Test
    fun statusIsDerivedFromCountryAndPage() {
        assertEquals(
            GeminiRegions.Status.OK,
            NodeCountryCache.status(NodeCountryCache.Entry("DE", now), now)
        )
        assertEquals(
            GeminiRegions.Status.UNSUPPORTED,
            NodeCountryCache.status(NodeCountryCache.Entry("RU", now), now)
        )
        assertEquals(GeminiRegions.Status.UNKNOWN, NodeCountryCache.status(null, now))
        assertEquals(
            GeminiRegions.Status.UNKNOWN,
            NodeCountryCache.status(NodeCountryCache.Entry("DE", now - NodeCountryCache.TTL_MS - 1), now)
        )
    }

    @Test
    fun pageVerdictOverridesCountry() {
        // Гео-база сказала «RU», но страница Gemini открылась — верим странице.
        val pageOk = NodeCountryCache.Entry("RU", now, pageOk = true)
        assertEquals(GeminiRegions.Status.OK, NodeCountryCache.status(pageOk, now))

        // Гео-база сказала «DE», но страница показала заглушку — блокируем.
        val pageBlocked = NodeCountryCache.Entry("DE", now, pageBlocked = true)
        assertEquals(GeminiRegions.Status.UNSUPPORTED, NodeCountryCache.status(pageBlocked, now))
    }

    @Test
    fun trustedNodeStaysOkAndLivesLonger() {
        val entries = mutableMapOf<String, NodeCountryCache.Entry>()
        NodeCountryCache.markTrusted(entries, "RU-9", "RU", now)
        val entry = entries["RU-9"]

        assertTrue(NodeCountryCache.isTrusted(entry, now))
        assertEquals(GeminiRegions.Status.OK, NodeCountryCache.status(entry, now))

        // Через 20 дней доверие ещё живо, а обычная проверка уже нет.
        val in20Days = now + 20L * 24L * 60L * 60L * 1000L
        assertTrue(NodeCountryCache.isTrusted(entry, in20Days))
        assertFalse(NodeCountryCache.isFresh(entry, in20Days))
        assertEquals(GeminiRegions.Status.OK, NodeCountryCache.status(entry, in20Days))

        // Через 31 день доверие истекло, данные устарели — нужна новая проверка.
        val in31Days = now + 31L * 24L * 60L * 60L * 1000L
        assertEquals(GeminiRegions.Status.UNKNOWN, NodeCountryCache.status(entry, in31Days))
    }

    @Test
    fun ignoresBrokenJson() {
        assertTrue(NodeCountryCache.parse(null).isEmpty())
        assertTrue(NodeCountryCache.parse("не json").isEmpty())
    }

    @Test
    fun ignoresInvalidCountryCode() {
        val entries = mutableMapOf<String, NodeCountryCache.Entry>()
        NodeCountryCache.put(entries, "DE-0", "Германия", now)
        assertEquals(null, entries["DE-0"]?.country)
        // Запись сохранилась (может прийти из проверки страницы), но страна не распознана.
        assertEquals(GeminiRegions.Status.UNKNOWN, NodeCountryCache.status(entries["DE-0"], now))
    }

    @Test
    fun putKeepsTrustedAndDropsItOnlyAfterExpiry() {
        val entries = mutableMapOf<String, NodeCountryCache.Entry>()
        NodeCountryCache.markTrusted(entries, "DE-0", "DE", now)

        // Обычная гео-проба после «доверия» не должна его снимать.
        NodeCountryCache.put(entries, "DE-0", "DE", now + 1_000)
        assertTrue(NodeCountryCache.isTrusted(entries["DE-0"], now + 1_000))
        assertEquals(GeminiRegions.Status.OK, NodeCountryCache.status(entries["DE-0"], now + 1_000))

        // А после истечения 30 дней доверие больше не удерживается.
        val expired = mutableMapOf<String, NodeCountryCache.Entry>()
        NodeCountryCache.markTrusted(expired, "DE-0", "DE", now)
        val late = now + NodeCountryCache.TRUSTED_TTL_MS + 1
        NodeCountryCache.put(expired, "DE-0", "RU", late)
        assertFalse(expired["DE-0"]?.trusted == true)
    }

    @Test
    fun explicitPageVerdictReplacesPreviousOne() {
        val entries = mutableMapOf<String, NodeCountryCache.Entry>()
        NodeCountryCache.put(entries, "DE-0", "DE", now, pageOk = true)
        NodeCountryCache.put(entries, "DE-0", "DE", now, pageBlocked = true)
        assertTrue(entries["DE-0"]?.pageBlocked == true)
        assertFalse(entries["DE-0"]?.pageOk == true)

        NodeCountryCache.put(entries, "DE-0", "DE", now, pageOk = true)
        assertTrue(entries["DE-0"]?.pageOk == true)
        assertFalse(entries["DE-0"]?.pageBlocked == true)
    }

    @Test
    fun geoProbeAloneDoesNotCreatePageBlock() {
        val entries = mutableMapOf<String, NodeCountryCache.Entry>()
        // Гео-IP сказал «RU», страницу не проверяли: признака заглушки быть не должно.
        NodeCountryCache.put(entries, "RU-0", "RU", now)
        assertFalse(entries["RU-0"]?.pageBlocked == true)
        assertEquals(GeminiRegions.Status.UNSUPPORTED, NodeCountryCache.status(entries["RU-0"], now))
    }

    @Test
    fun trustedEntrySurvivesSerializeBeyondPlainTtl() {
        val entries = mutableMapOf<String, NodeCountryCache.Entry>()
        NodeCountryCache.markTrusted(entries, "RU-9", "RU", now)
        val in20Days = now + 20L * 24L * 60L * 60L * 1000L

        val parsed = NodeCountryCache.parse(NodeCountryCache.serialize(entries, in20Days))

        assertTrue(NodeCountryCache.isTrusted(parsed["RU-9"], in20Days))
        assertEquals(GeminiRegions.Status.OK, NodeCountryCache.status(parsed["RU-9"], in20Days))
    }

    @Test
    fun retainTrustedOnlyDropsPlainEntries() {
        val entries = mutableMapOf<String, NodeCountryCache.Entry>()
        NodeCountryCache.put(entries, "DE-0", "DE", now)
        NodeCountryCache.markTrusted(entries, "RU-9", "RU", now)

        NodeCountryCache.retainTrustedOnly(entries, now)

        assertEquals(listOf("RU-9"), entries.keys.toList())
    }

    @Test
    fun retainKnownTagsKeepsChecksOfNodesStillInSubscription() {
        val entries = mutableMapOf<String, NodeCountryCache.Entry>()
        NodeCountryCache.put(entries, "DE-a1b2c3d4", "DE", now)
        NodeCountryCache.put(entries, "NL-0f3c9d21", "NL", now)
        NodeCountryCache.put(entries, "US-5b8c11aa", "US", now)

        // Подписка обновилась: эти два сервера в ней остались, третий исчез.
        NodeCountryCache.retainKnownTags(entries, listOf("DE-a1b2c3d4", "NL-0f3c9d21"), now)

        assertEquals(setOf("DE-a1b2c3d4", "NL-0f3c9d21"), entries.keys)
        assertEquals(GeminiRegions.Status.OK, NodeCountryCache.status(entries["DE-a1b2c3d4"], now))
        assertEquals(GeminiRegions.Status.OK, NodeCountryCache.status(entries["NL-0f3c9d21"], now))
    }

    @Test
    fun retainKnownTagsDropsExpiredButKeepsTrusted() {
        val entries = mutableMapOf<String, NodeCountryCache.Entry>()
        // Просроченная гео-проверка: её всё равно перепроверим.
        NodeCountryCache.put(entries, "DE-a1b2c3d4", "DE", now - NodeCountryCache.TTL_MS - 1)
        // Свежая проверка узла, который остался в подписке.
        NodeCountryCache.put(entries, "NL-0f3c9d21", "NL", now)
        // Доверенный узел, которого в новой подписке нет: обещание «30 дней» держим.
        NodeCountryCache.markTrusted(entries, "US-5b8c11aa", "US", now)

        NodeCountryCache.retainKnownTags(entries, listOf("DE-a1b2c3d4", "NL-0f3c9d21"), now)

        assertEquals(setOf("NL-0f3c9d21", "US-5b8c11aa"), entries.keys)
        assertTrue(NodeCountryCache.isTrusted(entries["US-5b8c11aa"], now))
    }

    @Test
    fun retainKnownTagsWithEmptyListLeavesOnlyTrusted() {
        val entries = mutableMapOf<String, NodeCountryCache.Entry>()
        NodeCountryCache.put(entries, "DE-a1b2c3d4", "DE", now)
        NodeCountryCache.markTrusted(entries, "US-5b8c11aa", "US", now)

        NodeCountryCache.retainKnownTags(entries, emptyList(), now)

        assertEquals(setOf("US-5b8c11aa"), entries.keys)
    }

    /**
     * «Страница Gemini открылась» — ответ самого Google, его не надо перепроверять
     * при каждом запуске VPN: иначе скан шёл по 30 секунд каждый раз.
     */
    @Test
    fun pageVerifiedEntryLivesThirtyDays() {
        val entries = mutableMapOf<String, NodeCountryCache.Entry>()
        NodeCountryCache.put(entries, "RU-1", "RU", now, pageOk = true)

        val in20Days = now + 20L * 24L * 60L * 60L * 1000L
        assertTrue(NodeCountryCache.isFresh(entries["RU-1"], in20Days))
        assertEquals(GeminiRegions.Status.OK, NodeCountryCache.status(entries["RU-1"], in20Days))
        // И запись переживает сериализацию — метка в списке серверов останется.
        val parsed = NodeCountryCache.parse(NodeCountryCache.serialize(entries, in20Days))
        assertEquals(GeminiRegions.Status.OK, NodeCountryCache.status(parsed["RU-1"], in20Days))

        // А заглушка «регион недоступен» так долго не живёт: её перепроверяем по обычному TTL.
        val blocked = mutableMapOf<String, NodeCountryCache.Entry>()
        NodeCountryCache.put(blocked, "DE-1", "DE", now, pageBlocked = true)
        assertFalse(
            NodeCountryCache.isFresh(blocked["DE-1"], now + NodeCountryCache.TTL_MS + 1)
        )
    }

    /**
     * После вердикта BLOCKED гео-запрос не выполняется (страна = null): известную
     * страну предыдущей проверки нельзя затирать, иначе узел потеряет метку региона.
     */
    @Test
    fun putKeepsPreviousCountryWhenGeoProbeWasSkipped() {
        val entries = mutableMapOf<String, NodeCountryCache.Entry>()
        NodeCountryCache.put(entries, "DE-a1b2c3d4", "DE", now)
        NodeCountryCache.put(
            entries,
            "DE-a1b2c3d4",
            null,
            now + 1_000,
            pageOk = false,
            pageBlocked = true
        )

        assertEquals("DE", entries["DE-a1b2c3d4"]?.country)
        assertTrue(entries["DE-a1b2c3d4"]?.pageBlocked == true)
        assertFalse(entries["DE-a1b2c3d4"]?.pageOk == true)
    }

    /**
     * Гео-проба без вердикта страницы не должна продлевать просроченный «страница
     * открылась»: иначе старый pageOk жил бы вечно, потому что checkedAt каждый раз новый.
     */
    @Test
    fun putDoesNotExtendExpiredPageVerdict() {
        val entries = mutableMapOf<String, NodeCountryCache.Entry>()
        NodeCountryCache.put(entries, "RU-91ff0c2a", "RU", now, pageOk = true)
        val in31Days = now + NodeCountryCache.PAGE_VERIFIED_TTL_MS + 1

        NodeCountryCache.put(
            entries = entries,
            node = "RU-91ff0c2a",
            country = "RU",
            now = in31Days,
            pageOk = false,
            pageBlocked = false
        )

        // Флаг снят, узел снова оценивается по гео-IP (RU — закрытый регион).
        assertFalse(entries["RU-91ff0c2a"]?.pageOk == true)
        assertEquals(
            GeminiRegions.Status.UNSUPPORTED,
            NodeCountryCache.status(entries["RU-91ff0c2a"], in31Days)
        )
        // И запись живёт обычные TTL_MS, а не 30 дней от новой отметки.
        assertFalse(
            NodeCountryCache.isFresh(
                entries["RU-91ff0c2a"],
                in31Days + NodeCountryCache.TTL_MS + 1
            )
        )
    }

    /** Ручное «✅ Gemini здесь работает» кэш не вытесняет, даже когда он самый старый. */
    @Test
    fun trimNeverEvictsTrustedEntry() {
        val entries = mutableMapOf<String, NodeCountryCache.Entry>()
        // Доверенный узел — самая старая запись, но ещё в пределах TRUSTED_TTL_MS.
        val trustedAt = now - NodeCountryCache.TRUSTED_TTL_MS + 24L * 60L * 60L * 1000L
        NodeCountryCache.markTrusted(entries, "RU-91ff0c2a", "RU", trustedAt)

        // Переполняем кэш (лимит MAX_ENTRIES = 400) свежими обычными проверками.
        for (i in 0 until 400) {
            NodeCountryCache.put(entries, "DE-%04d".format(i), "DE", now + i)
        }

        assertEquals(400, entries.size)
        assertTrue(NodeCountryCache.isTrusted(entries["RU-91ff0c2a"], now + 400))
        // Вытеснилась самая старая обычная запись, а не доверенная.
        assertFalse(entries.containsKey("DE-0000"))
    }
}
