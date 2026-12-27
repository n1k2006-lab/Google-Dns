package com.example.googleautotunnel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM-тесты оффлайн-списка серверов из кэша конфига sing-box.
 *
 * Экран серверов читает кэш при выключенном VPN: список должен собираться из
 * селектора `proxy` без служебной группы `auto`, а битый файл — не ронять экран.
 */
class CachedServerListTest {

    private val label: (String) -> String = { node -> "🌍 $node" }

    private fun selector(nodes: List<String>): String {
        val list = nodes.joinToString(",") { "\"$it\"" }
        return """
            {
              "outbounds": [
                {"type": "selector", "tag": "proxy", "outbounds": [$list], "default": "auto"},
                {"type": "urltest", "tag": "auto", "outbounds": [$list]},
                {"type": "direct", "tag": "direct"}
              ]
            }
        """.trimIndent()
    }

    @Test
    fun parsesSelectorNodesWithoutAutoAndDelay() {
        val servers = CachedServerList.parse(
            selector(listOf("auto", "DE-a1b2c3d4", "NL-0f3c9d21")),
            label
        )

        assertEquals(listOf("DE-a1b2c3d4", "NL-0f3c9d21"), servers.map { it.name })
        assertEquals("🌍 DE-a1b2c3d4", servers.first().label)
        // Задержек в конфиге нет: -1 = «ещё не измеряли».
        assertTrue(servers.all { it.delayMs == -1 })
    }

    @Test
    fun keepsOrderAndDropsBlankEntries() {
        val servers = CachedServerList.parse(
            selector(listOf("US-1", "", "  ", "auto", "JP-2")),
            label
        )

        assertEquals(listOf("US-1", "JP-2"), servers.map { it.name })
    }

    @Test
    fun brokenOrEmptyJsonGivesEmptyList() {
        assertEquals(emptyList<ServerPickerModel.Server>(), CachedServerList.parse(null, label))
        assertEquals(emptyList<ServerPickerModel.Server>(), CachedServerList.parse("", label))
        assertEquals(
            emptyList<ServerPickerModel.Server>(),
            CachedServerList.parse("{ not a json", label)
        )
        assertEquals(
            emptyList<ServerPickerModel.Server>(),
            CachedServerList.parse("""{"outbounds": [{"tag": "direct"}]}""", label)
        )
    }

    @Test
    fun selectorWithoutNodesGivesEmptyList() {
        val config = """{"outbounds": [{"type": "selector", "tag": "proxy"}]}"""

        assertEquals(emptyList<ServerPickerModel.Server>(), CachedServerList.parse(config, label))
    }
}
