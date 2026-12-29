package com.example.googleautotunnel

/**
 * Чистая модель вкладки «Радар соединений»: строки списка, категории, фильтры и
 * форматирование подписей.
 *
 * Никаких Android API: всё считается из снимка Clash API ([ClashApiClient.ConnectionsSnapshot]),
 * поэтому логика покрыта JVM-тестами ([ConnectionRadarModelTest]) — фильтры и скорости
 * не приходится проверять вручную на устройстве.
 *
 * Фейковых данных здесь нет: RTT не выдумывается, reject-строки не рисуются — радар
 * показывает ровно то, что вернул локальный Clash API.
 */
object ConnectionRadarModel {

    /** Категория потока: через прокси, напрямую или заблокирован правилом. */
    enum class Category { PROXY, DIRECT, REJECT }

    /** Быстрый фильтр списка: он же чипы над списком. */
    enum class Filter { ALL, PROXY, DIRECT, REJECT }

    /** Готовая строка списка: всё уже посчитано, адаптер только рисует. */
    data class ConnectionRow(
        val id: String,
        val endpoint: String,
        val networkLabel: String,
        val countryCode: String?,
        val inboundType: String,
        val chains: List<String>,
        val rule: String,
        val rulePayload: String,
        val uploadBytes: Long,
        val downloadBytes: Long,
        val totalBytes: Long,
        val rxBytesPerSec: Long,
        val txBytesPerSec: Long,
        val category: Category,
        val start: String,
        val rawHost: String,
        val destinationIp: String,
        val destinationPort: Int
    )

    /** Счётчики для подписей чипов: «Все · 12», «proxy · 8». */
    data class FilterCounts(
        val all: Int,
        val proxy: Int,
        val direct: Int,
        val reject: Int
    )

    /**
     * Категория потока по цепочке outbound'ов и правилу маршрута.
     *
     * Порядок элементов `chains` не важен: sing-box может вернуть `[auto, DE-…, proxy]`
     * или `[DE-…, direct]`. Явный `reject`/`block` (в цепочке или в самом правиле)
     * важнее всего; `direct` без прокси-звеньев (`proxy`, `auto`, `probe`, `probe-*`) —
     * прямое соединение; всё остальное идёт через прокси.
     */
    fun classifyCategory(chains: List<String>, rule: String = ""): Category {
        val normalized = chains.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        val ruleName = rule.trim().lowercase()
        if (normalized.any { it == "reject" || it == "block" } ||
            ruleName == "reject" || ruleName == "block"
        ) {
            return Category.REJECT
        }
        val hasDirect = normalized.contains("direct")
        val hasProxyLink = normalized.any {
            it == "proxy" || it == "auto" || it == "probe" || it.startsWith("probe-")
        }
        return if (hasDirect && !hasProxyLink) Category.DIRECT else Category.PROXY
    }

    /**
     * ISO-код страны из любого звена цепочки (`DE-a1b2c3d4` → `DE`).
     *
     * Обобщённый тег `EU-…` пропускается: он не называет страну выхода.
     */
    fun extractCountryCode(chains: List<String>): String? {
        for (tag in chains) {
            val code = GeminiRegions.codeOfTag(tag)
            if (code.isNotEmpty() && code != "EU") return code
        }
        return null
    }

    /**
     * Подпись адреса: домен, иначе IP (IPv6 — в квадратных скобках), плюс порт.
     * Пустыми оказались и хост, и IP — «—».
     */
    fun formatEndpoint(host: String, destinationIp: String, destinationPort: Int): String {
        val cleanHost = host.trim()
        val cleanIp = destinationIp.trim()
        val base = when {
            cleanHost.isNotEmpty() -> cleanHost
            cleanIp.isNotEmpty() ->
                if (cleanIp.contains(':') && !cleanIp.startsWith("[")) "[$cleanIp]" else cleanIp
            else -> return "—"
        }
        return if (destinationPort > 0) "$base:$destinationPort" else base
    }

    /**
     * Компактный размер на русском: «0 Б», «512 Б», «1.4 КБ», «18.2 МБ», «1.1 ГБ».
     *
     * Без `String.format`: в русской локали десятичный разделитель — запятая, а подписи
     * радара должны выглядеть одинаково на любом устройстве (как в [TunnelState.formatSpeed]).
     */
    fun formatBytes(bytes: Long): String {
        val value = if (bytes < 0L) 0L else bytes
        if (value < 1024L) return "$value Б"
        val kb = value / 1024.0
        if (kb < 1024.0) return "${oneDecimal(kb)} КБ"
        val mb = kb / 1024.0
        if (mb < 1024.0) return "${oneDecimal(mb)} МБ"
        return "${oneDecimal(mb / 1024.0)} ГБ"
    }

