package com.example.googleautotunnel

import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
import android.net.VpnService
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.core.widget.ImageViewCompat
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.googleautotunnel.databinding.BottomSheetServerActionsBinding
import com.example.googleautotunnel.databinding.FragmentServersBinding
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.color.MaterialColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

/**
 * Вкладка «Серверы»: полноценный экран вместо старого AlertDialog.
 *
 * Список живёт в [ServerPickerState] (один снимок под блокировкой), строки рисует
 * [ServerAdapter] на `ListAdapter`/`DiffUtil`, а не `removeAllViews` каждые 2 секунды.
 * Поиск и быстрые фильтры (✅ Gemini, ⭐, пинг, 🙈) применяются к уже готовым строкам.
 */
class ServersFragment : Fragment(), TabScrollable {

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

    /** Пул пингов: отменяется при уходе с экрана и остановке туннеля. */
    private var pingJob: Job? = null

    /** Разбор кэша стран: новый снимок отменяет предыдущий разбор. */
    private var cacheJob: Job? = null

    /** Текущий узел из [TunnelState]: меняем подсветку, только когда он реально сменился. */
    private var lastCurrentNode: String = ""

    /** Открытая шторка действий: при уходе с экрана её нужно закрыть. */
    private var actionsSheet: BottomSheetDialog? = null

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
            onLongPress = ::showServerActionsSheet
        )
        binding.serversList.layoutManager = LinearLayoutManager(requireContext())
        binding.serversList.adapter = adapter

        // Pull-to-Refresh: свайп вниз запускает пинги всех узлов.
        binding.serversSwipeRefresh.setColorSchemeResources(R.color.state_running)
        binding.serversSwipeRefresh.setProgressBackgroundColorSchemeColor(
            MaterialColors.getColor(
                binding.serversSwipeRefresh,
                com.google.android.material.R.attr.colorSurfaceContainerHigh
            )
        )
        binding.serversSwipeRefresh.setOnRefreshListener {
            pingAllServers(fromSwipe = true)
        }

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
        observeCacheUpdates()
    }

    override fun onResume() {
        super.onResume()
        if (_binding == null) return
        // Скрытая вкладка остаётся RESUMED (show/hide), поэтому onResume приходит
        // и ей: обновляться будет onHiddenChanged в момент показа, а не парсинг
        // кэша на каждом возврате приложения.
        if (isHidden) return
        refreshCacheSnapshot()
        updateEmptyState()
        // Список уже загружен — возврат из шторки не должен перезапускать загрузку
        // и автопинг: иначе пинги и фильтр сбрасывались бы при каждом возврате.
        if (TunnelVpnService.isRunning && !state.isLoaded()) {
            loadServers()
        } else {
            renderScan(TunnelState.snapshot())
        }
    }

    /**
     * Вкладки живут в MainActivity через show/hide, поэтому при переключении вкладок
     * вызывается onHiddenChanged, а не onResume. Здесь догоняем то, что пропустили,
     * пока экран был скрыт (кэш стран, загрузка списка, пинги).
     */
    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (hidden || _binding == null) return
        refreshCacheSnapshotAsync()
        updateEmptyState()
        if (TunnelVpnService.isRunning && !state.isLoaded()) {
            loadServers()
        } else if (state.isLoaded()) {
            refreshRows()
        }
    }

    override fun onDestroyView() {
        // Фоновые задачи держат ссылки на View и пул потоков: без отмены пинги
        // продолжали бы жить после ухода с экрана.
        pingJob?.cancel()
        cacheJob?.cancel()
        ui.removeCallbacksAndMessages(null)
        actionsSheet?.dismiss()
        actionsSheet = null
        super.onDestroyView()
        _binding = null
    }

    /**
     * Повторный тап по «Серверам» в нижнем меню: список плавно возвращается к первому
     * узлу. Поиск и фильтр не сбрасываются — фрагмент не пересоздаётся.
     */
    override fun scrollToTop() {
        if (_binding == null) return
        binding.serversList.smoothScrollToPosition(0)
    }

    /**
     * Скан Gemini, фаза туннеля и активный узел.
     *
     * Кроме прогресса скана здесь ловятся события, которые приходят извне экрана
     * (запуск/остановка из шторки или ярлыка Gemini, смена узла сервисом): список
     * подтягивается сам, а пинги остановленного туннеля больше не висят.
     */
    private fun observeTunnelState() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                TunnelState.state.collect { snapshot ->
                    if (_binding == null) return@collect
                    renderScan(snapshot)
                    updateEmptyState()
                    if (TunnelVpnService.isRunning) {
                        if (!state.isLoaded()) {
                            loadServers()
                        } else if (snapshot.currentNode.isNotEmpty() &&
                            snapshot.currentNode != lastCurrentNode
                        ) {
                            // Узел сменили из шторки, скана Gemini или автопереключением:
                            // подсветка строки должна догнать сервис.
                            lastCurrentNode = snapshot.currentNode
                            state.setCurrent(snapshot.currentNode)
                            refreshRows()
                        }
                    } else {
                        // Туннель выключили: пинги по Clash API уже бессмысленны,
                        // а автопинг должен сработать после следующего запуска.
                        pingJob?.cancel()
                        autoPingStarted = false
                        lastCurrentNode = ""
                    }
                }
            }
        }
    }

    /**
     * Кэш стран обновил сервис (смена узла, скан Gemini, «доверять») — перечитываем
     * его по событию [TunnelState.cacheVersion]. Раньше экран каждые 2 секунды
     * парсил JSON на главном потоке, даже когда ничего не менялось.
     */
    private fun observeCacheUpdates() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                TunnelState.cacheVersion.collect {
                    refreshCacheSnapshotAsync()
                }
            }
        }
    }

    /** Разбор кэша стран в фоне: JSON не парсится на главном потоке. */
    private fun refreshCacheSnapshotAsync() {
        val appContext = context?.applicationContext ?: return
        cacheJob?.cancel()
        cacheJob = viewLifecycleOwner.lifecycleScope.launch {
            val parsed = withContext(Dispatchers.Default) {
                NodeCountryCache.parse(
                    TunnelUi.tunnelPrefs(appContext)
                        .getString(TunnelVpnService.KEY_NODE_COUNTRY_CACHE, null)
                )
            }
            if (_binding == null) return@launch
            state.setCache(parsed)
            if (state.isLoaded()) refreshRows()
        }
    }

    /** Прогресс скана в шапке; во время скана кнопка становится «Стоп скан». */
    private fun renderScan(snapshot: TunnelState.Snapshot) {
        binding.serversScanBox.isVisible = snapshot.scanActive
        binding.geminiScanButton.text = if (snapshot.scanActive) "Стоп скан" else "Gemini"
        binding.pingButton.isEnabled = !snapshot.scanActive && !pinging
        binding.serversSwipeRefresh.isEnabled =
            TunnelVpnService.isRunning && !snapshot.scanActive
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
        binding.serversSwipeRefresh.isVisible = running && !empty
        binding.serversSwipeRefresh.isEnabled =
            running && !TunnelState.snapshot().scanActive
        if (!running) {
            // Список скрыт — индикатор обновления не должен остаться крутиться,
            // а чипы возвращаются к базовым подписям без счётчиков.
            binding.serversSwipeRefresh.isRefreshing = false
            updateFilterChips(null)
        }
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

    /**
     * Пинг всех узлов — отменяемая корутина вместо голого Thread.
     *
     * [runInterruptible] прерывает блокирующие сокеты Clash API при отмене: уход
     * с экрана или остановка туннеля больше не оставляют пул на 80 узлов жить
     * до 45 секунд и не блокируют кнопку «Пинги».
     */
    private fun pingAllServers(fromSwipe: Boolean = false) {
        // Атомарный захват «пингую»: два быстрых нажатия не запускают два пула потоков.
        if (!state.tryBeginPing()) {
            if (_binding != null) binding.serversSwipeRefresh.isRefreshing = false
            return
        }
        val names = state.names()
        if (names.isEmpty()) {
            state.endPing()
            if (_binding != null) binding.serversSwipeRefresh.isRefreshing = false
            return
        }
        val appContext = requireContext().applicationContext
        pinging = true
        binding.pingButton.isEnabled = false
        // При свайпе индикатор обновления уже показывает, что идёт работа.
        if (!fromSwipe) toast("Проверяю пинги: ${names.size} узлов")
        pingJob?.cancel()
        pingJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                val delays = runInterruptible(Dispatchers.IO) {
                    TunnelUi.pingAllNodes(appContext, names)
                }
                if (_binding == null) return@launch
                // Задержки и метки «⛔ не отвечает» применяются одним обновлением.
                state.applyDelays(delays)
                refreshRows()
                val alive = delays.count { it.value > 0 }
                toast("Ответили $alive из ${names.size}")
            } finally {
                // Слот освобождаем всегда, иначе «Пинги» остались бы заблокированы
                // (в том числе после отмены корутины при остановке VPN).
                state.endPing()
                pinging = false
                if (_binding != null) {
                    binding.pingButton.isEnabled = !TunnelState.snapshot().scanActive
                    binding.serversSwipeRefresh.isRefreshing = false
                }
            }
        }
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
        // Счётчики считаются по строкам до применения чипа, поэтому видны сразу все категории.
        updateFilterChips(ServerPickerModel.filterCounts(rows))
        binding.serversSummary.text = summaryText(visible.size)
        updateEmptyState(visible.isEmpty())
    }

    /** Подписи чипов со счётчиками: «Gemini · 12», «Скрытые · 2». */
    private fun updateFilterChips(counts: ServerPickerModel.FilterCounts?) {
        if (_binding == null) return
        binding.chipAll.text =
            if (counts != null && counts.all > 0) "Все · ${counts.all}" else "Все"
        binding.chipGemini.text =
            if (counts != null && counts.gemini > 0) "Gemini · ${counts.gemini}" else "Gemini"
        binding.chipFavorites.text = if (counts != null && counts.favorites > 0) {
            "Избранные · ${counts.favorites}"
        } else {
            "Избранные"
        }
        binding.chipFast.text =
            if (counts != null && counts.fast > 0) "<150 мс · ${counts.fast}" else "<150 мс"
        binding.chipHidden.text =
            if (counts != null && counts.hidden > 0) "Скрытые · ${counts.hidden}" else "Скрытые"
    }

    /**
     * Сводка одной строкой: счётчики категорий уже живут в чипах, поэтому здесь
     * только видимое количество, средний пинг и число неотвечающих узлов.
     */
    private fun summaryText(visible: Int): String {
        val summary = state.summary(System.currentTimeMillis())
        val parts = mutableListOf("Показано $visible из ${summary.total}")
        if (summary.averageDelayMs > 0) parts.add("средний пинг ${summary.averageDelayMs} мс")
        if (summary.dead > 0) parts.add("не отвечают ${summary.dead}")
        return parts.joinToString(" · ")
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

    /**
     * Шторка действий по серверу: подключиться, избранное, «доверять» и чёрный список.
     *
     * Открывается кнопкой «⋮» и долгим нажатием по карточке. Все действия — прежние
     * методы экрана, поэтому поведение (включая переключение туннеля при скрытии
     * активного узла) не меняется.
     */
    private fun showServerActionsSheet(row: ServerPickerModel.Row) {
        if (_binding == null) return
        val sheetBinding = BottomSheetServerActionsBinding.inflate(layoutInflater)
        val sheet = BottomSheetDialog(requireContext())
        sheet.setContentView(sheetBinding.root)

        sheetBinding.sheetFlag.text = TunnelUi.flagOfTag(row.name)
        sheetBinding.sheetTitle.text =
            TunnelUi.countryNameOfTag(row.name).ifEmpty { row.name }
        val pingText = if (row.delayMs > 0) "${row.delayMs} мс" else "—"
        sheetBinding.sheetSubtitle.text =
            "${row.name} · $pingText · ${ServerAdapter.badgeStyle(row).text}"

        val neutral = MaterialColors.getColor(
            sheetBinding.root,
            com.google.android.material.R.attr.colorOnSurfaceVariant
        )

        // Подключиться: для активного узла строка неактивна.
        if (row.isCurrent) {
            sheetBinding.actionConnect.isEnabled = false
            sheetBinding.actionConnect.alpha = 0.5f
            sheetBinding.actionConnectTitle.text = "Уже подключён"
        } else {
            sheetBinding.actionConnectTitle.text = "Подключиться"
            sheetBinding.actionConnect.setOnClickListener {
                TunnelUi.hapticTap(it)
                selectServer(row)
                sheet.dismiss()
            }
        }

        val favorite = row.isFavorite
        sheetBinding.actionFavoriteIcon.setImageResource(
            if (favorite) R.drawable.ic_star else R.drawable.ic_star_border
        )
        ImageViewCompat.setImageTintList(
            sheetBinding.actionFavoriteIcon,
            ColorStateList.valueOf(
                if (favorite) {
                    ContextCompat.getColor(requireContext(), R.color.favorite_active)
                } else {
                    neutral
                }
            )
        )
        sheetBinding.actionFavoriteTitle.text =
            if (favorite) "Убрать из избранного" else "Добавить в избранное"
        sheetBinding.actionFavorite.setOnClickListener {
            TunnelUi.hapticTap(it)
            toggleFavorite(row)
            sheet.dismiss()
        }

        sheetBinding.actionTrust.setOnClickListener {
            TunnelUi.hapticTap(it)
            trustServer(row)
            sheet.dismiss()
        }

        val hidden = row.isBlacklisted
        sheetBinding.actionBlacklistIcon.setImageResource(
            if (hidden) R.drawable.ic_visibility else R.drawable.ic_visibility_off
        )
        sheetBinding.actionBlacklistTitle.text =
            if (hidden) "Вернуть в автовыбор" else "Скрыть из автовыбора"
        sheetBinding.actionBlacklist.setOnClickListener {
            TunnelUi.hapticTap(it)
            toggleBlacklist(row)
            sheet.dismiss()
        }

        sheet.setOnDismissListener {
            if (actionsSheet === sheet) actionsSheet = null
        }
        actionsSheet?.dismiss()
        actionsSheet = sheet
        sheet.show()
    }

    private fun toast(text: String) {
        Toast.makeText(requireContext(), text, Toast.LENGTH_SHORT).show()
    }
}
