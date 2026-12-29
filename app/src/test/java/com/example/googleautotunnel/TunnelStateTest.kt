package com.example.googleautotunnel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Снимок состояния туннеля и подписи, которые из него строятся.
 *
 * Плитка, виджет и ярлык Gemini раньше показывали только ON/OFF (а ярлык — вообще ничего),
 * поэтому проверяем именно то, что видит пользователь: фазу, флаг страны, пинг и шаг скана.
 * Сам `TunnelVpnService` на JVM не поднять, но [TunnelState] от Android API не зависит.
 */
class TunnelStateTest {

    @Before
    fun resetState() {
        // TunnelState — объект-синглтон: каждый тест начинает с выключенного туннеля.
        TunnelState.stopped()
    }

    @Test
    fun initialStateIsStopped() {
        val snapshot = TunnelState.snapshot()

        assertEquals(TunnelState.Phase.STOPPED, snapshot.state)
        assertFalse(snapshot.isReady)
        assertTrue("пинг без измерения — это -1, а не 0", snapshot.pingMs < 0)
        assertTrue("скорость без измерения — это -1", snapshot.rxBytesPerSec < 0)
        assertNull(snapshot.countryCode)
    }

    @Test
    fun startingResetsMeasurementsOfPreviousRun() {
        TunnelState.ready()
        TunnelState.nodeChanged("DE-aaaaaaaa", country = "DE", delayMs = 64)
        TunnelState.traffic(rxBytesPerSec = 2048, txBytesPerSec = 1024)

        TunnelState.starting(nodeCount = 12)

        val snapshot = TunnelState.snapshot()
        assertEquals(TunnelState.Phase.STARTING, snapshot.state)
        assertFalse(snapshot.isReady)
        assertEquals(12, snapshot.nodeCount)
        assertEquals("старый пинг нового узла не описывает", -1, snapshot.pingMs)
        assertNull("старая страна нового узла не описывает", snapshot.countryCode)
        assertTrue("старая скорость после перезапуска недействительна", snapshot.rxBytesPerSec < 0)
    }

    @Test
    fun readyMarksTunnelRunningAndClearsError() {
        TunnelState.starting()
        TunnelState.failure("Ошибка туннеля: нет сети")

        TunnelState.ready()

        val snapshot = TunnelState.snapshot()
        assertEquals(TunnelState.Phase.RUNNING, snapshot.state)
        assertTrue(snapshot.isReady)
        assertNull("после успешного запуска ошибка не должна висеть", snapshot.lastError)
    }

    @Test
    fun nodeChangedFillsCountryLabelAndVerdict() {
        TunnelState.nodeChanged(
            node = "DE-aaaaaaaa",
            country = "DE",
            geminiStatus = GeminiRegions.Status.OK,
            pageVerified = true,
            delayMs = 64
        )

        val snapshot = TunnelState.snapshot()
        assertEquals("DE-aaaaaaaa", snapshot.currentNode)
        assertEquals("DE", snapshot.countryCode)
        assertEquals(GeminiRegions.label("DE"), snapshot.countryLabel)
        assertTrue(snapshot.pageVerified)
        assertEquals(64, snapshot.pingMs)
    }

    @Test
    fun switchingNodeDropsStalePing() {
        TunnelState.nodeChanged("DE-aaaaaaaa", country = "DE", delayMs = 64)

        TunnelState.nodeChanged("NL-bbbbbbbb", country = "NL")

        assertEquals("пинг старого узла рядом с новым флагом — ложь", -1, TunnelState.snapshot().pingMs)
    }

    @Test
    fun sameNodeKeepsMeasuredPing() {
        TunnelState.nodeChanged("DE-aaaaaaaa", country = "DE", delayMs = 64)

        // Повторный вердикт того же узла без нового пинга (showNodeStatus(delay = 0)).
        TunnelState.nodeChanged(
            "DE-aaaaaaaa",
            country = "DE",
            geminiStatus = GeminiRegions.Status.OK
        )

        assertEquals(64, TunnelState.snapshot().pingMs)
    }

    @Test
    fun trafficAndPingAreUpdatedSeparately() {
        TunnelState.traffic(rxBytesPerSec = 4096, txBytesPerSec = 2048)
        TunnelState.ping(48)

        val snapshot = TunnelState.snapshot()
        assertEquals(4096, snapshot.rxBytesPerSec)
        assertEquals(2048, snapshot.txBytesPerSec)
        assertEquals(48, snapshot.pingMs)
    }

    /**
     * Кэш стран обновляется отдельным счётчиком: на него подписан только экран
     * серверов, поэтому снимок туннеля (главная, плитка, виджет) не меняется.
     */
    @Test
    fun cacheVersionGrowsWithoutTouchingSnapshot() {
        val snapshotBefore = TunnelState.snapshot()
        val versionBefore = TunnelState.cacheVersion.value

        TunnelState.notifyCacheUpdated()

        assertEquals(
            "версия кэша стран должна увеличиться ровно на единицу",
            versionBefore + 1L,
            TunnelState.cacheVersion.value
        )
        assertEquals(
            "обновление кэша не должно менять снимок туннеля",
            snapshotBefore,
            TunnelState.snapshot()
        )
    }

