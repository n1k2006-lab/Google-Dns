package com.example.googleautotunnel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

/**
 * Быстрый TCP-отсев подписок.
 *
 * Проба инъектируется лямбдой, поэтому тесты не открывают реальных сокетов:
 * проверяются отбрасывание мёртвых узлов, сортировка по задержке, дедупликация
 * проб по `host:port`, нетронутые UDP-узлы, защитный fallback и бюджет времени.
 */
class TcpReachabilityFilterTest {

    private data class Node(
        val name: String,
        val host: String,
        val port: Int,
        val usesTcp: Boolean = true
    )

    private fun endpoint(node: Node) =
        TcpReachabilityFilter.Endpoint(node.host, node.port, node.usesTcp)

    @Test
    fun dropsUnreachableAndSortsByTcpLatency() {
        val nodes = listOf(
            Node("slow", "slow.example", 443),
            Node("dead", "dead.example", 443),
            Node("fast", "fast.example", 443)
        )
        val latencies = mapOf("slow.example" to 300, "dead.example" to -1, "fast.example" to 40)

        val ranked = TcpReachabilityFilter.filterAndRank(
            items = nodes,
            endpointOf = ::endpoint,
            probe = { host, _, _ -> latencies[host] ?: -1 }
        )

        assertEquals(listOf("fast", "slow"), ranked.map { it.name })
    }

    @Test
    fun udpNodesAreNotProbedAndNotDropped() {
        val nodes = listOf(
            Node("alive", "alive.example", 443),
            Node("dead-vless", "dead.example", 443),
            Node("hy2", "hy2.example", 8443, usesTcp = false),
            Node("tuic", "tuic.example", 9443, usesTcp = false)
        )
        val probedHosts = Collections.synchronizedList(ArrayList<String>())

        val ranked = TcpReachabilityFilter.filterAndRank(
            items = nodes,
            endpointOf = ::endpoint,
            probe = { host, _, _ ->
                probedHosts.add(host)
                if (host == "alive.example") 25 else -1
            }
        )

        // Мёртвый TCP-узел отброшен, QUIC-узлы остались без проверки.
        assertEquals(listOf("alive", "hy2", "tuic"), ranked.map { it.name })
        assertTrue(
            "hy2/tuic нельзя пробовать TCP-сокетом: $probedHosts",
            probedHosts.none { it == "hy2.example" || it == "tuic.example" }
        )
    }

    @Test
    fun probesSharedHostPortOnlyOnce() {
        val nodes = listOf(
            Node("a", "same.example", 443),
            Node("b", "same.example", 443),
            Node("c", "other.example", 443)
        )
        val calls = AtomicInteger(0)

        val ranked = TcpReachabilityFilter.filterAndRank(
            items = nodes,
            endpointOf = ::endpoint,
            probe = { _, _, _ ->
                calls.incrementAndGet()
                10
            }
        )

        assertEquals("три пути на одном сервере — одна проба", 2, calls.get())
        // Одинаковая задержка — исходный порядок подписки сохраняется.
        assertEquals(listOf("a", "b", "c"), ranked.map { it.name })
    }

    @Test
    fun keepsOriginalListWhenEveryProbeFails() {
        val nodes = (1..5).map { Node("n$it", "host$it.example", 443) }

        val ranked = TcpReachabilityFilter.filterAndRank(
            items = nodes,
            endpointOf = ::endpoint,
            probe = { _, _, _ -> -1 }
        )

        assertEquals("пустая база хуже, чем база с непроверенными узлами", nodes, ranked)
    }

    @Test
    fun respectsMaxProbeCandidates() {
        val nodes = (1..10).map { Node("n$it", "host$it.example", 443) }
        val calls = AtomicInteger(0)

        val ranked = TcpReachabilityFilter.filterAndRank(
            items = nodes,
            endpointOf = ::endpoint,
            probe = { _, _, _ ->
                calls.incrementAndGet()
                5
            },
            maxCandidates = 3
        )

        assertEquals("лишние кандидаты не пробуются", 3, calls.get())
        assertEquals(listOf("n1", "n2", "n3"), ranked.map { it.name })
    }

    @Test
    fun slowProbesDoNotHangTheBuildBudget() {
        val nodes = (1..20).map { Node("n$it", "host$it.example", 443) }
        val startedAt = System.currentTimeMillis()

        val ranked = TcpReachabilityFilter.filterAndRank(
            items = nodes,
            endpointOf = ::endpoint,
            probe = { _, _, _ ->
                Thread.sleep(3_000)
                10
            },
            parallelism = 2,
            budgetMs = 200L
        )

        val elapsed = System.currentTimeMillis() - startedAt
        assertTrue("фаза отсева не должна висеть: $elapsed мс", elapsed < 2_500)
        assertEquals("не успели — база остаётся исходной", nodes, ranked)
    }

    @Test
    fun realProbeRejectsInvalidEndpoints() {
        // Без сети: некорректный порт и пустой хост отсекаются до открытия сокета.
        assertEquals(-1, TcpReachabilityFilter.probeTcp("", 443))
        assertEquals(-1, TcpReachabilityFilter.probeTcp("example.com", 0))
        assertEquals(-1, TcpReachabilityFilter.probeTcp("example.com", 70_000))
    }
}
