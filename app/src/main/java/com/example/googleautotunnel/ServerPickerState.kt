package com.example.googleautotunnel

/**
 * Данные открытого списка серверов, доступные из нескольких потоков.
 *
 * Список заполняет фоновый поток (Clash API), задержки приходят из пула пингов, кэш
 * стран перечитывает Handler раз в 2 секунды, а читает всё это UI-поток. Раньше поля
 * были локальными `var` в `showServerPickerDialog()` без синхронизации: снимок кэша
 * читался из чужого потока без happens-before, а `servers`/`deadNodes` могли попасть
 * в перерисовку в промежуточном состоянии (список без пингов, метки «⛔» без узлов).
 *
 * Теперь все поля под одной блокировкой, наружу отдаются только неизменяемые снимки,
 * а «висит ли пинг» проверяется атомарно ([tryBeginPing]) — двойное нажатие «Пинги»
 * больше не запускает два пула потоков.
 *
 * Без Android API — покрыто JVM-тестами ([ServerPickerStateTest]).
 */
class ServerPickerState {

    private val lock = Any()

    private var servers: List<ServerPickerModel.Server> = emptyList()
    private var dead: Set<String> = emptySet()
    private var cache: Map<String, NodeCountryCache.Entry> = emptyMap()
    private var current: String = ""
    private var favorites: Set<String> = emptySet()
    private var blacklisted: Set<String> = emptySet()
    private var loaded: Boolean = false
    private var pinging: Boolean = false

    fun setServers(value: List<ServerPickerModel.Server>) {
        synchronized(lock) { servers = value.toList() }
    }

    fun setCurrent(name: String) {
        synchronized(lock) { current = name }
    }

    /** Избранные узлы: набор, а не один узел — звёздочек может быть сколько угодно. */
    fun setFavorites(names: Set<String>) {
        synchronized(lock) { favorites = LinkedHashSet(names) }
    }

    fun favorites(): Set<String> = synchronized(lock) { LinkedHashSet(favorites) }

    /** Постоянный чёрный список: такие узлы уходят в низ списка и не выбираются сами. */
    fun setBlacklisted(names: Set<String>) {
        synchronized(lock) { blacklisted = LinkedHashSet(names) }
    }

    fun blacklisted(): Set<String> = synchronized(lock) { LinkedHashSet(blacklisted) }

    fun setCache(entries: Map<String, NodeCountryCache.Entry>) {
        synchronized(lock) { cache = entries.toMap() }
    }

    fun markLoaded() {
        synchronized(lock) { loaded = true }
    }

    fun isLoaded(): Boolean = synchronized(lock) { loaded }

    /**
     * Сбрасывает список после «Обновить базу»: узлы перезагрузятся, когда туннель
     * поднимется заново. Избранное, чёрный список и кэш стран не трогаем.
     */
    fun clear() {
        synchronized(lock) {
            servers = emptyList()
            dead = emptySet()
            current = ""
            loaded = false
        }
    }

    fun isEmpty(): Boolean = synchronized(lock) { servers.isEmpty() }

    fun size(): Int = synchronized(lock) { servers.size }

    /** Имена узлов для пингов: снимок, чтобы фоновый поток не держал блокировку. */
    fun names(): List<String> = synchronized(lock) { servers.map { it.name } }

    /**
     * Занять «пингующий» слот. false — пинги уже идут или список пуст.
     * Проверка и захват — одна атомарная операция.
     */
    fun tryBeginPing(): Boolean {
        synchronized(lock) {
            if (pinging || servers.isEmpty()) return false
            pinging = true
        }
        return true
    }

    fun endPing() {
        synchronized(lock) { pinging = false }
    }

    /**
     * Результаты пингов: обновляем задержки и метки «узел не отвечает» одним куском,
     * иначе UI успевал перерисовать половину обновления.
     */
    fun applyDelays(delays: Map<String, Int>) {
        synchronized(lock) {
            if (delays.isEmpty()) return
            servers = servers.map { server ->
                val measured = delays[server.name] ?: -1
                if (measured > 0) server.copy(delayMs = measured) else server
            }
            val updated = dead.toMutableSet()
            for ((name, delay) in delays) {
                if (delay > 0) updated.remove(name) else updated.add(name)
            }
            dead = updated.toSet()
        }
    }

    /**
     * Узлы, которые не ответили на пинг и ещё не скрыты чёрным списком.
     * Именно их прячет кнопка «Скрыть мёртвые»: уже скрытые повторно не трогаем.
     */
    fun deadNotBlacklisted(): Set<String> = synchronized(lock) {
        val result = LinkedHashSet<String>(dead)
        result.removeAll(blacklisted)
        result
    }

    /**
     * Строки для отрисовки: снимок под блокировкой, отрисовка — уже снаружи.
     *
     * [sortMode] стоит перед [badge], чтобы вызов с лямбдой в хвосте
     * (`state.rows(query, now) { ... }`) продолжал работать без изменений.
     */
    fun rows(
        query: String,
        now: Long,
        sortMode: ServerPickerModel.SortMode = ServerPickerModel.SortMode.SMART,
        badge: (NodeStatusView.State, Boolean) -> String = { state, _ ->
            NodeStatusView.badge(state)
        }
    ): List<ServerPickerModel.Row> = synchronized(lock) {
        ServerPickerModel.rows(
            servers = servers,
            current = current,
            favorites = favorites,
            blacklisted = blacklisted,
            dead = dead,
            cache = cache,
            query = query,
            now = now,
            sortMode = sortMode,
            badge = badge
        )
    }

    fun summary(now: Long): ServerPickerModel.Summary = synchronized(lock) {
        ServerPickerModel.summary(servers, dead, cache, now)
    }
}
