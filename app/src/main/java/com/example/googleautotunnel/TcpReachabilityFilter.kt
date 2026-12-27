package com.example.googleautotunnel

import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicIntegerArray

/**
 * Быстрый параллельный TCP-отсев узлов подписки.
 *
 * Публичные подписки набиты серверами, которых уже нет: раньше они попадали в конфиг,
 * занимали лимит узлов и «съедали» выбор быстрых серверов. Здесь до обрезки по лимиту
 * открывается TCP-соединение с каждым узлом: недоступные отбрасываются, доступные
 * сортируются по времени рукопожатия — быстрые серверы встают выше.
 *
 * TCP-проба честная: сокет открывается напрямую ([Proxy.NO_PROXY]), мимо системного
 * прокси, а процесс приложения исключён из TUN — значит проверяется реальная
 * достижимость узла через физическую сеть устройства.
 *
 * UDP-узлы (`hysteria2://`/`hy2://`/`tuic://`) TCP-пробой не проверяются: их
 * транспорт — QUIC, и сокет-проба сказала бы о них неправду. Такие узлы проходят
 * без потерь.
 *
 * Без Android API — покрыто JVM-тестами ([TcpReachabilityFilterTest]).
 */
object TcpReachabilityFilter {

    /** Таймаут одного TCP-рукопожатия: 1.2 секунды хватает и на мобильную сеть. */
    const val DEFAULT_TIMEOUT_MS = 1_200

    /** Сколько сокетов открываем одновременно. */
    const val DEFAULT_PARALLELISM = 24

    /** Общий лимит времени на фазу отсева: сборка базы не должна зависнуть. */
    const val DEFAULT_BUDGET_MS = 8_000L

    /** Больше 400 уникальных TCP-кандидатов не проверяем: остальное — лишний трафик. */
    const val MAX_PROBE_CANDIDATES = 400

    /** Куда и каким транспортом ходит узел. [usesTcp] = false — QUIC (hy2/tuic). */
    data class Endpoint(val host: String, val port: Int, val usesTcp: Boolean)

    private val threadCounter = AtomicInteger(1)

    /**
     * Проверяет TCP-достижимость [host]:[port] и возвращает время рукопожатия в мс.
     * `-1` — узел не ответил, адрес/порт некорректны или сеть недоступна.
     */
    fun probeTcp(host: String, port: Int, timeoutMs: Int = DEFAULT_TIMEOUT_MS): Int {
        if (host.isBlank() || port !in 1..65_535) return -1
        return try {
            val startedAt = System.nanoTime()
            Socket(Proxy.NO_PROXY).use { socket ->
                socket.connect(InetSocketAddress(host, port), timeoutMs.coerceAtLeast(1))
            }
            val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000L
            elapsedMs.toInt().coerceAtLeast(1)
        } catch (_: Exception) {
            // IOException/SecurityException/невалидный хост — узел считается мёртвым.
            -1
        }
    }

