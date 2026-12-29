package com.example.googleautotunnel

/**
 * Стиль прозрачности приложения («Стекло»): как в [AppThemeMode] и [NotificationStyle],
 * значение живёт в prefs строкой и нормализуется здесь.
 *
 *  - [OFF] — по умолчанию: плотный фон Material 3, визуал приложения не меняется;
 *  - [GRADIENT] — полупрозрачные карточки поверх встроенного градиента со свечением
 *    цвета фазы туннеля (см. [GlassBackgroundDrawable]);
 *  - [WALLPAPER] — карточки поверх обоев рабочего стола (системный blur на Android 12+).
 *
 * Всё неизвестное (`null`, пустая строка, старое значение бэкапа) сводится к [OFF]:
 * битый импорт не должен внезапно «размывать» интерфейс.
 *
 * Без Android API — покрыто JVM-тестом [GlassModeTest].
 */
object GlassMode {

    const val OFF = "off"
    const val GRADIENT = "gradient"
    const val WALLPAPER = "wallpaper"

    /** Прозрачность по умолчанию — выключена. */
    const val DEFAULT = OFF

    /**
     * Мягкая прозрачность активной карточки в списках (200/255 ≈ 78 %): строка
     * сохраняет зелёную подсветку и обводку, но не выглядит плотной «заплаткой»
     * на стеклянном фоне. Используется ServerAdapter, SmartDnsAdapter и AppPickerAdapter.
     */
    const val ACTIVE_CARD_ALPHA = 200

    /** Приводит сохранённое значение к одному из трёх режимов. */
    fun normalize(raw: String?): String {
        val value = raw?.trim()?.lowercase() ?: return DEFAULT
        return when (value) {
            GRADIENT -> GRADIENT
            WALLPAPER -> WALLPAPER
            else -> OFF
        }
    }

    /** Включён ли какой-либо стеклянный режим (GRADIENT или WALLPAPER). */
    fun isEnabled(raw: String?): Boolean = normalize(raw) != OFF

    fun isGradient(raw: String?): Boolean = normalize(raw) == GRADIENT

    fun isWallpaper(raw: String?): Boolean = normalize(raw) == WALLPAPER
}