    @Test
    fun scanProgressIsVisibleWhileScanRuns() {
        TunnelState.scanStarted(total = 12)
        assertTrue(TunnelState.snapshot().scanActive)
        assertEquals(12, TunnelState.snapshot().scanTotal)

        TunnelState.scanProgress(checked = 3, total = 12, ok = 2)

        val snapshot = TunnelState.snapshot()
        assertTrue(snapshot.scanActive)
        assertEquals(3, snapshot.scanChecked)
        assertEquals(2, snapshot.scanOk)

        TunnelState.scanFinished()
        assertFalse(TunnelState.snapshot().scanActive)
    }

    @Test
    fun effectivePhaseFallsBackToServiceFlags() {
        val empty = TunnelState.Snapshot()

        assertEquals(
            "сервис уже поднимается, хотя снимок ещё пуст",
            TunnelState.Phase.STARTING,
            TunnelState.effectivePhase(empty, serviceRunning = true)
        )
        assertEquals(
            "TUN создан — туннель работает",
            TunnelState.Phase.RUNNING,
            TunnelState.effectivePhase(empty, serviceRunning = true, serviceReady = true)
        )
        assertEquals(
            TunnelState.Phase.STOPPED,
            TunnelState.effectivePhase(empty, serviceRunning = false)
        )
    }

    /**
     * Порядок обновления при остановке туннеля (фикс зависшего «Активен»).
     *
     * [TunnelState.effectivePhase] доверяет флагам сервиса больше самого снимка. Если
     * `stopTunnel()` публикует `stopped()` раньше, чем сбрасывает `isRunning`/`isReady`,
     * UI получает RUNNING и замирает: последующий сброс флагов StateFlow уже не будит.
     * Поэтому сервис сначала гасит флаги, а снимок публикует вторым.
     */
    @Test
    fun stoppedSnapshotNeedsClearedServiceFlagsToWinOverRunningState() {
        val stopped = TunnelState.Snapshot()

        assertEquals(
            "старый порядок: флаги ещё true — карточка главной осталась бы «Активен»",
            TunnelState.Phase.RUNNING,
            TunnelState.effectivePhase(stopped, serviceRunning = true, serviceReady = true)
        )
        assertEquals(
            "новый порядок stopTunnel(): флаги сброшены до публикации снимка",
            TunnelState.Phase.STOPPED,
            TunnelState.effectivePhase(stopped, serviceRunning = false, serviceReady = false)
        )
        assertEquals(
            "пока isReady не сброшен, UI всё ещё считает туннель живым",
            TunnelState.Phase.RUNNING,
            TunnelState.effectivePhase(stopped, serviceRunning = false, serviceReady = true)
        )
    }

    @Test
    fun tileSubtitleShowsStateCountryAndPing() {
        assertEquals("Выкл", TunnelState.tileSubtitle(TunnelState.snapshot()))

        assertEquals(
            "Подключение...",
            TunnelState.tileSubtitle(TunnelState.snapshot(), TunnelState.Phase.STARTING)
        )

        TunnelState.nodeChanged("DE-aaaaaaaa", country = "DE", delayMs = 64)
        assertEquals(
            "🇩🇪 64 мс",
            TunnelState.tileSubtitle(TunnelState.snapshot(), TunnelState.Phase.RUNNING)
        )

        TunnelState.nodeChanged("XX-cccccccc", delayMs = 64)
        assertEquals(
            "без страны остаётся только флаг-заглушка",
            "🌍 64 мс",
            TunnelState.tileSubtitle(TunnelState.snapshot(), TunnelState.Phase.RUNNING)
        )
    }

    @Test
    fun widgetStatusUsesOffInsteadOfVykl() {
        assertEquals("OFF", TunnelState.widgetStatus(TunnelState.snapshot()))

        TunnelState.nodeChanged("DE-aaaaaaaa", country = "DE", delayMs = 64)
        assertEquals(
            "🇩🇪 64 мс",
            TunnelState.widgetStatus(TunnelState.snapshot(), TunnelState.Phase.RUNNING)
        )
    }

    @Test
    fun widgetDetailShowsGeminiVerdictAndSpeed() {
        TunnelState.nodeChanged(
            "DE-aaaaaaaa",
            country = "DE",
            geminiStatus = GeminiRegions.Status.OK,
            delayMs = 64
        )
        TunnelState.traffic(rxBytesPerSec = 2048, txBytesPerSec = 0)

        assertEquals(
            "✅ · ↓ 2 КБ/с",
            TunnelState.widgetDetail(TunnelState.snapshot(), TunnelState.Phase.RUNNING)
        )
        assertEquals(
            "VPN",
            TunnelState.widgetDetail(TunnelState.snapshot(), TunnelState.Phase.STOPPED)
        )
    }