    /** Один знак после точки без зависимости от локали. */
    private fun oneDecimal(value: Double): String {
        val tenths = Math.round(value * 10.0)
        return "${tenths / 10}.${tenths % 10}"
    }

    /**
     * Строки списка со скоростями по дельте счётчиков.
     *
     * [previousById] — счётчики прошлого тика (`id → (upload, download)`),
     * [elapsedMs] — сколько прошло между снимками. Новое соединение или убывшая
     * дельта (sing-box перезапустился) даёт нулевую скорость, а не фейковый всплеск.
     *
     * Порядок детерминированный: сначала самые быстрые, затем объём, адрес и id —
     * без последнего пункта строки с одинаковой скоростью «прыгали» бы между тиками.
     */
    fun buildRows(
        current: ClashApiClient.ConnectionsSnapshot,
        previousById: Map<String, Pair<Long, Long>>,
        elapsedMs: Long
    ): List<ConnectionRow> {
        val rows = current.connections.map { connection ->
            val previous = previousById[connection.id]
            val rxBytesPerSec: Long
            val txBytesPerSec: Long
            if (previous != null && elapsedMs > 0L) {
                val downloadDelta = connection.downloadBytes - previous.second
                val uploadDelta = connection.uploadBytes - previous.first
                rxBytesPerSec = if (downloadDelta >= 0L) downloadDelta * 1000L / elapsedMs else 0L
                txBytesPerSec = if (uploadDelta >= 0L) uploadDelta * 1000L / elapsedMs else 0L
            } else {
                rxBytesPerSec = 0L
                txBytesPerSec = 0L
            }
            ConnectionRow(
                id = connection.id,
                endpoint = formatEndpoint(
                    connection.host,
                    connection.destinationIp,
                    connection.destinationPort
                ),
                networkLabel = connection.network.trim().uppercase().ifEmpty { "—" },
                countryCode = extractCountryCode(connection.chains),
                inboundType = connection.inboundType,
                chains = connection.chains,
                rule = connection.rule,
                rulePayload = connection.rulePayload,
                uploadBytes = connection.uploadBytes,
                downloadBytes = connection.downloadBytes,
                totalBytes = connection.uploadBytes + connection.downloadBytes,
                rxBytesPerSec = rxBytesPerSec,
                txBytesPerSec = txBytesPerSec,
                category = classifyCategory(connection.chains, connection.rule),
                start = connection.start,
                rawHost = connection.host,
                destinationIp = connection.destinationIp,
                destinationPort = connection.destinationPort
            )
        }
        return rows.sortedWith(
            compareByDescending<ConnectionRow> { it.rxBytesPerSec + it.txBytesPerSec }
                .thenByDescending { it.totalBytes }
                .thenBy { it.endpoint.lowercase() }
                .thenBy { it.id }
        )
    }

    /** Счётчики категорий по полному списку (чипы показывают их все сразу). */
    fun filterCounts(rows: List<ConnectionRow>): FilterCounts = FilterCounts(
        all = rows.size,
        proxy = rows.count { it.category == Category.PROXY },
        direct = rows.count { it.category == Category.DIRECT },
        reject = rows.count { it.category == Category.REJECT }
    )

    /** Фильтр чипа + поиск по адресу, IP, правилу и цепочке (без учёта регистра). */
    fun filterRows(
        rows: List<ConnectionRow>,
        filter: Filter,
        query: String
    ): List<ConnectionRow> {
        val needle = query.trim().lowercase()
        return rows.filter { row ->
            val categoryMatches = when (filter) {
                Filter.ALL -> true
                Filter.PROXY -> row.category == Category.PROXY
                Filter.DIRECT -> row.category == Category.DIRECT
                Filter.REJECT -> row.category == Category.REJECT
            }
            if (!categoryMatches) return@filter false
            if (needle.isEmpty()) return@filter true
            matchesQuery(row, needle)
        }
    }

    private fun matchesQuery(row: ConnectionRow, needle: String): Boolean =
        row.endpoint.lowercase().contains(needle) ||
            row.destinationIp.lowercase().contains(needle) ||
            row.rule.lowercase().contains(needle) ||
            row.rulePayload.lowercase().contains(needle) ||
            row.networkLabel.lowercase().contains(needle) ||
            row.chains.any { it.lowercase().contains(needle) }
}
