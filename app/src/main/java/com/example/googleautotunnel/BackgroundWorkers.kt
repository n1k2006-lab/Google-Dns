package com.example.googleautotunnel

/**
 * Именованные фоновые потоки сервиса: скан регионов (scanThread), переключение сервера
 * (switchThread) и синхронизация страны в шторке (countrySyncThread).
 *
 * `stopTunnel()` обязан их прерывать: иначе после выключения VPN старый поток продолжает
 * сетевые пробы, переключает узлы и показывает тосты «Проверяю регион...», хотя туннеля
 * уже нет. Раньше каждый такой поток запускался «в никуда» — ссылки на него не было.
 *
 * Логика вынесена из `TunnelVpnService`, потому что сам сервис на JVM не протестируешь
 * (Android API + libbox): здесь только работа с потоками, и она покрыта unit-тестами.
 *
 * Один слот = одна работа. Повторный запуск в тот же слот сначала прерывает прежний
 * поток: два одновременных скана или две смены узла одновременно не нужны.
 */
class BackgroundWorkers(
    private val threadFactory: (name: String, body: Runnable) -> Thread = { name, body ->
        Thread(body, name)
    }
) {

    private val lock = Any()
    private val threads = LinkedHashMap<String, Thread>()

    /** Запускает [body] в слоте [name], прерывая прежний поток этого слота. */
    fun start(name: String, body: () -> Unit) {
        val runnable = Runnable {
            try {
                body()
            } finally {
                // Поток завершился сам — слот свободен, прерывать его больше не нужно.
                forget(name)
            }
        }
        val thread = threadFactory(name, runnable)
        val previous = synchronized(lock) { threads.put(name, thread) }
        if (previous != null && previous !== Thread.currentThread()) {
            previous.interrupt()
        }
        thread.start()
    }

    /**
     * Прерывает все живые потоки. После вызова каждый из них обязан выйти из своего цикла
     * (проверяя [WorkCancellation.isCancelled] или получая InterruptedException).
     */
    fun cancelAll() {
        val active = synchronized(lock) {
            val snapshot = threads.values.toList()
            threads.clear()
            snapshot
        }
        for (thread in active) {
            // Себя прерывать нельзя: cancelAll может вызвать сам рабочий поток.
            if (thread !== Thread.currentThread()) thread.interrupt()
        }
    }

    /**
     * Прерывает поток одного слота, не трогая остальные работы.
     * Так «Стоп скан» гасит только проверку Gemini и не ломает переключение сервера.
     */
    fun cancel(name: String) {
        val thread = synchronized(lock) { threads.remove(name) }
        if (thread != null && thread !== Thread.currentThread()) {
            thread.interrupt()
        }
    }

    /** Имена занятых слотов (для логов и тестов). */
    fun activeNames(): Set<String> = synchronized(lock) { threads.keys.toSet() }

    fun isActive(name: String): Boolean = synchronized(lock) { threads.containsKey(name) }

    private fun forget(name: String) {
        synchronized(lock) {
            if (threads[name] === Thread.currentThread()) threads.remove(name)
        }
    }
}

/**
 * Отменена ли фоновая работа: сервис остановлен или поток прерван.
 * Длинные шаги (пробы, пинги, переключение, прогресс) обязаны спрашивать это до старта,
 * иначе после остановки VPN они ещё секунды ходят в сеть и показывают тосты.
 */
object WorkCancellation {

    fun isCancelled(running: Boolean, thread: Thread = Thread.currentThread()): Boolean =
        !running || thread.isInterrupted
}
