package com.example.googleautotunnel

import android.content.Context

/**
 * Android-склейка для [SubscriptionHealthPolicy]: сохранение времени автообновления,
 * сообщение пользователю и безопасный запуск «Обновить базу» в работающем туннеле.
 *
 * Само решение — чистая функция политики (покрыта JVM-тестами), здесь только чтение
 * prefs и отправка уже готового [TunnelVpnService.ACTION_REFRESH_SUBSCRIPTION]: подписки
 * скачиваются через активный прокси, а при ошибке остаётся прежняя база.
 */
object SubscriptionAutoRefresh {

    private const val TAG = "SubscriptionAutoRefresh"

    /** Короткое сообщение пользователю: почему список серверов обновляется сам. */
    const val MESSAGE = "Мало живых серверов — обновляю подписки в фоне"

    /**
     * Проверяет «выгорела» ли база и, если да, запускает фоновое обновление подписок.
     *
     * @param totalNodes сколько всего узлов в списке.
     * @param aliveNodes сколько из них ответило на пинг.
     * @param notify показ сообщения пользователю (тосты зовутся из разных потоков,
     *   поэтому конкретный способ показа выбирает вызывающая сторона).
     * @return true — автообновление запущено (cooldown уже отмечен).
     */
    fun maybeRefresh(
        context: Context,
        totalNodes: Int,
        aliveNodes: Int,
        notify: (String) -> Unit
    ): Boolean {
        val now = System.currentTimeMillis()
        // Смотрим только на активные подписки: выключенная пользователем ссылка
        // не повод качать подписки в фоне — качать нечего.
        val urls = Prefs.getActiveSubscriptionUrls(context)
        val hasHttpSubscription = urls.any {
            it.startsWith("http://") || it.startsWith("https://")
        }
        val shouldRefresh = SubscriptionHealthPolicy.shouldAutoRefresh(
            totalNodes = totalNodes,
            aliveNodes = aliveNodes,
            lastAutoRefreshAtMs = Prefs.getLastAutoRefreshTime(context),
            nowMs = now,
            hasHttpSubscription = hasHttpSubscription
        )
        if (!shouldRefresh) return false
        // Без работающего туннеля качать нечем: следующий запуск соберёт конфиг сам,
        // а время автообновления зря не расходуем.
        if (!TunnelVpnService.isRunning) return false

        Prefs.setLastAutoRefreshTime(context, now)
        AppLog.i(TAG, "$MESSAGE ($aliveNodes живых из $totalNodes)")
        notify(MESSAGE)
        // Сервис уже жив: ACTION_REFRESH_SUBSCRIPTION скачает подписки через активный
        // прокси и перезапустит туннель только после успеха.
        TunnelUi.sendServiceAction(context, TunnelVpnService.ACTION_REFRESH_SUBSCRIPTION)
        return true
    }
}
