package com.example.googleautotunnel

import android.app.Activity
import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.googleautotunnel.databinding.FragmentHomeBinding
import kotlinx.coroutines.launch

/**
 * Вкладка «Главная»: всё, что нужно чаще всего — включить туннель и увидеть, что с ним.
 *
 * Карточка требований полностью скрывается, когда выданы и VPN-разрешение, и
 * Спецвозможности; если чего-то не хватает, внутри остаются только нужные кнопки.
 * Карточка соединения подписана на [TunnelState.state] и перерисовывается событием:
 * флаг и тег узла, вердикт Gemini, пинг, живая скорость и прогресс скана.
 */
class HomeFragment : Fragment() {

    private var _binding: FragmentHomeBinding? = null
    private val binding get() = _binding!!

    /** Разрешение запросили тапом по большой карточке — после выдачи сразу включаем VPN. */
    private var startAfterPermission = false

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
        binding.vpnToggleCard.setOnClickListener { onToggleCardClick() }
        binding.quickSwitchServer.setOnClickListener {
            // Смена сервера — это осознанный выбор из списка, а не случайный NEXT.
            (activity as? MainActivity)?.openTab(R.id.nav_servers)
        }
        binding.quickTrust.setOnClickListener { trustCurrentNode() }
        binding.quickOpenGemini.setOnClickListener {
            startActivity(Intent(requireContext(), GeminiLauncherActivity::class.java))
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
        _binding = null
    }

    /** Карточка требований: целиком скрыта, когда выдано всё; иначе — только нужные кнопки. */
    private fun refreshSetupCard() {
        if (_binding == null || !isAdded) return
        val accessibilityOk = TunnelUi.isAccessibilityEnabled(requireContext())
        val vpnOk = TunnelUi.isVpnPermissionGranted(requireContext())
        binding.setupCard.isVisible = !(accessibilityOk && vpnOk)
        binding.setupAccessibilityButton.isVisible = !accessibilityOk
        binding.setupVpnPermissionButton.isVisible = !vpnOk
        binding.setupHint.text = when {
            !accessibilityOk && !vpnOk ->
                "Включите Спецвозможности и выдайте разрешение VPN."
            !accessibilityOk ->
                "Осталось включить Спецвозможности: без них VPN не выключится " +
                    "при выходе из Gemini."
            else -> "Осталось выдать разрешение VPN."
        }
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

        val containerColor = when (phase) {
            TunnelState.Phase.RUNNING -> R.color.state_running_container
            TunnelState.Phase.STARTING -> R.color.state_starting_container
            TunnelState.Phase.STOPPED -> R.color.state_stopped_container
        }
        val contentColor = when (phase) {
            TunnelState.Phase.RUNNING -> R.color.state_running
            TunnelState.Phase.STARTING -> R.color.state_starting
            TunnelState.Phase.STOPPED -> R.color.state_stopped
        }
        binding.vpnToggleCard.setCardBackgroundColor(
            ContextCompat.getColor(requireContext(), containerColor)
        )
        val content = ContextCompat.getColor(requireContext(), contentColor)
        binding.vpnStateTitle.setTextColor(content)
        binding.vpnStateSubtitle.setTextColor(content)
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

        // Карточка соединения: флаг + тег узла, Gemini, пинг, живая скорость.
        binding.connFlag.text = TunnelState.flag(snapshot)
        val country = TunnelUi.countryNameOfTag(snapshot.currentNode)
        binding.connNode.text = when {
            snapshot.currentNode.isEmpty() -> "Узел не выбран"
            country.isEmpty() -> snapshot.currentNode
            else -> "$country · ${snapshot.currentNode}"
        }
        binding.connGemini.text = geminiText(snapshot, phase)
        binding.connPing.text =
            if (snapshot.pingMs > 0) "Пинг: ${snapshot.pingMs} мс" else "Пинг: —"
        binding.connPing.setTextColor(
            ContextCompat.getColor(requireContext(), pingColor(snapshot.pingMs))
        )
        binding.connSpeed.text = "↓ ${TunnelState.formatSpeed(snapshot.rxBytesPerSec)}" +
            " · ↑ ${TunnelState.formatSpeed(snapshot.txBytesPerSec)}"

        // Прогресс полного прохода Gemini — прямо на главном экране.
        binding.scanBox.isVisible = snapshot.scanActive
        if (snapshot.scanActive) {
            binding.scanText.text =
                "Проверяю Gemini: ${snapshot.scanChecked}/${snapshot.scanTotal}" +
                    " · ✅ ${snapshot.scanOk}"
            // Индикатор всегда determinate: переключение indeterminate у видимого
            // прогресс-бара не поддерживается и могло бы уронить экран.
            binding.scanBar.progress = if (snapshot.scanTotal > 0) {
                (snapshot.scanChecked * 100 / snapshot.scanTotal).coerceIn(0, 100)
            } else {
                0
            }
        }

        binding.quickActions.isVisible = phase == TunnelState.Phase.RUNNING
    }

    private fun geminiText(
        snapshot: TunnelState.Snapshot,
        phase: TunnelState.Phase
    ): String {
        if (phase == TunnelState.Phase.STOPPED) return "❔ ещё не проверено"
        return when (snapshot.geminiStatus) {
            GeminiRegions.Status.OK ->
                if (snapshot.pageVerified) "✅ Проверено страницей" else "✅ Gemini доступен"
            GeminiRegions.Status.UNSUPPORTED -> "🚫 Gemini недоступен в этом регионе"
            GeminiRegions.Status.UNKNOWN -> "❔ ещё не проверено"
        }
    }

    /** Цвет пинга: зелёный <120 мс, жёлтый <250 мс, красный >=250 мс. */
    private fun pingColor(delayMs: Int): Int = when {
        delayMs <= 0 -> R.color.state_stopped
        delayMs < 120 -> R.color.ping_fast
        delayMs < 250 -> R.color.ping_medium
        else -> R.color.ping_slow
    }

    private fun toast(text: String) {
        Toast.makeText(requireContext(), text, Toast.LENGTH_SHORT).show()
    }
}
