package com.example.googleautotunnel

/**
 * Когда бесплатную подписку пора обновить автоматически.
 *
 * Публичные бесплатные подписки «выгорают» за 12–24 часа: узлы остаются в списке,
 * но перестают отвечать. Пользователь видел список из 40 мёртвых серверов и должен
 * был сам догадаться нажать «Обновить базу».
 *
 * Правила намеренно осторожные:
 *  - если у пользователя только свои прямые ключи (`vless://`, `trojan://`), качать
 *    из сети нечего — подписки не трогаем;
 *  - маленькую личную подписку (2–3 сервера) не перекачиваем вечно: она не «выгорает»
 *    от чужой нагрузки, и частые запросы только тратят трафик;
 *  - пока живых узлов достаточно ([MIN_ALIVE_NODES]), обновление не нужно;
 *  - после автообновления выдерживаем [AUTO_REFRESH_COOLDOWN_MS], иначе мёртвый
 *    источник перекачивался бы на каждый пинг.
 *
 * Класс без Android API: время и флаги приходят параметрами, поэтому все граничные
 * случаи покрыты JVM-тестами ([SubscriptionHealthPolicyTest]).
 */
object SubscriptionHealthPolicy {

    /** Меньше этого числа узлов — это личная подписка, а не «выгоревшая» база. */
    const val MIN_TOTAL_NODES = 10

    /** Столько живых узлов уже достаточно: обновлять подписку не нужно. */
    const val MIN_ALIVE_NODES = 4

    /** Не чаще одного автообновления в 6 часов. */
    const val AUTO_REFRESH_COOLDOWN_MS = 6L * 60L * 60L * 1000L

    /**
     * @param totalNodes сколько всего узлов в текущем списке.
     * @param aliveNodes сколько из них ответило на пинг.
     * @param lastAutoRefreshAtMs время последнего автообновления (0 — ещё не было).
     * @param nowMs текущее время в миллисекундах.
     * @param hasHttpSubscription в подписках есть хотя бы одна `http(s)://` ссылка.
     */
    fun shouldAutoRefresh(
        totalNodes: Int,
        aliveNodes: Int,
        lastAutoRefreshAtMs: Long,
        nowMs: Long,
        hasHttpSubscription: Boolean
    ): Boolean {
        // Только свои прямые ключи: скачивать нечего.
        if (!hasHttpSubscription) return false
        // Маленькая личная подписка: перекачивать её вечно нельзя.
        if (totalNodes < MIN_TOTAL_NODES) return false
        // Живых узлов достаточно — «выгорания» нет.
        if (aliveNodes >= MIN_ALIVE_NODES) return false
        // Недавно уже обновляли: источник мог быть просто на техобслуживании.
        if (lastAutoRefreshAtMs > 0L && nowMs - lastAutoRefreshAtMs < AUTO_REFRESH_COOLDOWN_MS) {
            return false
        }
        return true
    }
}
