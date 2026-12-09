package com.example.googleautotunnel
import android.view.View
import java.io.File
import android.widget.CheckBox
import android.text.TextWatcher
import android.text.Editable
import android.app.AlertDialog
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

    companion object {
        private const val CLASH_API = "http://127.0.0.1:9090"
    }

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
        window.decorView.post {
            setupStopModeSelector()
            setupExtraControls()
        }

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
            text = "Ссылка на подписку (http/https) или один ключ vless://:"
            textSize = 15f
            setPadding(0, 24, 0, 0)
        }

        val proxyInput = EditText(this).apply {
            hint = "https://.../sub.txt или vless://uuid@host:443?...#Название"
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

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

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
            if (pm.isIgnoringBatteryOptimizations(packageName)) return
            // Спрашиваем один раз: иначе диалог вылезает при каждом запуске приложения.
            if (Prefs.wasBatteryPromptShown(this)) return
            try {
                val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:$packageName")
                }
                startActivity(intent)
                Prefs.markBatteryPromptShown(this)
            } catch (e: Exception) {
                try {
                    startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                    Prefs.markBatteryPromptShown(this)
                } catch (_: Exception) {}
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

    private fun findVerticalContainer(view: View): LinearLayout? {
        if (view is LinearLayout && view.orientation == LinearLayout.VERTICAL) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                val found = findVerticalContainer(view.getChildAt(i))
                if (found != null) return found
            }
        }
        return null
    }

    private fun hideLegacyViews(view: View) {
        if (view is TextView) {
            val t = view.text?.toString() ?: ""
            // Прячем только переключатель режимов (встроенный движок теперь основной),
            // кнопка включения спецвозможностей должна оставаться доступной.
            if (t.startsWith("Контроллер v2rayNG") ||
                t.startsWith("Встроенный TunnelVpnService") ||
                t.startsWith("Режим работы:")
            ) {
                view.visibility = View.GONE
            }
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                hideLegacyViews(view.getChildAt(i))
            }
        }
    }

    private fun findPackagesEditText(view: View): EditText? {
        if (view is EditText) {
            val t = view.text?.toString() ?: ""
            if (t.contains("com.google.") || (!t.startsWith("http") && !t.startsWith("vless"))) {
                return view
            }
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                val found = findPackagesEditText(view.getChildAt(i))
                if (found != null) return found
            }
        }
        return null
    }

    private fun findSaveButton(view: View): Button? {
        if (view is Button && view.text?.toString()?.contains("СОХРАНИТЬ", ignoreCase = true) == true) {
            return view
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                val found = findSaveButton(view.getChildAt(i))
                if (found != null) return found
            }
        }
        return null
    }

    private fun setupExtraControls() {
        val root = findViewById<ViewGroup>(android.R.id.content) ?: return
        hideLegacyViews(root)

        val container = findVerticalContainer(root) ?: return

        val btnPickApps = Button(this).apply {
            text = "ВЫБРАТЬ ПРИЛОЖЕНИЯ (ГАЛОЧКАМИ)"
            setOnClickListener { showAppPickerDialog(root) }
        }

        val btnRefreshNodes = Button(this).apply {
            text = "ОБНОВИТЬ БАЗУ СЕРВЕРОВ СЕЙЧАС"
            setOnClickListener {
                File(filesDir, TunnelVpnService.CACHE_FILE_NAME).delete()
                getSharedPreferences(TunnelVpnService.PREFS_NAME, MODE_PRIVATE)
                    .edit()
                    .remove("last_node")
                    .apply()
                Toast.makeText(this@MainActivity, "Кэш серверов очищен. Перезапустите VPN.", Toast.LENGTH_SHORT).show()
                if (TunnelVpnService.isRunning) {
                    startService(Intent(this@MainActivity, TunnelVpnService::class.java).apply {
                        action = TunnelVpnService.ACTION_STOP
                    })
                }
            }
        }

        val btnPickServer = Button(this).apply {
            text = "ВЫБРАТЬ СЕРВЕР"
            setOnClickListener { showServerPickerDialog() }
        }

        container.addView(btnPickServer)
        container.addView(btnPickApps)
        container.addView(btnRefreshNodes)
        setupProControls(root, container)
    }

    private fun showServerPickerDialog() {
        if (!TunnelVpnService.isRunning) {
            Toast.makeText(this, "Сначала запустите туннель (Тест встроенного VPN)", Toast.LENGTH_LONG).show()
            return
        }

        val prefs = getSharedPreferences(TunnelVpnService.PREFS_NAME, MODE_PRIVATE)
        val favorite = prefs.getString(TunnelVpnService.KEY_FAVORITE_NODE, "") ?: ""

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 16, 32, 16)
        }

        val searchBox = EditText(this).apply {
            hint = "Поиск сервера (страна, код)..."
        }
        container.addView(searchBox)

        val listLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val scroll = ScrollView(this).apply {
            addView(listLayout)
        }
        container.addView(scroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(360)
        ))

        // (name, label, delayMs)
        val servers = mutableListOf<Triple<String, String, Int>>()
        var currentName = ""
        var loaded = false
        var pinging = false
        var dialogRef: AlertDialog? = null

        fun renderList(query: String) {
            listLayout.removeAllViews()
            val q = query.trim().lowercase()
            for ((name, label, delay) in servers) {
                if (q.isNotEmpty() && !label.lowercase().contains(q) && !name.lowercase().contains(q)) continue
                val isCurrent = name == currentName
                val isFav = name == favorite
                val prefix = when {
                    isCurrent && isFav -> "▶ ⭐ "
                    isCurrent -> "▶ "
                    isFav -> "⭐ "
                    else -> "     "
                }
                val delayStr = if (delay > 0) " · ${delay} мс" else ""
                val tv = TextView(this).apply {
                    text = "$prefix$label$delayStr"
                    textSize = 16f
                    setPadding(16, 28, 16, 28)
                    setOnClickListener {
                        val intent = Intent(this@MainActivity, TunnelVpnService::class.java).apply {
                            action = TunnelVpnService.ACTION_SELECT_SERVER
                            putExtra(TunnelVpnService.EXTRA_SERVER_NAME, name)
                        }
                        startService(intent)
                        Toast.makeText(this@MainActivity, "Переключение на $label", Toast.LENGTH_SHORT).show()
                        dialogRef?.dismiss()
                    }
                }
                listLayout.addView(tv)
            }
        }

        fun loadServers() {
            Thread {
                val result = mutableListOf<Triple<String, String, Int>>()
                var cur = ""
                try {
                    val conn = (java.net.URL("$CLASH_API/proxies").openConnection()
                        as java.net.HttpURLConnection).apply {
                        connectTimeout = 2500
                        readTimeout = 2500
                        requestMethod = "GET"
                        setRequestProperty(
                            "Authorization",
                            "Bearer " + Prefs.getClashSecret(this@MainActivity)
                        )
                    }
                    if (conn.responseCode in 200..299) {
                        val body = conn.inputStream.bufferedReader().use { it.readText() }
                        val proxies = org.json.JSONObject(body).optJSONObject("proxies")
                        val group = proxies?.optJSONObject("proxy")
                        val all = group?.optJSONArray("all")
                        if (group != null && all != null) {
                            cur = group.optString("now", "")
                            if (cur == "auto") {
                                cur = proxies?.optJSONObject("auto")?.optString("now", "") ?: ""
                            }
                            for (i in 0 until all.length()) {
                                val name = all.optString(i, "")
                                if (name.isEmpty() || name == "auto") continue
                                val nodeObj = proxies?.optJSONObject(name)
                                val delay = nodeObj?.optJSONArray("history")?.let { h ->
                                    if (h.length() == 0) -1 else h.optJSONObject(h.length() - 1)?.optInt("delay", 0) ?: 0
                                } ?: -1
                                result.add(Triple(name, nodeLabel(name), delay))
                            }
                        }
                    }
                } catch (e: Exception) {
                    runOnUiThread {
                        Toast.makeText(this@MainActivity, "Не удалось получить список: ${e.message}", Toast.LENGTH_LONG).show()
                    }
                }
                result.sortWith(compareBy({ it.first != cur }, { it.third <= 0 }, { it.third }))
                runOnUiThread {
                    servers.clear()
                    servers.addAll(result)
                    currentName = cur
                    loaded = true
                    renderList(searchBox.text?.toString() ?: "")
                    if (result.isEmpty()) {
                        Toast.makeText(this@MainActivity, "Список серверов пуст", Toast.LENGTH_SHORT).show()
                    }
                }
            }.start()
        }

        /**
         * Параллельно (по 5) спрашивает /proxies/{name}/delay у Clash API:
         * значения из истории urltest могут быть трёхминутной давности.
         */
        fun pingAllServers() {
            if (pinging || servers.isEmpty()) return
            pinging = true
            dialogRef?.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = false
            val snapshot = servers.map { it.first }
            Toast.makeText(
                this@MainActivity,
                "Проверяю пинги: ${snapshot.size} узлов",
                Toast.LENGTH_SHORT
            ).show()
            Thread {
                val delays = java.util.concurrent.ConcurrentHashMap<String, Int>()
                val pool = java.util.concurrent.Executors.newFixedThreadPool(5)
                for (name in snapshot) {
                    pool.execute { delays[name] = pingNode(name) }
                }
                pool.shutdown()
                try {
                    pool.awaitTermination(45, java.util.concurrent.TimeUnit.SECONDS)
                } catch (_: InterruptedException) {
                }
                runOnUiThread {
                    pinging = false
                    val updated = servers.map { (name, label, delay) ->
                        val fresh = delays[name] ?: -1
                        Triple(name, label, if (fresh > 0) fresh else delay)
                    }
                    servers.clear()
                    servers.addAll(
                        updated.sortedWith(
                            compareBy<Triple<String, String, Int>>(
                                { it.first != currentName },
                                { it.third <= 0 },
                                { it.third }
                            )
                        )
                    )
                    renderList(searchBox.text?.toString() ?: "")
                    dialogRef?.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = true
                    val alive = delays.count { it.value > 0 }
                    Toast.makeText(
                        this@MainActivity,
                        "Ответили $alive из ${snapshot.size}",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }.start()
        }

        searchBox.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (loaded) renderList(s?.toString() ?: "")
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        val dialog = AlertDialog.Builder(this)
            .setTitle("Выбор сервера")
            .setView(container)
            .setPositiveButton("Пинги", null)
            .setNeutralButton("Обновить", null)
            .setNegativeButton("Закрыть", null)
            .create()
        dialogRef = dialog
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { pingAllServers() }
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { loadServers() }
        }
        dialog.show()
        loadServers()
    }

    /** Задержка узла через Clash API; -1, если узел не ответил. */
    private fun pingNode(name: String): Int {
        return try {
            val encoded = java.net.URLEncoder.encode(name, "UTF-8")
            val conn = (java.net.URL(
                "$CLASH_API/proxies/$encoded/delay?timeout=2000" +
                    "&url=http://www.gstatic.com/generate_204"
            ).openConnection() as java.net.HttpURLConnection).apply {
                connectTimeout = 3000
                readTimeout = 3000
                requestMethod = "GET"
                setRequestProperty(
                    "Authorization",
                    "Bearer " + Prefs.getClashSecret(this@MainActivity)
                )
            }
            val code = conn.responseCode
            val body = if (code in 200..299) {
                conn.inputStream.bufferedReader().use { it.readText() }
            } else {
                null
            }
            conn.disconnect()
            if (body.isNullOrEmpty()) -1 else org.json.JSONObject(body).optInt("delay", -1)
        } catch (e: Exception) {
            -1
        }
    }

    private fun nodeLabel(nodeTag: String): String {
        val code = nodeTag.substringBefore("-").uppercase()
        val flags = mapOf(
            "PL" to "🇵🇱 Польша",
            "DE" to "🇩🇪 Германия",
            "NL" to "🇳🇱 Нидерланды",
            "FI" to "🇫🇮 Финляндия",
            "LT" to "🇱🇹 Литва",
            "SE" to "🇸🇪 Швеция",
            "FR" to "🇫🇷 Франция",
            "GB" to "🇬🇧 Великобритания",
            "US" to "🇺🇸 США",
            "EU" to "🇪🇺 Европа"
        )
        val country = flags[code] ?: "🌍 $code"
        return "$country · $nodeTag"
    }

    private fun showAppPickerDialog(root: ViewGroup) {
        val pkgInput = findPackagesEditText(root)
        val selected = (pkgInput?.text?.toString() ?: "")
            .lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toMutableSet()

        val pm = packageManager
        val apps = pm.getInstalledApplications(0)
            .filter { pm.getLaunchIntentForPackage(it.packageName) != null || it.packageName in selected }
            .map { it.packageName to pm.getApplicationLabel(it).toString() }
            .distinctBy { it.first }
            .sortedWith(compareByDescending<Pair<String, String>> { it.first in selected }.thenBy { it.second.lowercase() })

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 16, 32, 16)
        }

        val searchBox = EditText(this).apply {
            hint = "Поиск приложения..."
        }
        container.addView(searchBox)

        val listLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val scroll = ScrollView(this).apply {
            addView(listLayout)
        }
        container.addView(scroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(360)
        ))

        fun renderList(query: String) {
            listLayout.removeAllViews()
            val q = query.trim().lowercase()
            for ((pkg, label) in apps) {
                if (q.isNotEmpty() && !label.lowercase().contains(q) && !pkg.lowercase().contains(q)) continue
                val cb = CheckBox(this).apply {
                    text = "$label\n$pkg"
                    isChecked = pkg in selected
                    setOnCheckedChangeListener { _, isChecked ->
                        if (isChecked) selected.add(pkg) else selected.remove(pkg)
                    }
                }
                listLayout.addView(cb)
            }
        }

        renderList("")
        searchBox.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                renderList(s?.toString() ?: "")
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        AlertDialog.Builder(this)
            .setTitle("Приложения для туннеля")
            .setView(container)
            .setPositiveButton("Сохранить") { _, _ ->
                pkgInput?.setText(selected.joinToString("\n"))
                findSaveButton(root)?.performClick()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun setupProControls(root: ViewGroup, container: LinearLayout) {
        val prefs = getSharedPreferences(TunnelVpnService.PREFS_NAME, MODE_PRIVATE)

        val cbAdBlock = CheckBox(this).apply {
            text = "Блокировка рекламы (AdGuard DNS)"
            isChecked = prefs.getBoolean("adblock_dns", false)
            setOnCheckedChangeListener { _, checked ->
                prefs.edit().putBoolean("adblock_dns", checked).apply()
                Toast.makeText(
                    this@MainActivity,
                    if (checked) "AdGuard DNS включён (перезапустите VPN)" else "Обычный DNS (перезапустите VPN)",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

        val btnBackup = Button(this).apply {
            text = "ЭКСПОРТ / ИМПОРТ НАСТРОЕК (JSON)"
            setOnClickListener { showBackupDialog(root) }
        }

        val btnLogs = Button(this).apply {
            text = "ПОДЕЛИТЬСЯ ЛОГАМИ"
            setOnClickListener { shareLogs() }
        }

        container.addView(cbAdBlock)
        container.addView(btnBackup)
        container.addView(btnLogs)
    }

    private fun showBackupDialog(root: ViewGroup) {
        val prefs = getSharedPreferences(TunnelVpnService.PREFS_NAME, MODE_PRIVATE)
        val pkgInput = findPackagesEditText(root)

        val exportObj = org.json.JSONObject().apply {
            put("packages", pkgInput?.text?.toString() ?: "")
            put("proxy_uri", Prefs.getProxyUri(this@MainActivity))
            put("mode", Prefs.getMode(this@MainActivity))
            put("favorite_node", prefs.getString(TunnelVpnService.KEY_FAVORITE_NODE, "") ?: "")
            put("adblock_dns", prefs.getBoolean("adblock_dns", false))
            put("stop_mode", prefs.getString("stop_mode", "screen_off") ?: "screen_off")
        }

        val input = EditText(this).apply {
            setText(exportObj.toString(2))
            minLines = 6
            maxLines = 12
        }

        AlertDialog.Builder(this)
            .setTitle("Экспорт / Импорт (JSON)")
            .setView(input)
            .setNeutralButton("Копировать") { _, _ ->
                val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("vpn_backup", input.text.toString()))
                Toast.makeText(this, "Настройки скопированы", Toast.LENGTH_SHORT).show()
            }
            .setPositiveButton("Импортировать") { _, _ ->
                try {
                    val obj = org.json.JSONObject(input.text.toString())
                    val pkgs = obj.optString("packages", "")
                    if (pkgs.isNotEmpty()) {
                        pkgInput?.setText(pkgs)
                        findSaveButton(root)?.performClick()
                    }
                    val proxy = obj.optString("proxy_uri", "")
                    if (proxy.isNotEmpty()) Prefs.setProxyUri(this@MainActivity, proxy)
                    val mode = obj.optString("mode", "")
                    if (mode.isNotEmpty()) Prefs.setMode(this@MainActivity, mode)
                    prefs.edit()
                        .putString(TunnelVpnService.KEY_FAVORITE_NODE, obj.optString("favorite_node", ""))
                        .putBoolean("adblock_dns", obj.optBoolean("adblock_dns", false))
                        .putString("stop_mode", obj.optString("stop_mode", "screen_off"))
                        .apply()
                    File(filesDir, TunnelVpnService.CACHE_FILE_NAME).delete()
                    updateStatus()
                    Toast.makeText(this, "Настройки восстановлены", Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    Toast.makeText(this, "Ошибка JSON: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    /** Отдаёт логи через «Поделиться»: logcat стороннему приложению недоступен. */
    private fun shareLogs() {
        val dump = AppLog.dump()
        if (dump.isBlank()) {
            Toast.makeText(this, "Логов пока нет", Toast.LENGTH_SHORT).show()
            return
        }
        val report = buildString {
            append("Google Auto-Tunnel")
            try {
                val info = packageManager.getPackageInfo(packageName, 0)
                append(' ').append(info.versionName)
                append(" (").append(
                    androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(info)
                )
                append(')')
            } catch (_: Exception) {
            }
            append(" · Android ").append(Build.VERSION.RELEASE)
            append(" (API ").append(Build.VERSION.SDK_INT).append(')')
            append(" · ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
            append('\n')
            append("VPN: ").append(if (TunnelVpnService.isRunning) "ON" else "OFF")
            append(" · режим: ").append(Prefs.getMode(this@MainActivity))
            append(" · автостоп: ").append(
                getSharedPreferences(TunnelVpnService.PREFS_NAME, MODE_PRIVATE)
                    .getString(
                        TunnelVpnService.KEY_STOP_MODE,
                        TunnelVpnService.MODE_SCREEN_OFF
                    ) ?: TunnelVpnService.MODE_SCREEN_OFF
            )
            append("\n\n")
            append(dump)
        }
        val share = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Google Auto-Tunnel logs")
            putExtra(Intent.EXTRA_TEXT, report)
        }
        try {
            startActivity(Intent.createChooser(share, "Поделиться логами"))
        } catch (e: Exception) {
            val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                as android.content.ClipboardManager
            cm.setPrimaryClip(
                android.content.ClipData.newPlainText("google_auto_tunnel_logs", report)
            )
            Toast.makeText(this, "Логи скопированы в буфер", Toast.LENGTH_SHORT).show()
        }
    }
}


