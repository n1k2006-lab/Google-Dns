package com.example.googleautotunnel

import org.junit.Assert.assertEquals
import org.junit.Test

/** Порядок перебора узлов при поиске сервера, с которого работает Gemini. */
class GeminiRegionPickerTest {

    private fun candidate(
        name: String,
        delay: Int,
        status: GeminiRegions.Status,
        current: Boolean = false
    ) = GeminiRegionPicker.Candidate(name = name, delay = delay, status = status, current = current)

    @Test
    fun prefersCurrentThenVerifiedThenUnknownThenBlocked() {
        val ordered = GeminiRegionPicker.order(
            listOf(
                candidate("HK-1", 40, GeminiRegions.Status.UNSUPPORTED),
                candidate("EU-2", 300, GeminiRegions.Status.UNKNOWN),
                candidate("DE-3", 120, GeminiRegions.Status.OK),
                candidate("PL-4", 90, GeminiRegions.Status.OK, current = true)
            )
        )

        assertEquals(listOf("PL-4", "DE-3", "EU-2", "HK-1"), ordered.map { it.name })
    }

    @Test
    fun liveNodesGoBeforeDeadOnes() {
        val ordered = GeminiRegionPicker.order(
            listOf(
                candidate("DE-0", -1, GeminiRegions.Status.UNKNOWN),
                candidate("DE-1", 250, GeminiRegions.Status.UNKNOWN)
            )
        )

        assertEquals("DE-1", ordered.first().name)
    }

    @Test
    fun blockedCurrentNodeIsNotPreferred() {
        val ordered = GeminiRegionPicker.order(
            listOf(
                candidate("RU-0", 30, GeminiRegions.Status.UNSUPPORTED, current = true),
                candidate("NL-1", 200, GeminiRegions.Status.UNKNOWN)
            )
        )

        assertEquals("NL-1", ordered.first().name)
    }
}
