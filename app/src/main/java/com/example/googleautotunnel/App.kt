package com.example.googleautotunnel

import android.app.Application

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        // Инициализируем логи до старта сервисов и активити.
        AppLog.init(this)
    }
}
