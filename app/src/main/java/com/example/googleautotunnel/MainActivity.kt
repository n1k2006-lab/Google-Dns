package com.example.googleautotunnel

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.accessibility.AccessibilityManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.example.googleautotunnel.databinding.ActivityMainBinding
import java.io.File

class MainActivity : AppCompatActivity() {

    companion object {
        private const val CLASH_API = "http://127.0.0.1:9090"
    }

    private lateinit var binding: ActivityMainBinding

    private val vpnPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        updateStatus()
        Toast.makeText(this, "Статус VPN-разрешения обновлён", Toast.LENGTH_SHORT).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        requestNotificationPermissionIfNeeded()
        requestIgnoreBatteryOptimizationIfNeeded()

        binding.packagesInput.setText(Prefs.getTargetPackages(this).joinToString("\n"))
        binding.proxyInput.setText(Prefs.getProxyUri(this))
        binding.adBlockCheckBox.isChecked = tunnelPrefs().getBoolean("adblock_dns", false)
        binding.pinNodeCheckBox.isChecked =
            tunnelPrefs().getBoolean(TunnelVpnService.KEY_PIN_NODE, false)
        binding.geminiOnlyCheckBox.isChecked =
            tunnelPrefs().getBoolean(TunnelVpnService.KEY_GEMINI_ONLY, true)
        binding.geminiStrictCheckBox.isChecked =
            tunnelPrefs().getBoolean(TunnelVpnService.KEY_GEMINI_STRICT, false)
        binding.geminiPageCheckCheckBox.isChecked =
            tunnelPrefs().getBoolean(TunnelVpnService.KEY_GEMINI_PAGE_CHECK, true)

