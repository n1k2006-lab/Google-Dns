package com.example.googleautotunnel
import android.view.ViewGroup
import android.os.PowerManager
import android.net.Uri
import android.content.pm.PackageManager
import android.Manifest

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    private lateinit var statusText: TextView

    private val vpnPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        updateStatus()
        Toast.makeText(this, "Статус VPN-разрешения обновлён", Toast.LENGTH_SHORT).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestNotificationPermissionIfNeeded()
        requestIgnoreBatteryOptimizationIfNeeded()
        window.decorView.post { setupStopModeSelector() }

        val scroll = ScrollView(this)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 80, 48, 80)
        }

        val title = TextView(this).apply {
            text = "Google Auto-Tunnel"
            textSize = 24f
            setPadding(0, 0, 0, 24)
        }

        statusText = TextView(this).apply {
            textSize = 14f
            setPadding(0, 0, 0, 32)
        }

        val modeLabel = TextView(this).apply {
            text = "Режим работы:"
            textSize = 16f
            setPadding(0, 0, 0, 8)
        }

        val rbV2ray = RadioButton(this).apply {
            id = 101
            text = "Контроллер v2rayNG (рекомендуется для старта)"
        }
        val rbBuiltin = RadioButton(this).apply {
            id = 102
            text = "Встроенный TunnelVpnService (под libbox.aar)"
        }

        val radioGroup = RadioGroup(this).apply {
            addView(rbV2ray)
            addView(rbBuiltin)
            check(if (Prefs.getMode(this@MainActivity) == Prefs.MODE_V2RAYNG) 101 else 102)
            setPadding(0, 0, 0, 24)
        }

        val pkgLabel = TextView(this).apply {
            text = "Пакеты для авто-туннеля (по одному на строку):"
            textSize = 15f
        }

        val pkgInput = EditText(this).apply {
            setText(Prefs.getTargetPackages(this@MainActivity).joinToString("\n"))
            minLines = 3
        }

        val proxyLabel = TextView(this).apply {
            text = "Ссылка прокси (vless:// или socks5:// для встроенного движка):"
            textSize = 15f
            setPadding(0, 24, 0, 0)
        }

        val proxyInput = EditText(this).apply {
            hint = "vless://... или socks5://user:pass@ip:port"
            setText(Prefs.getProxyUri(this@MainActivity))
        }

        val saveBtn = Button(this).apply {
            text = "Сохранить настройки"
            setOnClickListener {
                val mode = if (radioGroup.checkedRadioButtonId == 101) {
                    Prefs.MODE_V2RAYNG
                } else {
                    Prefs.MODE_BUILTIN
                }
                Prefs.setMode(this@MainActivity, mode)
                Prefs.setTargetPackages(this@MainActivity, pkgInput.text.toString())
                Prefs.setProxyUri(this@MainActivity, proxyInput.text.toString())
                Toast.makeText(this@MainActivity, "Настройки сохранены", Toast.LENGTH_SHORT).show()
                updateStatus()
            }
        }

        val accBtn = Button(this).apply {
            text = "1. Включить в Спецвозможностях"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }

        val vpnBtn = Button(this).apply {
            text = "2. Выдать разрешение VPN"
            setOnClickListener {
                val intent = VpnService.prepare(this@MainActivity)
                if (intent != null) {
                    vpnPermissionLauncher.launch(intent)
                } else {
                    Toast.makeText(this@MainActivity, "VPN-разрешение уже выдано", Toast.LENGTH_SHORT).show()
                }
            }
        }

        val testBtn = Button(this).apply {
            text = "Тест встроенного VPN (Вкл / Выкл)"
            setOnClickListener {
                val intent = Intent(this@MainActivity, TunnelVpnService::class.java).apply {
                    action = if (TunnelVpnService.isRunning) {
                        TunnelVpnService.ACTION_STOP
                    } else {
                        TunnelVpnService.ACTION_START
                    }
                }
                if (!TunnelVpnService.isRunning && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(intent)
                } else {
                    startService(intent)
                }
                window.decorView.postDelayed({ updateStatus() }, 400)
            }
        }

        layout.addView(title)
        layout.addView(statusText)
        layout.addView(modeLabel)
        layout.addView(radioGroup)
        layout.addView(pkgLabel)
        layout.addView(pkgInput)
        layout.addView(proxyLabel)
        layout.addView(proxyInput)
        layout.addView(saveBtn)
        layout.addView(accBtn)
        layout.addView(vpnBtn)
        layout.addView(testBtn)

        scroll.addView(layout)
        setContentView(scroll)
    }

    override fun onResume() {
        super.onResume()
        updateStatus()
    }

    private fun isAccessibilityEnabled(): Boolean {
        val am = getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        val enabled = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        return enabled.any { it.resolveInfo.serviceInfo.packageName == packageName }
    }

    private fun updateStatus() {
        val accStatus = if (isAccessibilityEnabled()) "ВКЛ" else "ВЫКЛ"
        val vpnPerm = if (VpnService.prepare(this) == null) "ВЫДАНО" else "НЕТ"
        val vpnState = if (TunnelVpnService.isRunning) "АКТИВЕН" else "ОСТАНОВЛЕН"
        statusText.text = "Спецвозможности: $accStatus\nVPN-разрешение: $vpnPerm\nВстроенный TUN: $vpnState"
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1002)
            }
        }
    }

    private fun requestIgnoreBatteryOptimizationIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val pm = getSystemService(POWER_SERVICE) as? PowerManager ?: return
            if (!pm.isIgnoringBatteryOptimizations(packageName)) {
                try {
                    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = Uri.parse("package:$packageName")
                    }
                    startActivity(intent)
                } catch (e: Exception) {
                    try {
                        startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                    } catch (_: Exception) {}
                }
            }
        }
    }

    private fun findFirstLinearLayout(view: ViewGroup): LinearLayout? {
        if (view is LinearLayout && view.orientation == LinearLayout.VERTICAL) return view
        for (i in 0 until view.childCount) {
            val child = view.getChildAt(i)
            if (child is ViewGroup) {
                val found = findFirstLinearLayout(child)
                if (found != null) return found
            }
        }
        return null
    }

    private fun setupStopModeSelector() {
        val root = findViewById<ViewGroup>(android.R.id.content) ?: return
        val container = findFirstLinearLayout(root) ?: return

        val prefs = getSharedPreferences(TunnelVpnService.PREFS_NAME, MODE_PRIVATE)
        val currentMode = prefs.getString(
            TunnelVpnService.KEY_STOP_MODE,
            TunnelVpnService.MODE_SCREEN_OFF
        ) ?: TunnelVpnService.MODE_SCREEN_OFF

        val title = TextView(this).apply {
            text = "Автоотключение VPN:"
            textSize = 15f
            setPadding(0, 32, 0, 8)
        }

        val rbScreenOff = RadioButton(this).apply {
            id = 2001
            text = "При блокировке экрана (60 сек)"
        }
        val rbIdle = RadioButton(this).apply {
            id = 2002
            text = "При простое трафика (3 мин)"
        }
        val rbManual = RadioButton(this).apply {
            id = 2003
            text = "Только вручную (кнопка в шторке)"
        }

        val group = RadioGroup(this).apply {
            orientation = RadioGroup.VERTICAL
            addView(rbScreenOff)
            addView(rbIdle)
            addView(rbManual)
            check(
                when (currentMode) {
                    TunnelVpnService.MODE_IDLE -> rbIdle.id
                    TunnelVpnService.MODE_MANUAL -> rbManual.id
                    else -> rbScreenOff.id
                }
            )
            setOnCheckedChangeListener { _, checkedId ->
                val mode = when (checkedId) {
                    rbIdle.id -> TunnelVpnService.MODE_IDLE
                    rbManual.id -> TunnelVpnService.MODE_MANUAL
                    else -> TunnelVpnService.MODE_SCREEN_OFF
                }
                prefs.edit().putString(TunnelVpnService.KEY_STOP_MODE, mode).apply()
                if (TunnelVpnService.isRunning) {
                    val intent = Intent(this@MainActivity, TunnelVpnService::class.java).apply {
                        action = TunnelVpnService.ACTION_UPDATE_MODE
                    }
                    startService(intent)
                }
            }
        }

        container.addView(title)
        container.addView(group)
    }
}