    @Test
    fun launcherStatusShowsLiveStep() {
        TunnelState.starting()
        assertEquals(
            "Запускаю туннель...",
            TunnelState.launcherStatus(TunnelState.snapshot(), TunnelState.Phase.STARTING)
        )

        TunnelState.scanStarted(total = 10)
        TunnelState.scanProgress(checked = 4, total = 10, ok = 1)
        assertEquals(
            "Проверяю Gemini: 4/10",
            TunnelState.launcherStatus(TunnelState.snapshot(), TunnelState.Phase.STARTING)
        )

        TunnelState.scanFinished()
        TunnelState.ready()
        TunnelState.nodeChanged(
            "DE-aaaaaaaa",
            country = "DE",
            geminiStatus = GeminiRegions.Status.OK,
            delayMs = 64
        )
        assertEquals(
            "Готово: 🇩🇪 64 мс · Gemini ✅",
            TunnelState.launcherStatus(TunnelState.snapshot(), TunnelState.Phase.RUNNING)
        )

        TunnelState.stopped()
        TunnelState.failure("Ошибка туннеля: нет сети")
        assertEquals(
            "Ошибка: Ошибка туннеля: нет сети",
            TunnelState.launcherStatus(TunnelState.snapshot(), TunnelState.Phase.STOPPED)
        )
    }

    @Test
    fun formatSpeedIsLocaleIndependent() {
        assertEquals("—", TunnelState.formatSpeed(-1))
        assertEquals("0 КБ/с", TunnelState.formatSpeed(0))
        assertEquals("2 КБ/с", TunnelState.formatSpeed(2048))
        // 1.5 МБ/с: точка, а не запятая — подпись одинакова на любом устройстве.
        assertEquals("1.5 МБ/с", TunnelState.formatSpeed(1536L * 1024L))
    }

    /**
     * Режим «Только Smart DNS»: «текущий узел» — адрес DNS-сервера, а не тег
     * `DE-1a2b3c4d`. Разбирать URL как ISO-код страны нельзя (получилась бы битая
     * пара региональных индикаторов), поэтому флаг нейтральный, а имя приходит
     * отдельным полем `currentNodeLabel`.
     */
    @Test
    fun smartDnsModeUsesNeutralFlagAndLabel() {
        TunnelState.ready()
        TunnelState.nodeChanged(
            node = "https://xbox-dns.ru/dns-query",
            geminiStatus = GeminiRegions.Status.OK,
            pageVerified = true,
            delayMs = 45,
            smartDnsMode = true,
            nodeLabel = "Xbox DNS (DoH)"
        )

        val snapshot = TunnelState.snapshot()
        assertTrue(snapshot.smartDnsMode)
        assertEquals("Xbox DNS (DoH)", snapshot.currentNodeLabel)
        assertNull("страны выхода у DNS-сервера нет", snapshot.countryCode)
        assertEquals(
            "адрес DoH-сервера не должен разбираться как тег узла",
            TunnelState.SMART_DNS_FLAG,
            TunnelState.flag(snapshot)
        )
        assertEquals("🌐 45 мс", TunnelState.tileSubtitle(snapshot, TunnelState.Phase.RUNNING))
        assertEquals(
            "Готово: Xbox DNS (DoH) · 45 мс · Gemini ✅",
            TunnelState.launcherStatus(snapshot, TunnelState.Phase.RUNNING)
        )
        assertEquals(
            "в виджете та же нейтральная подпись",
            "🌐 45 мс",
            TunnelState.widgetStatus(snapshot, TunnelState.Phase.RUNNING)
        )
    }

    @Test
    fun smartDnsLauncherStatusOmitsUnknownPing() {
        TunnelState.nodeChanged(
            node = "tls://xbox-dns.ru",
            smartDnsMode = true,
            nodeLabel = "Xbox DNS (DoT)"
        )

        assertEquals(
            "пинг без измерения не печатается",
            "Готово: Xbox DNS (DoT)",
            TunnelState.launcherStatus(TunnelState.snapshot(), TunnelState.Phase.RUNNING)
        )
    }

    @Test
    fun stoppedResetsSmartDnsState() {
        TunnelState.ready()
        TunnelState.nodeChanged(
            node = "111.88.96.54",
            delayMs = 40,
            smartDnsMode = true,
            nodeLabel = "Xbox DNS (IPv4)"
        )

        TunnelState.stopped()

        val snapshot = TunnelState.snapshot()
        assertFalse("после остановки режим Smart DNS не наследуется", snapshot.smartDnsMode)
        assertEquals("", snapshot.currentNodeLabel)
        assertEquals("", snapshot.currentNode)
        assertEquals("обычный «нет страны» после остановки", "🌍", TunnelState.flag(snapshot))
    }
}
