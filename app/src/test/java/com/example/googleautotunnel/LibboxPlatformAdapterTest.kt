package com.example.googleautotunnel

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
}
