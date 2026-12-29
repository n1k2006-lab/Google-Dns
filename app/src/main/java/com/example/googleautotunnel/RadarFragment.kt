package com.example.googleautotunnel

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.net.VpnService
import android.os.Bundle
import android.os.SystemClock
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import com.example.googleautotunnel.databinding.BottomSheetConnectionActionsBinding
import com.example.googleautotunnel.databinding.FragmentRadarBinding
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Вкладка «Радар соединений»: живой монитор активных потоков sing-box.
 *
 * Данные приходят из локального Clash API (`GET /connections`), который поднимает
 * встроенный движок — и полный конфиг, и режим «Только Smart DNS» (см.
 * [SmartDnsConfigBuilder]). В режиме v2rayNG своего туннеля нет, поэтому радар честно
 * показывает, что недоступен.
 *
 * Опрос живёт ровно столько, сколько экран виден: `pollJob` отменяется в `onStop()` и
 * при скрытии вкладки (`onHiddenChanged(true)`), пауза снимается кнопкой. База скоростей
 * (`previousById`, `lastSampleElapsedMs`) сбрасывается при возврате на вкладку и снятии
 * с паузы — иначе первый тик рисовал бы всплеск, равный трафику за всё время паузы.
 *
 * Список строит чистая модель [ConnectionRadarModel] (покрыта JVM-тестами), строки —
 * [ConnectionRadarAdapter] на `ListAdapter`/`DiffUtil`, поэтому скорости обновляются
 * без пересоздания карточек.
 */
class RadarFragment : Fragment(), TabScrollable {

    private var _binding: FragmentRadarBinding? = null
    private val binding get() = _binding!!

    /** Клиент Clash API: тот же (и с тем же секретом), что у сервиса. */
    private val clashApi: ClashApiClient by lazy { ClashApiClient.forContext(requireContext()) }

    private lateinit var adapter: ConnectionRadarAdapter

    /** Открытая шторка деталей: закрывается при уходе с экрана. */
    private var detailsSheet: BottomSheetDialog? = null

    /** Живой опрос Clash API: один Job на экран, отменяется при скрытии вкладки. */
    private var pollJob: Job? = null

    /** Пауза живого опроса: список и график замирают, кнопка меняет иконку. */
    private var paused = false

    /** Окно графика: не больше [TrafficSparklineView.MAX_POINTS] замеров. */
    private val sparkSamples = ArrayList<Long>(TrafficSparklineView.MAX_POINTS)

    /** Полный список последнего снимка: поиск и чипы фильтруют его без нового запроса. */
    private var allRows: List<ConnectionRadarModel.ConnectionRow> = emptyList()

    private var currentFilter = ConnectionRadarModel.Filter.ALL

    /** Счётчики прошлого тика: `id → (upload, download)` для дельт скорости. */
    private var previousById: Map<String, Pair<Long, Long>> = emptyMap()

    /** `uploadTotal`/`downloadTotal` прошлого тика: ловим перезапуск sing-box. */
    private var previousTotals: Pair<Long, Long>? = null

    /** Время прошлого замера для расчёта скорости; `0` — базы ещё нет. */
    private var lastSampleElapsedMs = 0L

    private var lastRxBytesPerSec = 0L
    private var lastTxBytesPerSec = 0L
    private var totalTraffic = 0L

    /** Список пуст после поиска и чипов: от этого зависит, что показывать в пустом состоянии. */
    private var visibleRowsEmpty = true

