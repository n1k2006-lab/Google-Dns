package com.example.googleautotunnel

/**
 * Переходы состояния туннеля: запуск и остановка.
 *
 * `ACTION_START` / `ACTION_STOP` приходят из разных мест (кнопка в приложении, плитка
 * быстрых настроек, виджет, уведомление, будильник автостопа), а сам запуск идёт в
 * отдельном потоке: скачивается подписка, собирается конфиг, поднимается libbox.
 *
 * Раньше единственной защитой был `if (isRunning) return`, поэтому быстрые
 * «старт → стоп → старт» приводили к трём разным проблемам:
 *  1. второй START поднимал второй `boxService` и затирал ссылку на первый — поток
 *     libbox оставался жить (утечка + два туннеля на одном TUN);
 *  2. STOP, пришедший во время запуска, ничего не отменял: поток запуска всё равно
 *     присваивал `boxService` / `tunInterface`, и туннель «оживал» после остановки;
 *  3. поток остановки вызывал `stopSelf()` уже после нового старта и гасил рабочий сервис.
 *
 * Класс делает переходы атомарными и раздаёт токены поколений: работа, начатая для
 * устаревшего токена, обязана прекратиться, а закрытие ресурсов не должно гасить
 * сервис, который успели запустить заново.
 *
 * Без Android API — покрыто JVM-тестами ([TunnelLifecycleTest]).
 */
class TunnelLifecycle {

    enum class State { STOPPED, STARTING, RUNNING }

    private val lock = Any()
    private var state: State = State.STOPPED
    private var generation: Int = 0

    fun state(): State = synchronized(lock) { state }

    fun currentToken(): Int = synchronized(lock) { generation }

    /**
     * Начать запуск. Возвращает токен поколения или null, если туннель уже
     * запускается либо уже запущен — повторный `ACTION_START` игнорируется.
     */
    fun beginStart(): Int? {
        synchronized(lock) {
            if (state != State.STOPPED) return null
            generation++
            state = State.STARTING
        }
        return generation
    }

    /**
     * Запуск удался (libbox поднят). false — пока грузили конфиг, пришла команда
     * остановки: созданный `boxService` нужно закрыть, а не публиковать.
     */
    fun markRunning(token: Int): Boolean {
        synchronized(lock) {
            if (token != generation || state != State.STARTING) return false
            state = State.RUNNING
        }
        return true
    }

    /**
     * Начать остановку. Всегда переводит состояние в [State.STOPPED] и увеличивает
     * поколение, поэтому незавершённый запуск сам увидит, что устарел.
     *
     * Возвращает токен остановки: по нему поток закрытия ресурсов понимает, что за это
     * время туннель успели запустить заново, и не вызывает `stopSelf()`.
     */
    fun beginStop(): Int = synchronized(lock) {
        generation++
        state = State.STOPPED
        generation
    }

    /** Работа (или закрытие ресурсов), начатая для [token], всё ещё актуальна? */
    fun isCurrent(token: Int): Boolean = synchronized(lock) { token == generation }

    /** [token] устарел: туннель успели остановить или запустить заново. */
    fun isStale(token: Int): Boolean = !isCurrent(token)
}
