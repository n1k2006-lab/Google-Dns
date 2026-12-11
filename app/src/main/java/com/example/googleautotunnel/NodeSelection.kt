package com.example.googleautotunnel

import org.json.JSONArray

/**
 * Выбор узлов: `last_node`, набор избранных и чёрный список.
 *
 * Все ключи живут в SharedPreferences сервиса (`tunnel_prefs`), но пишутся из разных
 * мест: сервис обновляет `last_node` при каждом переключении, приложение — набор
 * избранного звёздочкой и чёрный список долгим нажатием.
 *
 * Теги узлов теперь стабильны (`<CODE>-<hash8>`, см. [NodeId]), поэтому обновление
 * подписки не сдвигает номера: избранное и чёрный список можно не сбрасывать.
 * Старый одиночный `favorite_node` читается и переносится в набор [KEY_FAVORITE_NODES].
 *
 * Без Android API — покрыто JVM-тестами ([NodeSelectionTest]).
 */
object NodeSelection {

    /** Ключ SharedPreferences: последний выбранный узел. */
    const val KEY_LAST_NODE = "last_node"

    /** Старый ключ одиночного избранного: читается при миграции. */
    const val KEY_FAVORITE_NODE = "favorite_node"

    /** Набор избранных узлов (JSON-массив строк). */
    const val KEY_FAVORITE_NODES = "favorite_nodes"

    /** Постоянный чёрный список узлов (JSON-массив строк). */
    const val KEY_BLACKLISTED_NODES = "blacklisted_nodes"

    /**
     * Какой узел считать выбранным при старте туннеля.
     *
     * Первое избранное важнее последнего узла: пользователь отметил его звёздочкой
     * осознанно. Порядок набора сохраняется (JSON-массив), поэтому выбор стабилен.
     * Пустая строка — выбирать нечего, узел определит Clash API (selector → urltest).
     */
    fun preferredOnStart(lastNode: String?, favorites: Collection<String>): String {
        for (favorite in favorites) {
            val node = favorite.trim()
            if (node.isNotEmpty()) return node
        }
        return lastNode?.trim().orEmpty()
    }

    /**
     * Согласованы ли ключи. `last_node` должен быть одним из избранных, иначе шторка
     * и список серверов показывают разные «текущие» узлы. Пустой набор согласован
     * всегда: тогда единственный источник истины — `last_node`.
     */
    fun isConsistent(lastNode: String?, favorites: Collection<String>): Boolean {
        val nodes = favorites.map { it.trim() }.filter { it.isNotEmpty() }
        if (nodes.isEmpty()) return true
        return nodes.any { it == lastNode?.trim().orEmpty() }
    }

    /**
     * Ключи, которые нужно сбросить при обновлении базы узлов.
     *
     * Теги стабильны, поэтому избранное ([KEY_FAVORITE_NODES]), чёрный список
     * ([KEY_BLACKLISTED_NODES]) и кэш стран переживают обновление. Сбрасываем только
     * `last_node`: такого узла может уже не быть в новой подписке, и «текущим»
     * он станет только после проверки списка сервисом.
     */
    fun keysToResetOnRefresh(): List<String> = listOf(KEY_LAST_NODE)

    /**
     * Набор узлов из JSON-массива. Понимает и «сырой» список через запятую/перенос строки
     * (старые бэкапы и ручные правки), битый JSON не роняет приложение.
     */
    fun parseSet(raw: String?): Set<String> {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return emptySet()

        if (text.startsWith("[")) {
            return try {
                val array = JSONArray(text)
                val result = linkedSetOf<String>()
                for (i in 0 until array.length()) {
                    val node = array.optString(i, "").trim()
                    if (node.isNotEmpty()) result.add(node)
                }
                result
            } catch (_: Exception) {
                // Начало похоже на массив, но JSON битый: доверять такому списку нельзя.
                emptySet()
            }
        }

        val result = linkedSetOf<String>()
        for (part in text.split('\n', ',', ';')) {
            val node = part.trim().trim('"')
            if (node.isNotEmpty()) result.add(node)
        }
        return result
    }

    /** Набор узлов → JSON-массив строк (порядок сохраняется: первое избранное — главное). */
    fun serializeSet(nodes: Collection<String>): String {
        val array = JSONArray()
        for (node in nodes) {
            val value = node.trim()
            if (value.isNotEmpty()) array.put(value)
        }
        return array.toString()
    }

    /**
     * Избранное из prefs с обратной миграцией: набор [saved] + старый одиночный
     * [legacy] (`favorite_node`), который писали прошлые версии приложения.
     */
    fun merge(saved: String?, legacy: String?): Set<String> {
        val result = linkedSetOf<String>()
        result.addAll(parseSet(saved))
        val old = legacy?.trim().orEmpty()
        if (old.isNotEmpty()) result.add(old)
        return result
    }

    /** Переключает узел в наборе: был — убираем, не было — добавляем. */
    fun toggle(nodes: Set<String>, node: String): Set<String> {
        val value = node.trim()
        if (value.isEmpty()) return nodes
        val result = linkedSetOf<String>()
        result.addAll(nodes)
        if (!result.remove(value)) result.add(value)
        return result
    }

    /**
     * Оставляет только узлы, которые ещё есть в подписке. Нужно после обновления базы:
     * стабильные теги исчезнувших серверов копить незачем, а оставшиеся не трогаем.
     */
    fun retainExisting(nodes: Collection<String>, available: Collection<String>): Set<String> {
        val known = available.toSet()
        val result = linkedSetOf<String>()
        for (node in nodes) {
            val value = node.trim()
            if (value.isNotEmpty() && value in known) result.add(value)
        }
        return result
    }
}

