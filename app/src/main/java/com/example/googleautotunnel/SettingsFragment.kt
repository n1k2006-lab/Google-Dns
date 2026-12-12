package com.example.googleautotunnel

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.net.VpnService
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import com.example.googleautotunnel.databinding.FragmentSettingsBinding

/**
 * Вкладка «Настройки»: всё, что раньше было разбросано по одной длинной ленте.
 *
 * Настройки сгруппированы по смыслу в `MaterialCardView`: движок, приложения в туннеле,
 * подписки, автоотключение (режим + задержка [AppMonitorService]), опции и система
 * (разрешения, бэкап, логи). Кнопка «Разрешения» открывает Спецвозможности, запрос VPN
 * и настройки батареи в любой момент, а не только при первом запуске.
 */
class SettingsFragment : Fragment() {

    private var _binding: FragmentSettingsBinding? = null
    private val binding get() = _binding!!

    private val vpnPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        updatePermissionsStatus()
        toast("Статус VPN-разрешения обновлён")
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentSettingsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        binding.proxyInput.setText(Prefs.getProxyUri(requireContext()))
        binding.adBlockCheckBox.isChecked =
            tunnelPrefs().getBoolean(TunnelVpnService.KEY_ADBLOCK_DNS, false)
        binding.pinNodeCheckBox.isChecked =
            tunnelPrefs().getBoolean(TunnelVpnService.KEY_PIN_NODE, false)
        // Галочек проверки региона больше нет: страница Gemini проверяется всегда,
        // вердикт и метки серверов приложение держит само (см. TunnelVpnService).

        setupModeSelector()
        setupStopModeSelector()
        setupMonitorDelaySelector()
        setupListeners()