        setupModeSelector()
        setupStopModeSelector()
        setupListeners()
    }

    override fun onResume() {
        super.onResume()
        updateStatus()
    }

    private fun tunnelPrefs() =
        getSharedPreferences(TunnelVpnService.PREFS_NAME, MODE_PRIVATE)

    private fun setupModeSelector() {
        val v2ray = Prefs.getMode(this) == Prefs.MODE_V2RAYNG
        binding.rbV2rayNg.isChecked = v2ray
        binding.rbBuiltin.isChecked = !v2ray
        binding.modeGroup.setOnCheckedChangeListener { _, checkedId ->
            Prefs.setMode(
                this,
                if (checkedId == R.id.rbV2rayNg) Prefs.MODE_V2RAYNG else Prefs.MODE_BUILTIN
            )
            updateStatus()
        }
    }

    private fun setupStopModeSelector() {
        val current = tunnelPrefs().getString(
            TunnelVpnService.KEY_STOP_MODE,
            TunnelVpnService.MODE_SCREEN_OFF
        ) ?: TunnelVpnService.MODE_SCREEN_OFF

        when (current) {
            TunnelVpnService.MODE_IDLE -> binding.rbStopIdle.isChecked = true
            TunnelVpnService.MODE_MANUAL -> binding.rbStopManual.isChecked = true
            else -> binding.rbStopScreenOff.isChecked = true
        }

        binding.stopModeGroup.setOnCheckedChangeListener { _, checkedId ->
            val mode = when (checkedId) {
                R.id.rbStopIdle -> TunnelVpnService.MODE_IDLE
                R.id.rbStopManual -> TunnelVpnService.MODE_MANUAL
                else -> TunnelVpnService.MODE_SCREEN_OFF
            }
            tunnelPrefs().edit().putString(TunnelVpnService.KEY_STOP_MODE, mode).apply()
            if (TunnelVpnService.isRunning) {
                startService(Intent(this, TunnelVpnService::class.java).apply {
                    action = TunnelVpnService.ACTION_UPDATE_MODE
                })
            }
        }
    }

    private fun setupListeners() {
        binding.saveButton.setOnClickListener { saveSettings() }

        binding.accessibilityButton.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        binding.vpnPermissionButton.setOnClickListener {
            val intent = VpnService.prepare(this)
            if (intent != null) {
                vpnPermissionLauncher.launch(intent)
            } else {
                Toast.makeText(this, "VPN-разрешение уже выдано", Toast.LENGTH_SHORT).show()
            }
        }

        binding.testVpnButton.setOnClickListener {
            val running = TunnelVpnService.isRunning
            val intent = Intent(this, TunnelVpnService::class.java).apply {
                action = if (running) TunnelVpnService.ACTION_STOP else TunnelVpnService.ACTION_START
            }
            if (!running && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
            binding.root.postDelayed({ updateStatus() }, 400)
        }

        binding.pickServerButton.setOnClickListener { showServerPickerDialog() }
        binding.pickAppsButton.setOnClickListener { showAppPickerDialog() }
        binding.refreshNodesButton.setOnClickListener { refreshNodeBase() }

        binding.geminiOnlyCheckBox.setOnCheckedChangeListener { _, checked ->
            tunnelPrefs().edit().putBoolean(TunnelVpnService.KEY_GEMINI_ONLY, checked).apply()
            Toast.makeText(
                this,
                if (checked) "Выбираем только серверы, где работает Gemini"
                else "Проверка региона Gemini выключена",
                Toast.LENGTH_SHORT
            ).show()
            if (checked) requestGeminiCheck()
        }

        binding.geminiCheckButton.setOnClickListener { requestGeminiCheck() }

        binding.geminiStrictCheckBox.setOnCheckedChangeListener { _, checked ->
            tunnelPrefs().edit().putBoolean(TunnelVpnService.KEY_GEMINI_STRICT, checked).apply()
            Toast.makeText(
                this,
                if (checked) "Строгий режим: нерабочий регион — сервер переключим сами"
                else "Мягкий режим: сервер не переключаем, только предупреждаем",
                Toast.LENGTH_LONG
            ).show()
            if (checked) requestGeminiCheck()
        }

        binding.geminiPageCheckCheckBox.setOnCheckedChangeListener { _, checked ->
            tunnelPrefs().edit().putBoolean(TunnelVpnService.KEY_GEMINI_PAGE_CHECK, checked).apply()
            Toast.makeText(
                this,
                if (checked) "Проверка через gemini.google.com включена"
                else "Проверка через gemini.google.com выключена (только регион IP)",
                Toast.LENGTH_SHORT
            ).show()
        }

        binding.trustNodeButton.setOnClickListener { trustCurrentNode() }

        binding.adBlockCheckBox.setOnCheckedChangeListener { _, checked ->
            tunnelPrefs().edit().putBoolean("adblock_dns", checked).apply()
            Toast.makeText(
                this,
                if (checked) "AdGuard DNS включён (перезапустите VPN)"
                else "Обычный DNS (перезапустите VPN)",
                Toast.LENGTH_SHORT
            ).show()
        }

        binding.backupButton.setOnClickListener { showBackupDialog() }
        binding.logsButton.setOnClickListener { shareLogs() }

        binding.pinNodeCheckBox.setOnCheckedChangeListener { _, checked ->
            tunnelPrefs().edit().putBoolean(TunnelVpnService.KEY_PIN_NODE, checked).apply()
            if (checked && TunnelVpnService.isRunning) {
                startService(Intent(this, TunnelVpnService::class.java).apply {
                    action = TunnelVpnService.ACTION_PIN_NODE
                })
            }
            Toast.makeText(
                this,
                if (checked) "Сервер закреплён: автопереключение отключено"
                else "Автопереключение включено",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun saveSettings() {
        Prefs.setMode(
            this,
            if (binding.rbV2rayNg.isChecked) Prefs.MODE_V2RAYNG else Prefs.MODE_BUILTIN
        )
        Prefs.setTargetPackages(this, binding.packagesInput.text.toString())
        val subscriptions = SubscriptionParser.splitSourceUrls(binding.proxyInput.text.toString())
        Prefs.setProxyUri(this, binding.proxyInput.text.toString())
        Toast.makeText(
            this,
            if (subscriptions.size > 1) "Настройки сохранены: подписок — ${subscriptions.size}"
            else "Настройки сохранены",
            Toast.LENGTH_SHORT
        ).show()
        updateStatus()
    }

    private fun refreshNodeBase() {
        File(filesDir, TunnelVpnService.CACHE_FILE_NAME).delete()
        tunnelPrefs().edit()
            .remove("last_node")
            // Теги узлов после обновления подписки укажут на другие IP — кэш стран невалиден.
            .remove(TunnelVpnService.KEY_NODE_COUNTRY_CACHE)
            .apply()
        Toast.makeText(this, "Кэш серверов очищен. Перезапустите VPN.", Toast.LENGTH_SHORT).show()
        if (TunnelVpnService.isRunning) {
            startService(Intent(this, TunnelVpnService::class.java).apply {
                action = TunnelVpnService.ACTION_STOP
            })
        }
    }

    /** Просит сервис проверить, с каких узлов открывается Gemini, и выбрать рабочий. */
    private fun requestGeminiCheck() {
        if (!TunnelVpnService.isRunning) {
            Toast.makeText(
                this,
                "Сначала запустите туннель (Тест встроенного VPN)",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        startService(Intent(this, TunnelVpnService::class.java).apply {
            action = TunnelVpnService.ACTION_VERIFY_GEMINI
        })
        Toast.makeText(
            this,
            "Проверяю регионы: мёртвые узлы отсеиваются, обычно 10–30 секунд",
            Toast.LENGTH_LONG
        ).show()
    }

    /** «✅ Gemini здесь работает»: узел запоминается доверенным на 30 дней. */
    private fun trustCurrentNode() {
        if (!TunnelVpnService.isRunning) {
            Toast.makeText(this, "Сначала запустите туннель", Toast.LENGTH_LONG).show()
            return
        }
        startService(Intent(this, TunnelVpnService::class.java).apply {
            action = TunnelVpnService.ACTION_TRUST_NODE
        })
        Toast.makeText(
            this,
            "Помечаю сервер как доверенный: автопереключение его не тронет",
            Toast.LENGTH_LONG
        ).show()
    }

    private fun isAccessibilityEnabled(): Boolean {
        val am = getSystemService(ACCESSIBILITY_SERVICE) as AccessibilityManager
        val enabled =
            am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        return enabled.any { it.resolveInfo.serviceInfo.packageName == packageName }
    }

    private fun updateStatus() {
        val accStatus = if (isAccessibilityEnabled()) "ВКЛ" else "ВЫКЛ"
        val vpnPerm = if (VpnService.prepare(this) == null) "ВЫДАНО" else "НЕТ"
        val vpnState = if (TunnelVpnService.isRunning) "АКТИВЕН" else "ОСТАНОВЛЕН"
        binding.statusText.text =
            "Спецвозможности: $accStatus\nVPN-разрешение: $vpnPerm\nВстроенный TUN: $vpnState"
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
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
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun showServerPickerDialog() {
        if (!TunnelVpnService.isRunning) {
            Toast.makeText(
                this,
                "Сначала запустите туннель (Тест встроенного VPN)",
                Toast.LENGTH_LONG
            ).show()
            return
        }

        val favorite = tunnelPrefs().getString(TunnelVpnService.KEY_FAVORITE_NODE, "") ?: ""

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
        container.addView(
            scroll,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(360))
        )

        val legend = TextView(this).apply {
            text = "✅ Gemini / по гео-IP / по тегу · 🚫 Gemini нет / по гео-IP / по тегу\n" +
                "❔ не проверен · тап — переключиться, ✅ справа — доверять серверу (30 дней)"
            textSize = 12f
            setPadding(8, 8, 8, 8)
        }
        container.addView(legend)

        // (name, baseLabel, delayMs) — метку статуса рисуем при каждом обновлении.
        val servers = mutableListOf<Triple<String, String, Int>>()
        var currentName = ""
        var loaded = false
        var pinging = false
        var dialogRef: AlertDialog? = null
        var cacheSnapshot: Map<String, NodeCountryCache.Entry> = emptyMap()

        fun refreshCacheSnapshot() {
            cacheSnapshot = NodeCountryCache.parse(
                tunnelPrefs().getString(TunnelVpnService.KEY_NODE_COUNTRY_CACHE, null)
            )
        }

        fun stateOf(name: String): NodeStatusView.State =
            NodeStatusView.of(name, cacheSnapshot[name], System.currentTimeMillis())

        fun resortServers() {
            servers.sortWith(
                compareBy<Triple<String, String, Int>>(
                    { it.first != currentName },
                    { NodeStatusView.rank(stateOf(it.first)) },
                    { it.third <= 0 },
                    { it.third.coerceAtLeast(0) }
                )
            )
        }

        fun switchToServer(name: String, label: String) {
            startService(Intent(this@MainActivity, TunnelVpnService::class.java).apply {
                action = TunnelVpnService.ACTION_SELECT_SERVER
                putExtra(TunnelVpnService.EXTRA_SERVER_NAME, name)
            })
            Toast.makeText(this@MainActivity, "Переключение на $label", Toast.LENGTH_SHORT).show()
            dialogRef?.dismiss()
        }

        fun trustServer(name: String, label: String) {
            startService(Intent(this@MainActivity, TunnelVpnService::class.java).apply {
                action = TunnelVpnService.ACTION_TRUST_NODE
                putExtra(TunnelVpnService.EXTRA_SERVER_NAME, name)
            })
            Toast.makeText(
                this@MainActivity,
                "Доверяем серверу: $label (Gemini здесь работает)",
                Toast.LENGTH_SHORT
            ).show()
        }

        fun renderList(query: String) {
            listLayout.removeAllViews()
            val q = query.trim().lowercase()
            for ((name, baseLabel, delay) in servers) {
                val state = stateOf(name)
                val badge = NodeStatusView.badge(state)
                val fullLabel = "$baseLabel · $badge"
                if (q.isNotEmpty() &&
                    !fullLabel.lowercase().contains(q) &&
                    !name.lowercase().contains(q)
                ) {
                    continue
                }
                val isCurrent = name == currentName
                val isFav = name == favorite
                val prefix = when {
                    isCurrent && isFav -> "▶ ⭐ "
                    isCurrent -> "▶ "
                    isFav -> "⭐ "
                    else -> "     "
                }
                val delayStr = if (delay > 0) " · ${delay} мс" else ""

                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                }
                val tv = TextView(this).apply {
                    text = "$prefix$fullLabel$delayStr"
                    textSize = 16f
                    setPadding(16, 28, 8, 28)
                    setOnClickListener { switchToServer(name, baseLabel) }
                    setOnLongClickListener {
                        switchToServer(name, baseLabel)
                        true
                    }
                }
                // «Галочка»: доверять этому серверу, даже если проверка недоступна.
                val trust = TextView(this).apply {
                    text = "✅"
                    textSize = 20f
                    setPadding(16, 20, 20, 20)
                    contentDescription = "Доверять серверу $name"
                    setOnClickListener { trustServer(name, baseLabel) }
                }
                row.addView(tv, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                row.addView(trust)
                listLayout.addView(row)
            }
        }

        fun loadServers() {
            Thread {
                val result = mutableListOf<Triple<String, String, Int>>()
                var cur = ""
                refreshCacheSnapshot()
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
                                    if (h.length() == 0) -1
                                    else h.optJSONObject(h.length() - 1)?.optInt("delay", 0) ?: 0
                                } ?: -1
                                result.add(Triple(name, nodeLabel(name), delay))
                            }
                        }
                    }
                } catch (e: Exception) {
                    runOnUiThread {
                        Toast.makeText(
                            this@MainActivity,
                            "Не удалось получить список: ${e.message}",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
                runOnUiThread {
                    servers.clear()
                    servers.addAll(result)
                    currentName = cur
                    loaded = true
                    resortServers()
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
                    servers.addAll(updated)
                    resortServers()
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

        // Пока диалог открыт — раз в 2 секунды подтягиваем свежие статусы из кэша сервиса,
        // чтобы метки появлялись сами после проверки региона.
        val refreshHandler = android.os.Handler(android.os.Looper.getMainLooper())
        val refreshTask = object : Runnable {
            override fun run() {
                refreshCacheSnapshot()
                if (loaded) {
                    resortServers()
                    renderList(searchBox.text?.toString() ?: "")
                }
                refreshHandler.postDelayed(this, 2000)
            }
        }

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
        dialog.setOnDismissListener { refreshHandler.removeCallbacks(refreshTask) }
        dialog.show()
        refreshHandler.post(refreshTask)
        loadServers()
    }

    /** Задержка узла через Clash API; -1, если узел не ответил. */
    private fun pingNode(name: String): Int {
        return try {
            val encoded = ClashApiPath.encodeSegment(name)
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
        val code = GeminiRegions.codeOfTag(nodeTag)
        val country = if (code.isEmpty()) "🌍 $nodeTag" else GeminiRegions.label(code)
        return "$country · $nodeTag"
    }

    private fun showAppPickerDialog() {
        val selected = binding.packagesInput.text.toString()
            .lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toMutableSet()

        val pm = packageManager
        val apps = pm.getInstalledApplications(0)
            .filter {
                pm.getLaunchIntentForPackage(it.packageName) != null ||
                    it.packageName in selected
            }
            .map { it.packageName to pm.getApplicationLabel(it).toString() }
            .distinctBy { it.first }
            .sortedWith(
                compareByDescending<Pair<String, String>> { it.first in selected }
                    .thenBy { it.second.lowercase() }
            )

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
        container.addView(
            scroll,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(360))
        )

        fun renderList(query: String) {
            listLayout.removeAllViews()
            val q = query.trim().lowercase()
            for ((pkg, label) in apps) {
                if (q.isNotEmpty() && !label.lowercase().contains(q) && !pkg.lowercase().contains(q)) continue
                val cb = android.widget.CheckBox(this).apply {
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
                binding.packagesInput.setText(selected.joinToString("\n"))
                saveSettings()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun showBackupDialog() {
        val prefs = tunnelPrefs()

        val exportObj = org.json.JSONObject().apply {
            put("packages", binding.packagesInput.text.toString())
            put("proxy_uri", Prefs.getProxyUri(this@MainActivity))
            put("mode", Prefs.getMode(this@MainActivity))
            put("favorite_node", prefs.getString(TunnelVpnService.KEY_FAVORITE_NODE, "") ?: "")
            put("adblock_dns", prefs.getBoolean("adblock_dns", false))
            put("pin_node", prefs.getBoolean(TunnelVpnService.KEY_PIN_NODE, false))
            put("gemini_only", prefs.getBoolean(TunnelVpnService.KEY_GEMINI_ONLY, true))
            put("gemini_strict", prefs.getBoolean(TunnelVpnService.KEY_GEMINI_STRICT, false))
            put("gemini_page_check", prefs.getBoolean(TunnelVpnService.KEY_GEMINI_PAGE_CHECK, true))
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
                val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                    as android.content.ClipboardManager
                cm.setPrimaryClip(
                    android.content.ClipData.newPlainText("vpn_backup", input.text.toString())
                )
                Toast.makeText(this, "Настройки скопированы", Toast.LENGTH_SHORT).show()
            }
            .setPositiveButton("Импортировать") { _, _ ->
                try {
                    val obj = org.json.JSONObject(input.text.toString())
                    val pkgs = obj.optString("packages", "")
                    if (pkgs.isNotEmpty()) {
                        binding.packagesInput.setText(pkgs)
                        saveSettings()
                    }
                    val proxy = obj.optString("proxy_uri", "")
                    if (proxy.isNotEmpty()) Prefs.setProxyUri(this, proxy)
                    val mode = obj.optString("mode", "")
                    if (mode.isNotEmpty()) {
                        Prefs.setMode(this, mode)
                        val v2ray = mode == Prefs.MODE_V2RAYNG
                        binding.rbV2rayNg.isChecked = v2ray
                        binding.rbBuiltin.isChecked = !v2ray
                    }
                    val adBlock = obj.optBoolean("adblock_dns", false)
                    val pinNode = obj.optBoolean("pin_node", false)
                    val geminiOnly = obj.optBoolean("gemini_only", true)
                    val geminiStrict = obj.optBoolean("gemini_strict", false)
                    val geminiPageCheck = obj.optBoolean("gemini_page_check", true)
                    prefs.edit()
                        .putString(
                            TunnelVpnService.KEY_FAVORITE_NODE,
                            obj.optString("favorite_node", "")
                        )
                        .putBoolean("adblock_dns", adBlock)
                        .putBoolean(TunnelVpnService.KEY_PIN_NODE, pinNode)
                        .putBoolean(TunnelVpnService.KEY_GEMINI_ONLY, geminiOnly)
                        .putBoolean(TunnelVpnService.KEY_GEMINI_STRICT, geminiStrict)
                        .putBoolean(TunnelVpnService.KEY_GEMINI_PAGE_CHECK, geminiPageCheck)
                        .putString("stop_mode", obj.optString("stop_mode", "screen_off"))
                        .apply()
                    binding.adBlockCheckBox.isChecked = adBlock
                    binding.pinNodeCheckBox.isChecked = pinNode
                    binding.geminiOnlyCheckBox.isChecked = geminiOnly
                    binding.geminiStrictCheckBox.isChecked = geminiStrict
                    binding.geminiPageCheckCheckBox.isChecked = geminiPageCheck
                    when (obj.optString("stop_mode", TunnelVpnService.MODE_SCREEN_OFF)) {
                        TunnelVpnService.MODE_IDLE -> binding.rbStopIdle.isChecked = true
                        TunnelVpnService.MODE_MANUAL -> binding.rbStopManual.isChecked = true
                        else -> binding.rbStopScreenOff.isChecked = true
                    }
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

    /**
     * Логи: показываем их в диалоге и сразу копируем в буфер — кнопка не «молчит»,
     * даже если меню «Поделиться» на прошивке недоступно или текст слишком большой.
     */
    private fun shareLogs() {
        AppLog.init(applicationContext)
        val dump = AppLog.dump()
        if (dump.isBlank()) {
            AlertDialog.Builder(this)
                .setTitle("Логи")
                .setMessage(
                    "Лог пока пуст: приложение ещё не писало событий.\n" +
                        "Запустите VPN или проверку региона и нажмите кнопку снова."
                )
                .setPositiveButton("Закрыть", null)
                .show()
            return
        }

        val prepared = LogSharing.prepare(dump, buildLogHeader())
        val copied = copyLogsToClipboard(prepared.text)
        val toastText = if (copied) {
            "Логи уже в буфере обмена — можно вставить в чат"
        } else {
            "Не удалось скопировать автоматически, нажмите «Копировать»"
        }
        Toast.makeText(this, toastText, Toast.LENGTH_LONG).show()

        val textView = TextView(this).apply {
            text = prepared.text
            typeface = android.graphics.Typeface.MONOSPACE
            textSize = 11f
            setTextIsSelectable(true)
            setPadding(24, 16, 24, 16)
        }
        val scroll = ScrollView(this).apply { addView(textView) }
        val sizeNote = if (prepared.truncated) {
            "показаны последние строки (всего ${prepared.totalChars} символов)"
        } else {
            "весь лог (${prepared.totalChars} символов)"
        }

        AlertDialog.Builder(this)
            .setTitle("Логи: $sizeNote")
            .setView(scroll)
            .setPositiveButton("Поделиться") { _, _ -> shareLogText(prepared.text) }
            .setNeutralButton("Копировать") { _, _ ->
                if (copyLogsToClipboard(prepared.text)) {
                    Toast.makeText(this, "Логи в буфере обмена", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    /** Шапка лога: версия, Android, модель, состояние туннеля. */
    private fun buildLogHeader(): String = buildString {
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
            tunnelPrefs().getString(
                TunnelVpnService.KEY_STOP_MODE,
                TunnelVpnService.MODE_SCREEN_OFF
            ) ?: TunnelVpnService.MODE_SCREEN_OFF
        )
        append('\n')
        append("Gemini: проверка ").append(
            if (tunnelPrefs().getBoolean(TunnelVpnService.KEY_GEMINI_ONLY, true)) "ON" else "OFF"
        )
        append(", строгий режим ").append(
            if (tunnelPrefs().getBoolean(TunnelVpnService.KEY_GEMINI_STRICT, false)) "ON" else "OFF"
        )
        append(", страница ").append(
            if (tunnelPrefs().getBoolean(TunnelVpnService.KEY_GEMINI_PAGE_CHECK, true)) "ON" else "OFF"
        )
        append("\n\n")
    }

    private fun copyLogsToClipboard(text: String): Boolean {
        return try {
            val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                as android.content.ClipboardManager
            cm.setPrimaryClip(
                android.content.ClipData.newPlainText("google_auto_tunnel_logs", text)
            )
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun shareLogText(text: String) {
        val share = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Google Auto-Tunnel logs")
            putExtra(Intent.EXTRA_TEXT, text)
        }
        try {
            startActivity(Intent.createChooser(share, "Поделиться логами"))
        } catch (e: Exception) {
            val copied = copyLogsToClipboard(text)
            Toast.makeText(
                this,
                if (copied) "Меню «Поделиться» не открылось — логи уже в буфере"
                else "Не удалось ни поделиться, ни скопировать",
                Toast.LENGTH_LONG
            ).show()
        }
    }
}
