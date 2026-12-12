package com.example.googleautotunnel

import android.app.Activity
import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.googleautotunnel.databinding.FragmentServersBinding
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Вкладка «Серверы»: полноценный экран вместо старого AlertDialog.
 *
 * Список живёт в [ServerPickerState] (один снимок под блокировкой), строки рисует
 * [ServerAdapter] на `ListAdapter`/`DiffUtil`, а не `removeAllViews` каждые 2 секунды.
 * Поиск и быстрые фильтры (✅ Gemini, ⭐, пинг, 🙈) применяются к уже готовым строкам.
 */
class ServersFragment : Fragment() {

    /** Быстрые фильтры ChipGroup. */
    private enum class Filter { ALL, GEMINI, FAVORITES, FAST, HIDDEN }

    private var _binding: FragmentServersBinding? = null
    private val binding get() = _binding!!

    private val state = ServerPickerState()
    private lateinit var adapter: ServerAdapter

    private val ui = Handler(Looper.getMainLooper())

    private var filter = Filter.ALL
    private var autoPingStarted = false
    private var pinging = false
    private var loading = false
    private var startAfterPermission = false

    private val vpnPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (startAfterPermission && result.resultCode == Activity.RESULT_OK) {
            startTunnel()
        }
        startAfterPermission = false
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentServersBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        adapter = ServerAdapter(
            onSelect = ::selectServer,
            onFavorite = ::toggleFavorite,
            onTrust = ::trustServer,
            onLongPress = ::toggleBlacklist
        )
        binding.serversList.layoutManager = LinearLayoutManager(requireContext())
        binding.serversList.adapter = adapter

        binding.serverSearch.doAfterTextChanged { refreshRows() }

        binding.filterChips.setOnCheckedStateChangeListener { _, checkedIds ->
            filter = when (checkedIds.firstOrNull()) {
                R.id.chipGemini -> Filter.GEMINI
                R.id.chipFavorites -> Filter.FAVORITES
                R.id.chipFast -> Filter.FAST
                R.id.chipHidden -> Filter.HIDDEN
                else -> Filter.ALL
            }
            refreshRows()
        }

        binding.pingButton.setOnClickListener { pingAllServers() }
        binding.geminiScanButton.setOnClickListener { toggleGeminiScan() }
        binding.refreshBaseButton.setOnClickListener {
            TunnelUi.refreshNodeBase(requireContext())
            // Старый список относился к прежнему конфигу: покажем пустое состояние,
            // а узлы загрузятся заново после повторного запуска VPN.
            state.clear()
            // Новый список — новый автопинг: без сброса флага пинги после
            // повторного запуска VPN больше не считались бы сами.
            autoPingStarted = false
            adapter.submitList(emptyList())
            binding.serversSummary.text = "Серверы не загружены"
            updateEmptyState()
        }
        binding.serversStartVpn.setOnClickListener { onStartVpnClicked() }

