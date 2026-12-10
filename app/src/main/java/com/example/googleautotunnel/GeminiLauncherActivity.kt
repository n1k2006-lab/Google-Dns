package com.example.googleautotunnel

import android.app.Activity
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.widget.Toast

class GeminiLauncherActivity : Activity() {

    companion object {
        private const val TAG = "GeminiLauncher"
        private const val REQ_VPN = 2001
        private const val GEMINI_PKG = "com.google.android.apps.bard"
        private const val GOOGLE_PKG = "com.google.android.googlequicksearchbox"
        /** Сколько ждём готовности туннеля, прежде чем открыть Gemini «как есть». */
        private const val READY_TIMEOUT_MS = 7000L
        private const val READY_POLL_MS = 150L
        /** Пауза после готовности TUN: маршруты должны устаканиться. */
        private const val ROUTES_SETTLE_MS = 350L
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Пишем в файл логов: действие часто запускается ярлыком/плиткой и падает без следов.
        AppLog.init(applicationContext)

        val prep = VpnService.prepare(this)
        if (prep != null) {
            AppLog.i(TAG, "Нет VPN-разрешения — показываем системный запрос")
            @Suppress("DEPRECATION")
            startActivityForResult(prep, REQ_VPN)
        } else {
            startVpnAndLaunchGemini()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_VPN && resultCode == RESULT_OK) {
            AppLog.i(TAG, "VPN-разрешение выдано пользователем")
            startVpnAndLaunchGemini()
        } else {
            // Toast через applicationContext: Activity может быть уже уничтожена.
            AppLog.w(TAG, "VPN-разрешение не выдано (resultCode=$resultCode)")
            Toast.makeText(applicationContext, "Нужно VPN-разрешение", Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    /**
     * Запускает туннель и открывает Gemini.
     *
     * Всё, что делает поток [Thread], привязано к `applicationContext`: Activity может быть
     * уже уничтожена (пользователь ушёл из ярлыка), и тогда Toast/startActivity через `this`
     * молча терялись. Проверка `isFinishing || isDestroyed` в runOnUiThread не даёт открыть
     * приложение из завершающейся Activity.
     */
    private fun startVpnAndLaunchGemini() {
        val appContext = applicationContext
        val alreadyReady = TunnelVpnService.isReady
        if (alreadyReady) {
            AppLog.i(TAG, "Туннель уже готов — открываем Gemini без ожидания")
        } else {
            AppLog.i(TAG, "Запускаем TunnelVpnService (ACTION_START) перед открытием Gemini")
            Toast.makeText(appContext, "Подключаю Gemini VPN...", Toast.LENGTH_SHORT).show()
            val intent = Intent(this, TunnelVpnService::class.java).apply {
                action = TunnelVpnService.ACTION_START
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(intent)
                } else {
                    startService(intent)
                }
            } catch (e: Exception) {
                AppLog.e(TAG, "Не удалось запустить TunnelVpnService", e)
            }
        }

        Thread {
            if (!alreadyReady) {
                AppLog.i(TAG, "Ожидаем готовности TunnelVpnService.isReady (до $READY_TIMEOUT_MS мс)")
                val deadline = System.currentTimeMillis() + READY_TIMEOUT_MS
                while (!TunnelVpnService.isReady && System.currentTimeMillis() < deadline) {
                    Thread.sleep(READY_POLL_MS)
                }
                if (TunnelVpnService.isReady) {
                    AppLog.i(TAG, "Туннель готов, ждём стабилизации маршрутов")
                    // Небольшая пауза, чтобы маршруты TUN устаканились
                    Thread.sleep(ROUTES_SETTLE_MS)
                } else {
                    AppLog.w(TAG, "Туннель не стал готовым за $READY_TIMEOUT_MS мс — открываем как есть")
                }
            }

            runOnUiThread {
                if (isFinishing || isDestroyed) {
                    // Activity уже закрывается: запуск приложения отсюда не сработает.
                    AppLog.w(TAG, "Activity завершается — открытие Gemini отменено")
                    return@runOnUiThread
                }

                val geminiIntent = packageManager.getLaunchIntentForPackage(GEMINI_PKG)
                val launchIntent = geminiIntent
                    ?: packageManager.getLaunchIntentForPackage(GOOGLE_PKG)

                if (launchIntent == null) {
                    AppLog.w(TAG, "Ни $GEMINI_PKG, ни $GOOGLE_PKG не установлены")
                    Toast.makeText(appContext, "Приложение Gemini не найдено", Toast.LENGTH_SHORT).show()
                } else {
                    val pkg = if (geminiIntent != null) GEMINI_PKG else GOOGLE_PKG
                    AppLog.i(TAG, "Открываем целевое приложение: $pkg")
                    launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    try {
                        // applicationContext + FLAG_ACTIVITY_NEW_TASK: не зависим от жизненного цикла Activity.
                        appContext.startActivity(launchIntent)
                    } catch (e: Exception) {
                        AppLog.e(TAG, "Не удалось открыть $pkg", e)
                        Toast.makeText(
                            appContext,
                            "Не удалось открыть приложение: ${e.message}",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
                finish()
            }
        }.start()
    }
}
