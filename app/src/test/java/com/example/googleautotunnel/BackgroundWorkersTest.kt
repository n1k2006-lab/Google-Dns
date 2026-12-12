package com.example.googleautotunnel

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Остановка VPN обязана прерывать фоновые потоки: скан регионов (scanThread), переключение
 * сервера (switchThread) и синхронизацию страны (countrySyncThread). Иначе после выключения
 * VPN старый поток ещё секунды ходит в сеть, переключает узлы и показывает тосты.
 *
 * Сам `TunnelVpnService` на JVM не запустить (Android API + libbox), поэтому логика
 * вынесена в [BackgroundWorkers] / [WorkCancellation] и проверяется здесь.
 */
class BackgroundWorkersTest {

    @Test
    fun runsBodyAndFreesSlotAfterFinish() {
        val workers = BackgroundWorkers()
        val done = CountDownLatch(1)

        workers.start("scanThread") { done.countDown() }

        assertTrue(done.await(2, TimeUnit.SECONDS))
        assertTrue("слот должен освободиться сам", waitUntilFree(workers, "scanThread"))
        assertTrue(workers.activeNames().isEmpty())
    }

    @Test
    fun cancelAllInterruptsRunningWorker() {
        val workers = BackgroundWorkers()
        val started = CountDownLatch(1)
        val stopped = CountDownLatch(1)
        val interrupted = AtomicBoolean(false)

        workers.start("scanThread") {
            started.countDown()
            try {
                Thread.sleep(10_000L)
            } catch (_: InterruptedException) {
                interrupted.set(true)
            } finally {
                stopped.countDown()
            }
        }

        assertTrue(started.await(2, TimeUnit.SECONDS))
        assertTrue(workers.isActive("scanThread"))

        workers.cancelAll()

        assertTrue("поток должен выйти из сна по прерыванию", stopped.await(2, TimeUnit.SECONDS))
        assertTrue("поток должен увидеть InterruptedException", interrupted.get())
        assertTrue(workers.activeNames().isEmpty())
    }

    @Test
    fun restartSameSlotInterruptsPreviousWorker() {
        val workers = BackgroundWorkers()
        val firstStarted = CountDownLatch(1)
        val firstStopped = CountDownLatch(1)
        val secondDone = CountDownLatch(1)
        val firstInterrupted = AtomicBoolean(false)

        workers.start("switchThread") {
            firstStarted.countDown()
            try {
                Thread.sleep(10_000L)
            } catch (_: InterruptedException) {
                firstInterrupted.set(true)
            } finally {
                firstStopped.countDown()
            }
        }
        assertTrue(firstStarted.await(2, TimeUnit.SECONDS))

        // Второе переключение не должно идти параллельно первому.
        workers.start("switchThread") { secondDone.countDown() }

        assertTrue(firstStopped.await(2, TimeUnit.SECONDS))
        assertTrue(firstInterrupted.get())
        assertTrue(secondDone.await(2, TimeUnit.SECONDS))
    }

    @Test
    fun cancelAllFromWorkerDoesNotInterruptItself() {
        val workers = BackgroundWorkers()
        val finished = CountDownLatch(1)
        val interrupted = AtomicBoolean(false)

        workers.start("countrySyncThread") {
            // stopTunnel() может быть вызван самим рабочим потоком — себя прерывать нельзя.
            workers.cancelAll()
            try {
                Thread.sleep(200L)
            } catch (_: InterruptedException) {
                interrupted.set(true)
            }
            finished.countDown()
        }

        assertTrue(finished.await(2, TimeUnit.SECONDS))
        assertFalse("свой поток не должен быть прерван", interrupted.get())
    }

    @Test
    fun cancelOneSlotLeavesOtherWorkersRunning() {
        val workers = BackgroundWorkers()
        val scanStarted = CountDownLatch(1)
        val scanStopped = CountDownLatch(1)
        val scanInterrupted = AtomicBoolean(false)
        val switchStarted = CountDownLatch(1)
        val switchFinished = CountDownLatch(1)
        val switchInterrupted = AtomicBoolean(false)

        workers.start("scanThread") {
            scanStarted.countDown()
            try {
                Thread.sleep(10_000L)
            } catch (_: InterruptedException) {
                scanInterrupted.set(true)
            } finally {
                scanStopped.countDown()
            }
        }
        workers.start("switchThread") {
            switchStarted.countDown()
            try {
                Thread.sleep(300L)
            } catch (_: InterruptedException) {
                switchInterrupted.set(true)
            } finally {
                switchFinished.countDown()
            }
        }

        assertTrue(scanStarted.await(2, TimeUnit.SECONDS))
        assertTrue(switchStarted.await(2, TimeUnit.SECONDS))

        // «Стоп скан» должен прервать только скан.
        workers.cancel("scanThread")

        assertTrue("скан должен выйти по прерыванию", scanStopped.await(2, TimeUnit.SECONDS))
        assertTrue(scanInterrupted.get())
        assertFalse(workers.isActive("scanThread"))
        assertTrue(workers.isActive("switchThread"))
        assertTrue("смена сервера должна доработать", switchFinished.await(2, TimeUnit.SECONDS))
        assertFalse("смена сервера не должна быть прервана", switchInterrupted.get())
    }

    @Test
    fun cancelAllWithoutWorkersIsNoOp() {
        val workers = BackgroundWorkers()

        workers.cancelAll()

        assertTrue(workers.activeNames().isEmpty())
        assertFalse(workers.isActive("scanThread"))
    }

    @Test
    fun cancellationMeansStoppedTunnelOrInterruptedThread() {
        val finished = Thread { }.apply { start(); join() }
        assertFalse(WorkCancellation.isCancelled(running = true, thread = finished))
        assertTrue(WorkCancellation.isCancelled(running = false, thread = finished))

        val interrupted = Thread { }.apply {
            start()
            join()
            interrupt()
        }
        assertTrue(
            "прерванный поток — тоже отмена, даже если VPN ещё числится запущенным",
            WorkCancellation.isCancelled(running = true, thread = interrupted)
        )
    }

    private fun waitUntilFree(workers: BackgroundWorkers, name: String): Boolean {
        val deadline = System.currentTimeMillis() + 2_000L
        while (System.currentTimeMillis() < deadline) {
            if (!workers.isActive(name)) return true
            Thread.sleep(10L)
        }
        return false
    }
}
