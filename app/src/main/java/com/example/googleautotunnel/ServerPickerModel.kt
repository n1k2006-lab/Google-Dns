package com.example.googleautotunnel

/**
 * Список серверов в диалоге: порядок строк, фильтр поиска и сводка.
 *
 * Раньше это жило прямо в `MainActivity.showServerPickerDialog()`: `servers`,
 * `deadNodes` и `cacheSnapshot` были локальными `var` без синхронизации, а список
 * перерисовывался целиком каждые 2 секунды (`removeAllViews` + новые View).
 * Здесь только чистая логика: её видно в тестах, а UI занимается отрисовкой готовых строк.
 *
 * Без Android API — покрыто JVM-тестами ([ServerPickerModelTest]).
 */
object ServerPickerModel {

    /** Сервер из Clash API: тег-имя, подпись для человека и пинг из истории urltest. */
    data class Server(val name: String, val label: String, val delayMs: Int)

    /**
     * Готовая строка списка. [badge] считается один раз, чтобы UI не пересчитывал
     * статус заново, а сравнение «данные не изменились» работало по факту.
     */
    data class Row(
        val name: String,
        val label: String,
        val delayMs: Int,
        val badge: String,
        val dead: Boolean,
        val isCurrent: Boolean,
        val isFavorite: Boolean
    )

    /** Сводка по всем серверам (не по строкам, отфильтрованным поиском). */
    data class Summary(
        val ok: Int,
        val blocked: Int,
        val unknown: Int,
        val dead: Int,
        val total: Int,
        val averageDelayMs: Int
    )

    /**
     * Порядок строк: активный узел, избранный, затем по метке статуса и пингу.
     * На этом держится подпись «▶ / ⭐» в начале строки.
     */
    fun order(
        servers: List<Server>,
        current: String,
        favorite: String,
        cache: Map<String, NodeCountryCache.Entry>,
        now: Long
    ): List<Server> = servers.sortedWith(
        compareBy(
            { it.name != current },
            { it.name != favorite },
            { NodeStatusView.rank(stateOf(it.name, cache, now)) },
            { it.delayMs <= 0 },
            { it.delayMs.coerceAtLeast(0) }
        )
    )

    /**
     * Строки для отрисовки: порядок плюс фильтр поиска.
     *
     * @param badge подпись статуса. Текст («⛔ не отвечает» для мёртвого узла или
     *   [NodeStatusView.badge]) задаёт Activity: строки интерфейса не должны
     *   расползаться по моделям.
     */
    fun rows(
        servers: List<Server>,
        current: String,
        favorite: String,
        dead: Set<String>,
        cache: Map<String, NodeCountryCache.Entry>,
        query: String,
        now: Long,
        badge: (NodeStatusView.State, Boolean) -> String = { state, _ ->
            NodeStatusView.badge(state)
        }
    ): List<Row> {
        val q = query.trim().lowercase()
        val result = ArrayList<Row>(servers.size)
        for (server in order(servers, current, favorite, cache, now)) {
            val isDead = server.name in dead
            val row = Row(
                name = server.name,
                label = server.label,
                delayMs = server.delayMs,
                badge = badge(stateOf(server.name, cache, now), isDead),
                dead = isDead,
                isCurrent = server.name == current,
                isFavorite = server.name == favorite
            )
            if (q.isNotEmpty() && !matches(row, q)) continue
            result.add(row)
        }
        return result
    }

    /** Сводка для подписи под списком: ✅/🚫/❔, мёртвые узлы и средний пинг. */
    fun summary(
        servers: List<Server>,
        dead: Set<String>,
        cache: Map<String, NodeCountryCache.Entry>,
        now: Long
    ): Summary {
        var ok = 0
        var blocked = 0
        var unknown = 0
        var delaySum = 0
        var delayCount = 0
        for (server in servers) {
            when (stateOf(server.name, cache, now).status) {
                GeminiRegions.Status.OK -> ok++
                GeminiRegions.Status.UNSUPPORTED -> blocked++
                GeminiRegions.Status.UNKNOWN -> unknown++
            }
            if (server.delayMs > 0) {
                delaySum += server.delayMs
                delayCount++
            }
        }
        return Summary(
            ok = ok,
            blocked = blocked,
            unknown = unknown,
            dead = dead.size,
            total = servers.size,
            averageDelayMs = if (delayCount > 0) delaySum / delayCount else 0
        )
    }

    /** Поиск по подписи, тегу и метке статуса — как в списке было раньше. */
    private fun matches(row: Row, query: String): Boolean {
        if (row.label.lowercase().contains(query)) return true
        if (row.name.lowercase().contains(query)) return true
        return row.badge.lowercase().contains(query)
    }

    private fun stateOf(
        name: String,
        cache: Map<String, NodeCountryCache.Entry>,
        now: Long
    ): NodeStatusView.State = NodeStatusView.of(name, cache[name], now)
}
