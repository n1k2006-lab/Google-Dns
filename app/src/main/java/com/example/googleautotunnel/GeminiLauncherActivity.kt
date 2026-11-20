package com.example.googleautotunnel

import android.app.Activity
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.widget.Toast

class GeminiLauncherActivity : Activity() {

    companion object {
        private const val REQ_VPN = 2001
        private const val GEMINI_PKG = "com.google.android.apps.bard"
        private const val GOOGLE_PKG = "com.google.android.googlequicksearchbox"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prep = VpnService.prepare(this)
        if (prep != null) {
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
            startVpnAndLaunchGemini()
        } else {
            Toast.makeText(this, "Нужно VPN-разрешение", Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    private fun startVpnAndLaunchGemini() {
        val alreadyReady = TunnelVpnService.isReady
        if (!alreadyReady) {
            Toast.makeText(applicationContext, "Подключаю Gemini VPN...", Toast.LENGTH_SHORT).show()
            val intent = Intent(this, TunnelVpnService::class.java).apply {
                action = TunnelVpnService.ACTION_START
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
        }

        Thread {
            if (!alreadyReady) {
                val deadline = System.currentTimeMillis() + 7000L
                while (!TunnelVpnService.isReady && System.currentTimeMillis() < deadline) {
                    Thread.sleep(150)
                }
                // Небольшая пауза, чтобы маршруты TUN устаканились
                if (TunnelVpnService.isReady) {
                    Thread.sleep(350)
                }
            }

            runOnUiThread {
                val launchIntent = packageManager.getLaunchIntentForPackage(GEMINI_PKG)
                    ?: packageManager.getLaunchIntentForPackage(GOOGLE_PKG)

                if (launchIntent != null) {
                    launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(launchIntent)
                } else {
                    Toast.makeText(applicationContext, "Приложение Gemini не найдено", Toast.LENGTH_SHORT).show()
                }
                finish()
            }
        }.start()
    }
}
