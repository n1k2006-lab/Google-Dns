package com.example.googleautotunnel

import android.animation.AnimatorSet
import android.animation.ArgbEvaluator
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
import android.net.VpnService
import android.os.Bundle
import android.provider.Settings
import android.util.Property
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.core.widget.ImageViewCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.googleautotunnel.databinding.FragmentHomeBinding
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Вкладка «Главная»: всё, что нужно чаще всего — включить туннель и увидеть, что с ним.
 *
 * Карточка требований полностью скрывается, когда выданы и VPN-разрешение, и
 * Спецвозможности; если чего-то не хватает, внутри остаются только нужные кнопки.
 *
 * Hero-карточка (круг с иконкой питания + крупная фаза) плавно перекрашивается при
 * смене фазы: цвета идут через ValueAnimator/ArgbEvaluator, а в фазе STARTING круг
 * мягко пульсирует. Тики скорости каждые 3 секунды приходят с той же фазой, поэтому
 * аниматоры не перезапускаются, пока фаза действительно не изменится.
 *
 * Карточка соединения подписана на [TunnelState.state] и перерисовывается событием:
 * флаг и тег узла, плашка-бейдж Gemini, пинг, живая скорость и прогресс скана.
 * Пока туннель выключен, карточка показывает узел, который поднимется при запуске
 * ([NodeSelection.preferredOnStart]), и прячет пустую телеметрию; тап по карточке
 * открывает вкладку «Серверы».
 *
 * Ошибка запуска приходит в [TunnelState.Snapshot.lastError] и показывается отдельным
 * баннером под карточкой соединения с действиями «К серверам» и «Скрыть».
 */
class HomeFragment : Fragment(), TabScrollable {

    private var _binding: FragmentHomeBinding? = null
    private val binding get() = _binding!!

    /** Разрешение запросили тапом по большой карточке — после выдачи сразу включаем VPN. */
    private var startAfterPermission = false

    /** Фаза, для которой уже выставлены цвета и запущена пульсация (null — ещё не рисовали). */
    private var lastRenderedPhase: TunnelState.Phase? = null

    /** Текущий (возможно промежуточный) цвет карточки: стартовая точка следующей анимации. */
    private var currentCardBgColor: Int? = null

    /** Текущий цвет текста/иконок Hero-карточки. */
    private var currentContentColor: Int? = null

    /** Анимация смены фазы: отменяется при новом переходе и в onDestroyView. */
    private var colorAnimator: ValueAnimator? = null

    /** Пульсация круга с иконкой питания в фазе STARTING. */
    private var pulseAnimator: AnimatorSet? = null

    private val vpnPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        refreshSetupCard()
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
        _binding = FragmentHomeBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        binding.setupAccessibilityButton.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        binding.setupVpnPermissionButton.setOnClickListener { requestVpnPermission() }
        binding.vpnToggleCard.setOnClickListener {
            // Главное действие экрана: тактильное подтверждение, что тап принят.
            TunnelUi.hapticConfirm(it)
            onToggleCardClick()
        }
        binding.quickSwitchServer.setOnClickListener {
            // Смена сервера — это осознанный выбор из списка, а не случайный NEXT.
            (activity as? MainActivity)?.openTab(R.id.nav_servers)
        }
        binding.quickTrust.setOnClickListener {
            TunnelUi.hapticConfirm(it)
            trustCurrentNode()
        }
        binding.quickOpenGemini.setOnClickListener {
            startActivity(Intent(requireContext(), GeminiLauncherActivity::class.java))
        }
        // Тап по карточке соединения — самый короткий путь к списку серверов.
        binding.connectionCard.setOnClickListener {
            TunnelUi.hapticTap(it)
            (activity as? MainActivity)?.openTab(R.id.nav_servers)
        }
        binding.errorOpenServers.setOnClickListener {
            TunnelUi.hapticTap(it)
            (activity as? MainActivity)?.openTab(R.id.nav_servers)
        }
        binding.errorDismiss.setOnClickListener {
            TunnelUi.hapticTap(it)
            // «Скрыть» гасит баннер до следующей ошибки: снимок живёт в TunnelState.
            TunnelState.failure(null)
        }
        // Скан можно прервать прямо с главной: туннель при этом остаётся поднятым.
        binding.scanCancelButton.setOnClickListener {
            TunnelUi.hapticTap(it)
            TunnelUi.sendServiceAction(requireContext(), TunnelVpnService.ACTION_CANCEL_SCAN)
        }
        binding.setupBatteryButton.setOnClickListener {
            TunnelUi.hapticTap(it)
            // Системное окно про батарею больше не вылезает при старте приложения:
            // напоминание живёт в карточке, и отметка не даёт показать его повторно.
            Prefs.markBatteryPromptShown(requireContext())
            TunnelUi.openBatteryOptimizationSettings(requireContext())
            refreshSetupCard()
        }
        binding.setupBatteryDismissButton.setOnClickListener {
            TunnelUi.hapticTap(it)
            Prefs.markBatteryPromptShown(requireContext())
            refreshSetupCard()
        }