    /**
     * Отсеивает недоступные TCP-узлы и сортирует остальные по задержке.
     *
     * @param probe инъектируемая проба (в тестах — без реальной сети);
     * @param budgetMs общий лимит времени: не успели — возвращаем исходный список.
     *
     * Защитный fallback: если TCP-узлы были, а живых не нашлось (временный сбой сети,
     * бюджет кончился), исходный список возвращается как есть — пустая база хуже,
     * чем база с непроверенными серверами.
     */
    fun <T> filterAndRank(
        items: List<T>,
        endpointOf: (T) -> Endpoint,
        probe: (host: String, port: Int, timeoutMs: Int) -> Int = ::probeTcp,
        timeoutMs: Int = DEFAULT_TIMEOUT_MS,
        parallelism: Int = DEFAULT_PARALLELISM,
        budgetMs: Long = DEFAULT_BUDGET_MS,
        maxCandidates: Int = MAX_PROBE_CANDIDATES
    ): List<T> {
        if (items.size <= 1) return items

        val udpItems = ArrayList<T>()
        val tcpItems = ArrayList<T>()
        for (item in items) {
            if (endpointOf(item).usesTcp) tcpItems.add(item) else udpItems.add(item)
        }
        // Только UDP-узлы: проверять нечего, порядок не меняем.
        if (tcpItems.isEmpty()) return items

        val candidates = if (maxCandidates > 0) tcpItems.take(maxCandidates) else tcpItems
        // Один и тот же host:port открывается одним сокетом: три ссылки с разными
        // путями на одном сервере не должны проверяться трижды.
        val uniqueKeys = HashMap<String, Int>()
        val hosts = ArrayList<String>(candidates.size)
        val ports = ArrayList<Int>(candidates.size)
        val itemKeys = IntArray(candidates.size)
        for ((index, item) in candidates.withIndex()) {
            val endpoint = endpointOf(item)
            val key = "${endpoint.host}:${endpoint.port}"
            val existing = uniqueKeys[key]
            if (existing != null) {
                itemKeys[index] = existing
            } else {
                val slot = hosts.size
                uniqueKeys[key] = slot
                itemKeys[index] = slot
                hosts.add(endpoint.host)
                ports.add(endpoint.port)
            }
        }

        val latencies = probeAll(hosts, ports, probe, timeoutMs, parallelism, budgetMs)
        val reachable = ArrayList<Int>(candidates.size)
        for (index in candidates.indices) {
            if (latencies.get(itemKeys[index]) > 0) reachable.add(index)
        }
        // Ни один TCP-узел не ответил — не выбрасываем базу целиком.
        if (reachable.isEmpty()) return items

        // Быстрые первыми; при равной задержке — исходный порядок подписки.
        reachable.sortWith(compareBy({ latencies.get(itemKeys[it]) }, { it }))
        val result = ArrayList<T>(reachable.size + udpItems.size)
        for (index in reachable) result.add(candidates[index])
        result.addAll(udpItems)
        return result
    }

    /**
     * Параллельные пробы фиксированным пулом: общий [budgetMs] соблюдается по
     * дедлайну, после которого пул останавливается ([Executors.shutdownNow]).
     * Не проверенные кандидаты остаются с `-1`.
     */
    private fun probeAll(
        hosts: List<String>,
        ports: List<Int>,
        probe: (host: String, port: Int, timeoutMs: Int) -> Int,
        timeoutMs: Int,
        parallelism: Int,
        budgetMs: Long
    ): AtomicIntegerArray {
        val total = hosts.size
        val results = AtomicIntegerArray(total)
        for (index in 0 until total) results.set(index, -1)
        if (total == 0) return results

        val workers = parallelism.coerceAtLeast(1).coerceAtMost(total)
        val next = AtomicInteger(0)
        val stopped = AtomicBoolean(false)
        val pool = Executors.newFixedThreadPool(workers) { runnable ->
            Thread(runnable, "tcp-probe-${threadCounter.getAndIncrement()}").apply {
                isDaemon = true
            }
        }
        try {
            repeat(workers) {
                pool.execute {
                    while (!stopped.get() && !Thread.currentThread().isInterrupted) {
                        val index = next.getAndIncrement()
                        if (index >= total) return@execute
                        val latency = try {
                            probe(hosts[index], ports[index], timeoutMs)
                        } catch (_: Exception) {
                            -1
                        }
                        results.set(index, latency)
                    }
                }
            }
            pool.shutdown()
            val deadline = System.currentTimeMillis() + budgetMs.coerceAtLeast(1L)
            while (!pool.awaitTermination(50L, TimeUnit.MILLISECONDS)) {
                if (System.currentTimeMillis() >= deadline) {
                    stopped.set(true)
                    pool.shutdownNow()
                    break
                }
            }
        } catch (_: InterruptedException) {
            stopped.set(true)
            pool.shutdownNow()
            Thread.currentThread().interrupt()
        } finally {
            if (!pool.isTerminated) pool.shutdownNow()
        }
        return results
    }
}