        observeTunnelState()
        observePeriodicRefresh()
    }

    override fun onResume() {
        super.onResume()
        if (_binding == null) return
        refreshCacheSnapshot()
        updateEmptyState()
        if (TunnelVpnService.isRunning) loadServers() else renderScan(TunnelState.snapshot())
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    /** Скан Gemini и фаза туннеля: кнопка «Стоп скан», прогресс и пустое состояние. */
    private fun observeTunnelState() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                TunnelState.state.collect { snapshot ->
                    if (_binding == null) return@collect
                    renderScan(snapshot)
                    updateEmptyState()
                }
            }
        }
    }

    /**
     * Раз в 2 секунды подтягиваем свежие вердикты Gemini из кэша сервиса: метки
     * появляются сами после проверки. Перерисовка идёт через DiffUtil, поэтому
     * прокрутка и позиция списка не сбрасываются.
     */
    private fun observePeriodicRefresh() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    delay(2_000L)
                    if (_binding == null) continue
                    if (TunnelVpnService.isRunning) {
                        if (state.isLoaded()) {
                            refreshCacheSnapshot()
                            refreshRows()
                        } else {
                            loadServers()
                        }
                    } else {
                        updateEmptyState()
                    }
                }
            }
        }
    }

    /** Прогресс скана в шапке; во время скана кнопка становится «Стоп скан». */
    private fun renderScan(snapshot: TunnelState.Snapshot) {
        binding.serversScanBox.isVisible = snapshot.scanActive
        binding.geminiScanButton.text =
            if (snapshot.scanActive) "Стоп скан" else "Проверить Gemini"
        binding.pingButton.isEnabled = !snapshot.scanActive && !pinging
        if (!snapshot.scanActive) return
        binding.serversScanText.text =
            "${snapshot.scanChecked}/${snapshot.scanTotal} · ✅ ${snapshot.scanOk}"
        // Индикатор всегда determinate: переключение indeterminate у видимого
        // прогресс-бара не поддерживается и могло бы уронить экран.
        binding.serversScanBar.progress = if (snapshot.scanTotal > 0) {
            (snapshot.scanChecked * 100 / snapshot.scanTotal).coerceIn(0, 100)
        } else {
            0
        }
    }

    /**
     * Пустое состояние: VPN выключен — предлагаем запустить; список пуст —
     * «Обновить базу»; фильтр ничего не нашёл — изменить запрос.
     */
    private fun updateEmptyState(empty: Boolean = adapter.itemCount == 0) {
        if (_binding == null) return
        val running = TunnelVpnService.isRunning
        binding.serversEmpty.isVisible = !running || empty
        binding.serversStartVpn.isVisible = !running
        binding.serversList.isVisible = running && !empty
        binding.serversEmptyText.text = when {
            !running -> "VPN выключен — список серверов появится после подключения."
            !state.isLoaded() -> "Загружаю список серверов…"
            state.isEmpty() -> "Список серверов пуст — нажмите «Обновить базу»."
            else -> "Ничего не найдено: измените запрос или фильтр."
        }
    }

    /** Свежий снимок кэша стран: его обновляет сервис, читает UI-поток. */
    private fun refreshCacheSnapshot() {
        if (_binding == null) return
        state.setCache(
            NodeCountryCache.parse(
                TunnelUi.tunnelPrefs(requireContext())
                    .getString(TunnelVpnService.KEY_NODE_COUNTRY_CACHE, null)
            )
        )
    }

    /** Загрузка списка узлов из Clash API: фон + результат на главном потоке. */
    private fun loadServers() {
        if (_binding == null || loading) return
        loading = true
        state.setFavorites(TunnelUi.loadFavoriteNodes(requireContext()))
        state.setBlacklisted(TunnelUi.loadBlacklistedNodes(requireContext()))
        TunnelUi.loadServers(requireContext()) { servers, current, error ->
            loading = false
            // Фрагмент могли закрыть, пока шёл запрос: View уже нет — трогать нельзя.
            if (_binding != null) {
                state.setServers(servers)
                state.setCurrent(current)
                state.markLoaded()
                refreshRows()
                when {
                    error != null -> toast("Не удалось получить список: $error")
                    servers.isEmpty() -> toast("Список серверов пуст")
                    else -> triggerAutoPing()
                }
            }
        }
    }

    /** Пинг показываем сразу после загрузки: по нему видно, жив ли сервер. */
    private fun triggerAutoPing() {
        if (autoPingStarted) return
        autoPingStarted = true
        pingAllServers()
    }

    private fun pingAllServers() {
        // Атомарный захват «пингую»: два быстрых нажатия не запускают два пула потоков.
        if (!state.tryBeginPing()) return
        val names = state.names()
        if (names.isEmpty()) {
            state.endPing()
            return
        }
        val appContext = requireContext().applicationContext
        pinging = true
        binding.pingButton.isEnabled = false
        toast("Проверяю пинги: ${names.size} узлов")
        Thread {
            val delays = TunnelUi.pingAllNodes(appContext, names)
            // Слот освобождаем всегда, иначе «Пинги» остались бы заблокированы.
            state.endPing()
            ui.post {
                if (_binding == null) return@post
                pinging = false
                binding.pingButton.isEnabled = !TunnelState.snapshot().scanActive
                // Задержки и метки «⛔ не отвечает» применяются одним обновлением.
                state.applyDelays(delays)
                refreshRows()
                val alive = delays.count { it.value > 0 }
                toast("Ответили $alive из ${names.size}")
            }
        }.start()
    }

    /** «Проверить Gemini» запускает полный проход, во время скана — отменяет его. */
    private fun toggleGeminiScan() {
        if (!TunnelVpnService.isRunning) {
            toast("Сначала запустите туннель")
            return
        }
        if (TunnelState.snapshot().scanActive) {
            TunnelUi.sendServiceAction(requireContext(), TunnelVpnService.ACTION_CANCEL_SCAN)
            return
        }
        TunnelUi.sendServiceAction(
            requireContext(),
            TunnelVpnService.ACTION_VERIFY_GEMINI,
            TunnelVpnService.EXTRA_SWEEP_ALL to true
        )
        toast("Проверяю Gemini на всех серверах: метки ✅/🚫 и пинг появятся в списке")
    }

    private fun onStartVpnClicked() {
        val intent = VpnService.prepare(requireContext())
        if (intent != null) {
            startAfterPermission = true
            vpnPermissionLauncher.launch(intent)
        } else {
            startTunnel()
        }
    }

    private fun startTunnel() {
        TunnelUi.sendServiceAction(requireContext(), TunnelVpnService.ACTION_START)
        // Сервис поднимает libbox и локальный Clash API не мгновенно.
        ui.postDelayed({ if (_binding != null) loadServers() }, 1_500L)
    }

    /** Готовые строки из [ServerPickerState] + фильтр ChipGroup → адаптер. */
    private fun refreshRows() {
        if (_binding == null) return
        if (!state.isLoaded()) {
            updateEmptyState()
            return
        }
        val query = binding.serverSearch.text?.toString().orEmpty()
        val rows = state.rows(query, System.currentTimeMillis()) { status, dead ->
            TunnelUi.badgeOf(status, dead)
        }
        val visible = rows.filter(::matchesFilter)
        adapter.submitList(visible)
        binding.serversSummary.text = summaryText(visible.size)
        updateEmptyState(visible.isEmpty())
    }

    private fun summaryText(visible: Int): String {
        val summary = state.summary(System.currentTimeMillis())
        val average = if (summary.averageDelayMs > 0) {
            " · средний пинг ${summary.averageDelayMs} мс"
        } else {
            ""
        }
        return "✅ ${summary.ok} · 🚫 ${summary.blocked} · ❔ ${summary.unknown} · " +
            "⛔ ${summary.dead} из ${summary.total}$average\nПоказано: $visible"
    }

    private fun matchesFilter(row: ServerPickerModel.Row): Boolean = when (filter) {
        Filter.ALL -> true
        Filter.GEMINI -> row.badge.startsWith("✅")
        Filter.FAVORITES -> row.isFavorite
        Filter.FAST -> row.delayMs in 1 until 150
        Filter.HIDDEN -> row.isBlacklisted
    }

    /** Тап по строке: переключаем узел в работающем туннеле. */
    private fun selectServer(row: ServerPickerModel.Row) {
        if (!TunnelVpnService.isRunning) {
            toast("Сначала запустите туннель")
            return
        }
        TunnelUi.sendServiceAction(
            requireContext(),
            TunnelVpnService.ACTION_SELECT_SERVER,
            TunnelVpnService.EXTRA_SERVER_NAME to row.name
        )
        state.setCurrent(row.name)
        refreshRows()
        toast("Переключение на ${row.label}")
    }

    /** «✅» в строке: доверяем серверу, даже если проверка недоступна. */
    private fun trustServer(row: ServerPickerModel.Row) {
        if (!TunnelVpnService.isRunning) {
            toast("Сначала запустите туннель")
            return
        }
        TunnelUi.sendServiceAction(
            requireContext(),
            TunnelVpnService.ACTION_TRUST_NODE,
            TunnelVpnService.EXTRA_SERVER_NAME to row.name
        )
        toast("Доверяем серверу: ${row.label} (Gemini здесь работает)")
    }

    /**
     * ⭐/☆ в строке: узел добавляется в набор [TunnelVpnService.KEY_FAVORITE_NODES]
     * (набор читают бэкап и старт туннеля) и сразу поднимается вверх списка.
     * Избранный узел не может быть скрытым — 🙈 с него снимается.
     */
    private fun toggleFavorite(row: ServerPickerModel.Row) {
        val updated = NodeSelection.toggle(state.favorites(), row.name)
        val starred = row.name in updated
        TunnelUi.saveFavoriteNodes(requireContext(), updated)
        state.setFavorites(updated)
        if (starred) {
            val blacklisted = state.blacklisted() - row.name
            if (blacklisted.size != state.blacklisted().size) {
                TunnelUi.saveBlacklistedNodes(requireContext(), blacklisted)
                state.setBlacklisted(blacklisted)
            }
        }
        toast(
            if (starred) "⭐ Добавлено в избранное: ${row.label}"
            else "Убрано из избранного: ${row.label}"
        )
        refreshRows()
    }

    /**
     * Долгое нажатие по строке: узел уходит в постоянный чёрный список
     * ([TunnelVpnService.KEY_BLACKLISTED_NODES]) или возвращается из него.
     *
     * Скрытые узлы исключаются из автопереключения и скана Gemini, уходят в самый низ
     * списка с меткой «🙈 скрыт» и снимаются из избранного. Если скрыли текущий узел,
     * сервис сразу переключится на другой (ACTION_SWITCH_SERVER + EXTRA_MANUAL).
     */
    private fun toggleBlacklist(row: ServerPickerModel.Row) {
        val updated = NodeSelection.toggle(state.blacklisted(), row.name)
        val hidden = row.name in updated
        TunnelUi.saveBlacklistedNodes(requireContext(), updated)
        state.setBlacklisted(updated)
        if (hidden) {
            val favorites = state.favorites() - row.name
            if (favorites.size != state.favorites().size) {
                TunnelUi.saveFavoriteNodes(requireContext(), favorites)
                state.setFavorites(favorites)
            }
            // Переключаемся только если скрыли именно текущий узел: иначе любой
            // 🙈 на другом сервере рвал бы рабочее соединение.
            if (row.isCurrent && TunnelVpnService.isRunning) {
                TunnelUi.sendServiceAction(
                    requireContext(),
                    TunnelVpnService.ACTION_SWITCH_SERVER,
                    TunnelVpnService.EXTRA_MANUAL to true
                )
            }
        }
        toast(
            if (hidden) "🙈 Скрыт: ${row.label} (не участвует в автопереключении)"
            else "Узел снова доступен: ${row.label}"
        )
        refreshRows()
    }

    private fun toast(text: String) {
        Toast.makeText(requireContext(), text, Toast.LENGTH_SHORT).show()
    }
}