        // Стеклянные блики — только в режимах «Стекло»: в «Выкл» вид остаётся прежним.
        if (isGlassUiEnabled()) {
            GlassSurfaceDrawables.attachGlassHighlight(binding.vpnToggleCard)
            GlassSurfaceDrawables.attachGlassHighlight(binding.connectionCard)
            // Оптическая фаска с хроматической дисперсией: центр карточки остаётся
            // чётким, преломление живёт только по краю и следует за наклоном/скроллом.
            GlassLensRefraction.attachCardLens(binding.vpnToggleCard)
            GlassLensRefraction.attachCardLens(binding.connectionCard)
            // Прокрутка ленты сдвигает блик по граням (в «Выкл» слушателя нет вовсе).
            binding.root.setOnScrollChangeListener(
                View.OnScrollChangeListener { _, _, scrollY, _, _ ->
                    GlassLensRefraction.updateScrollOffset(scrollY)
                }
            )
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                TunnelState.state.collect { render(it) }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Разрешения могли выдать в системных настройках, пока приложение было свёрнуто.
        refreshSetupCard()
        render(TunnelState.snapshot())
    }

    /**
     * Вкладки переключаются через show/hide (см. `MainActivity.showTab`), поэтому
     * при возврате на «Главную» вызывается onHiddenChanged, а не onResume: без этого
     * карточка разрешений оставалась бы в состоянии до выдачи VPN-разрешения.
     */
    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (hidden || _binding == null) return
        refreshSetupCard()
        render(TunnelState.snapshot())
    }

    override fun onDestroyView() {
        super.onDestroyView()
        // Аниматоры держат ссылки на view: без отмены и обнуления они переживут экран.
        colorAnimator?.cancel()
        pulseAnimator?.cancel()
        colorAnimator = null
        pulseAnimator = null
        lastRenderedPhase = null
        currentCardBgColor = null
        currentContentColor = null
        // Блик живёт в overlay карточки: снимаем его, пока binding ещё доступен.
        if (_binding != null) {
            GlassSurfaceDrawables.cancelGlassGlint(binding.vpnToggleCard)
            // Линзы тоже живут в overlay: без снятия они держали бы ссылку на view.
            GlassLensRefraction.detachCardLens(binding.vpnToggleCard)
            GlassLensRefraction.detachCardLens(binding.connectionCard)
        }
        _binding = null
    }

    /**
     * Повторный тап по «Главной» в нижнем меню: содержимое плавно возвращается к началу.
     * ViewBinding обнуляется в [onDestroyView], поэтому проверяем его явно.
     */
    override fun scrollToTop() {
        if (_binding == null) return
        binding.root.smoothScrollTo(0, 0)
    }

    /**
     * Карточка требований: состояние считает [HomeSetupState] (чистая логика, покрыта
     * тестами), здесь только чтение флагов Android и раскладка кнопок.
     */
    private fun refreshSetupCard() {
        if (_binding == null || !isAdded) return
        val state = HomeSetupState.compute(
            vpnGranted = TunnelUi.isVpnPermissionGranted(requireContext()),
            accessibilityEnabled = TunnelUi.isAccessibilityEnabled(requireContext()),
            // В режиме exclude Спецвозможности не используются (см. MonitorDecision).
            excludeSplitMode = SplitMode.isExclude(Prefs.getSplitMode(requireContext())),
            batteryIgnored = TunnelUi.isBatteryOptimizationIgnored(requireContext()),
            batteryPromptDismissed = Prefs.wasBatteryPromptShown(requireContext()),
            // «Автозапуск при открытии приложений» выключен — Спецвозможности не нужны:
            // карточка требований не должна просить их включать.
            autoMonitorEnabled = Prefs.isAutoMonitorEnabled(requireContext())
        )
        binding.setupCard.isVisible = state.visible
        binding.setupAccessibilityButton.isVisible = state.showAccessibility
        binding.setupVpnPermissionButton.isVisible = state.showVpn
        binding.setupBatteryRow.isVisible = state.showBattery
        binding.setupBatteryDismissButton.isVisible = state.showBatteryDismiss
        binding.setupHint.text = state.hint
    }

    private fun requestVpnPermission() {
        val intent = VpnService.prepare(requireContext())
        if (intent != null) {
            vpnPermissionLauncher.launch(intent)
        } else {
            toast("VPN-разрешение уже выдано")
        }
        refreshSetupCard()
    }

    private fun onToggleCardClick() {
        if (TunnelVpnService.isRunning) {
            TunnelUi.sendServiceAction(requireContext(), TunnelVpnService.ACTION_STOP)
            // Страховка от дедупликации StateFlow: если снимок уже был STOPPED, повторная
            // эмиссия не придёт — перерисовываем карточку по свежим флагам сервиса,
            // чтобы «Активен» не висел до переключения вкладки.
            val root = view ?: return
            root.post {
                if (_binding != null) render(TunnelState.snapshot())
            }
            return
        }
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
    }

    private fun trustCurrentNode() {
        if (!TunnelVpnService.isRunning) {
            toast("Сначала запустите туннель")
            return
        }
        TunnelUi.sendServiceAction(requireContext(), TunnelVpnService.ACTION_TRUST_NODE)
        toast("Помечаю сервер как доверенный: автопереключение его не тронет")
    }

    /** Перерисовка по снимку [TunnelState]: никаких таймеров и опроса флагов. */
    private fun render(snapshot: TunnelState.Snapshot) {
        if (_binding == null) return
        val phase = TunnelState.effectivePhase(
            snapshot,
            TunnelVpnService.isRunning,
            TunnelVpnService.isReady
        )

        renderHero(phase)
        renderError(snapshot)
        renderConnection(snapshot, phase)
        renderScan(snapshot)
        renderQuickActions(phase, snapshot)
    }

    /**
     * Баннер последней ошибки: виден, только когда [TunnelState.failure] записал текст.
     * «Скрыть» очищает снимок, поэтому баннер гаснет сам, без локального флага.
     */
    private fun renderError(snapshot: TunnelState.Snapshot) {
        val message = snapshot.lastError?.trim().orEmpty()
        binding.errorCard.isVisible = message.isNotEmpty()
        binding.errorText.text = message
    }

    /**
     * Быстрые действия. Контейнер больше не прячется целиком: «Открыть Gemini» умеет
     * сама поднять туннель, поэтому нужна и при выключенном VPN. Смена сервера и
     * «Доверять» имеют смысл только на живом туннеле, а в фазе STARTING повторный
     * запуск Gemini только мешал бы — кнопка видна, но неактивна.
     *
     * В режиме «Только Smart DNS» «Доверять» скрыта: доступность там проверяется
     * прямой пробой DNS, и помечать сервер «доверенным» нечего.
     */
    private fun renderQuickActions(phase: TunnelState.Phase, snapshot: TunnelState.Snapshot) {
        val running = phase == TunnelState.Phase.RUNNING
        // Режим мог включить только что в настройках: снимок сервиса ещё старый.
        val smartDns = snapshot.smartDnsMode || Prefs.isSmartDnsMode(requireContext())
        // Контейнер остаётся на экране всегда: «Gemini» нужна в любой фазе, а при
        // скрытых соседях она растягивается на всю ширину и не выглядит «обрубком».
        binding.quickActions.isVisible = true
        binding.quickSwitchServer.isVisible = running
        binding.quickTrust.isVisible = running && !smartDns
        binding.quickOpenGemini.isEnabled = phase != TunnelState.Phase.STARTING
    }

    /**
     * Hero-карточка: цвета, подписи и пульсация фазы.
     *
     * Пока фаза та же (например, тик скорости раз в 3 секунды), аниматоры не трогаем —
     * иначе карточка дёргалась бы на каждом обновлении снимка.
     */
    private fun renderHero(phase: TunnelState.Phase) {
        if (lastRenderedPhase == phase) return
        val previousPhase = lastRenderedPhase
        val targetBg = ContextCompat.getColor(requireContext(), heroContainerColor(phase))
        val targetContent = ContextCompat.getColor(requireContext(), heroContentColor(phase))
        if (lastRenderedPhase == null) {
            // Первая отрисовка: цвета ставим мгновенно, без мигания из «пустого» состояния.
            applyHeroColors(targetBg, targetContent)
        } else {
            animateHeroColors(targetBg, targetContent)
        }
        binding.vpnStateTitle.text = when (phase) {
            TunnelState.Phase.RUNNING -> "Активен"
            TunnelState.Phase.STARTING -> "Подключение"
            TunnelState.Phase.STOPPED -> "Выключен"
        }
        binding.vpnStateSubtitle.text = when (phase) {
            TunnelState.Phase.RUNNING -> "Нажмите, чтобы выключить туннель"
            TunnelState.Phase.STARTING -> "Поднимаю туннель…"
            TunnelState.Phase.STOPPED -> "Нажмите, чтобы включить туннель"
        }
        binding.vpnProgress.isVisible = phase == TunnelState.Phase.STARTING
        updatePulse(phase)
        // Реальный переход в RUNNING (а не холодное открытие экрана) — короткий
        // диагональный пробег блика по Hero-карточке, только в стеклянных режимах.
        if (previousPhase != null &&
            previousPhase != TunnelState.Phase.RUNNING &&
            phase == TunnelState.Phase.RUNNING &&
            isGlassUiEnabled()
        ) {
            GlassSurfaceDrawables.playGlassGlint(binding.vpnToggleCard)
        }
        lastRenderedPhase = phase
    }

    /** Включён ли стеклянный режим: блики и анимации света нужны только тогда. */
    private fun isGlassUiEnabled(): Boolean =
        GlassMode.isEnabled(Prefs.getGlassMode(requireContext()))

    private fun heroContainerColor(phase: TunnelState.Phase): Int = when (phase) {
        TunnelState.Phase.RUNNING -> R.color.state_running_container
        TunnelState.Phase.STARTING -> R.color.state_starting_container
        TunnelState.Phase.STOPPED -> R.color.state_stopped_container
    }

    private fun heroContentColor(phase: TunnelState.Phase): Int = when (phase) {
        TunnelState.Phase.RUNNING -> R.color.state_running
        TunnelState.Phase.STARTING -> R.color.state_starting
        TunnelState.Phase.STOPPED -> R.color.state_stopped
    }

    /**
     * Единая точка применения палитры Hero-карточки: и мгновенный старт, и кадры
     * анимации идут сюда, поэтому текущий цвет всегда известен следующему переходу.
     */
    private fun applyHeroColors(bgColor: Int, contentColor: Int) {
        // Стеклянные режимы «Стекло»: карточка полупрозрачная и обведена тоном фазы,
        // чтобы сквозь неё читался градиент или обои. В режиме «Выкл» — как раньше.
        val glass = GlassMode.isEnabled(Prefs.getGlassMode(requireContext()))
        if (glass) {
            binding.vpnToggleCard.setCardBackgroundColor(
                ColorUtils.setAlphaComponent(bgColor, HERO_GLASS_ALPHA)
            )
            val density = binding.root.resources.displayMetrics.density
            binding.vpnToggleCard.strokeWidth =
                (HERO_GLASS_STROKE_DP * density).roundToInt().coerceAtLeast(1)
            binding.vpnToggleCard.strokeColor =
                ColorUtils.setAlphaComponent(contentColor, HERO_GLASS_STROKE_ALPHA)
        } else {
            binding.vpnToggleCard.setCardBackgroundColor(bgColor)
        }
        binding.vpnStateTitle.setTextColor(contentColor)
        binding.vpnStateSubtitle.setTextColor(contentColor)
        ImageViewCompat.setImageTintList(binding.vpnPowerIcon, ColorStateList.valueOf(contentColor))
        // Круг под иконкой — полупрозрачный оттенок того же цвета, а не отдельная краска.
        ViewCompat.setBackgroundTintList(
            binding.vpnIconContainer,
            ColorStateList.valueOf(ColorUtils.setAlphaComponent(contentColor, ICON_BADGE_ALPHA))
        )
        currentCardBgColor = bgColor
        currentContentColor = contentColor
    }

    /** Плавная смена фазы: отменяем прошлую анимацию, чтобы не спорить за один и тот же цвет. */
    private fun animateHeroColors(targetBg: Int, targetContent: Int) {
        colorAnimator?.cancel()
        val fromBg = currentCardBgColor ?: targetBg
        val fromContent = currentContentColor ?: targetContent
        val evaluator = ArgbEvaluator()
        colorAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = COLOR_ANIMATION_MS
            addUpdateListener { animation ->
                val fraction = animation.animatedFraction
                applyHeroColors(
                    evaluator.evaluate(fraction, fromBg, targetBg) as Int,
                    evaluator.evaluate(fraction, fromContent, targetContent) as Int
                )
            }
            start()
        }
    }

    /**
     * Пульсация круга с иконкой питания: только в фазе STARTING и только один раз —
     * повторный запуск на том же STARTING сбросил бы анимацию в начало.
     */
    private fun updatePulse(phase: TunnelState.Phase) {
        val container = binding.vpnIconContainer
        if (phase == TunnelState.Phase.STARTING) {
            if (pulseAnimator == null) {
                pulseAnimator = AnimatorSet().apply {
                    playTogether(
                        pulse(container, View.SCALE_X, 1f, 1.07f),
                        pulse(container, View.SCALE_Y, 1f, 1.07f),
                        pulse(container, View.ALPHA, 1f, 0.55f)
                    )
                    start()
                }
            }
        } else {
            pulseAnimator?.cancel()
            pulseAnimator = null
            container.scaleX = 1f
            container.scaleY = 1f
            container.alpha = 1f
        }
    }

    /** Одно «плечо» пульсации: 750 мс туда-обратно, бесконечно. */
    private fun pulse(
        target: View,
        property: Property<View, Float>,
        from: Float,
        to: Float
    ): ObjectAnimator = ObjectAnimator.ofFloat(target, property, from, to).apply {
        duration = PULSE_ANIMATION_MS
        repeatCount = ValueAnimator.INFINITE
        repeatMode = ValueAnimator.REVERSE
    }

    /**
     * Карточка соединения: флаг + тег узла, плашка Gemini, пинг и живой трафик.
     *
     * Пока туннель выключен, живой телеметрии нет: вместо плиток «—» и «↓ 0 Б/с»
     * показываем узел, который поднимется при запуске ([NodeSelection.preferredOnStart]).
     */
    private fun renderConnection(snapshot: TunnelState.Snapshot, phase: TunnelState.Phase) {
        val stopped = phase == TunnelState.Phase.STOPPED
        binding.connMetrics.isVisible = !stopped
        if (stopped) {
            // Выключенный туннель: показываем то, что поднимется при запуске. В режиме
            // «Только Smart DNS» это следующий DNS-сервер, а не узел подписки.
            if (Prefs.isSmartDnsMode(requireContext())) {
                renderSmartDnsStart()
            } else {
                renderStartNode(snapshot.currentNode)
            }
        } else {
            if (snapshot.smartDnsMode) {
                // «Сервер» Smart DNS — адрес DNS, а не тег узла: разбирать его как
                // ISO-код страны нельзя, поэтому флаг нейтральный, а подпись — имя.
                binding.connFlag.text = TunnelState.flag(snapshot)
                binding.connNode.text = snapshot.currentNodeLabel.ifEmpty { snapshot.currentNode }
                    .ifEmpty { "Smart DNS" }
            } else {
                binding.connFlag.text = TunnelState.flag(snapshot)
                // Реальная страна из пробы важнее тега: узел `EU-…` мог выходить из США,
                // и подпись «Европа» на главной вводила в заблуждение.
                val probedCode = snapshot.countryCode?.takeIf { it.isNotEmpty() && it != "EU" }
                val country = if (probedCode != null) {
                    GeminiRegions.label(probedCode).substringAfter(' ').trim()
                } else {
                    TunnelUi.countryNameOfTag(snapshot.currentNode)
                }
                binding.connNode.text = when {
                    snapshot.currentNode.isEmpty() -> "Узел не выбран"
                    country.isEmpty() -> snapshot.currentNode
                    else -> "$country · ${snapshot.currentNode}"
                }
            }
            // Подпись «Пинг» уже вынесена в заголовок плитки: здесь только значение.
            binding.connPing.text = if (snapshot.pingMs > 0) "${snapshot.pingMs} мс" else "—"
            binding.connPing.setTextColor(
                ContextCompat.getColor(requireContext(), TunnelUi.pingColor(snapshot.pingMs))
            )
            binding.connSpeed.text = "↓ ${TunnelState.formatSpeed(snapshot.rxBytesPerSec)}\n" +
                "↑ ${TunnelState.formatSpeed(snapshot.txBytesPerSec)}"
        }
        renderGeminiPill(snapshot, phase)
    }

    /**
     * Выключенный туннель в режиме «Только Smart DNS»: какой сервер поднимется.
     *
     * Правила те же, что у сервиса ([SmartDnsSelector.pickOnStart]): сохранённый выбор
     * остаётся, если про него нет свежего «регион закрыт», иначе берётся быстрый
     * подтверждённый сервер.
     */
    private fun renderSmartDnsStart() {
        val context = requireContext()
        val entry = SmartDnsSelector.pickOnStart(
            Prefs.getSmartDnsEntries(context),
            Prefs.getSelectedSmartDns(context),
            null,
            Prefs.getSmartDnsCache(context),
            System.currentTimeMillis()
        )
        binding.connFlag.text = TunnelState.SMART_DNS_FLAG
        binding.connNode.text = entry?.let { "Smart DNS: ${it.name}" } ?: "Smart DNS не выбран"
    }

    /**
     * Выключенный туннель: вместо пустых метрик — узел следующего запуска.
     * Пусто — сервис выберет сам (Clash API: selector → urltest), так и подписываем.
     */
    private fun renderStartNode(currentNode: String) {
        val node = preferredStartNode(currentNode)
        if (node.isEmpty()) {
            binding.connFlag.text = "🌍"
            binding.connNode.text = "Автовыбор при подключении"
            return
        }
        binding.connFlag.text = TunnelUi.flagOfTag(node)
        val country = TunnelUi.countryNameOfTag(node)
        binding.connNode.text = if (country.isEmpty()) {
            "Следующий запуск: $node"
        } else {
            "Следующий запуск: $country · $node"
        }
    }

    /**
     * Стартовый узел по тем же правилам, что и у сервиса ([NodeSelection.preferredOnStart]):
     * избранное важнее последнего использованного узла.
     */
    private fun preferredStartNode(currentNode: String): String {
        if (currentNode.isNotEmpty()) return currentNode
        val lastNode = TunnelUi.tunnelPrefs(requireContext())
            .getString(NodeSelection.KEY_LAST_NODE, null)
        val favorites = TunnelUi.loadFavoriteNodes(requireContext())
        return NodeSelection.preferredOnStart(lastNode, favorites)
    }

    /**
     * Pill-бейдж Gemini: текст без эмодзи (их заменяет иконка [binding.connGeminiIcon]),
     * заливка и цвет текста — из палитры состояний.
     *
     * Пока туннель выключен, проверять нечего — плашка нейтрально сообщает, что узел
     * готов к запуску (рядом уже подписан следующий узел из prefs).
     */
    private fun renderGeminiPill(snapshot: TunnelState.Snapshot, phase: TunnelState.Phase) {
        val text: String
        val iconRes: Int
        val containerRes: Int
        val contentRes: Int
        when {
            phase == TunnelState.Phase.STOPPED -> {
                text = "Готов к запуску"
                iconRes = R.drawable.ic_power
                containerRes = R.color.state_stopped_container
                contentRes = R.color.state_stopped
            }
            snapshot.geminiStatus == GeminiRegions.Status.OK -> {
                text = if (snapshot.pageVerified) "Gemini подтверждён" else "Gemini доступен"
                iconRes = R.drawable.ic_check_circle
                containerRes = R.color.state_running_container
                contentRes = R.color.state_running
            }
            snapshot.geminiStatus == GeminiRegions.Status.UNSUPPORTED -> {
                text = "Gemini недоступен"
                iconRes = R.drawable.ic_block
                containerRes = R.color.state_blocked_container
                contentRes = R.color.state_blocked
            }
            else -> {
                text = "Не проверено"
                iconRes = R.drawable.ic_help_outline
                containerRes = R.color.state_stopped_container
                contentRes = R.color.state_stopped
            }
        }
        val container = ContextCompat.getColor(requireContext(), containerRes)
        val content = ContextCompat.getColor(requireContext(), contentRes)
        binding.connGeminiPill.backgroundTintList = ColorStateList.valueOf(container)
        binding.connGeminiIcon.setImageResource(iconRes)
        ImageViewCompat.setImageTintList(binding.connGeminiIcon, ColorStateList.valueOf(content))
        binding.connGemini.setTextColor(content)
        binding.connGemini.text = text
    }

    /** Прогресс полного прохода Gemini — прямо на главном экране, внутри карточки. */
    private fun renderScan(snapshot: TunnelState.Snapshot) {
        binding.scanBox.isVisible = snapshot.scanActive
        if (!snapshot.scanActive) return
        // Без эмодзи: цифры выровнены tnum, а «найдено» читается как обычный текст.
        binding.scanText.text =
            "Проверяю Gemini: ${snapshot.scanChecked}/${snapshot.scanTotal}" +
                " · найдено ${snapshot.scanOk}"
        // Индикатор всегда determinate: переключение indeterminate у видимого
        // прогресс-бара не поддерживается и могло бы уронить экран.
        binding.scanBar.progress = if (snapshot.scanTotal > 0) {
            (snapshot.scanChecked * 100 / snapshot.scanTotal).coerceIn(0, 100)
        } else {
            0
        }
    }

    private fun toast(text: String) {
        Toast.makeText(requireContext(), text, Toast.LENGTH_SHORT).show()
    }

    private companion object {
        /** Плавная смена цвета Hero-карточки при переходе фазы. */
        const val COLOR_ANIMATION_MS = 260L

        /** Одно «плечо» пульсации круга с иконкой питания. */
        const val PULSE_ANIMATION_MS = 750L

        /** Прозрачность заливки круга под иконкой: 34/255 ≈ 13 % от цвета фазы. */
        const val ICON_BADGE_ALPHA = 34

        /** Прозрачность Hero-карточки в стеклянных режимах: 196/255 ≈ 77 %. */
        const val HERO_GLASS_ALPHA = 196

        /** Прозрачность обводки Hero-карточки: 84/255 ≈ 33 % от цвета фазы. */
        const val HERO_GLASS_STROKE_ALPHA = 84

        /** Толщина обводки Hero-карточки в стеклянных режимах, dp. */
        const val HERO_GLASS_STROKE_DP = 1f
    }
}
