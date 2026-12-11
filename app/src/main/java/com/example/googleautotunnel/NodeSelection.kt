package com.example.googleautotunnel

/**
 * Согласование двух ключей «выбранного узла»: `last_node` и `favorite_node`.
 *
 * Оба ключа живут в SharedPreferences сервиса (`tunnel_prefs`), но пишутся из разных
 * мест: сервис обновляет `last_node` при каждом переключении, приложение — `favorite_node`
 * звёздочкой в списке серверов. Из-за этого после «Обновить базу» (кэш конфига и кэш
 * стран сброшены) избранным оставался тег из старой подписки: при старте туннеля он же
 * записывался в `last_node`, и шторка показывала один узел, а список — другой.
 *
 * Без Android API — покрыто JVM-тестами ([NodeSelectionTest]).
 */
object NodeSelection {

    /** Ключ SharedPreferences: последний выбранный узел. */
    const val KEY_LAST_NODE = "last_node"

    /**
     * Какой узел считать выбранным при старте туннеля.
     *
     * Избранный узел важнее последнего: пользователь отметил его звёздочкой осознанно.
     * Пустая строка — выбирать нечего, узел определит Clash API (selector → urltest).
     */
    fun preferredOnStart(lastNode: String?, favorite: String?): String {
        val fav = favorite?.trim().orEmpty()
        if (fav.isNotEmpty()) return fav
        return lastNode?.trim().orEmpty()
    }

    /**
     * Согласованы ли ключи. Если избранный узел и `last_node` разные, шторка и список
     * серверов показывают разные «текущие» узлы. Пустое избранное согласовано всегда:
     * тогда единственный источник истины — `last_node`.
     */
    fun isConsistent(lastNode: String?, favorite: String?): Boolean {
        val fav = favorite?.trim().orEmpty()
        if (fav.isEmpty()) return true
        return fav == lastNode?.trim().orEmpty()
    }

    /**
     * Ключи, которые нужно сбросить при обновлении базы узлов.
     *
     * Теги узлов (`DE-3`, `US-1`, …) привязаны к порядку серверов в новой подписке:
     * после пересборки конфига и `last_node`, и `favorite_node` указывают на чужие
     * серверы. Кэш стран сбрасывается отдельно
     * ([TunnelVpnService.KEY_NODE_COUNTRY_CACHE]).
     */
    fun keysToResetOnRefresh(favoriteKey: String): List<String> = listOf(KEY_LAST_NODE, favoriteKey)
}
