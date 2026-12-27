package com.example.googleautotunnel

/**
 * Мягкие квоты по странам при отборе узлов из подписок.
 *
 * Публичная подписка часто начинается с десятков серверов одной страны: жёсткий
 * лимит «взяли первые N» вытеснял все остальные регионы, и микс стран исчезал.
 * Здесь отбор идёт в два этапа:
 *  1. равномерно по странам — не больше [PER_COUNTRY_QUOTA] узлов на ISO-код
 *     (порядок появления в подписке сохраняется);
 *  2. всё сверх квоты складывается в `overflow` по странам и добирается по кругу
 *     (round-robin: по одному узлу с каждой страны по очереди), пока не достигнут
 *     [maxNodes] или не кончится `overflow`.
 *
 * Поэтому подписка из 15 серверов одной страны не обрезается зря до [PER_COUNTRY_QUOTA],
 * а большая публичная подписка даёт ровный микс стран (DE, NL, FI, PL, US, GB, …).
 *
 * Прямые ключи пользователя (`vless://` и т.п.) в квоту не входят: парсер отдаёт
 * их первыми, а [directCount] лишь уменьшает оставшуюся ёмкость.
 *
 * [interleaveByCountry] нужен ещё до отбора: TCP-отсев проверяет ограниченное число
 * кандидатов, и чередование стран гарантирует, что в пробы попадут все регионы
 * из 3–10 ссылок, а не только первые строки одной «толстой» страны.
 *
 * Без Android API — покрыто JVM-тестами ([NodeQuotaSelectorTest]).
 */
object NodeQuotaSelector {

    /** Максимум узлов одной страны на первом проходе. */
    const val PER_COUNTRY_QUOTA = 12

    /** Максимум узлов в собранном конфиге (совпадает с лимитом парсера). */
    const val DEFAULT_MAX_NODES = 120

    /**
     * Равномерно чередует элементы по стране: DE,DE,DE,NL,NL,US → DE,NL,US,DE,NL,DE.
     *
     * Порядок первых вхождений стран сохраняется (DE, NL, US), внутри страны — порядок
     * исходного списка. Если страна одна, список возвращается как есть.
     */
    fun <T> interleaveByCountry(items: List<T>, codeOf: (T) -> String): List<T> {
        if (items.size <= 1) return items
        val queues = LinkedHashMap<String, ArrayDeque<T>>()
        for (item in items) {
            queues.getOrPut(codeOf(item)) { ArrayDeque() }.addLast(item)
        }
        if (queues.size <= 1) return items
        val interleaved = ArrayList<T>(items.size)
        while (queues.values.any { it.isNotEmpty() }) {
            for (queue in queues.values) {
                val next = queue.removeFirstOrNull() ?: continue
                interleaved.add(next)
            }
        }
        return interleaved
    }

    /**
     * Возвращает индексы [regionalCodes] в порядке отбора.
     *
     * @param directCount сколько мест уже занято прямыми ключами пользователя —
     *   они приоритетны и квотой не режутся
     * @param regionalCodes ISO-код страны каждого узла из HTTP(S)-подписок
     * @param maxNodes общий лимит узлов конфига
     * @param perCountryQuota мягкая квота на страну на первом проходе
     */
    fun select(
        directCount: Int,
        regionalCodes: List<String>,
        maxNodes: Int = DEFAULT_MAX_NODES,
        perCountryQuota: Int = PER_COUNTRY_QUOTA
    ): List<Int> {
        if (maxNodes <= 0 || perCountryQuota <= 0 || regionalCodes.isEmpty()) return emptyList()
        val capacity = (maxNodes - directCount.coerceAtLeast(0)).coerceAtLeast(0)
        if (capacity == 0) return emptyList()

        val takenPerCountry = HashMap<String, Int>()
        val firstPass = ArrayList<Int>(minOf(regionalCodes.size, capacity))
        // Ссылки на очереди стран в порядке первого появления: добор идёт по кругу.
        val overflow = LinkedHashMap<String, ArrayDeque<Int>>()

        for ((index, code) in regionalCodes.withIndex()) {
            val taken = takenPerCountry[code] ?: 0
            if (taken < perCountryQuota) {
                takenPerCountry[code] = taken + 1
                if (firstPass.size < capacity) firstPass.add(index)
                // Узлы сверх ёмкости тоже попадают в overflow: если первый проход
                // упёрся в лимит, добор распределит их по кругу.
                else overflow.getOrPut(code) { ArrayDeque() }.addLast(index)
            } else {
                overflow.getOrPut(code) { ArrayDeque() }.addLast(index)
            }
        }

        val result = ArrayList<Int>(minOf(capacity, regionalCodes.size))
        result.addAll(firstPass)
        if (result.size >= capacity || overflow.isEmpty()) return result

        val queues = overflow.values.filter { it.isNotEmpty() }
        while (result.size < capacity && queues.any { it.isNotEmpty() }) {
            for (queue in queues) {
                if (result.size >= capacity) break
                val next = queue.removeFirstOrNull() ?: continue
                result.add(next)
            }
        }
        return result
    }
}
