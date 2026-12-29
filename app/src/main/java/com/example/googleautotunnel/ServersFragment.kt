package com.example.googleautotunnel

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.net.VpnService
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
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
import androidx.recyclerview.widget.RecyclerView
import com.example.googleautotunnel.databinding.BottomSheetServerActionsBinding
import com.example.googleautotunnel.databinding.FragmentServersBinding
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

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

    /** Список Smart DNS: отдельный адаптер, обычный VPN-режим он не трогает. */
    private lateinit var smartDnsAdapter: SmartDnsAdapter

    /** Экран показывает каталог Smart DNS (режим включён в настройках). */
    private var smartDnsMode = false

    /** Выбранный чип Smart DNS: «Все» / «Gemini» / «<150 мс». */
    private var smartDnsFilter = SmartDnsListModel.Filter.ALL

    /** Фоновая проверка каталога без VPN: отменяется повторным нажатием и уходом. */
    private var smartDnsProbeJob: Job? = null

    /** Одиночная проверка одного DNS из меню «⋮». */
    private var singleSmartDnsProbeJob: Job? = null

    /** Адрес активного Smart DNS на прошлой отрисовке: лишних перерисовок не нужно. */
    private var lastSmartDnsAddress: String = ""

    private val ui = Handler(Looper.getMainLooper())

    private var filter = Filter.ALL

    /** Режим сортировки строк: переключается компактной кнопкой рядом со сводкой. */
    private var sortMode = ServerPickerModel.SortMode.SMART
    private var autoPingStarted = false
    private var pinging = false
    private var loading = false
    private var startAfterPermission = false

    /** Узел, который нужно поднять после выдачи VPN-разрешения (тап по серверу). */
    private var pendingServerName: String? = null

    /** Список отрисован из кэша конфига (VPN выключен): при готовности туннеля перечитаем. */
    private var loadedFromCache = false

    /** Накопитель батчевого пинга: пишут потоки пула, сбрасывает главный поток. */
    private val pingBatch = ConcurrentHashMap<String, Int>()
    private var pingFlushScheduled = false
    private val pingFlushRunnable = Runnable { flushPingBatch() }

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
        // Запомненный узел важнее простого «Запустить VPN»: пользователь выбрал сервер.
        val requestedNode = pendingServerName
        pendingServerName = null
        val startPlain = startAfterPermission
        startAfterPermission = false
        if (result.resultCode == Activity.RESULT_OK) {
            if (requestedNode != null) startTunnel(requestedNode) else if (startPlain) startTunnel()
        }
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
            onLongPress = ::showServerActionsSheet
        )
        smartDnsAdapter = SmartDnsAdapter(
            onSelect = ::selectSmartDnsServer,
            onActions = ::showSmartDnsActions
        )
        binding.serversList.layoutManager = LinearLayoutManager(requireContext())
        binding.serversList.adapter = adapter

        // Pull-to-Refresh: свайп вниз запускает пинги всех узлов, а в режиме Smart DNS —
        // проверку всего каталога (работает и без VPN: проба ходит напрямую).
        binding.serversSwipeRefresh.setColorSchemeResources(R.color.state_running)
        binding.serversSwipeRefresh.setProgressBackgroundColorSchemeColor(
            MaterialColors.getColor(
                binding.serversSwipeRefresh,
                com.google.android.material.R.attr.colorSurfaceContainerHigh
            )
        )
        binding.serversSwipeRefresh.setOnRefreshListener {
            if (smartDnsMode) startSmartDnsProbe() else pingAllServers(fromSwipe = true)
        }

        // Стеклянные режимы: прокрутка списка сдвигает блик по граням карточек.
        // В режиме «Выкл» слушатель не ставится вовсе — нулевая нагрузка.
        if (GlassMode.isEnabled(Prefs.getGlassMode(requireContext()))) {
            binding.serversList.addOnScrollListener(
                object : RecyclerView.OnScrollListener() {
                    override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                        GlassLensRefraction.updateScrollOffset(
                            recyclerView.computeVerticalScrollOffset()
                        )
                    }
                }
            )
        }

        binding.serverSearch.doAfterTextChanged {
            if (smartDnsMode) refreshSmartDnsRows() else refreshRows()
        }

        binding.filterChips.setOnCheckedStateChangeListener { _, checkedIds ->
            if (smartDnsMode) {
                smartDnsFilter = when (checkedIds.firstOrNull()) {
                    R.id.chipGemini -> SmartDnsListModel.Filter.GEMINI
                    R.id.chipFast -> SmartDnsListModel.Filter.FAST
                    else -> SmartDnsListModel.Filter.ALL
                }
                refreshSmartDnsRows()
                return@setOnCheckedStateChangeListener
            }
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
        // Smart DNS: каталог DNS-серверов, а не узлы подписки.
        binding.addSmartDnsButton.setOnClickListener {
            TunnelUi.hapticTap(it)
            showAddSmartDnsDialog()
        }
        // Сортировка: цикл «Умная» → «По пингу» → «По стране» с подписью на кнопке.
        binding.sortButton.setOnClickListener {
            TunnelUi.hapticTap(it)
            cycleSortMode()
        }
        updateSortButton()
        // «Скрыть мёртвые»: все не ответившие узлы уходят в чёрный список одним тапом,
        // откат — кнопкой «Отменить» в Snackbar.
        binding.hideDeadButton.setOnClickListener {
            TunnelUi.hapticTap(it)
            hideDeadServers()
        }
        binding.refreshBaseButton.setOnClickListener {
            // При работающем VPN подписки скачиваются в фоне через активный туннель:
            // список не стираем — он сам перезагрузится, когда сервис перезапустит
            // туннель с новой базой. Если загрузка упадёт, старая база останется.
            val refreshing = TunnelUi.refreshNodeBase(requireContext())
            if (refreshing) return@setOnClickListener
            // VPN выключен — кэш уже очищен: показываем пустое состояние, узлы
            // загрузятся при следующем запуске VPN.
            state.clear()
            loadedFromCache = false
            // Новый список — новый автопинг: без сброса флага пинги после
            // повторного запуска VPN больше не считались бы сами.
            autoPingStarted = false
            adapter.submitList(emptyList())
            binding.serversSummary.text = "Серверы не загружены"
            updateEmptyState()
        }
        binding.serversStartVpn.setOnClickListener { onStartVpnClicked() }
        // «Включить» в оффлайн-баннере: обычный запуск туннеля без выбранного узла.
        binding.serversOfflineStart.setOnClickListener { onStartVpnClicked() }

        observeTunnelState()
        observeCacheUpdates()
        // Какой набор строк показать (Smart DNS или узлы подписки) решает режим движка.
        syncDisplayMode()
    }

    override fun onResume() {
        super.onResume()
        if (_binding == null) return
        // Скрытая вкладка остаётся RESUMED (show/hide), поэтому onResume приходит
        // и ей: обновляться будет onHiddenChanged в момент показа, а не парсинг
        // кэша на каждом возврате приложения.
        if (isHidden) return
        // Кэш конфига читается с диска: синхронное чтение блокировало бы главный поток.
        refreshCacheSnapshotAsync()
        updateEmptyState()
        // Режим могли переключить в настройках: список переезжает на другой адаптер.
        syncDisplayMode()
        if (smartDnsMode) {
            refreshSmartDnsRows()
            return
        }
        // Список уже загружен — возврат из шторки не должен перезапускать загрузку
        // и автопинг: иначе пинги и фильтр сбрасывались бы при каждом возврате.
        when {
            // Оффлайн-кэш устарел, как только поднялся туннель: нужны живые узлы.
            TunnelVpnService.isRunning && (!state.isLoaded() || loadedFromCache) -> loadServers()
            // VPN выключен — показываем базу из кэша конфига, а не пустую заглушку.
            !TunnelVpnService.isRunning && !state.isLoaded() -> loadCachedServers()
            else -> renderScan(TunnelState.snapshot())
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
        // Возврат из «Настроек» после смены движка: экран обязан перерисоваться.
        syncDisplayMode()
        if (smartDnsMode) {
            refreshSmartDnsRows()
            return
        }
        when {
            TunnelVpnService.isRunning && (!state.isLoaded() || loadedFromCache) -> loadServers()
            !TunnelVpnService.isRunning && !state.isLoaded() -> loadCachedServers()
            state.isLoaded() -> refreshRows()
        }
    }

    override fun onDestroyView() {
        // Фоновые задачи держат ссылки на View и пул потоков: без отмены пинги
        // продолжали бы жить после ухода с экрана.
        pingJob?.cancel()
        cacheJob?.cancel()
        // Пробы Smart DNS (каталог и одиночный сервер) тоже держат ссылки на View.
        smartDnsProbeJob?.cancel()
        singleSmartDnsProbeJob?.cancel()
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

    // --- Режим «Только Smart DNS»: свой адаптер, пробы и действия ---

    /**
     * Переключает список между узлами подписки ([ServerAdapter]) и каталогом DNS
     * ([SmartDnsAdapter]) по текущему движку из настроек.
     *
     * Вызывается при создании экрана, возврате на вкладку (onResume/onHiddenChanged) и
     * после смены режима — иначе после «Настроек» на экране остался бы чужой список.
     */
    private fun syncDisplayMode() {
        if (_binding == null) return
        val smart = Prefs.isSmartDnsMode(requireContext())
        smartDnsMode = smart
        val expected = if (smart) smartDnsAdapter else adapter
        if (binding.serversList.adapter !== expected) {
            binding.serversList.adapter = expected
        }
        if (smart) {
            // Clash API в Smart DNS не опрашивается: узлов подписки там нет.
            pingJob?.cancel()
            pinging = false
            binding.serversPingBar.isVisible = false
            binding.serversSwipeRefresh.isRefreshing = false
            // Чипы «Избранные» и «Скрытые» в Smart DNS скрыты: уходим на «Все».
            val checked = binding.filterChips.checkedChipId
            if (checked == R.id.chipFavorites || checked == R.id.chipHidden) {
                binding.filterChips.check(R.id.chipAll)
            }
        } else {
            // Ушли из Smart DNS — фоновая проверка каталога больше не нужна.
            cancelSmartDnsProbe()
            binding.hideDeadButton.isVisible = false
        }
        applyDisplayChrome(smart)
        refreshSmartDnsRows()
        updateEmptyState()
    }

    /** Кнопки и чипы, которые относятся только к одному из двух режимов списка. */
    private fun applyDisplayChrome(smart: Boolean) {
        if (_binding == null) return
        // Proxy-кнопки в Smart DNS ничего не настраивают: подписок и узлов там нет.
        binding.pingButton.isVisible = !smart
        binding.refreshBaseButton.isVisible = !smart
        binding.sortButton.isVisible = !smart
        binding.chipFavorites.isVisible = !smart
        binding.chipHidden.isVisible = !smart
        binding.addSmartDnsButton.isVisible = smart
        binding.geminiScanButton.isVisible = true
        if (smart) {
            updateSmartDnsButtons()
        } else {
            binding.geminiScanButton.text =
                if (TunnelState.snapshot().scanActive) "Стоп скан" else "Gemini"
            binding.serversScanBox.isVisible = TunnelState.snapshot().scanActive
        }
    }

    /** Подпись кнопки проверки в Smart DNS: во время прямой пробы — «Стоп». */
    private fun updateSmartDnsButtons() {
        if (_binding == null || !smartDnsMode) return
        val scanning = smartDnsProbeJob != null || TunnelState.snapshot().scanActive
        binding.geminiScanButton.text = if (scanning) "Стоп" else "Проверить DNS"
    }

    /**
     * Готовые строки каталога Smart DNS: порядок, поиск и фильтр чипов.
     *
     * Кэш проверок читается один раз на перерисовку: он же даёт статус Gemini,
     * задержку, IP и причину ошибки — отдельные источники разошлись бы.
     */
    private fun refreshSmartDnsRows() {
        if (_binding == null || !smartDnsMode) return
        val context = requireContext()
        val now = System.currentTimeMillis()
        val entries = Prefs.getSmartDnsEntries(context)
        val cache = Prefs.getSmartDnsCache(context)
        val snapshot = TunnelState.snapshot()
        // Активен только реально поднятый Smart DNS: выключенный туннель подсвечивает
        // сохранённый выбор (isSelected), а не «последний узел» обычного режима.
        val current = if (snapshot.smartDnsMode) snapshot.currentNode else ""
        val all = SmartDnsListModel.rows(
            entries = entries,
            currentAddress = current,
            selectedAddress = Prefs.getSelectedSmartDns(context),
            cache = cache,
            query = binding.serverSearch.text?.toString().orEmpty(),
            now = now
        )
        val visible = SmartDnsListModel.filterRows(all, smartDnsFilter)
        smartDnsAdapter.submitList(visible)
        updateSmartDnsChips(SmartDnsListModel.filterCounts(all))
        binding.serversSummary.text = smartDnsSummaryText(
            SmartDnsListModel.summary(entries, cache, now),
            visible.size
        )
        updateEmptyState(visible.isEmpty())
    }

    /** Подписи чипов в Smart DNS: «Все · 5», «Gemini · 2», «<150 мс · 3». */
    private fun updateSmartDnsChips(counts: SmartDnsListModel.FilterCounts) {
        if (_binding == null) return
        binding.chipAll.text = if (counts.all > 0) "Все · ${counts.all}" else "Все"
        binding.chipGemini.text =
            if (counts.gemini > 0) "Gemini · ${counts.gemini}" else "Gemini"
        binding.chipFast.text =
            if (counts.fast > 0) "<150 мс · ${counts.fast}" else "<150 мс"
    }

    /** Сводка под списком Smart DNS: видимое количество, рабочие и средний отклик. */
    private fun smartDnsSummaryText(summary: SmartDnsListModel.Summary, visible: Int): String {
        val parts = mutableListOf("Показано $visible из ${summary.total}")
        if (summary.ok > 0) parts.add("Gemini OK ${summary.ok}")
        if (summary.averageLatencyMs > 0) parts.add("средний ${summary.averageLatencyMs} мс")
        return parts.joinToString(" · ")
    }

    /**
     * «Проверить DNS» / «Стоп» в режиме Smart DNS.
     *
     * С работающим VPN проверку делает сервис (`ACTION_VERIFY_GEMINI` +
     * `EXTRA_SWEEP_ALL`): он же может переключить сервер. Без VPN каталог проверяется
     * прямо из экрана — проба ходит напрямую и туннель ей не нужен.
     */
    private fun toggleSmartDnsProbe() {
        if (smartDnsProbeJob != null) {
            cancelSmartDnsProbe()
            toast("Проверка Smart DNS остановлена")
            return
        }
        if (TunnelState.snapshot().scanActive) {
            TunnelUi.sendServiceAction(requireContext(), TunnelVpnService.ACTION_CANCEL_SCAN)
            return
        }
        if (TunnelVpnService.isRunning) {
            TunnelUi.sendServiceAction(
                requireContext(),
                TunnelVpnService.ACTION_VERIFY_GEMINI,
                TunnelVpnService.EXTRA_SWEEP_ALL to true
            )
            toast("Проверяю Smart DNS: метки и задержки появятся в списке")
            return
        }
        startSmartDnsProbe()
    }

    /**
     * Проверка всего каталога без VPN: [SmartDnsProbe.probeAll] в фоне.
     *
     * Каждый результат сразу пишется в кэш ([Prefs.saveSmartDnsCache]) и список
     * перерисовывается — статусы «оживают» по шагам, а не после последнего сервера.
     * Повторное нажатие «Стоп» отменяет корутину ([cancelSmartDnsProbe]).
     */
    private fun startSmartDnsProbe() {
        if (_binding == null || !smartDnsMode || smartDnsProbeJob != null) return
        val entries = Prefs.getSmartDnsEntries(requireContext())
        if (entries.isEmpty()) {
            toast("Список Smart DNS пуст")
            return
        }
        val appContext = requireContext().applicationContext
        val cacheLock = Any()
        binding.serversSwipeRefresh.isRefreshing = false
        binding.serversScanBox.isVisible = true
        binding.serversScanBar.progress = 0
        binding.serversScanText.text = "0/${entries.size} · найдено 0"
        smartDnsProbeJob = viewLifecycleOwner.lifecycleScope.launch {
            var okCount = 0
            try {
                runInterruptible(Dispatchers.IO) {
                    SmartDnsProbe.probeAll(
                        addresses = entries.map { it.address },
                        isCancelled = {
                            !isActive || Thread.currentThread().isInterrupted
                        },
                        onProgress = { result, completed, total ->
                            // Запись идёт из рабочих потоков пула: кэш правим под замком.
                            synchronized(cacheLock) {
                                val cache = Prefs.getSmartDnsCache(appContext)
                                cache[smartDnsKey(result.address)] = result.toCacheEntry()
                                Prefs.saveSmartDnsCache(appContext, cache)
                            }
                            ui.post {
                                if (_binding == null) return@post
                                if (result.verdict == GeminiProbe.Verdict.OK) okCount++
                                binding.serversScanText.text =
                                    "$completed/$total · найдено $okCount"
                                binding.serversScanBar.progress = if (total > 0) {
                                    (completed * 100 / total).coerceIn(0, 100)
                                } else {
                                    0
                                }
                                refreshSmartDnsRows()
                            }
                        }
                    )
                }
                if (_binding != null) {
                    toast("Проверено ${entries.size} · Gemini OK $okCount")
                }
            } finally {
                smartDnsProbeJob = null
                if (_binding != null) {
                    binding.serversScanBox.isVisible = false
                    binding.serversSwipeRefresh.isRefreshing = false
                    updateSmartDnsButtons()
                    updateActionsEnabled()
                    refreshSmartDnsRows()
                }
            }
        }
    }

    /** Останавливает фоновую проверку каталога и убирает прогресс. */
    private fun cancelSmartDnsProbe() {
        smartDnsProbeJob?.cancel()
        smartDnsProbeJob = null
        if (_binding == null) return
        binding.serversSwipeRefresh.isRefreshing = false
        binding.serversScanBox.isVisible = false
        updateSmartDnsButtons()
        updateActionsEnabled()
    }

    /** Ключ кэша проверок: нормализованный адрес (см. [SmartDnsCatalog]). */
    private fun smartDnsKey(address: String): String =
        SmartDnsCatalog.parseAddress(address)?.normalizedAddress ?: address.trim()

    /** Результат пробы в записи кэша: тот же формат, что у сервиса и скана. */
    private fun SmartDnsProbe.ProbeResult.toCacheEntry() = SmartDnsResultCache.Entry(
        verdict = verdict,
        resolvedIp = resolvedIp,
        dnsLatencyMs = dnsLatencyMs,
        httpLatencyMs = httpLatencyMs,
        httpCode = httpCode,
        reason = reason,
        checkedAt = System.currentTimeMillis()
    )

    /**
     * Тап по строке Smart DNS.
     *
     *  - туннель работает в Smart DNS — сервис переключает DNS и перезапускает конфиг;
     *  - туннель выключен — поднимаем VPN сразу на этом сервере;
     *  - туннель работает в обычном режиме (движок переключили, но не перезапустили) —
     *    сохраняем выбор и просим перезапуск, иначе тап ничего бы не изменил.
     */
    private fun selectSmartDnsServer(row: SmartDnsListModel.Row) {
        val context = requireContext()
        if (TunnelVpnService.isRunning) {
            if (TunnelState.snapshot().smartDnsMode) {
                TunnelUi.sendServiceAction(
                    context,
                    TunnelVpnService.ACTION_SELECT_SERVER,
                    TunnelVpnService.EXTRA_SERVER_NAME to row.address
                )
            } else {
                Prefs.setSelectedSmartDns(context, row.address)
                TunnelUi.sendServiceAction(context, TunnelVpnService.ACTION_RESTART)
            }
            Prefs.setSelectedSmartDns(context, row.address)
            refreshSmartDnsRows()
            toast("Smart DNS: ${row.name}")
            return
        }
        // VPN выключен: сервер запоминается — если разрешение ещё не выдано, после
        // системного диалога туннель поднимется именно на нём.
        pendingServerName = row.address
        val intent = VpnService.prepare(context)
        if (intent != null) {
            toast("Разрешите VPN — и подключусь через ${row.name}")
            vpnPermissionLauncher.launch(intent)
            return
        }
        pendingServerName = null
        Prefs.setSelectedSmartDns(context, row.address)
        refreshSmartDnsRows()
        startTunnel(row.address)
        toast("Подключаюсь через ${row.name}")
    }

    /** Меню «⋮» / долгое нажатие по строке Smart DNS. */
    private fun showSmartDnsActions(row: SmartDnsListModel.Row) {
        if (_binding == null) return
        val items = mutableListOf<String>()
        val actions = mutableListOf<() -> Unit>()
        if (!row.isCurrent) {
            items.add("Подключиться")
            actions.add { selectSmartDnsServer(row) }
        }
        items.add("Проверить этот DNS")
        actions.add { probeSingleSmartDns(row) }
        items.add("Копировать адрес")
        actions.add { copySmartDnsAddress(row) }
        items.add("Удалить")
        actions.add { removeSmartDns(row) }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(row.name)
            .setItems(items.toTypedArray()) { _, which -> actions[which].invoke() }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    /** Одиночная проверка из меню: работает и без VPN. */
    private fun probeSingleSmartDns(row: SmartDnsListModel.Row) =
        probeSmartDns(row.address, row.name)

    /**
     * Прямая проба одного адреса ([SmartDnsProbe.probe]) в фоне: результат сразу
     * ложится в кэш, а пользователь видит понятный итог вместо «тишины».
     */
    private fun probeSmartDns(address: String, name: String) {
        if (_binding == null) return
        singleSmartDnsProbeJob?.cancel()
        toast("Проверяю $name…")
        val appContext = requireContext().applicationContext
        singleSmartDnsProbeJob = viewLifecycleOwner.lifecycleScope.launch {
            val result = runInterruptible(Dispatchers.IO) { SmartDnsProbe.probe(address) }
            val cache = Prefs.getSmartDnsCache(appContext)
            cache[smartDnsKey(address)] = result.toCacheEntry()
            Prefs.saveSmartDnsCache(appContext, cache)
            if (_binding == null) return@launch
            refreshSmartDnsRows()
            toast(smartDnsProbeText(result))
        }
    }

    /** Итог одиночной пробы человеческим языком: «Gemini OK · 48 мс». */
    private fun smartDnsProbeText(result: SmartDnsProbe.ProbeResult): String {
        val latency = SmartDnsResultCache.totalLatencyMs(result.toCacheEntry())
        return when (result.verdict) {
            GeminiProbe.Verdict.OK -> "Gemini OK · $latency мс"
            GeminiProbe.Verdict.BLOCKED -> "Заблокирован Google"
            GeminiProbe.Verdict.UNKNOWN -> result.reason ?: "Проверка не дала результата"
        }
    }

    /** «Копировать адрес»: в буфер кладётся нормализованный адрес сервера. */
    private fun copySmartDnsAddress(row: SmartDnsListModel.Row) {
        val clipboard = requireContext()
            .getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        if (clipboard == null) {
            toast("Буфер обмена недоступен")
            return
        }
        clipboard.setPrimaryClip(ClipData.newPlainText("smart_dns", row.address))
        toast("Адрес скопирован: ${row.address}")
    }

    /**
     * «Удалить»: последний сервер удалить нельзя ([SmartDnsCatalog.removeEntry] вернёт
     * `null`), иначе режим останется без DNS вообще. Если удалили выбранный сервер,
     * выбор переезжает на первый оставшийся. Откат — «Отменить» в Snackbar.
     */
    private fun removeSmartDns(row: SmartDnsListModel.Row) {
        if (_binding == null) return
        val context = requireContext()
        val previous = Prefs.getSmartDnsEntries(context)
        val previousSelected = Prefs.getSelectedSmartDns(context)
        val remaining = SmartDnsCatalog.removeEntry(previous, row.address)
        if (remaining == null) {
            toast("Нельзя удалить последний Smart DNS")
            return
        }
        Prefs.setSmartDnsEntries(context, remaining)
        if (previousSelected == smartDnsKey(row.address)) {
            Prefs.setSelectedSmartDns(context, remaining.first().address)
        }
        refreshSmartDnsRows()
        Snackbar.make(binding.root, "Smart DNS удалён: ${row.name}", Snackbar.LENGTH_LONG)
            .setAction("Отменить") { restoreSmartDns(previous, previousSelected) }
            .show()
    }

    /** Возврат каталога и выбора к снимку «до действия» (кнопка «Отменить»). */
    private fun restoreSmartDns(
        entries: List<SmartDnsCatalog.SmartDnsEntry>,
        selected: String
    ) {
        if (_binding == null) return
        Prefs.setSmartDnsEntries(requireContext(), entries)
        Prefs.setSelectedSmartDns(requireContext(), selected)
        refreshSmartDnsRows()
    }

    /**
     * «Добавить DNS»: адрес и необязательное название.
     *
     * Валидацию делает [SmartDnsCatalog.addEntry]: мусор не попадает в список
     * (тост «Некорректный адрес DNS»), а повторная вставка того же сервера в другом
     * виде обновляет подпись, а не создаёт дубль. Новый сервер сразу проверяется,
     * чтобы статус Gemini появился сам.
     */
    private fun showAddSmartDnsDialog() {
        if (_binding == null || !isAdded) return
        val density = resources.displayMetrics.density
        val corner = (14 * density).toInt().toFloat()
        val addressInput = TextInputLayout(requireContext()).apply {
            boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
            hint = "Адрес DNS"
            helperText = "https://..., tls://..., домен или IPv4"
            setBoxCornerRadii(corner, corner, corner, corner)
        }
        val addressEditor = TextInputEditText(requireContext()).apply {
            textSize = 13f
            maxLines = 1
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        addressInput.addView(
            addressEditor,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        val nameInput = TextInputLayout(requireContext()).apply {
            boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
            hint = "Название (необязательно)"
            setBoxCornerRadii(corner, corner, corner, corner)
        }
        val nameEditor = TextInputEditText(requireContext()).apply {
            textSize = 13f
            maxLines = 1
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        nameInput.addView(
            nameEditor,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        val container = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            addView(addressInput)
            addView(
                nameInput,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (8 * density).toInt() }
            )
        }
        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle("Добавить Smart DNS")
            .setView(container)
            .setPositiveButton("Добавить", null)
            .setNeutralButton("Сбросить пресеты", null)
            .setNegativeButton("Отмена", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE)
                .setOnClickListener {
                    val added = SmartDnsCatalog.addEntry(
                        Prefs.getSmartDnsEntries(requireContext()),
                        addressEditor.text?.toString().orEmpty(),
                        nameEditor.text?.toString()
                    )
                    if (added == null) {
                        toast("Некорректный адрес DNS")
                        return@setOnClickListener
                    }
                    Prefs.setSmartDnsEntries(requireContext(), added.first)
                    refreshSmartDnsRows()
                    dialog.dismiss()
                    // Статус Gemini появится сам: новый сервер проверяется сразу.
                    probeSmartDns(added.second.address, added.second.name)
                }
            dialog.getButton(android.content.DialogInterface.BUTTON_NEUTRAL)
                .setOnClickListener {
                    resetSmartDnsPresets()
                    dialog.dismiss()
                }
        }
        dialog.show()
    }

    /** «Сбросить пресеты»: возвращает стартовый каталог [SmartDnsCatalog.DEFAULT_ENTRIES]. */
    private fun resetSmartDnsPresets() {
        if (_binding == null) return
        val context = requireContext()
        val previous = Prefs.getSmartDnsEntries(context)
        val previousSelected = Prefs.getSelectedSmartDns(context)
        Prefs.setSmartDnsEntries(context, SmartDnsCatalog.DEFAULT_ENTRIES)
        Prefs.setSelectedSmartDns(context, SmartDnsCatalog.DEFAULT_ENTRIES.first().address)
        refreshSmartDnsRows()
        Snackbar.make(binding.root, "Список Smart DNS сброшен к пресетам", Snackbar.LENGTH_LONG)
            .setAction("Отменить") { restoreSmartDns(previous, previousSelected) }
            .show()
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
                    if (smartDnsMode) {
                        // «Узел» Smart DNS — адрес сервера: список подсвечивает активный
                        // DNS и обновляется только при реальной смене адреса.
                        val address = if (snapshot.smartDnsMode) snapshot.currentNode else ""
                        if (address != lastSmartDnsAddress) {
                            lastSmartDnsAddress = address
                            refreshSmartDnsRows()
                        }
                        return@collect
                    }
                    if (TunnelVpnService.isRunning) {
                        val ready = snapshot.isReady || TunnelState.effectivePhase(
                            snapshot,
                            serviceRunning = true,
                            serviceReady = TunnelVpnService.isReady
                        ) == TunnelState.Phase.RUNNING
                        when {
                            // Живые данные важнее оффлайн-кэша. Clash API отвечает только
                            // после подъёма libbox, поэтому ждём готовность из TunnelState,
                            // а не «слепые» 1.5 секунды после запуска.
                            ready && (!state.isLoaded() || loadedFromCache) -> loadServers()
                            !state.isLoaded() -> Unit
                            snapshot.currentNode.isNotEmpty() &&
                                snapshot.currentNode != lastCurrentNode -> {
                                // Узел сменили из шторки, скана Gemini или автопереключением:
                                // подсветка строки должна догнать сервис.
                                lastCurrentNode = snapshot.currentNode
                                state.setCurrent(snapshot.currentNode)
                                refreshRows()
                            }
                        }
                    } else {
                        // Туннель выключили: пинги по Clash API уже бессмысленны,
                        // а автопинг должен сработать после следующего запуска.
                        pingJob?.cancel()
                        autoPingStarted = false
                        lastCurrentNode = ""
                        // Список не прячем: оффлайн-база читается из кэша конфига.
                        if (!state.isLoaded()) loadCachedServers()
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
                    if (smartDnsMode) {
                        // Кэш проверок Smart DNS пишется и сервисом, и прямой пробой:
                        // список должен оживать по событию, а не по таймеру.
                        refreshSmartDnsRows()
                    } else {
                        refreshCacheSnapshotAsync()
                    }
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
        if (smartDnsMode) {
            // В Smart DNS кнопка запускает проверку каталога, в том числе без VPN.
            updateSmartDnsButtons()
        } else {
            binding.geminiScanButton.text = if (snapshot.scanActive) "Стоп скан" else "Gemini"
        }
        updateActionsEnabled()
        if (!snapshot.scanActive) return
        binding.serversScanText.text =
            "${snapshot.scanChecked}/${snapshot.scanTotal} · найдено ${snapshot.scanOk}"
        // Индикатор всегда determinate: переключение indeterminate у видимого
        // прогресс-бара не поддерживается и могло бы уронить экран.
        binding.serversScanBar.progress = if (snapshot.scanTotal > 0) {
            (snapshot.scanChecked * 100 / snapshot.scanTotal).coerceIn(0, 100)
        } else {
            0
        }
    }

    /**
     * Кнопки, которым нужен живой туннель.
     *
     * В оффлайне список читается из кэша конфига, а Clash API недоступен: пинги
     * и скан Gemini выключены. «Стоп скан» остаётся нажимаемым — отмена проверки
     * не зависит от состояния туннеля.
     */
    private fun updateActionsEnabled() {
        if (_binding == null) return
        // Smart DNS проверяется прямой пробой DNS: ни Clash API, ни VPN не нужны.
        if (smartDnsMode) {
            val probeActive = smartDnsProbeJob != null || TunnelState.snapshot().scanActive
            binding.pingButton.isEnabled = false
            binding.geminiScanButton.isEnabled = true
            binding.serversSwipeRefresh.isEnabled = !probeActive
            return
        }
        val online = TunnelVpnService.isRunning
        val scanActive = TunnelState.snapshot().scanActive
        binding.pingButton.isEnabled = online && !scanActive && !pinging
        binding.geminiScanButton.isEnabled = online || scanActive
        binding.serversSwipeRefresh.isEnabled = online && !scanActive
    }

    /**
     * Пустое состояние и оффлайн-режим.
     *
     * Список показывается и без VPN (база читается из кэша конфига), поэтому
     * большая заглушка `serversEmpty` остаётся только для реально пустого кэша
     * и фильтра, который ничего не нашёл.
     */
    private fun updateEmptyState(empty: Boolean = currentRowsEmpty()) {
        if (_binding == null) return
        val running = TunnelVpnService.isRunning
        if (smartDnsMode) {
            // Список Smart DNS виден всегда: проверка работает и без VPN. Баннер лишь
            // объясняет, что тап по строке поднимет туннель на этом сервере.
            val hasSmartRows = !empty
            binding.hideDeadButton.isVisible = false
            binding.serversList.isVisible = hasSmartRows
            binding.serversSwipeRefresh.isVisible = hasSmartRows
            binding.serversEmpty.isVisible = !hasSmartRows
            binding.serversStartVpn.isVisible = !running
            binding.serversOfflineBanner.isVisible = !running && hasSmartRows
            binding.serversOfflineText.text =
                "Smart DNS выключен · нажмите на сервер для подключения"
            if (!running) binding.serversSwipeRefresh.isRefreshing = false
            binding.serversEmptyText.text = "Ничего не найдено: измените запрос или фильтр."
            updateActionsEnabled()
            return
        }
        binding.serversOfflineText.text = "VPN выключен · нажмите на сервер для подключения"
        val loaded = state.isLoaded()
        val hasRows = !empty
        // «Скрыть мёртвые» показываем, только когда есть что скрывать: не ответившие
        // узлы, которых ещё нет в чёрном списке.
        val deadCount = state.deadNotBlacklisted().size
        binding.hideDeadButton.isVisible = deadCount > 0
        binding.hideDeadButton.text = "Скрыть мёртвые · $deadCount"
        // Список живёт и в оффлайне: избранное, фильтры и шторка работают без VPN.
        binding.serversList.isVisible = loaded && hasRows
        binding.serversSwipeRefresh.isVisible = loaded && hasRows
        binding.serversEmpty.isVisible = !loaded || !hasRows
        binding.serversStartVpn.isVisible = !running
        // Баннер оффлайна: база показана, а туннель ещё не поднят.
        binding.serversOfflineBanner.isVisible = !running && loaded && hasRows
        if (!running) binding.serversSwipeRefresh.isRefreshing = false
        // Считать нечего — чипы возвращаются к базовым подписям без счётчиков.
        if (!loaded || !hasRows) updateFilterChips(null)
        binding.serversEmptyText.text = when {
            !loaded && running -> "Загружаю список серверов…"
            !loaded -> "Читаю список серверов из кэша…"
            state.isEmpty() && running -> "Список серверов пуст — нажмите «Обновить базу»."
            state.isEmpty() ->
                "VPN выключен, а база серверов ещё не загружена. Включите VPN один раз."
            else -> "Ничего не найдено: измените запрос или фильтр."
        }
        updateActionsEnabled()
    }

    /** Пуст ли текущий список: в Smart DNS считаем строки своего адаптера. */
    private fun currentRowsEmpty(): Boolean =
        if (smartDnsMode) smartDnsAdapter.itemCount == 0 else adapter.itemCount == 0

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
                // Живой список заменил оффлайн-кэш: перечитывать его больше не нужно.
                loadedFromCache = false
                lastCurrentNode = current
                refreshRows()
                when {
                    error != null -> toast("Не удалось получить список: $error")
                    servers.isEmpty() -> toast("Список серверов пуст")
                    else -> triggerAutoPing()
                }
            }
        }
    }

    /**
     * Оффлайн-режим: список узлов берём из кэша конфига sing-box.
     *
     * Clash API живёт только внутри поднятого туннеля, но база серверов уже лежит
     * в файле ([TunnelVpnService.CACHE_FILE_NAME]). Разбор идёт в фоне: JSON большой
     * подписки весит сотни килобайт, а главный поток занят списком.
     */
    private fun loadCachedServers() {
        if (_binding == null || loading || state.isLoaded()) return
        val appContext = context?.applicationContext ?: return
        loading = true
        // Избранное и 🙈 — локальные prefs, а не Clash API: работают и без VPN.
        state.setFavorites(TunnelUi.loadFavoriteNodes(appContext))
        state.setBlacklisted(TunnelUi.loadBlacklistedNodes(appContext))
        viewLifecycleOwner.lifecycleScope.launch {
            val servers = withContext(Dispatchers.IO) {
                val file = File(appContext.filesDir, TunnelVpnService.CACHE_FILE_NAME)
                if (!file.exists()) return@withContext emptyList()
                val json = try {
                    file.readText()
                } catch (_: Exception) {
                    // Кэш удалили или он занят записью — просто покажем пустое состояние.
                    null
                }
                CachedServerList.parse(json) { node -> TunnelUi.nodeLabel(node) }
            }
            loading = false
            if (_binding == null) return@launch
            state.setServers(servers)
            // Активного узла без туннеля нет: подсвечивать нечего.
            state.setCurrent("")
            state.markLoaded()
            loadedFromCache = true
            refreshRows()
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
        // Clash API живёт внутри туннеля: в оффлайне пинговать нечего.
        if (!TunnelVpnService.isRunning) {
            if (_binding != null) binding.serversSwipeRefresh.isRefreshing = false
            toast("Сначала запустите туннель")
            return
        }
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
        // Тонкий прогресс-бар: видно, сколько узлов уже измерено из ${names.size}.
        binding.serversPingBar.progress = 0
        binding.serversPingBar.isVisible = true
        // При свайпе индикатор обновления уже показывает, что идёт работа.
        if (!fromSwipe) toast("Проверяю пинги: ${names.size} узлов")
        pingJob?.cancel()
        pingJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                val delays = runInterruptible(Dispatchers.IO) {
                    TunnelUi.pingAllNodes(appContext, names) { node, delay, completed, total ->
                        onPingProgress(node, delay, completed, total)
                    }
                }
                // Финальный сброс: последние узлы могли не набрать полную пачку.
                flushPingBatch()
                if (_binding == null) return@launch
                state.applyDelays(delays)
                refreshRows()
                val alive = delays.count { it.value > 0 }
                toast("Ответили $alive из ${names.size}")
                // Бесплатная подписка «выгорела»: живых узлов почти нет — обновляем
                // её в фоне через работающий туннель (см. SubscriptionHealthPolicy).
                SubscriptionAutoRefresh.maybeRefresh(appContext, names.size, alive) { toast(it) }
            } finally {
                // Слот освобождаем всегда, иначе «Пинги» остались бы заблокированы
                // (в том числе после отмены корутины при остановке VPN).
                ui.removeCallbacks(pingFlushRunnable)
                pingFlushScheduled = false
                pingBatch.clear()
                state.endPing()
                pinging = false
                if (_binding != null) {
                    binding.serversPingBar.isVisible = false
                    binding.serversSwipeRefresh.isRefreshing = false
                    updateActionsEnabled()
                }
            }
        }
    }

    /**
     * Результат одного узла из пула пингов: копим в буфере и сбрасываем пачками.
     *
     * Метод зовётся из рабочего потока (`measureDelays`), поэтому прогресс и сброс
     * идут через главный поток: список обновляется пачкой, а не на каждый узел.
     */
    private fun onPingProgress(node: String, delayMs: Int, completed: Int, total: Int) {
        pingBatch[node] = delayMs
        ui.post {
            if (_binding == null) {
                pingBatch.clear()
                return@post
            }
            binding.serversPingBar.progress =
                if (total > 0) (completed * 100 / total).coerceIn(0, 100) else 0
            when {
                pingBatch.size >= PING_BATCH_SIZE -> flushPingBatch()
                !pingFlushScheduled -> {
                    pingFlushScheduled = true
                    // Медленный пул не должен «замерзать» до полной пачки.
                    ui.postDelayed(pingFlushRunnable, PING_BATCH_DELAY_MS)
                }
            }
        }
    }

    /** Сброс накопленных пингов в список: одно обновление вместо одного на узел. */
    private fun flushPingBatch() {
        ui.removeCallbacks(pingFlushRunnable)
        pingFlushScheduled = false
        if (pingBatch.isEmpty()) return
        val batch = HashMap(pingBatch)
        pingBatch.clear()
        state.applyDelays(batch)
        if (_binding != null) refreshRows()
    }

    /** «Проверить Gemini» запускает полный проход, во время скана — отменяет его. */
    private fun toggleGeminiScan() {
        if (smartDnsMode) {
            toggleSmartDnsProbe()
            return
        }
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
        toast("Проверяю Gemini на всех серверах: метки и пинг появятся в списке")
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

    /**
     * Запуск туннеля. [preferredNode] уходит в `ACTION_START` как `EXTRA_SERVER_NAME`:
     * сервис сделает этот узел стартовым (важнее избранного).
     *
     * Живой список подтянется по событию готовности из [TunnelState]
     * (см. [observeTunnelState]), поэтому «слепая» пауза перед загрузкой больше не нужна.
     */
    private fun startTunnel(preferredNode: String? = null) {
        if (preferredNode.isNullOrEmpty()) {
            TunnelUi.sendServiceAction(requireContext(), TunnelVpnService.ACTION_START)
        } else {
            TunnelUi.sendServiceAction(
                requireContext(),
                TunnelVpnService.ACTION_START,
                TunnelVpnService.EXTRA_SERVER_NAME to preferredNode
            )
        }
    }

    /** Готовые строки из [ServerPickerState] + фильтр ChipGroup → адаптер. */
    private fun refreshRows() {
        // В режиме Smart DNS на экране другой список: строки узлов его не трогают.
        if (_binding == null || smartDnsMode) return
        if (!state.isLoaded()) {
            updateEmptyState()
            return
        }
        val query = binding.serverSearch.text?.toString().orEmpty()
        val rows = state.rows(query, System.currentTimeMillis(), sortMode) { status, dead ->
            TunnelUi.badgeOf(status, dead)
        }
        val visible = rows.filter(::matchesFilter)
        adapter.submitList(visible)
        // Счётчики считаются по строкам до применения чипа, поэтому видны сразу все категории.
        updateFilterChips(ServerPickerModel.filterCounts(rows))
        binding.serversSummary.text = summaryText(visible.size)
        // Кнопка «Скрыть мёртвые» живёт по тем же данным, что и список.
        val deadCount = state.deadNotBlacklisted().size
        binding.hideDeadButton.isVisible = deadCount > 0
        binding.hideDeadButton.text = "Скрыть мёртвые · $deadCount"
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

    /**
     * Следующий режим сортировки по кругу: «Умная» → «По пингу» → «По стране».
     * Подпись кнопки всегда говорит, как отсортирован список, а сами правила живут
     * в [ServerPickerModel.order] и покрыты unit-тестами.
     */
    private fun cycleSortMode() {
        sortMode = when (sortMode) {
            ServerPickerModel.SortMode.SMART -> ServerPickerModel.SortMode.PING
            ServerPickerModel.SortMode.PING -> ServerPickerModel.SortMode.COUNTRY
            ServerPickerModel.SortMode.COUNTRY -> ServerPickerModel.SortMode.SMART
        }
        updateSortButton()
        refreshRows()
    }

    private fun updateSortButton() {
        if (_binding == null) return
        binding.sortButton.text = when (sortMode) {
            ServerPickerModel.SortMode.SMART -> "Умная"
            ServerPickerModel.SortMode.PING -> "По пингу"
            ServerPickerModel.SortMode.COUNTRY -> "По стране"
        }
    }

    /**
     * Тап по строке: в работающем туннеле переключаем узел, в оффлайне — поднимаем VPN
     * сразу на этом сервере.
     */
    private fun selectServer(row: ServerPickerModel.Row) {
        if (!TunnelVpnService.isRunning) {
            startTunnelWith(row)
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

    /**
     * Оффлайн-режим: тап по серверу поднимает туннель именно на нём.
     *
     * Узел запоминается в [pendingServerName]: если система ещё не давала разрешение
     * VPN, после системного диалога старт произойдёт с тем же сервером.
     */
    private fun startTunnelWith(row: ServerPickerModel.Row) {
        pendingServerName = row.name
        val intent = VpnService.prepare(requireContext())
        if (intent != null) {
            toast("Разрешите VPN — и подключусь к ${row.label}")
            vpnPermissionLauncher.launch(intent)
            return
        }
        pendingServerName = null
        // Строка сразу помечается как стартовая: туннель поднимется именно на ней.
        state.setCurrent(row.name)
        refreshRows()
        startTunnel(row.name)
        toast("Подключаюсь к ${row.label}")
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
     * Звезда в строке: узел добавляется в набор [TunnelVpnService.KEY_FAVORITE_NODES]
     * (набор читают бэкап и старт туннеля) и сразу поднимается вверх списка.
     * Избранный узел не может быть скрытым — метка «скрыт» с него снимается.
     *
     * Снятие звезды легко промахнуться, поэтому оно откатывается кнопкой «Отменить»
     * в Snackbar: возвращаются и избранное, и чёрный список.
     */
    private fun toggleFavorite(row: ServerPickerModel.Row) {
        val previousFavorites = state.favorites()
        val previousBlacklisted = state.blacklisted()
        val updated = NodeSelection.toggle(previousFavorites, row.name)
        val starred = row.name in updated
        TunnelUi.saveFavoriteNodes(requireContext(), updated)
        state.setFavorites(updated)
        if (starred) {
            val blacklisted = previousBlacklisted - row.name
            if (blacklisted.size != previousBlacklisted.size) {
                TunnelUi.saveBlacklistedNodes(requireContext(), blacklisted)
                state.setBlacklisted(blacklisted)
            }
        }
        refreshRows()
        if (starred) {
            // Добавление отменять нечем: короткое подтверждение, ничего не перекрывает.
            Snackbar.make(
                binding.root,
                "Добавлено в избранное: ${row.label}",
                Snackbar.LENGTH_SHORT
            ).show()
            return
        }
        Snackbar.make(
            binding.root,
            "Убрано из избранного: ${row.label}",
            Snackbar.LENGTH_LONG
        )
            .setAction("Отменить") { restoreSelection(previousFavorites, previousBlacklisted) }
            .show()
    }

    /**
     * Откат избранного и чёрного списка к снимку «до действия».
     *
     * Звезда и скрытие связаны: снятие одной могло снять и метку «скрыт», поэтому
     * Snackbar возвращает оба набора сразу — иначе узел вернулся бы «наполовину».
     */
    private fun restoreSelection(favorites: Set<String>, blacklisted: Set<String>) {
        if (_binding == null) return
        TunnelUi.saveFavoriteNodes(requireContext(), favorites)
        TunnelUi.saveBlacklistedNodes(requireContext(), blacklisted)
        state.setFavorites(favorites)
        state.setBlacklisted(blacklisted)
        refreshRows()
    }

    /**
     * «Скрыть мёртвые»: все не ответившие узлы ([ServerPickerState.deadNotBlacklisted])
     * уходят в постоянный чёрный список и снимаются из избранного — одним действием,
     * без шторки по каждому серверу.
     *
     * Если среди них оказался текущий узел, сервис сразу уходит на другой
     * (`ACTION_SWITCH_SERVER` + `EXTRA_MANUAL`, как в [toggleBlacklist]).
     * Откат — кнопкой «Отменить»: возвращаются оба набора целиком.
     */
    private fun hideDeadServers() {
        if (_binding == null) return
        val deadToHide = state.deadNotBlacklisted()
        if (deadToHide.isEmpty()) return
        val previousFavorites = state.favorites()
        val previousBlacklisted = state.blacklisted()
        val nextBlacklisted = previousBlacklisted + deadToHide
        val nextFavorites = previousFavorites - deadToHide
        TunnelUi.saveBlacklistedNodes(requireContext(), nextBlacklisted)
        TunnelUi.saveFavoriteNodes(requireContext(), nextFavorites)
        state.setBlacklisted(nextBlacklisted)
        state.setFavorites(nextFavorites)
        refreshRows()
        // Скрыли именно текущий узел — соединение должно уйти на живой сервер.
        val current = TunnelState.snapshot().currentNode
        if (current.isNotEmpty() && current in deadToHide && TunnelVpnService.isRunning) {
            TunnelUi.sendServiceAction(
                requireContext(),
                TunnelVpnService.ACTION_SWITCH_SERVER,
                TunnelVpnService.EXTRA_MANUAL to true
            )
        }
        Snackbar.make(
            binding.root,
            "Скрыто мёртвых серверов: ${deadToHide.size}",
            Snackbar.LENGTH_LONG
        )
            .setAction("Отменить") { restoreSelection(previousFavorites, previousBlacklisted) }
            .show()
    }

    /**
     * Долгое нажатие по строке: узел уходит в постоянный чёрный список
     * ([TunnelVpnService.KEY_BLACKLISTED_NODES]) или возвращается из него.
     *
     * Скрытые узлы исключаются из автопереключения и скана Gemini, уходят в самый низ
     * списка с меткой «скрыт» и снимаются из избранного. Если скрыли текущий узел,
     * сервис сразу переключится на другой (ACTION_SWITCH_SERVER + EXTRA_MANUAL).
     * Действие откатывается кнопкой «Отменить»: возвращаются оба набора.
     */
    private fun toggleBlacklist(row: ServerPickerModel.Row) {
        val previousFavorites = state.favorites()
        val previousBlacklisted = state.blacklisted()
        val updated = NodeSelection.toggle(previousBlacklisted, row.name)
        val hidden = row.name in updated
        TunnelUi.saveBlacklistedNodes(requireContext(), updated)
        state.setBlacklisted(updated)
        if (hidden) {
            val favorites = previousFavorites - row.name
            if (favorites.size != previousFavorites.size) {
                TunnelUi.saveFavoriteNodes(requireContext(), favorites)
                state.setFavorites(favorites)
            }
            // Переключаемся только если скрыли именно текущий узел: иначе любое
            // скрытие на другом сервере рвало бы рабочее соединение.
            if (row.isCurrent && TunnelVpnService.isRunning) {
                TunnelUi.sendServiceAction(
                    requireContext(),
                    TunnelVpnService.ACTION_SWITCH_SERVER,
                    TunnelVpnService.EXTRA_MANUAL to true
                )
            }
        }
        refreshRows()
        val text = if (hidden) {
            "Скрыт из автовыбора: ${row.label}"
        } else {
            "Узел снова доступен: ${row.label}"
        }
        Snackbar.make(binding.root, text, Snackbar.LENGTH_LONG)
            .setAction("Отменить") { restoreSelection(previousFavorites, previousBlacklisted) }
            .show()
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

    private companion object {
        /** Сколько результатов пинга копим до сброса в список. */
        const val PING_BATCH_SIZE = 5

        /** Максимальная пауза между сбросами: медленный пул не должен «замерзать». */
        const val PING_BATCH_DELAY_MS = 350L
    }
}
