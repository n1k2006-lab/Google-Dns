package com.example.googleautotunnel

import org.json.JSONObject

/**
 * Кэш состояния узла: реальная страна выхода, результат прямой проверки Gemini
 * и ручное «доверие» (кнопка «✅ Gemini здесь работает»).
 *
 * Проверка стоит запросов и переключений узла, поэтому результат живёт [TTL_MS]:
 * при повторном запуске VPN узлы с известным хорошим состоянием берутся сразу.
 * Доверенный узел живёт [TRUSTED_TTL_MS] и перебивает любые проверки.
 *
 * Формат (SharedPreferences, строка):
 * {"DE-a1b2c3d4":{"cc":"DE","t":1700000000000},"HK-91ff0c2a":{"cc":"HK","t":...,"page_ok":true},"US-2c71ee90":{"t":...,"trusted":true}}
 * Ключ — стабильный тег узла (`<CODE>-<hash8>`, см. [NodeId]), поэтому записи переживают
 * обновление подписки: номер узла в списке больше не «съезжает».
 * Класс не зависит от Android API — покрывается JVM-тестами.
 */
object NodeCountryCache {

    /** Через сколько часов обычную проверку нужно повторять. */
    const val TTL_MS = 12L * 60L * 60L * 1000L

    /**
     * Сколько живёт запись «страница Gemini открылась через этот узел».
     * Дольше гео-IP-проверки: это ответ самого Google, и перепроверять его каждый
     * запуск VPN бессмысленно — именно из-за этого скан шёл по 30 секунд.
     * Деградацию узла ловит фоновая перепроверка страницы (health-watch).
     */
    const val PAGE_VERIFIED_TTL_MS = 30L * 24L * 60L * 60L * 1000L

    /** Сколько живёт ручное «доверие» узлу (кнопка «Gemini здесь работает»). */
    const val TRUSTED_TTL_MS = 30L * 24L * 60L * 60L * 1000L

    /** Больше этого числа записей кэш не растёт: старые вытесняются. */
    private const val MAX_ENTRIES = 400

    /**
     * @param country ISO-код реального выхода (может быть null, если не определили)
     * @param checkedAt время проверки
     * @param pageOk страница gemini.google.com открылась (проверено напрямую)
     * @param pageBlocked страница Gemini показала заглушку «регион недоступен»
     * @param trusted пользователь подтвердил, что Gemini здесь работает
     */
    data class Entry(
        val country: String?,
        val checkedAt: Long,
        val pageOk: Boolean = false,
        val pageBlocked: Boolean = false,
        val trusted: Boolean = false
    )

    fun parse(raw: String?): MutableMap<String, Entry> {
        val result = mutableMapOf<String, Entry>()
        if (raw.isNullOrBlank()) return result
        try {
            val root = JSONObject(raw)
            for (node in root.keys()) {
                val obj = root.optJSONObject(node) ?: continue
                val country = obj.optString("cc", "").uppercase().takeIf { it.length == 2 }
                val checkedAt = obj.optLong("t", 0L)
                if (checkedAt <= 0L) continue
                result[node] = Entry(
                    country = country,
                    checkedAt = checkedAt,
                    pageOk = obj.optBoolean("page_ok", false),
                    pageBlocked = obj.optBoolean("page_blocked", false),
                    trusted = obj.optBoolean("trusted", false)
                )
            }
        } catch (_: Exception) {
        }
        return result
    }

    /** Сериализует только «свежие» записи: просроченные не нужно хранить. */
    fun serialize(entries: Map<String, Entry>, now: Long): String {
        val root = JSONObject()
        for ((node, entry) in entries) {
            // Доверенные узлы живут по TRUSTED_TTL_MS: иначе запись пропадала бы из
            // хранилища уже через TTL_MS, хотя пользователю обещали 30 дней.
            if (!isFresh(entry, now) && !isTrusted(entry, now)) continue
            val obj = JSONObject().put("t", entry.checkedAt)
            entry.country?.let { obj.put("cc", it.uppercase()) }
            if (entry.pageOk) obj.put("page_ok", true)
            if (entry.pageBlocked) obj.put("page_blocked", true)
            if (entry.trusted) obj.put("trusted", true)
            root.put(node, obj)
        }
        return root.toString()
    }

