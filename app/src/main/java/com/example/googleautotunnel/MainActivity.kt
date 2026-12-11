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

        /** Метка узла, который не ответил на пинг: он всё равно не подключится. */
        private const val DEAD_BADGE = "⛔ не отвечает"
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
        binding.adBlockCheckBox.isChecked =
            tunnelPrefs().getBoolean(TunnelVpnService.KEY_ADBLOCK_DNS, false)
        binding.pinNodeCheckBox.isChecked =
            tunnelPrefs().getBoolean(TunnelVpnService.KEY_PIN_NODE, false)
        // Галочек проверки региона больше нет: страница Gemini проверяется всегда,
        // вердикт и метки серверов приложение держит само (см. TunnelVpnService).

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
        syncStopModeButtons()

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

    /** Показывает в переключателе тот режим автоотключения, который сохранён в prefs. */
    private fun syncStopModeButtons() {
        val mode = tunnelPrefs().getString(
            TunnelVpnService.KEY_STOP_MODE,
            TunnelVpnService.MODE_SCREEN_OFF
        ) ?: TunnelVpnService.MODE_SCREEN_OFF

        when (mode) {
            TunnelVpnService.MODE_IDLE -> binding.rbStopIdle.isChecked = true
            TunnelVpnService.MODE_MANUAL -> binding.rbStopManual.isChecked = true
            else -> binding.rbStopScreenOff.isChecked = true
        }
    }

    /**
     * Значение `stop_mode` из бэкапа: неизвестная строка не должна оставлять пользователя
     * без режима — трактуем её как «останавливать при выключении экрана».
     */
    private fun normalizeStopMode(raw: String): String = when (raw) {
        TunnelVpnService.MODE_IDLE -> TunnelVpnService.MODE_IDLE
        TunnelVpnService.MODE_MANUAL -> TunnelVpnService.MODE_MANUAL
        else -> TunnelVpnService.MODE_SCREEN_OFF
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

        binding.geminiCheckButton.setOnClickListener { requestGeminiCheck() }

        binding.trustNodeButton.setOnClickListener { trustCurrentNode() }

        binding.adBlockCheckBox.setOnCheckedChangeListener { _, checked ->
            tunnelPrefs().edit().putBoolean(TunnelVpnService.KEY_ADBLOCK_DNS, checked).apply()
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
        // Теги узлов стабильны (`<CODE>-<hash8>` из отпечатка сервера, см. NodeId),
        // поэтому избранное, чёрный список и проверенные страны переживают обновление
        // подписки: номер узла больше не «съезжает» на чужой сервер.
        // Сбрасываем только last_node — такого узла может уже не быть в новой подписке.
        val editor = tunnelPrefs().edit()
        for (key in NodeSelection.keysToResetOnRefresh()) {
            editor.remove(key)
        }
        // Кэш стран чистим по TTL: serialize() выбрасывает просроченные записи,
        // а свежие проверки (и доверенные узлы) остаются.
        val cache = NodeCountryCache.parse(
            tunnelPrefs().getString(TunnelVpnService.KEY_NODE_COUNTRY_CACHE, null)
        )
        editor.putString(
            TunnelVpnService.KEY_NODE_COUNTRY_CACHE,
            NodeCountryCache.serialize(cache, System.currentTimeMillis())
        ).apply()
        Toast.makeText(
            this,
            "Кэш серверов очищен. Избранное и 🙈 сохранены. Перезапустите VPN.",
            Toast.LENGTH_SHORT
        ).show()
        if (TunnelVpnService.isRunning) {
            startService(Intent(this, TunnelVpnService::class.java).apply {
                action = TunnelVpnService.ACTION_STOP
            })
        }
    }

    /**
     * Избранные узлы из prefs с обратной миграцией старого одиночного `favorite_node`.
     * Миграция сразу пишется в набор [TunnelVpnService.KEY_FAVORITE_NODES], поэтому
     * старые версии приложения и бэкапы продолжают работать.
     */
    private fun loadFavoriteNodes(): Set<String> {
        val prefs = tunnelPrefs()
        val saved = prefs.getString(TunnelVpnService.KEY_FAVORITE_NODES, null)
        val legacy = prefs.getString(TunnelVpnService.KEY_FAVORITE_NODE, null)
        val favorites = NodeSelection.merge(saved, legacy)
        if (!legacy.isNullOrBlank() || saved != NodeSelection.serializeSet(favorites)) {
            prefs.edit()
                .putString(TunnelVpnService.KEY_FAVORITE_NODES, NodeSelection.serializeSet(favorites))
                .remove(TunnelVpnService.KEY_FAVORITE_NODE)
                .apply()
        }
        return favorites
    }

    private fun saveFavoriteNodes(nodes: Set<String>) {
        tunnelPrefs().edit()
            .putString(TunnelVpnService.KEY_FAVORITE_NODES, NodeSelection.serializeSet(nodes))
            .remove(TunnelVpnService.KEY_FAVORITE_NODE)
            .apply()
    }

    private fun loadBlacklistedNodes(): Set<String> = NodeSelection.parseSet(
        tunnelPrefs().getString(TunnelVpnService.KEY_BLACKLISTED_NODES, null)
    )

    private fun saveBlacklistedNodes(nodes: Set<String>) {
        tunnelPrefs().edit()
            .putString(TunnelVpnService.KEY_BLACKLISTED_NODES, NodeSelection.serializeSet(nodes))
            .apply()
    }

    /**
     * «ПРОВЕРИТЬ GEMINI»: полный проход по серверам через gemini.google.com.
     * Для каждого живого узла открывается настоящая страница Gemini, результат
     * (✅ работает / 🚫 нет / ❔ не ответил) остаётся в кэше и виден в списке серверов.
     */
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
            putExtra(TunnelVpnService.EXTRA_SWEEP_ALL, true)
        })
        Toast.makeText(
            this,
            "Проверяю Gemini на всех серверах: метки ✅/🚫 и пинг появятся в «Выбрать сервер»",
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

        // Всё состояние списка живёт в ServerPickerState: список заполняет фоновый поток
        // Clash API, задержки приходят из пула пингов, кэш стран перечитывает Handler,
        // а читает всё UI-поток. Раньше это были локальные var без синхронизации.
        val state = ServerPickerState()
        state.setFavorites(loadFavoriteNodes())
        state.setBlacklisted(loadBlacklistedNodes())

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
            textSize = 12f
            setPadding(8, 8, 8, 8)
        }
        container.addView(legend)

        // Последний отрисованный набор строк: если данные не изменились, View не трогаем.
        var renderedRows: List<ServerPickerModel.Row>? = null
        var autoPingStarted = false
        var dialogRef: AlertDialog? = null
        var triggerAutoPing: () -> Unit = {}
        // Переключение избранного и чёрного списка: реализации ниже, после renderList
        // (иначе в Kotlin не сослаться на объявленную позже локальную функцию).
        var toggleFavorite: (String, String) -> Unit = { _, _ -> }
        var toggleBlacklist: (String, String) -> Unit = { _, _ -> }

        /** Диалог могли закрыть, пока шёл фоновый запрос: View уже нет, трогать нельзя. */
        fun isAlive(): Boolean = !isFinishing && !isDestroyed

        fun currentQuery(): String = searchBox.text?.toString() ?: ""

        fun refreshCacheSnapshot() {
            state.setCache(
                NodeCountryCache.parse(
                    tunnelPrefs().getString(TunnelVpnService.KEY_NODE_COUNTRY_CACHE, null)
                )
            )
        }

        /** Метка строки: мёртвый узел важнее любого вердикта Gemini. */
        fun badgeOf(status: NodeStatusView.State, dead: Boolean): String =
            if (dead) DEAD_BADGE else NodeStatusView.badge(status)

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
            // Один снимок состояния под блокировкой: строки уже отсортированы и отфильтрованы.
            val rows = state.rows(query, System.currentTimeMillis()) { status, dead ->
                badgeOf(status, dead)
            }
            // Данные не изменились — не пересоздаём до 80 View каждые 2 секунды: иначе
            // список дёргается, прокрутка сбрасывается, а мусор копится быстрее.
            if (rows == renderedRows) return
            renderedRows = rows
            listLayout.removeAllViews()
            for (row in rows) {
                val prefix = when {
                    row.isBlacklisted -> "🙈 "
                    row.isCurrent && row.isFavorite -> "▶ ⭐ "
                    row.isCurrent -> "▶ "
                    row.isFavorite -> "⭐ "
                    else -> "     "
                }
                val delayStr = if (row.delayMs > 0) " · ${row.delayMs} мс" else ""

                val rowLayout = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                }
                val tv = TextView(this).apply {
                    text = "$prefix${row.label} · ${row.badge}$delayStr"
                    textSize = 16f
                    setPadding(16, 28, 8, 28)
                    setOnClickListener { switchToServer(row.name, row.label) }
                    // Долгое нажатие — чёрный список: узел остаётся в списке, но больше
                    // не участвует в автопереключении и скане Gemini.
                    setOnLongClickListener {
                        toggleBlacklist(row.name, row.label)
                        true
                    }
                }
                // «Галочка»: доверять этому серверу, даже если проверка недоступна.
                val trust = TextView(this).apply {
                    text = "✅"
                    textSize = 20f
                    setPadding(16, 20, 20, 20)
                    contentDescription = "Доверять серверу ${row.name}"
                    setOnClickListener { trustServer(row.name, row.label) }
                }
                // «Звёздочка»: избранный узел всегда идёт вторым (сразу после активного)
                // и поднимается при старте туннеля.
                val star = TextView(this).apply {
                    text = if (row.isFavorite) "⭐" else "☆"
                    textSize = 20f
                    setPadding(16, 20, 0, 20)
                    contentDescription = if (row.isFavorite) {
                        "Убрать из избранного ${row.name}"
                    } else {
                        "В избранное ${row.name}"
                    }
                    setOnClickListener { toggleFavorite(row.name, row.label) }
                }
                rowLayout.addView(
                    tv,
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                )
                rowLayout.addView(star)
                rowLayout.addView(trust)
                listLayout.addView(rowLayout)
            }
            // Сводка считается по всему списку, а не по строкам после фильтра.
            val summary = state.summary(System.currentTimeMillis())
            val avg = if (summary.averageDelayMs > 0) {
                " · средний пинг ${summary.averageDelayMs} мс"
            } else {
                ""
            }
            legend.text = "Проверено страницей gemini.google.com: ✅ ${summary.ok} · " +
                "🚫 ${summary.blocked} · ❔ ${summary.unknown}$avg · " +
                "⛔ ${summary.dead} из ${summary.total}\n" +
                "Тап — переключиться · ☆ — в избранное (⭐ можно несколько) · " +
                "долгое нажатие — 🙈 скрыть/показать · ✅ справа — доверять серверу · " +
                "«Пинги» — замерить заново"
        }

        /**
         * ⭐/☆ в строке: узел добавляется в набор [TunnelVpnService.KEY_FAVORITE_NODES]
         * (набор читают бэкап и старт туннеля) и сразу поднимается вверх списка.
         * Избранный узел не может быть скрытым — 🙈 с него снимается.
         */
        toggleFavorite = { name, baseLabel ->
            val updated = NodeSelection.toggle(state.favorites(), name)
            val starred = name in updated
            saveFavoriteNodes(updated)
            state.setFavorites(updated)
            if (starred) {
                val blacklisted = state.blacklisted() - name
                if (blacklisted.size != state.blacklisted().size) {
                    saveBlacklistedNodes(blacklisted)
                    state.setBlacklisted(blacklisted)
                }
            }
            Toast.makeText(
                this@MainActivity,
                if (starred) "⭐ Добавлено в избранное: $baseLabel"
                else "Убрано из избранного: $baseLabel",
                Toast.LENGTH_SHORT
            ).show()
            renderList(currentQuery())
        }

        /**
         * Долгое нажатие по строке: узел уходит в постоянный чёрный список
         * ([TunnelVpnService.KEY_BLACKLISTED_NODES]) или возвращается из него.
         *
         * Скрытые узлы исключаются из автопереключения и скана Gemini, уходят в самый низ
         * списка с меткой «🙈 скрыт» и снимаются из избранного. Если скрыли текущий узел,
         * сервис сразу переключится на другой (ACTION_SWITCH_SERVER + EXTRA_MANUAL).
         */
        toggleBlacklist = { name, baseLabel ->
            val updated = NodeSelection.toggle(state.blacklisted(), name)
            val hidden = name in updated
            saveBlacklistedNodes(updated)
            state.setBlacklisted(updated)
            if (hidden) {
                val favorites = state.favorites() - name
                if (favorites.size != state.favorites().size) {
                    saveFavoriteNodes(favorites)
                    state.setFavorites(favorites)
                }
                if (TunnelVpnService.isRunning) {
                    startService(Intent(this@MainActivity, TunnelVpnService::class.java).apply {
                        action = TunnelVpnService.ACTION_SWITCH_SERVER
                        putExtra(TunnelVpnService.EXTRA_MANUAL, true)
                    })
                }
            }
            Toast.makeText(
                this@MainActivity,
                if (hidden) "🙈 Скрыт: $baseLabel (не участвует в автопереключении)"
                else "Узел снова доступен: $baseLabel",
                Toast.LENGTH_SHORT
            ).show()
            renderList(currentQuery())
        }

        fun loadServers() {
            // Кэш стран читаем на UI-потоке (это SharedPreferences + JSON разбора на 40 узлов)
            // и отдаём в state целиком: фоновая запись не должна перетереть более свежий снимок.
            refreshCacheSnapshot()
            Thread {
                val loaded = mutableListOf<ServerPickerModel.Server>()
                var cur = ""
                try {
                    // Proxy.NO_PROXY: системный прокси не должен перехватывать 127.0.0.1:9090.
                    val conn = (java.net.URL("$CLASH_API/proxies")
                        .openConnection(java.net.Proxy.NO_PROXY)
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
                                loaded.add(
                                    ServerPickerModel.Server(name, nodeLabel(name), delay)
                                )
                            }
                        }
                    }
                    conn.disconnect()
                } catch (e: Exception) {
                    runOnUiThread {
                        // Диалог могли закрыть, пока шёл запрос — тост уже не нужен.
                        if (!isAlive()) return@runOnUiThread
                        Toast.makeText(
                            this@MainActivity,
                            "Не удалось получить список: ${e.message}",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
                runOnUiThread {
                    if (!isAlive()) return@runOnUiThread
                    state.setServers(loaded)
                    state.setCurrent(cur)
                    state.markLoaded()
                    renderList(currentQuery())
                    if (loaded.isEmpty()) {
                        Toast.makeText(
                            this@MainActivity,
                            "Список серверов пуст",
                            Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        // Пинг показываем сразу, без нажатия «Пинги»: по нему видно, жив ли сервер.
                        triggerAutoPing()
                    }
                }
            }.start()
        }

        /**
         * Параллельно (по 5) спрашивает /proxies/{name}/delay у Clash API:
         * значения из истории urltest могут быть трёхминутной давности.
         */
        fun pingAllServers() {
            // Атомарный захват «пингую»: два быстрых нажатия не запускают два пула потоков.
            if (!state.tryBeginPing()) return
            val snapshot = state.names()
            dialogRef?.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = false
            Toast.makeText(
                this@MainActivity,
                "Проверяю пинги: ${snapshot.size} узлов",
                Toast.LENGTH_SHORT
            ).show()
            Thread {
                val delays = java.util.concurrent.ConcurrentHashMap<String, Int>()
                val pool = java.util.concurrent.Executors.newFixedThreadPool(5)
                try {
                    for (name in snapshot) {
                        pool.execute { delays[name] = pingNode(name) }
                    }
                    pool.shutdown()
                    pool.awaitTermination(45, java.util.concurrent.TimeUnit.SECONDS)
                } catch (_: InterruptedException) {
                    pool.shutdownNow()
                } finally {
                    // Слот освобождаем всегда, иначе «Пинги» остались бы заблокированы.
                    state.endPing()
                }
                runOnUiThread {
                    if (!isAlive()) return@runOnUiThread
                    // Задержки и метки «⛔ не отвечает» применяются одним обновлением.
                    state.applyDelays(delays)
                    renderList(currentQuery())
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

        // Пинг автоматически после загрузки списка (один раз за открытие окна).
        triggerAutoPing = {
            if (!autoPingStarted) {
                autoPingStarted = true
                pingAllServers()
            }
        }

        searchBox.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (state.isLoaded()) renderList(s?.toString() ?: "")
            }

            override fun afterTextChanged(s: Editable?) {}
        })

        // Пока диалог открыт — раз в 2 секунды подтягиваем свежие статусы из кэша сервиса,
        // чтобы метки появлялись сами после проверки региона. Перерисовка случается только
        // когда данные реально изменились (см. renderList), поэтому пустых проходов нет.
        val refreshHandler = android.os.Handler(android.os.Looper.getMainLooper())
        val refreshTask = object : Runnable {
            override fun run() {
                // Activity закрыли вместе с диалогом — себя больше не перезапускаем.
                if (!isAlive()) return
                refreshCacheSnapshot()
                if (state.isLoaded()) renderList(currentQuery())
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
            // Proxy.NO_PROXY: системный прокси не должен перехватывать локальный Clash API.
            val conn = (java.net.URL(
                "$CLASH_API/proxies/$encoded/delay?timeout=2000" +
                    "&url=http://www.gstatic.com/generate_204"
            ).openConnection(java.net.Proxy.NO_PROXY) as java.net.HttpURLConnection).apply {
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
        val favorites = loadFavoriteNodes()
        val blacklisted = loadBlacklistedNodes()

        val exportObj = org.json.JSONObject().apply {
            put("packages", binding.packagesInput.text.toString())
            put("proxy_uri", Prefs.getProxyUri(this@MainActivity))
            put("mode", Prefs.getMode(this@MainActivity))
            // Наборы узлов: звёздочек может быть несколько, а 🙈 — постоянный список.
            put("favorite_nodes", org.json.JSONArray(favorites.toList()))
            put("blacklisted_nodes", org.json.JSONArray(blacklisted.toList()))
            // Старый ключ пишем ради отката на предыдущую версию приложения — она
            // знает только одиночное избранное.
            put("favorite_node", favorites.firstOrNull() ?: "")
            put("adblock_dns", prefs.getBoolean(TunnelVpnService.KEY_ADBLOCK_DNS, false))
            put("pin_node", prefs.getBoolean(TunnelVpnService.KEY_PIN_NODE, false))
            // Ключ и значения берём из констант сервиса: строковые литералы уже расходились
            // с TunnelVpnService и ломали импорт режима автоотключения.
            put(
                "stop_mode",
                normalizeStopMode(
                    prefs.getString(
                        TunnelVpnService.KEY_STOP_MODE,
                        TunnelVpnService.MODE_SCREEN_OFF
                    ) ?: TunnelVpnService.MODE_SCREEN_OFF
                )
            )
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
                    // Новые наборы + старый одиночный favorite_node: бэкап прошлой версии
                    // должен восстанавливаться, а не молча терять избранное.
                    val favorites = NodeSelection.merge(
                        obj.opt("favorite_nodes")?.toString(),
                        obj.optString("favorite_node", "")
                    )
                    val blacklisted = NodeSelection.parseSet(
                        obj.opt("blacklisted_nodes")?.toString()
                    )
                    // stop_mode: ключ и значения — из TunnelVpnService (см. KEY_STOP_MODE/MODE_*),
                    // неизвестное значение сводим к «при выключении экрана».
                    val stopMode = normalizeStopMode(
                        obj.optString("stop_mode", TunnelVpnService.MODE_SCREEN_OFF)
                    )
                    prefs.edit()
                        .putString(
                            TunnelVpnService.KEY_FAVORITE_NODES,
                            NodeSelection.serializeSet(favorites)
                        )
                        .putString(
                            TunnelVpnService.KEY_BLACKLISTED_NODES,
                            NodeSelection.serializeSet(blacklisted)
                        )
                        .remove(TunnelVpnService.KEY_FAVORITE_NODE)
                        .putBoolean(TunnelVpnService.KEY_ADBLOCK_DNS, adBlock)
                        .putBoolean(TunnelVpnService.KEY_PIN_NODE, pinNode)
                        .putString(TunnelVpnService.KEY_STOP_MODE, stopMode)
                        .apply()
                    binding.adBlockCheckBox.isChecked = adBlock
                    binding.pinNodeCheckBox.isChecked = pinNode
                    // Перерисовываем переключатель из prefs: setChecked сам по себе не сработает,
                    // если та же кнопка уже выбрана, и экран остался бы со старым режимом.
                    syncStopModeButtons()
                    if (TunnelVpnService.isRunning) {
                        startService(Intent(this, TunnelVpnService::class.java).apply {
                            action = TunnelVpnService.ACTION_UPDATE_MODE
                        })
                    }
                    File(filesDir, TunnelVpnService.CACHE_FILE_NAME).delete()
                    updateStatus()
                    // Диалог закрывается уже после этого колбэка — обновляем статус ещё раз,
                    // когда экран снова активен: иначе виден «старый» режим VPN.
                    binding.root.post { updateStatus() }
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
        append("Gemini: проверка страницей gemini.google.com — всегда включена")
        append('\n')
        append(
            "Серверов в кэше проверок: " +
                NodeCountryCache.parse(
                    tunnelPrefs().getString(TunnelVpnService.KEY_NODE_COUNTRY_CACHE, null)
                ).size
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
