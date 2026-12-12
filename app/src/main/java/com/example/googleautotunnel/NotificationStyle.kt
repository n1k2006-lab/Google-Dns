package com.example.googleautotunnel

/**
 * Стиль постоянного уведомления VPN-сервиса.
 *
 *  - [MINIMAL] («Невидимое»): канал `IMPORTANCE_MIN` (без иконки в верхней строке),
 *    без обновления скорости, только страна/пинг, тег узла и кнопка «Остановить».
 *  - [COMPACT] («Минимализм», по умолчанию): канал `IMPORTANCE_MIN` (без иконки в верхней
 *    строке), страна + пинг + иконка Gemini в заголовке, скорость только при наличии
 *    трафика (в простое строка пустая и уведомление не дёргается), две кнопки «Сменить» / «Стоп».
 *  - [DETAILED] («Подробное»): канал `IMPORTANCE_LOW`, развёрнутый статус, скорость/пинг
 *    и три кнопки («Выбрать сервер», «Сменить сервер», «Остановить»).
 *
 * Класс не зависит от Android API: нормализация значения (старые версии, битые бэкапы,
 * `null`) проверяется JVM-тестом [NotificationStyleTest], как и у [SplitMode].
 */
object NotificationStyle {

    /** «Невидимое»: минимум текста, одна кнопка. */
    const val MINIMAL = "minimal"

    /** «Минимализм» — поведение по умолчанию. */
    const val COMPACT = "compact"

    /** «Подробное»: полный статус, скорость и три кнопки. */
    const val DETAILED = "detailed"

    const val DEFAULT = COMPACT

    /**
     * Приводит сохранённое значение к одному из трёх стилей.
     * Всё неизвестное (`null`, пустая строка, опечатка) — безопасный [COMPACT]:
     * он не шумит второй иконкой и не теряет кнопки управления.
     */
    fun normalize(raw: String?): String = when (raw?.trim()?.lowercase()) {
        MINIMAL -> MINIMAL
        DETAILED -> DETAILED
        else -> COMPACT
    }

    fun isMinimal(raw: String?): Boolean = normalize(raw) == MINIMAL

    fun isCompact(raw: String?): Boolean = normalize(raw) == COMPACT

    fun isDetailed(raw: String?): Boolean = normalize(raw) == DETAILED
}
