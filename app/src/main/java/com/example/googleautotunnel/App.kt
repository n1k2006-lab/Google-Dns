package com.example.googleautotunnel

import android.app.Application
import android.content.Context
import androidx.appcompat.app.AppCompatDelegate

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        // Инициализируем логи до старта сервисов и активити.
        AppLog.init(this)
        // Тема применяется до создания первой Activity: иначе первый кадр
        // успевал мигнуть светлым при сохранённой тёмной теме.
        applyNightMode(this)
    }
}

/**
 * Применяет сохранённую тему ко всему приложению ([AppThemeMode] → AppCompatDelegate).
 *
 * Вызывается при старте процесса и сразу после смены темы в настройках: у
 * `AppCompatDelegate.setDefaultNightMode` пересоздание Activity происходит само,
 * поэтому вручную `recreate()` здесь не нужен.
 */
fun applyNightMode(context: Context) {
    AppCompatDelegate.setDefaultNightMode(
        when (AppThemeMode.normalize(Prefs.getThemeMode(context))) {
            AppThemeMode.LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
            AppThemeMode.DARK -> AppCompatDelegate.MODE_NIGHT_YES
            else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        }
    )
}
