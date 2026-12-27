package com.example.googleautotunnel

/**
 * Тема оформления приложения: как в [SplitMode] и [NotificationStyle], значение живёт
 * в prefs строкой и нормализуется здесь.
 *
 *  - [SYSTEM] — как в системе (по умолчанию): пользователь ничего не выбирал;
 *  - [LIGHT] / [DARK] — принудительно светлая или тёмная тема.
 *
 * Всё неизвестное (`null`, пустая строка, старое значение бэкапа) сводится к [SYSTEM]:
 * приложение не должно внезапно «переодеваться» из-за битого импорта.
 *
 * Без Android API — покрыто JVM-тестом [AppThemeModeTest].
 */
object AppThemeMode {

    const val SYSTEM = "system"
    const val LIGHT = "light"
    const val DARK = "dark"

    /** Тема по умолчанию — системная. */
    const val DEFAULT = SYSTEM

    /** Приводит сохранённое значение к одной из трёх тем. */
    fun normalize(raw: String?): String {
        val value = raw?.trim()?.lowercase() ?: return DEFAULT
        return when (value) {
            LIGHT -> LIGHT
            DARK -> DARK
            else -> SYSTEM
        }
    }

    fun isSystem(raw: String?): Boolean = normalize(raw) == SYSTEM

    fun isLight(raw: String?): Boolean = normalize(raw) == LIGHT

    fun isDark(raw: String?): Boolean = normalize(raw) == DARK
}