        updateAppsSummary()
        updateSubscriptionSummary()
        updatePermissionsStatus()
    }

    override fun onResume() {
        super.onResume()
        // Разрешения могли выдать в системных настройках, пока экран был неактивен.
        updatePermissionsStatus()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private fun tunnelPrefs() = TunnelUi.tunnelPrefs(requireContext())

    private fun setupModeSelector() {
        val v2ray = Prefs.getMode(requireContext()) == Prefs.MODE_V2RAYNG
        binding.rbV2rayNg.isChecked = v2ray
        binding.rbBuiltin.isChecked = !v2ray
        binding.modeGroup.setOnCheckedChangeListener { _, checkedId ->
            Prefs.setMode(
                requireContext(),
                if (checkedId == R.id.rbV2rayNg) Prefs.MODE_V2RAYNG else Prefs.MODE_BUILTIN
            )
            toast("Движок сохранён (применится при следующем запуске VPN)")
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
            tunnelPrefs().edit()
                .putString(TunnelVpnService.KEY_STOP_MODE, mode)
                .apply()
            if (TunnelVpnService.isRunning) {
                TunnelUi.sendServiceAction(
                    requireContext(),
                    TunnelVpnService.ACTION_UPDATE_MODE
                )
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

    /** Задержка автоотключения после ухода из целевого приложения: 5/15/30/60 сек. */
    private fun setupMonitorDelaySelector() {
        syncMonitorDelayChips()
        binding.monitorDelayGroup.setOnCheckedStateChangeListener { _, checkedIds ->
            val seconds = when (checkedIds.firstOrNull()) {
                R.id.chipDelay5 -> 5
                R.id.chipDelay15 -> 15
                R.id.chipDelay60 -> 60
                else -> 30
            }
            Prefs.setMonitorStopDelaySec(requireContext(), seconds)
            toast("VPN выключится через $seconds сек после выхода из приложения")
        }
    }

    private fun syncMonitorDelayChips() {
        val seconds = Prefs.getMonitorStopDelaySec(requireContext())
        val chip = when (seconds) {
            5 -> R.id.chipDelay5
            15 -> R.id.chipDelay15
            60 -> R.id.chipDelay60
            else -> R.id.chipDelay30
        }
        binding.monitorDelayGroup.check(chip)
    }

    private fun setupListeners() {
        binding.saveButton.setOnClickListener { saveSettings() }
        binding.pickAppsButton.setOnClickListener { showAppPickerDialog() }
        binding.permissionsButton.setOnClickListener { showPermissionsDialog() }
        binding.backupButton.setOnClickListener { showBackupDialog() }
        binding.logsButton.setOnClickListener { shareLogs() }

        binding.adBlockCheckBox.setOnCheckedChangeListener { _, checked ->
            tunnelPrefs().edit()
                .putBoolean(TunnelVpnService.KEY_ADBLOCK_DNS, checked)
                .apply()
            toast(
                if (checked) "AdGuard DNS включён (перезапустите VPN)"
                else "Обычный DNS (перезапустите VPN)"
            )
        }

        binding.pinNodeCheckBox.setOnCheckedChangeListener { _, checked ->
            tunnelPrefs().edit()
                .putBoolean(TunnelVpnService.KEY_PIN_NODE, checked)
                .apply()
            if (checked && TunnelVpnService.isRunning) {
                TunnelUi.sendServiceAction(
                    requireContext(),
                    TunnelVpnService.ACTION_PIN_NODE
                )
            }
            toast(
                if (checked) "Сервер закреплён: автопереключение отключено"
                else "Автопереключение включено"
            )
        }
    }

    private fun saveSettings() {
        Prefs.setMode(
            requireContext(),
            if (binding.rbV2rayNg.isChecked) Prefs.MODE_V2RAYNG else Prefs.MODE_BUILTIN
        )
        val subscriptions = SubscriptionParser.splitSourceUrls(binding.proxyInput.text.toString())
        Prefs.setProxyUri(requireContext(), binding.proxyInput.text.toString())
        // Prefs хранит нормализованный список: показываем его же, чтобы поле не «врало».
        binding.proxyInput.setText(Prefs.getProxyUri(requireContext()))
        toast(
            if (subscriptions.size > 1) "Настройки сохранены: подписок — ${subscriptions.size}"
            else "Настройки сохранены"
        )
        updateSubscriptionSummary()
    }

    private fun updateAppsSummary() {
        val packages = Prefs.getTargetPackages(requireContext())
        binding.appsSummary.text = "Выбрано приложений: ${packages.size}"
    }

    private fun updateSubscriptionSummary() {
        val sources = SubscriptionParser.splitSourceUrls(binding.proxyInput.text.toString())
        val cache = NodeCountryCache.parse(
            tunnelPrefs().getString(TunnelVpnService.KEY_NODE_COUNTRY_CACHE, null)
        )
        val lastFetch = Prefs.getLastFetchTime(requireContext())
        val fetched = if (lastFetch > 0L) {
            val time = android.text.format.DateFormat
                .format("dd.MM HH:mm", lastFetch)
                .toString()
            "\nПоследнее обновление: $time"
        } else {
            ""
        }
        binding.subscriptionSummary.text =
            "Подписок: ${sources.size} · узлов в кэше проверок: ${cache.size}$fetched"
    }

    private fun updatePermissionsStatus() {
        if (_binding == null || !isAdded) return
        val context = requireContext()
        val accessibility =
            if (TunnelUi.isAccessibilityEnabled(context)) "ВКЛ" else "ВЫКЛ"
        val vpn = if (TunnelUi.isVpnPermissionGranted(context)) "ВЫДАНО" else "НЕТ"
        val battery =
            if (TunnelUi.isBatteryOptimizationIgnored(context)) "не ограничена" else "ограничена"
        binding.permissionsStatus.text =
            "Спецвозможности: $accessibility · VPN-разрешение: $vpn\n" +
                "Оптимизация батареи: $battery"
    }

    private fun requestVpnPermission() {
        val intent = VpnService.prepare(requireContext())
        if (intent != null) {
            vpnPermissionLauncher.launch(intent)
        } else {
            toast("VPN-разрешение уже выдано")
        }
    }

    /** «Разрешения»: Спецвозможности, VPN и батарея доступны в любой момент. */
    private fun showPermissionsDialog() {
        val items = arrayOf(
            "Спецвозможности",
            "Разрешение VPN",
            "Оптимизация батареи",
            "Настройки приложения"
        )
        android.app.AlertDialog.Builder(requireContext())
            .setTitle("Разрешения")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    1 -> requestVpnPermission()
                    2 -> TunnelUi.openBatteryOptimizationSettings(requireContext())
                    else -> startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                            data = Uri.parse("package:${requireContext().packageName}")
                        }
                    )
                }
            }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    /** Выбор приложений галочками: результат сразу пишется в prefs (счётчик обновляется). */
    private fun showAppPickerDialog() {
        val selected = Prefs.getTargetPackages(requireContext()).toMutableSet()
        val pm = requireContext().packageManager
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

        val container = android.widget.LinearLayout(requireContext()).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(32, 16, 32, 16)
        }
        val searchBox = android.widget.EditText(requireContext()).apply {
            hint = "Поиск приложения..."
        }
        container.addView(searchBox)

        val listLayout = android.widget.LinearLayout(requireContext()).apply {
            orientation = android.widget.LinearLayout.VERTICAL
        }
        val scroll = android.widget.ScrollView(requireContext()).apply {
            addView(listLayout)
        }
        container.addView(
            scroll,
            android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                dp(360)
            )
        )

        fun renderList(query: String) {
            listLayout.removeAllViews()
            val q = query.trim().lowercase()
            for ((pkg, label) in apps) {
                if (q.isNotEmpty() &&
                    !label.lowercase().contains(q) &&
                    !pkg.lowercase().contains(q)
                ) {
                    continue
                }
                val checkBox = android.widget.CheckBox(requireContext()).apply {
                    text = "$label\n$pkg"
                    isChecked = pkg in selected
                    setOnCheckedChangeListener { _, isChecked ->
                        if (isChecked) selected.add(pkg) else selected.remove(pkg)
                    }
                }
                listLayout.addView(checkBox)
            }
        }

        renderList("")
        searchBox.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                renderList(s?.toString() ?: "")
            }

            override fun afterTextChanged(s: android.text.Editable?) {}
        })

        android.app.AlertDialog.Builder(requireContext())
            .setTitle("Приложения для туннеля")
            .setView(container)
            .setPositiveButton("Сохранить") { _, _ ->
                Prefs.setTargetPackages(requireContext(), selected.joinToString("\n"))
                updateAppsSummary()
                toast("Выбрано приложений: ${selected.size}")
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    /** Экспорт / импорт настроек: JSON со всеми наборами узлов и режимами. */
    private fun showBackupDialog() {
        val prefs = tunnelPrefs()
        val favorites = TunnelUi.loadFavoriteNodes(requireContext())
        val blacklisted = TunnelUi.loadBlacklistedNodes(requireContext())

        val exportObj = org.json.JSONObject().apply {
            put("packages", Prefs.getTargetPackages(requireContext()).joinToString("\n"))
            put("proxy_uri", Prefs.getProxyUri(requireContext()))
            put("mode", Prefs.getMode(requireContext()))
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
                TunnelUi.normalizeStopMode(
                    prefs.getString(
                        TunnelVpnService.KEY_STOP_MODE,
                        TunnelVpnService.MODE_SCREEN_OFF
                    ) ?: TunnelVpnService.MODE_SCREEN_OFF
                )
            )
        }

        val input = android.widget.EditText(requireContext()).apply {
            setText(exportObj.toString(2))
            minLines = 6
            maxLines = 12
        }

        android.app.AlertDialog.Builder(requireContext())
            .setTitle("Экспорт / Импорт (JSON)")
            .setView(input)
            .setNeutralButton("Копировать") { _, _ ->
                val cm = requireContext()
                    .getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                    as android.content.ClipboardManager
                cm.setPrimaryClip(
                    android.content.ClipData.newPlainText("vpn_backup", input.text.toString())
                )
                toast("Настройки скопированы")
            }
            .setPositiveButton("Импортировать") { _, _ ->
                importBackup(input.text.toString())
            }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    private fun importBackup(raw: String) {
        try {
            val obj = org.json.JSONObject(raw)
            val prefs = tunnelPrefs()

            val packages = obj.optString("packages", "")
            if (packages.isNotEmpty()) {
                Prefs.setTargetPackages(requireContext(), packages)
                updateAppsSummary()
            }
            val proxy = obj.optString("proxy_uri", "")
            if (proxy.isNotEmpty()) {
                Prefs.setProxyUri(requireContext(), proxy)
                binding.proxyInput.setText(Prefs.getProxyUri(requireContext()))
            }
            val mode = obj.optString("mode", "")
            if (mode.isNotEmpty()) {
                Prefs.setMode(requireContext(), mode)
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
            // stop_mode: ключ и значения — из TunnelVpnService, неизвестное значение
            // сводим к «при выключении экрана».
            val stopMode = TunnelUi.normalizeStopMode(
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
            syncMonitorDelayChips()
            if (TunnelVpnService.isRunning) {
                TunnelUi.sendServiceAction(
                    requireContext(),
                    TunnelVpnService.ACTION_UPDATE_MODE
                )
            }
            // Конфиг собран из старых настроек — пересоберём его при следующем запуске.
            java.io.File(requireContext().filesDir, TunnelVpnService.CACHE_FILE_NAME).delete()
            updateSubscriptionSummary()
            toast("Настройки восстановлены")
        } catch (e: Exception) {
            toast("Ошибка JSON: ${e.message}")
        }
    }

    /**
     * Логи: показываем их в диалоге и сразу копируем в буфер — кнопка не «молчит»,
     * даже если меню «Поделиться» на прошивке недоступно или текст слишком большой.
     */
    private fun shareLogs() {
        AppLog.init(requireContext().applicationContext)
        val dump = AppLog.dump()
        if (dump.isBlank()) {
            android.app.AlertDialog.Builder(requireContext())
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
        toast(toastText)

        val textView = android.widget.TextView(requireContext()).apply {
            text = prepared.text
            typeface = android.graphics.Typeface.MONOSPACE
            textSize = 11f
            setTextIsSelectable(true)
            setPadding(24, 16, 24, 16)
        }
        val scroll = android.widget.ScrollView(requireContext()).apply { addView(textView) }
        val sizeNote = if (prepared.truncated) {
            "показаны последние строки (всего ${prepared.totalChars} символов)"
        } else {
            "весь лог (${prepared.totalChars} символов)"
        }

        android.app.AlertDialog.Builder(requireContext())
            .setTitle("Логи: $sizeNote")
            .setView(scroll)
            .setPositiveButton("Поделиться") { _, _ -> shareLogText(prepared.text) }
            .setNeutralButton("Копировать") { _, _ ->
                if (copyLogsToClipboard(prepared.text)) {
                    toast("Логи в буфере обмена")
                }
            }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    /** Шапка лога: версия, Android, модель, состояние туннеля. */
    private fun buildLogHeader(): String = buildString {
        val context = requireContext()
        append("Google Auto-Tunnel")
        try {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            append(' ').append(info.versionName)
            append(" (").append(
                androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(info)
            )
            append(')')
        } catch (_: Exception) {
        }
        append(" · Android ").append(android.os.Build.VERSION.RELEASE)
        append(" (API ").append(android.os.Build.VERSION.SDK_INT).append(')')
        append(" · ").append(android.os.Build.MANUFACTURER)
        append(' ').append(android.os.Build.MODEL)
        append('\n')
        append("VPN: ").append(if (TunnelVpnService.isRunning) "ON" else "OFF")
        append(" · режим: ").append(Prefs.getMode(context))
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
            val cm = requireContext()
                .getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                as android.content.ClipboardManager
            cm.setPrimaryClip(
                android.content.ClipData.newPlainText("google_auto_tunnel_logs", text)
            )
            true
        } catch (_: Exception) {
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
        } catch (_: Exception) {
            val copied = copyLogsToClipboard(text)
            toast(
                if (copied) "Меню «Поделиться» не открылось — логи уже в буфере"
                else "Не удалось ни поделиться, ни скопировать"
            )
        }
    }

    private fun toast(text: String) {
        Toast.makeText(requireContext(), text, Toast.LENGTH_SHORT).show()
    }
}