    /**
     * Записывает результат проверки узла.
     *
     * Доверие пользователя и прошлый вердикт страницы **сохраняются**: иначе обычный
     * гео-запрос молча снимал бы «✅ Gemini здесь работает» и подменял подтверждённый
     * результат страницы данными гео-базы. Явный новый вердикт страницы
     * ([pageOk] или [pageBlocked]) перекрывает противоположный старый флаг.
     *
     * Известное ограничение: гео-проба при неопределённом ответе страницы (капча, 429)
     * приходит с известной страной и `pageOk = false, pageBlocked = false` — у свежей
     * записи `checkedAt` всё же сдвигается, а вместе с ним и срок подтверждённого
     * `pageOk`. Деградацию такого узла ловят явный `BLOCKED` и фоновая перепроверка
     * страницы; полностью развязать сроки позволит отдельное поле «время проверки
     * страницы». Пустая проба без прошлой записи создаёт запись «неизвестно» на
     * [TTL_MS] — на выбор узлов она не влияет: [status] вернёт `UNKNOWN`.
     */
    fun put(
        entries: MutableMap<String, Entry>,
        node: String,
        country: String?,
        now: Long,
        pageOk: Boolean = false,
        pageBlocked: Boolean = false
    ) {
        val previous = entries[node]
        val code = country?.trim()?.uppercase()?.takeIf { it.length == 2 }
        // Прошлый вердикт страницы переносим, только пока он сам свежий: иначе старый
        // pageOk/pageBlocked жил бы вечно — checkedAt обновляется при каждой проверке.
        val previousIsFresh = isFresh(previous, now)
        // Ничего не определили (гео-запрос пропущен после BLOCKED, страница молчит),
        // а запись ещё годна: оставляем её как есть. Иначе checkedAt = now молча
        // продлевал бы и вердикт страницы, и ручное «доверие» без новой проверки.
        if (code == null && !pageOk && !pageBlocked &&
            (previousIsFresh || isTrusted(previous, now))
        ) {
            return
        }
        entries[node] = Entry(
            // Страну не затираем в null: после BLOCKED гео-запрос не выполняется,
            // и «DE» предыдущей проверки — единственное, что мы знаем об узле.
            country = code ?: previous?.country,
            checkedAt = now,
            pageOk = when {
                pageBlocked -> false
                pageOk -> true
                else -> previousIsFresh && previous?.pageOk == true
            },
            pageBlocked = when {
                pageOk -> false
                pageBlocked -> true
                else -> previousIsFresh && previous?.pageBlocked == true
            },
            trusted = isTrusted(previous, now)
        )
        trim(entries, now)
    }

    /** Пользователь нажал «✅ Gemini здесь работает»: узел больше не переключаем. */
    fun markTrusted(entries: MutableMap<String, Entry>, node: String, country: String?, now: Long) {
        val code = country?.trim()?.uppercase()?.takeIf { it.length == 2 }
        entries[node] = Entry(
            country = code,
            checkedAt = now,
            pageOk = entries[node]?.pageOk == true,
            trusted = true
        )
        trim(entries, now)
    }

    /**
     * Подписка перечитана, но список её узлов неизвестен (например, старый кэш конфига):
     * доверенные записи оставляем, обычные удаляем — проверить их актуальность нечем.
     * Когда теги нового списка есть, используется точный [retainKnownTags].
     */
    fun retainTrustedOnly(entries: MutableMap<String, Entry>, now: Long) {
        val iterator = entries.iterator()
        while (iterator.hasNext()) {
            // Важно: isTrustedFresh проверяет только возраст записи, флаг trusted — isTrusted.
            if (!isTrusted(iterator.next().value, now)) iterator.remove()
        }
    }

    /**
     * Подписка перечитана, и список её узлов известен.
     *
     * Теги стабильны (`<CODE>-<hash8>`), поэтому запись узла, который остался в подписке,
     * по-прежнему описывает тот же сервер — её сохраняем. Удаляем только просроченные
     * записи и записи исчезнувших узлов. Доверенные узлы живут свой 30-дневный срок.
     */
    fun retainKnownTags(
        entries: MutableMap<String, Entry>,
        nodeTags: Collection<String>,
        now: Long
    ) {
        val known = nodeTags.toSet()
        val iterator = entries.iterator()
        while (iterator.hasNext()) {
            val (node, entry) = iterator.next()
            if (isTrusted(entry, now)) continue
            if (node !in known || !isFresh(entry, now)) iterator.remove()
        }
    }

    fun status(entry: Entry?, now: Long): GeminiRegions.Status {
        if (entry == null) return GeminiRegions.Status.UNKNOWN
        if (entry.trusted && isTrustedFresh(entry, now)) return GeminiRegions.Status.OK
        if (!isFresh(entry, now)) return GeminiRegions.Status.UNKNOWN
        if (entry.pageBlocked) return GeminiRegions.Status.UNSUPPORTED
        if (entry.pageOk) return GeminiRegions.Status.OK
        return GeminiRegions.status(entry.country)
    }

    fun isTrusted(entry: Entry?, now: Long): Boolean =
        entry != null && entry.trusted && isTrustedFresh(entry, now)

    /**
     * Свежая ли запись. Вердикт страницы («Gemini открылся») живёт [PAGE_VERIFIED_TTL_MS],
     * обычная гео-проверка страны — [TTL_MS]: она врёт чаще и быстрее устаревает.
     */
    fun isFresh(entry: Entry?, now: Long): Boolean {
        if (entry == null || entry.checkedAt <= 0L) return false
        val ttl = if (entry.pageOk && !entry.pageBlocked) PAGE_VERIFIED_TTL_MS else TTL_MS
        return now - entry.checkedAt <= ttl
    }

    fun isTrustedFresh(entry: Entry?, now: Long): Boolean {
        if (entry == null || entry.checkedAt <= 0L) return false
        return now - entry.checkedAt <= TRUSTED_TTL_MS
    }

    /**
     * Держит размер кэша в пределах [MAX_ENTRIES].
     *
     * Вытесняется самая старая запись среди **не** доверенных: ручное «✅ Gemini здесь
     * работает» не должно пропадать из-за того, что подписка принесла много новых
     * узлов. Если доверенных записей больше лимита, вытесняем самую старую из всех.
     */
    private fun trim(entries: MutableMap<String, Entry>, now: Long) {
        while (entries.size > MAX_ENTRIES) {
            val oldest = entries.entries
                .filterNot { isTrusted(it.value, now) }
                .minByOrNull { it.value.checkedAt }
                ?: entries.entries.minByOrNull { it.value.checkedAt }
                ?: return
            entries.remove(oldest.key)
        }
    }
}
