package com.example.googleautotunnel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Приоритет физических сетей для `updateDefaultInterface` в libbox.
 *
 * Сам [LibboxPlatformAdapter] поднимает TUN и говорит с libbox, поэтому на JVM
 * проверяется только чистая функция выбора сети: при одновременном Wi-Fi и 4G
 * sing-box должен получить проверенный и проводной интерфейс, а не мобильный.
 */
class LibboxPlatformAdapterTest {

    @Test
    fun networkPriority_prefersValidatedOverUnvalidated() {
        val validatedCellular = LibboxPlatformAdapter.networkPriority(
            validated = true,
            ethernet = false,
            wifi = false
        )
        val unvalidatedWifi = LibboxPlatformAdapter.networkPriority(
            validated = false,
            ethernet = false,
            wifi = true
        )

        assertTrue(
            "проверенная мобильная сеть важнее непроверенного Wi-Fi",
            validatedCellular > unvalidatedWifi
        )
    }

    @Test
    fun networkPriority_prefersEthernetThenWifiThenCellular() {
        val ethernet = LibboxPlatformAdapter.networkPriority(
            validated = true,
            ethernet = true,
            wifi = false
        )
        val wifi = LibboxPlatformAdapter.networkPriority(
            validated = true,
            ethernet = false,
            wifi = true
        )
        val cellular = LibboxPlatformAdapter.networkPriority(
            validated = true,
            ethernet = false,
            wifi = false
        )

        assertTrue("Ethernet важнее Wi-Fi", ethernet > wifi)
        assertTrue("Wi-Fi важнее мобильной сети", wifi > cellular)
    }

    /**
     * v1.11 добавил в `updateDefaultInterface` флаги `isExpensive`/`isConstrained`,
     * а в v1.10 их не было. Хелпер обязан собрать аргументы под реальную сигнатуру
     * сборки libbox: 4-аргументная форма в приоритете, 2-аргументная — фолбэк.
     */
    @Test
    fun defaultInterfaceArguments_supportsBothLibrarySignatures() {
        val v111 = LibboxPlatformAdapter.defaultInterfaceArguments(
            parameterCount = 4,
            interfaceName = "wlan0",
            interfaceIndex = 7,
            metered = true
        )
        // isExpensive = сеть лимитная, isConstrained нам неизвестен → false.
        assertEquals(listOf<Any>("wlan0", 7, true, false), v111)

        val v110 = LibboxPlatformAdapter.defaultInterfaceArguments(
            parameterCount = 2,
            interfaceName = "wlan0",
            interfaceIndex = 7,
            metered = true
        )
        assertEquals(listOf<Any>("wlan0", 7), v110)

        // Неизвестное число параметров — вызов не делаем вовсе (null).
        assertNull(
            LibboxPlatformAdapter.defaultInterfaceArguments(
                parameterCount = 3,
                interfaceName = "wlan0",
                interfaceIndex = 7,
                metered = false
            )
        )
    }

    /** Неизвестная лимитность сети не должна помечать её лимитной. */
    @Test
    fun defaultInterfaceArguments_treatsUnknownMeteredAsNotExpensive() {
        val unknown = LibboxPlatformAdapter.defaultInterfaceArguments(
            parameterCount = 4,
            interfaceName = "rmnet0",
            interfaceIndex = 3,
            metered = null
        )
        assertEquals(listOf<Any>("rmnet0", 3, false, false), unknown)

        val unmetered = LibboxPlatformAdapter.defaultInterfaceArguments(
            parameterCount = 4,
            interfaceName = "eth0",
            interfaceIndex = 2,
            metered = false
        )
        assertEquals(listOf<Any>("eth0", 2, false, false), unmetered)
    }
}
