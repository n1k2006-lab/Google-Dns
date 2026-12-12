package com.example.googleautotunnel

/**
 * Режим Split Tunneling: кого именно пускает через туннель.
 *
 * Раньше выбор приложений всегда означал «только эти приложения» (allow-list),
 * и чтобы пустить через VPN «весь телефон, кроме пары банковских приложений»,
 * приходилось отмечать всё вручную. Теперь режим хранится рядом со списком:
 *  - [INCLUDE] — через VPN идут только отмеченные приложения (по умолчанию);
 *  - [EXCLUDE] — через VPN идёт весь телефон, кроме отмеченных.
 *
 * Класс не зависит от Android API: нормализация значения (старые версии,
 * битые бэкапы, `null`) проверяется JVM-тестом [SplitModeTest].
 */
object SplitMode {

    /** Только выбранные приложения (allow-list) — поведение по умолчанию. */
    const val INCLUDE = "include"

    /** Весь телефон, кроме выбранных приложений (deny-list). */
    const val EXCLUDE = "exclude"

    const val DEFAULT = INCLUDE

    /**
     * Приводит сохранённое значение к одному из двух режимов.
     * Всё неизвестное (`null`, пустая строка, опечатка) — безопасный [INCLUDE]:
     * fail-closed лучше, чем неожиданно завернуть весь телефон в VPN.
     */
    fun normalize(raw: String?): String {
        val value = raw?.trim()?.lowercase() ?: return DEFAULT
        return if (value == EXCLUDE) EXCLUDE else INCLUDE
    }

    fun isInclude(raw: String?): Boolean = normalize(raw) == INCLUDE

    fun isExclude(raw: String?): Boolean = normalize(raw) == EXCLUDE
}
