package com.example.googleautotunnel

import org.json.JSONArray

/**
 * Какие источники подписок включены, а какие пользователь временно выключил.
 *
 * В prefs лежит весь список источников (`proxy_uri`), а здесь — только набор
 * выключенных: включённые ссылки не дублируются, поэтому новая ссылка из буфера
 * или `ACTION_SEND` сразу активна. Выключение одной подписки не удаляет её из
 * списка: её можно вернуть тумблером или действием «Включить все».
 *
 * Без Android API — покрыто JVM-тестами ([SubscriptionSourcesStateTest]).
 */
object SubscriptionSourcesState {

    /** Реально активные источники: порядок исходного списка сохраняется. */
    fun activeSources(all: List<String>, disabled: Set<String>): List<String> =
        all.filterNot { it in disabled }

    /**
     * Оставляет в [disabled] только те источники, которые ещё есть в [all].
     * Удалённые и переименованные ссылки незачем копить: иначе после повторного
     * добавления той же ссылки она оказалась бы выключенной.
     */
    fun prune(all: Collection<String>, disabled: Collection<String>): Set<String> {
        val known = all.toSet()
        val result = linkedSetOf<String>()
        for (source in disabled) {
            val value = source.trim()
            if (value.isNotEmpty() && value in known) result.add(value)
        }
        return result
    }

    /**
     * Переключает один источник.
     *
     * Выключенный источник включается (убирается из [disabled]), активный —
     * выключается. Последний активный источник выключить нельзя: туннелю нужна
     * хотя бы одна подписка, поэтому возвращается `null` — сигнал для UI откатить
     * тумблер и показать подсказку. Источник, которого нет в [all], ничего не меняет.
     */
    fun toggle(all: List<String>, disabled: Set<String>, source: String): Set<String>? {
        val value = source.trim()
        if (value.isEmpty() || value !in all) return disabled
        val result = linkedSetOf<String>()
        result.addAll(disabled)
        // Источник был выключен — включаем его, даже если других активных нет.
        if (result.remove(value)) return result
        if (activeSources(all, result).size <= 1) return null
        result.add(value)
        return result
    }

    /**
     * «Оставить только эту»: выбранная ссылка остаётся активной, все остальные
     * попадают в [disabled]. Ссылки, которой нет в [all], здесь нет — тогда
     * выключать нечего и набор остаётся пустым (включены все источники).
     */
    fun solo(all: List<String>, source: String): Set<String> {
        val value = source.trim()
        if (value.isEmpty() || value !in all) return emptySet()
        return all.filter { it != value }.toSet()
    }

    /** «Включить все»: выключенных источников нет. */
    fun enableAll(): Set<String> = emptySet()

    /** Набор выключенных источников → JSON-массив строк (для prefs и бэкапа). */
    fun serializeDisabled(disabled: Collection<String>): String {
        val array = JSONArray()
        for (source in disabled) {
            val value = source.trim()
            if (value.isNotEmpty()) array.put(value)
        }
        return array.toString()
    }

    /**
     * JSON-массив из prefs/бэкапа → набор выключенных источников.
     * `null`, пустая строка и битый JSON дают пустой набор: включать все источники
     * безопаснее, чем случайно отключить их из-за повреждённой записи.
     */
    fun parseDisabled(raw: String?): Set<String> {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty() || !text.startsWith("[")) return emptySet()
        return try {
            val array = JSONArray(text)
            val result = linkedSetOf<String>()
            for (i in 0 until array.length()) {
                val value = array.optString(i, "").trim()
                if (value.isNotEmpty()) result.add(value)
            }
            result
        } catch (_: Exception) {
            emptySet()
        }
    }

    /**
     * Активный набор не изменился? Нужно, чтобы не сбрасывать кэш конфига зря:
     * `KEY_FORCE_REFRESH` выставляется только при реальной смене того, что качается.
     */
    fun sameActiveSources(
        allA: List<String>,
        disabledA: Set<String>,
        allB: List<String>,
        disabledB: Set<String>
    ): Boolean = activeSources(allA, disabledA) == activeSources(allB, disabledB)
}