    private val vpnPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) startTunnel()
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentRadarBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        adapter = ConnectionRadarAdapter { row -> showConnectionDetails(row) }
        binding.radarList.layoutManager = LinearLayoutManager(requireContext())
        binding.radarList.adapter = adapter
        // Скорости обновляются каждые 2 секунды: анимация смены содержимого мигала бы.
        (binding.radarList.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
        // Стеклянные режимы: карточка сводки получает матовый блик и подсветку граней.
        if (GlassMode.isEnabled(Prefs.getGlassMode(requireContext()))) {
            GlassSurfaceDrawables.attachGlassHighlight(binding.radarSummaryCard)
            // Оптическая фаска с дисперсией: центр карточки остаётся чётким.
            GlassLensRefraction.attachCardLens(binding.radarSummaryCard)
            // Прокрутка потоков двигает блик по граням карточки сводки.
            binding.radarList.addOnScrollListener(
                object : RecyclerView.OnScrollListener() {
                    override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                        GlassLensRefraction.updateScrollOffset(
                            recyclerView.computeVerticalScrollOffset()
                        )
                    }
                }
            )
        }

        binding.radarSearch.doAfterTextChanged { refreshList() }

        binding.radarFilterChips.setOnCheckedStateChangeListener { _, checkedIds ->
            currentFilter = when (checkedIds.firstOrNull()) {
                R.id.radarChipProxy -> ConnectionRadarModel.Filter.PROXY
                R.id.radarChipDirect -> ConnectionRadarModel.Filter.DIRECT
                R.id.radarChipReject -> ConnectionRadarModel.Filter.REJECT
                else -> ConnectionRadarModel.Filter.ALL
            }
            refreshList()
        }

        binding.radarPauseButton.setOnClickListener {
            TunnelUi.hapticTap(it)
            togglePause()
        }
        binding.radarCloseAllButton.setOnClickListener {
            TunnelUi.hapticTap(it)
            confirmCloseAll()
        }
        binding.radarEmptyStartVpn.setOnClickListener { onStartVpnClicked() }

        updatePauseButton()
        updateEmptyState()
        observeTunnelState()
    }

    override fun onStart() {
        super.onStart()
        syncPolling()
    }

    override fun onResume() {
        super.onResume()
        if (_binding == null) return
        // Возврат на вкладку: база скоростей сбрасывается, всплеска на первом тике нет.
        if (!isHidden) resetBaselines()
        syncPolling()
    }

    /**
     * Переключение вкладок идёт через show/hide: скрытый радар обязан замолчать сразу,
     * иначе Clash API опрашивался бы с невидимого экрана и жёг батарею.
     */
    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (_binding == null) return
        if (hidden) {
            stopPolling()
            renderLiveDot(polling = false)
            return
        }
        resetBaselines()
        syncPolling()
        updateEmptyState()
    }

    override fun onStop() {
        stopPolling()
        if (_binding != null) renderLiveDot(polling = false)
        super.onStop()
    }

    override fun onDestroyView() {
        // Задачи и шторка держат ссылки на View: без отмены экран «жил» бы после ухода.
        stopPolling()
        detailsSheet?.dismiss()
        detailsSheet = null
        binding.radarList.adapter = null
        // Линза сводки живёт в overlay карточки: снимаем её вместе с адаптером.
        GlassLensRefraction.detachCardLens(binding.radarSummaryCard)
        super.onDestroyView()
        _binding = null
    }

    /** Повторный тап по «Радар» в нижнем меню: список плавно возвращается к началу. */
    override fun scrollToTop() {
        if (_binding == null) return
        binding.radarList.smoothScrollToPosition(0)
    }

    // --- Живой опрос Clash API ---

    /**
     * Опрос разрешён только когда экран реально виден и живёт во встроенном движке:
     * `_binding != null`, RESUMED, не скрыт, не на паузе, режим не v2rayNG, туннель поднят.
     */
    private fun pollingAllowed(): Boolean {
        if (_binding == null) return false
        val context = context ?: return false
        return isResumed && !isHidden && !paused &&
            Prefs.getMode(context) != Prefs.MODE_V2RAYNG &&
            TunnelVpnService.isRunning
    }

    /** Единственная точка включения/выключения опроса: зовётся из всех колбэков экрана. */
    private fun syncPolling() {
        if (_binding == null) return
        val allowed = pollingAllowed()
        if (allowed) startPolling() else stopPolling()
        renderLiveDot(allowed)
        updatePauseButton()
        updateEmptyState()
    }

    private fun startPolling() {
        if (pollJob?.isActive == true) return
        pollJob = viewLifecycleOwner.lifecycleScope.launch {
            while (isActive) {
                // Сеть и HTTP — только в IO: главный поток рисует список.
                val snapshot = withContext(Dispatchers.IO) { clashApi.fetchConnectionsSnapshot() }
                if (_binding == null) break
                applySnapshot(snapshot)
                delay(POLL_INTERVAL_MS)
            }
        }
    }

    private fun stopPolling() {
        pollJob?.cancel()
        pollJob = null
    }

    /**
     * Снимок Clash API → состояние экрана.
     *
     * Скорости считаются по дельте счётчиков соединений ([ConnectionRadarModel.buildRows]),
     * а общий трафик — по `uploadTotal`/`downloadTotal`: если они уменьшились, sing-box
     * перезапустился и база скоростей недействительна.
     */
    private fun applySnapshot(snapshot: ClashApiClient.ConnectionsSnapshot?) {
        if (_binding == null) return
        if (snapshot == null) {
            // API не ответил: туннель ещё поднимается или Clash API недоступен.
            allRows = emptyList()
            visibleRowsEmpty = true
            adapter.submitList(emptyList())
            updateEmptyState()
            return
        }
        val totals = previousTotals
        if (totals != null &&
            (snapshot.uploadTotal < totals.first || snapshot.downloadTotal < totals.second)
        ) {
            resetBaselines()
        }
        val now = SystemClock.elapsedRealtime()
        val elapsed = if (lastSampleElapsedMs > 0L) now - lastSampleElapsedMs else 0L
        val rows = ConnectionRadarModel.buildRows(snapshot, previousById, elapsed)
        lastSampleElapsedMs = now
        previousTotals = snapshot.uploadTotal to snapshot.downloadTotal
        previousById = snapshot.connections.associate {
            it.id to (it.uploadBytes to it.downloadBytes)
        }
        totalTraffic = snapshot.uploadTotal + snapshot.downloadTotal
        allRows = rows

        var rx = 0L
        var tx = 0L
        for (row in rows) {
            rx += row.rxBytesPerSec
            tx += row.txBytesPerSec
        }
        appendSparkSample(rx + tx)
        renderSummary(rows.size, rx, tx)
        refreshList()
    }

    /** Один замер графика: окно не растёт больше [TrafficSparklineView.MAX_POINTS]. */
    private fun appendSparkSample(value: Long) {
        if (_binding == null) return
        sparkSamples.add(if (value < 0L) 0L else value)
        while (sparkSamples.size > TrafficSparklineView.MAX_POINTS) {
            sparkSamples.removeAt(0)
        }
        binding.radarSparkline.submitSamples(sparkSamples)
    }

    /** Сводка: количество потоков, суммарная скорость и общий трафик. */
    private fun renderSummary(count: Int, rx: Long, tx: Long) {
        if (_binding == null) return
        lastRxBytesPerSec = rx
        lastTxBytesPerSec = tx
        binding.radarSummaryCount.text = getString(R.string.radar_active_count, count)
        binding.radarSummarySpeed.text = getString(
            R.string.radar_speed,
            TunnelState.formatSpeed(rx),
            TunnelState.formatSpeed(tx)
        )
        binding.radarSummaryFooter.text = getString(
            if (paused) R.string.radar_footer_paused else R.string.radar_footer_live,
            ConnectionRadarModel.formatBytes(totalTraffic)
        )
    }

    /** Поиск и чипы применяются к уже полученному снимку, без нового запроса. */
    private fun refreshList() {
        if (_binding == null) return
        updateFilterChips(ConnectionRadarModel.filterCounts(allRows))
        val visible = ConnectionRadarModel.filterRows(
            allRows,
            currentFilter,
            binding.radarSearch.text?.toString().orEmpty()
        )
        adapter.submitList(visible)
        visibleRowsEmpty = visible.isEmpty()
        updateEmptyState(visibleRowsEmpty)
    }

    /** Подписи чипов со счётчиками: «Все · 12», «proxy · 8». */
    private fun updateFilterChips(counts: ConnectionRadarModel.FilterCounts) {
        if (_binding == null) return
        binding.radarChipAll.text = chipText(getString(R.string.radar_chip_all), counts.all)
        binding.radarChipProxy.text = chipText(getString(R.string.radar_chip_proxy), counts.proxy)
        binding.radarChipDirect.text = chipText(getString(R.string.radar_chip_direct), counts.direct)
        binding.radarChipReject.text = chipText(getString(R.string.radar_chip_reject), counts.reject)
    }

    private fun chipText(label: String, count: Int): String =
        if (count > 0) getString(R.string.radar_chip_count, label, count) else label

    /**
     * Оффлайн-режим и пустые состояния.
     *
     * В v2rayNG своего туннеля нет — радар честно объясняет это и прячет кнопку запуска.
     * Выключенный туннель предлагает включить VPN. Пустой отфильтрованный список при
     * работающем туннеле — «Активных соединений нет» или «Ничего не найдено».
     */
    private fun updateEmptyState(visibleEmpty: Boolean = visibleRowsEmpty) {
        if (_binding == null) return
        val context = context ?: return
        val v2ray = Prefs.getMode(context) == Prefs.MODE_V2RAYNG
        val running = TunnelVpnService.isRunning
        val fullEmpty = v2ray || !running
        val empty = fullEmpty || visibleEmpty

        binding.radarSummaryCard.isVisible = !fullEmpty
        binding.radarSearchLayout.isVisible = !fullEmpty
        binding.radarFilterScroll.isVisible = !fullEmpty
        binding.radarEmpty.isVisible = empty
        binding.radarList.isVisible = !empty

        binding.radarEmptyTitle.text = when {
            v2ray -> getString(R.string.radar_v2rayng_title)
            !running -> getString(R.string.radar_offline_title)
            hasActiveFilter() -> getString(R.string.radar_empty_search_title)
            else -> getString(R.string.radar_empty_title)
        }
        binding.radarEmptyText.text = when {
            v2ray -> getString(R.string.radar_v2rayng_text)
            !running -> getString(R.string.radar_offline_text)
            hasActiveFilter() -> getString(R.string.radar_empty_search_text)
            else -> getString(R.string.radar_empty_text)
        }
        // В v2rayNG кнопка запуска не нужна: радар там не работает по определению.
        binding.radarEmptyStartVpn.isVisible = !v2ray && !running
        binding.radarPauseButton.isEnabled = !v2ray && running
        binding.radarCloseAllButton.isEnabled = !v2ray && running
    }

    /** Активен ли поиск или фильтр чипа: от этого зависит текст пустого состояния. */
    private fun hasActiveFilter(): Boolean =
        currentFilter != ConnectionRadarModel.Filter.ALL ||
            !binding.radarSearch.text.isNullOrBlank()

    /** Пауза живого опроса: снятие с паузы сбрасывает базу скоростей. */
    private fun togglePause() {
        if (_binding == null) return
        paused = !paused
        if (!paused) {
            // Иначе первый тик нарисовал бы всплеск, равный трафику за всё время паузы.
            resetBaselines()
        }
        updatePauseButton()
        renderSummary(allRows.size, lastRxBytesPerSec, lastTxBytesPerSec)
        syncPolling()
    }

    private fun updatePauseButton() {
        if (_binding == null) return
        binding.radarPauseButton.setImageResource(
            if (paused) R.drawable.ic_play_arrow else R.drawable.ic_pause
        )
        binding.radarPauseButton.contentDescription =
            getString(if (paused) R.string.radar_resume else R.string.radar_pause)
    }

    /** Точка live-индикатора: зелёная на живом опросе, серая на паузе/оффлайне. */
    private fun renderLiveDot(polling: Boolean) {
        if (_binding == null) return
        val context = context ?: return
        ViewCompat.setBackgroundTintList(
            binding.radarLiveDot,
            ColorStateList.valueOf(
                ContextCompat.getColor(
                    context,
                    if (polling) R.color.state_running else R.color.state_stopped
                )
            )
        )
    }

    /**
     * Сброс базы скоростей: следующий тик начнёт считать дельты заново, а не
     * «всплеск» за всё время, пока экран был скрыт или на паузе.
     */
    private fun resetBaselines() {
        lastSampleElapsedMs = 0L
        previousTotals = null
        previousById = emptyMap()
    }

    /**
     * Фаза туннеля: остановка чистит список, график и базу скоростей и снимает паузу,
     * запуск/смена режима — включает или выключает опрос.
     */
    private fun observeTunnelState() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                TunnelState.state.collect {
                    if (_binding == null) return@collect
                    if (!TunnelVpnService.isRunning) resetForStoppedTunnel()
                    syncPolling()
                }
            }
        }
    }

    /** Туннель выключили: показывать потоков нечего — очищаем всё, включая паузу. */
    private fun resetForStoppedTunnel() {
        if (_binding == null) return
        val hadContent = allRows.isNotEmpty() || sparkSamples.isNotEmpty()
        paused = false
        resetBaselines()
        allRows = emptyList()
        visibleRowsEmpty = true
        sparkSamples.clear()
        lastRxBytesPerSec = 0L
        lastTxBytesPerSec = 0L
        totalTraffic = 0L
        binding.radarSparkline.clear()
        if (hadContent) {
            adapter.submitList(emptyList())
            updateFilterChips(ConnectionRadarModel.filterCounts(emptyList()))
        }
        updatePauseButton()
        renderSummary(0, 0L, 0L)
        updateEmptyState()
    }

    // --- Закрытие соединений ---

    /** Корзина в шапке: подтверждение, затем `DELETE /connections`. */
    private fun confirmCloseAll() {
        if (_binding == null) return
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.radar_confirm_close_all_title)
            .setMessage(R.string.radar_confirm_close_all_text)
            .setPositiveButton(R.string.radar_confirm_close_all_action) { _, _ ->
                closeAllConnections()
            }
            .setNegativeButton(R.string.radar_cancel, null)
            .show()
    }

    private fun closeAllConnections() {
        viewLifecycleOwner.lifecycleScope.launch {
            val closed = withContext(Dispatchers.IO) { clashApi.closeAllConnections() }
            if (_binding == null) return@launch
            // Счётчики закрытых соединений больше не нужны: база скоростей сбрасывается.
            resetBaselines()
            allRows = emptyList()
            visibleRowsEmpty = true
            adapter.submitList(emptyList())
            updateFilterChips(ConnectionRadarModel.filterCounts(emptyList()))
            updateEmptyState(true)
            toast(
                getString(
                    if (closed) R.string.radar_closed_all else R.string.radar_close_all_failed
                )
            )
            refreshOnce()
        }
    }

    /** Внеочередной тик: список обновляется сразу, а не через 2 секунды. */
    private fun refreshOnce() {
        if (_binding == null) return
        viewLifecycleOwner.lifecycleScope.launch {
            val snapshot = withContext(Dispatchers.IO) { clashApi.fetchConnectionsSnapshot() }
            if (_binding == null) return@launch
            applySnapshot(snapshot)
        }
    }

    /** Одно соединение: `DELETE /connections/{id}` и мгновенное обновление списка. */
    private fun closeConnection(row: ConnectionRadarModel.ConnectionRow) {
        viewLifecycleOwner.lifecycleScope.launch {
            val closed = withContext(Dispatchers.IO) { clashApi.closeConnection(row.id) }
            if (_binding == null) return@launch
            previousById = previousById - row.id
            allRows = allRows.filterNot { it.id == row.id }
            refreshList()
            toast(
                getString(
                    if (closed) R.string.radar_connection_closed
                    else R.string.radar_connection_already_closed
                )
            )
            refreshOnce()
        }
    }

    // --- Шторка деталей соединения ---

    private fun showConnectionDetails(row: ConnectionRadarModel.ConnectionRow) {
        if (_binding == null) return
        val context = context ?: return
        val sheetBinding = BottomSheetConnectionActionsBinding.inflate(layoutInflater)
        val sheet = BottomSheetDialog(context)
        sheet.setContentView(sheetBinding.root)

        sheetBinding.sheetEndpoint.text = row.endpoint
        sheetBinding.sheetSubtitle.text = ConnectionRadarAdapter.subtitle(context, row)
        val style = ConnectionRadarAdapter.categoryStyle(row.category)
        sheetBinding.sheetCategory.text =
            context.getString(ConnectionRadarAdapter.categoryLabelRes(row.category))
        sheetBinding.sheetCategory.setTextColor(
            ContextCompat.getColor(context, style.textColorRes)
        )
        ViewCompat.setBackgroundTintList(
            sheetBinding.sheetCategory,
            ColorStateList.valueOf(ContextCompat.getColor(context, style.containerColorRes))
        )

        val unknown = context.getString(R.string.radar_unknown)
        sheetBinding.sheetDetailIp.text = context.getString(
            R.string.radar_detail_ip,
            ConnectionRadarModel.formatEndpoint("", row.destinationIp, row.destinationPort)
        )
        sheetBinding.sheetDetailNetwork.text = context.getString(
            R.string.radar_detail_network,
            row.networkLabel,
            row.inboundType.ifEmpty { unknown }
        )
        sheetBinding.sheetDetailChains.text = context.getString(
            R.string.radar_detail_chains,
            row.chains.joinToString(" → ").ifEmpty { unknown }
        )
        val ruleText = listOf(row.rule, row.rulePayload)
            .filter { it.isNotBlank() }
            .joinToString(" ")
            .ifEmpty { unknown }
        sheetBinding.sheetDetailRule.text = context.getString(R.string.radar_detail_rule, ruleText)
        sheetBinding.sheetDetailTraffic.text = context.getString(
            R.string.radar_detail_traffic,
            ConnectionRadarModel.formatBytes(row.downloadBytes),
            ConnectionRadarModel.formatBytes(row.uploadBytes)
        )
        sheetBinding.sheetDetailStart.text = context.getString(
            R.string.radar_detail_start,
            row.start.ifEmpty { unknown }
        )

        sheetBinding.sheetCopyEndpoint.setOnClickListener {
            TunnelUi.hapticTap(it)
            copyEndpoint(row)
            sheet.dismiss()
        }
        sheetBinding.sheetCloseConnection.setOnClickListener {
            TunnelUi.hapticTap(it)
            closeConnection(row)
            sheet.dismiss()
        }
        sheet.setOnDismissListener {
            if (detailsSheet === sheet) detailsSheet = null
        }
        detailsSheet?.dismiss()
        detailsSheet = sheet
        sheet.show()
    }

    /** «Копировать домен»: в буфер идёт имя хоста (или адрес, если домена нет). */
    private fun copyEndpoint(row: ConnectionRadarModel.ConnectionRow) {
        val context = context ?: return
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        if (clipboard == null) {
            toast(getString(R.string.radar_clipboard_unavailable))
            return
        }
        val text = row.rawHost.ifEmpty { row.endpoint }
        clipboard.setPrimaryClip(ClipData.newPlainText("connection", text))
        toast(getString(R.string.radar_domain_copied, text))
    }

    // --- Запуск VPN из пустого состояния ---

    private fun onStartVpnClicked() {
        val context = context ?: return
        val intent = VpnService.prepare(context)
        if (intent != null) {
            vpnPermissionLauncher.launch(intent)
        } else {
            startTunnel()
        }
    }

    private fun startTunnel() {
        val context = context ?: return
        TunnelUi.sendServiceAction(context, TunnelVpnService.ACTION_START)
    }

    private fun toast(text: String) {
        val context = context ?: return
        Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
    }

    private companion object {
        /** Период живого опроса: чаще двух секунд Clash API не нужен. */
        const val POLL_INTERVAL_MS = 2_000L
    }
}
