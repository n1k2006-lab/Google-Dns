package com.example.googleautotunnel

import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.net.VpnService
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.ColorRes
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.fragment.app.setFragmentResultListener
import androidx.lifecycle.lifecycleScope
import com.example.googleautotunnel.databinding.FragmentSettingsBinding
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.chip.Chip
import com.google.android.material.color.DynamicColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.slider.Slider
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Вкладка «Настройки»: всё, что раньше было разбросано по одной длинной ленте.
 *
 * Настройки сгруппированы по смыслу в `MaterialCardView`: движок, приложения в туннеле,
 * подписки, автоотключение (режим + задержка [AppMonitorService]), опции и система
 * (разрешения, бэкап, логи). Кнопка «Разрешения» открывает Спецвозможности, запрос VPN
 * и настройки батареи в любой момент, а не только при первом запуске.
 */
class SettingsFragment : Fragment(), TabScrollable {

    companion object {
        /** Пауза в наборе подписки: prefs не пишутся на каждый символ. */
        private const val SUBSCRIPTION_SAVE_DELAY_MS = 400L

        /** Имя файла бэкапа по умолчанию для `CreateDocument`. */
        private const val BACKUP_FILE_NAME = "google-auto-tunnel-backup.json"

        /** Файловые менеджеры метят `.json` по-разному — принимаем все частые типы. */
        private val BACKUP_MIME_TYPES =
            arrayOf("application/json", "text/plain", "application/octet-stream")

        /** Пункты компактного меню подписки (⋮): id однозначно опознают действие. */
        private const val MENU_ACTION_SOLO = 1
        private const val MENU_ACTION_ENABLE_ALL = 2
        private const val MENU_ACTION_COPY = 3
        private const val MENU_ACTION_DELETE = 4
    }

    private var _binding: FragmentSettingsBinding? = null
    private val binding get() = _binding!!

    /** Отложенное автосохранение поля подписок. */
    private val saveHandler = Handler(Looper.getMainLooper())
    private val saveSubscriptionRunnable = Runnable { saveSubscriptionNow() }

    /** Подавляет слушатели на время программного обновления полей (импорт, вставка). */
    private var suppressListeners = false

    /**
     * Сколько источников было в списке на прошлой отрисовке: многострочное поле
     * (`proxyInput`) показывается, только когда список опустел — иначе ручной
     * редактор оставался бы открытым после каждого обновления списка.
     */
    private var renderedSourceCount = -1

    private val vpnPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        updatePermissionsStatus()
        toast("Статус VPN-разрешения обновлён")
    }

    /** «Экспорт в файл»: системный диалог сохранения, имя по умолчанию — [BACKUP_FILE_NAME]. */
    private val exportBackupLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) writeBackupFile(uri)
    }

    /** «Импорт из файла»: JSON, выбранный в системном проводнике. */
    private val importBackupLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) readBackupFile(uri)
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

        // Список приложений сохраняется сам (AppPickerDialogFragment): здесь только
        // обновляем счётчик и предлагаем применить изменения к работающему туннелю.
        parentFragmentManager.setFragmentResultListener(
            AppPickerDialogFragment.REQUEST_KEY,
            viewLifecycleOwner
        ) { _, _ ->
            updateAppsSummary()
            promptApplyRestart()
        }

        setupModeSelector()
        setupSplitModeSelector()
        setupStopModeSelector()
        setupAutoMonitorSwitch()
        setupMonitorDelaySelector()
        setupNotificationStyleSelector()
        setupThemeSelector()
        setupGlassModeSelector()
        setupWallpaperFrost()
        setupBypassLocalDomainsSwitch()
        setupSmartDnsOptions()
        setupListeners()

        updateAppsSummary()
        updateSubscriptionSummary()
        // Новое представление — видимость редактора пересчитываем с нуля.
        renderedSourceCount = -1
        renderSourcesList()
        updatePermissionsStatus()
        // Скрываем блоки, которые не работают в выбранном движке/режиме Split.
        updateContextualAvailability()
        // Стеклянные режимы: карточки настроек получают оптическую фаску с дисперсией,
        // а прокрутка ленты сдвигает блик по граням. В режиме «Выкл» — ничего.
        if (GlassMode.isEnabled(Prefs.getGlassMode(requireContext()))) {
            GlassLensRefraction.attachCardLens(binding.themeCard)
            GlassLensRefraction.attachCardLens(binding.subscriptionCard)
            GlassLensRefraction.attachCardLens(binding.optionsCard)
            GlassLensRefraction.attachCardLens(binding.notificationCard)
            binding.root.setOnScrollChangeListener(
                View.OnScrollChangeListener { _, _, scrollY, _, _ ->
                    GlassLensRefraction.updateScrollOffset(scrollY)
                }
            )
        }
    }

    override fun onPause() {
        super.onPause()
        // Последний ввод в поле подписки должен сохраниться даже при быстром уходе
        // с экрана: отложенная запись иначе осталась бы в Handler'е.
        saveHandler.removeCallbacks(saveSubscriptionRunnable)
        saveSubscriptionNow()
    }

    override fun onResume() {
        super.onResume()
        // Разрешения могли выдать в системных настройках, пока экран был неактивен.
        updatePermissionsStatus()
        updateContextualAvailability()
    }

    /**
     * Вкладки переключаются через show/hide (`MainActivity.showTab`), поэтому уход
     * с экрана приходит в onHiddenChanged, а не в onPause.
     *
     * При скрытии недописанные подписки сохраняются сразу (отложенный Runnable иначе
     * ждал бы возврата на вкладку), а при показе подтягиваем статусы и поле подписки:
     * ссылку могли добавить из другого приложения (`ACTION_SEND`/`ACTION_VIEW`),
     * и поле осталось бы со старым текстом.
     */
    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (_binding == null) return
        if (hidden) {
            saveHandler.removeCallbacks(saveSubscriptionRunnable)
            saveSubscriptionNow()
            return
        }
        updatePermissionsStatus()
        updateContextualAvailability()
        updateSubscriptionSummary()
        val saved = Prefs.getProxyUri(requireContext())
        if (saved != binding.proxyInput.text?.toString().orEmpty()) {
            suppressListeners = true
            try {
                binding.proxyInput.setText(saved)
            } finally {
                suppressListeners = false
            }
        }
        renderSourcesList()
    }

    override fun onDestroyView() {
        saveHandler.removeCallbacks(saveSubscriptionRunnable)
        // Оптические линзы живут в overlay карточек: снимаем их, пока binding доступен.
        if (_binding != null) {
            GlassLensRefraction.detachCardLens(binding.themeCard)
            GlassLensRefraction.detachCardLens(binding.subscriptionCard)
            GlassLensRefraction.detachCardLens(binding.optionsCard)
            GlassLensRefraction.detachCardLens(binding.notificationCard)
        }
        super.onDestroyView()
        _binding = null
    }

    /**
     * Повторный тап по «Настройкам» в нижнем меню: лента плавно возвращается к началу,
     * введённый текст и выбранные режимы при этом сохраняются.
     */
    override fun scrollToTop() {
        if (_binding == null) return
        binding.root.smoothScrollTo(0, 0)
    }

    private fun tunnelPrefs() = TunnelUi.tunnelPrefs(requireContext())

    /**
     * Движок: сегментированный переключатель. У `MaterialButtonToggleGroup` своё
     * событие `addOnButtonCheckedListener`, а выбор выставляется через `check(id)`,
     * поэтому слушатели RadioGroup здесь больше не используются.
     *
     * Три движка: встроенный sing-box, внешний v2rayNG и «Только Smart DNS»
     * ([Prefs.MODE_SMART_DNS]). Переключение между встроенным и Smart DNS меняет
     * конфиг целиком (подписка ↔ минимальный DNS-конфиг), поэтому работающему
     * туннелю сразу предлагается «Применить» — иначе до перезапуска остался бы
     * старый режим и пользователь видел бы «ничего не изменилось».
     */
    private fun setupModeSelector() {
        syncModeButtons()
        binding.modeGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked || suppressListeners) return@addOnButtonCheckedListener
            TunnelUi.hapticTap(binding.modeGroup)
            val previous = Prefs.getMode(requireContext())
            val mode = when (checkedId) {
                R.id.rbV2rayNg -> Prefs.MODE_V2RAYNG
                R.id.rbSmartDns -> Prefs.MODE_SMART_DNS
                else -> Prefs.MODE_BUILTIN
            }
            Prefs.setMode(requireContext(), mode)
            // Движок меняет подписи виджета («VPN» / «DNS» / «Режим v2rayNG») и набор
            // его кнопок — перерисовываем сразу, не дожидаясь следующего события сервиса.
            TunnelWidgetProvider.requestUpdate(requireContext(), force = true)
            // Блоки, которые в выбранном движке не используются, сразу скрываются.
            updateContextualAvailability()
            // v2rayNG подхватит сам себя при следующем запуске, а встроенный режим и
            // Smart DNS отличаются конфигом TUN — работающему туннелю нужен перезапуск.
            val tunnelSwitch = (previous == Prefs.MODE_BUILTIN && mode == Prefs.MODE_SMART_DNS) ||
                (previous == Prefs.MODE_SMART_DNS && mode == Prefs.MODE_BUILTIN)
            if (tunnelSwitch) promptApplyRestart()
        }
    }

    /** Показывает в группе движок из prefs (старт экрана и импорт бэкапа). */
    private fun syncModeButtons() {
        val id = when (Prefs.getMode(requireContext())) {
            Prefs.MODE_V2RAYNG -> R.id.rbV2rayNg
            Prefs.MODE_SMART_DNS -> R.id.rbSmartDns
            else -> R.id.rbBuiltin
        }
        binding.modeGroup.check(id)
    }

    /**
     * Блокировка QUIC для режима «Только Smart DNS».
     *
     * Мобильный Gemini и Chrome ходят в Google по HTTP/3 (UDP/443), и без этого
     * правила заблокированный SNI-прокси обходился бы мимо DNS. Значение читает
     * сервис при сборке конфига, поэтому работающему туннелю предлагается «Применить».
     */
    private fun setupSmartDnsOptions() {
        binding.smartDnsBlockQuicSwitch.isChecked = Prefs.isSmartDnsBlockQuic(requireContext())
        binding.smartDnsBlockQuicSwitch.setOnCheckedChangeListener { buttonView, checked ->
            if (suppressListeners) return@setOnCheckedChangeListener
            TunnelUi.hapticTap(buttonView)
            Prefs.setSmartDnsBlockQuic(requireContext(), checked)
            promptApplyRestart()
        }
    }

    /**
     * Режим Split Tunneling: include — через VPN только отмеченные приложения,
     * exclude — весь телефон, кроме отмеченных. Меняется одним тапом и сохраняется
     * сразу; работающему туннелю предлагается «Применить» (пересборка TUN).
     */
    private fun setupSplitModeSelector() {
        syncSplitModeButtons()
        binding.splitModeGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked || suppressListeners) return@addOnButtonCheckedListener
            TunnelUi.hapticTap(binding.splitModeGroup)
            Prefs.setSplitMode(
                requireContext(),
                if (checkedId == R.id.rbSplitExclude) SplitMode.EXCLUDE else SplitMode.INCLUDE
            )
            updateAppsSummary()
            // В exclude монитор не управляет туннелем, а Спецвозможности не нужны:
            // пояснение под чипами и плашка разрешений меняются вместе с режимом.
            updateContextualAvailability()
            updatePermissionsStatus()
            promptApplyRestart()
        }
    }

    private fun syncSplitModeButtons() {
        val exclude = SplitMode.isExclude(Prefs.getSplitMode(requireContext()))
        binding.splitModeGroup.check(if (exclude) R.id.rbSplitExclude else R.id.rbSplitInclude)
    }

    private fun setupStopModeSelector() {
        syncStopModeButtons()

        binding.stopModeGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked || suppressListeners) return@addOnButtonCheckedListener
            TunnelUi.hapticTap(binding.stopModeGroup)
            val mode = when (checkedId) {
                R.id.rbStopIdle -> TunnelVpnService.MODE_IDLE
                R.id.rbStopManual -> TunnelVpnService.MODE_MANUAL
                else -> TunnelVpnService.MODE_SCREEN_OFF
            }
            tunnelPrefs().edit()
                .putString(TunnelVpnService.KEY_STOP_MODE, mode)
                .apply()
            updateStopModeHint(mode)
            if (TunnelVpnService.isRunning) {
                TunnelUi.sendServiceAction(
                    requireContext(),
                    TunnelVpnService.ACTION_UPDATE_MODE
                )
            }
        }
    }

    /** Показывает в группе тот режим автоотключения, который сохранён в prefs. */
    private fun syncStopModeButtons() {
        val mode = tunnelPrefs().getString(
            TunnelVpnService.KEY_STOP_MODE,
            TunnelVpnService.MODE_SCREEN_OFF
        ) ?: TunnelVpnService.MODE_SCREEN_OFF

        val id = when (mode) {
            TunnelVpnService.MODE_IDLE -> R.id.rbStopIdle
            TunnelVpnService.MODE_MANUAL -> R.id.rbStopManual
            else -> R.id.rbStopScreenOff
        }
        binding.stopModeGroup.check(id)
        updateStopModeHint(mode)
    }

    /**
     * Короткие подписи «Экран / Простой / Вручную» без пояснения читались бы
     * двусмысленно, поэтому выбранный режим расшифровывается одной строкой.
     */
    private fun updateStopModeHint(mode: String) {
        binding.stopModeHint.text = when (mode) {
            TunnelVpnService.MODE_IDLE -> "Отключится через 3 минуты без трафика"
            TunnelVpnService.MODE_MANUAL -> "Работает, пока не выключите вручную"
            else -> "Отключится через 60 сек после выключения экрана"
        }
    }

    /**
     * «Автозапуск при открытии приложений»: включает [AppMonitorService] (Спецвозможности).
     *
     * Некоторым пользователям Спецвозможности включать нельзя или не хочется (банковские
     * приложения, расход батареи): они поднимают VPN вручную, ярлыком Gemini или плиткой.
     * Выключение сразу гасит чипы задержки и просит пересчитать карточку требований.
     */
    private fun setupAutoMonitorSwitch() {
        binding.autoMonitorSwitch.isChecked = Prefs.isAutoMonitorEnabled(requireContext())
        binding.autoMonitorSwitch.setOnCheckedChangeListener { buttonView, checked ->
            if (suppressListeners) return@setOnCheckedChangeListener
            TunnelUi.hapticTap(buttonView)
            Prefs.setAutoMonitorEnabled(requireContext(), checked)
            // Задержка автоотключения без монитора не работает, а плашка разрешений
            // меняется на «Не требуется» — пересчитываем оба блока сразу.
            updateContextualAvailability()
            updatePermissionsStatus()
        }
    }

    /** Задержка автоотключения после ухода из целевого приложения: 5/15/30/60 сек. */
    private fun setupMonitorDelaySelector() {
        syncMonitorDelayChips()
        binding.monitorDelayGroup.setOnCheckedStateChangeListener { _, checkedIds ->
            if (suppressListeners) return@setOnCheckedStateChangeListener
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

    /**
     * Стиль уведомления: «Невидимое» / «Минимализм» (по умолчанию) / «Подробное».
     * Сохраняется сразу; работающему туннелю отправляется просьба перерисовать шторку,
     * чтобы канал `IMPORTANCE_MIN` ↔ `IMPORTANCE_LOW` переключился без перезапуска VPN.
     */
    private fun setupNotificationStyleSelector() {
        syncNotificationStyleChips()
        binding.notificationStyleGroup.setOnCheckedStateChangeListener { _, checkedIds ->
            if (suppressListeners) return@setOnCheckedStateChangeListener
            val style = when (checkedIds.firstOrNull()) {
                R.id.chipNotifMinimal -> NotificationStyle.MINIMAL
                R.id.chipNotifDetailed -> NotificationStyle.DETAILED
                else -> NotificationStyle.COMPACT
            }
            Prefs.setNotificationStyle(requireContext(), style)
            updateNotificationStyleHint(style)
            if (TunnelVpnService.isRunning) {
                TunnelUi.sendServiceAction(
                    requireContext(),
                    TunnelVpnService.ACTION_UPDATE_NOTIFICATION_STYLE
                )
            }
        }
    }

    private fun syncNotificationStyleChips() {
        val style = Prefs.getNotificationStyle(requireContext())
        val chip = when (style) {
            NotificationStyle.MINIMAL -> R.id.chipNotifMinimal
            NotificationStyle.DETAILED -> R.id.chipNotifDetailed
            else -> R.id.chipNotifCompact
        }
        binding.notificationStyleGroup.check(chip)
        updateNotificationStyleHint(style)
    }

    private fun updateNotificationStyleHint(style: String) {
        binding.notificationStyleHint.text = when (style) {
            NotificationStyle.MINIMAL ->
                "Без иконки в верхней строке и без скорости · только страна, узел и «Остановить»"
            NotificationStyle.DETAILED ->
                "Иконка в верхней строке, полный статус, скорость и список серверов в шторке"
            else ->
                "Без иконки в верхней строке · страна, пинг, скорость при трафике и «Сменить / Стоп»"
        }
    }

    /**
     * Тема: «Системная» / «Светлая» / «Тёмная». Значение сохраняется сразу, а ночной
     * режим применяется через [applyNightMode]: AppCompat сам пересоздаёт экраны,
     * поэтому вручную `recreate()` здесь не нужен.
     */
    private fun setupThemeSelector() {
        syncThemeChips()
        binding.themeGroup.setOnCheckedStateChangeListener { _, checkedIds ->
            if (suppressListeners) return@setOnCheckedStateChangeListener
            val mode = when (checkedIds.firstOrNull()) {
                R.id.chipThemeLight -> AppThemeMode.LIGHT
                R.id.chipThemeDark -> AppThemeMode.DARK
                else -> AppThemeMode.SYSTEM
            }
            TunnelUi.hapticTap(binding.themeGroup)
            Prefs.setThemeMode(requireContext(), mode)
            applyNightMode(requireContext())
        }
        setupDynamicColors()
    }

    /** Показывает в группе тему из prefs (старт экрана и импорт бэкапа). */
    private fun syncThemeChips() {
        val id = when (AppThemeMode.normalize(Prefs.getThemeMode(requireContext()))) {
            AppThemeMode.LIGHT -> R.id.chipThemeLight
            AppThemeMode.DARK -> R.id.chipThemeDark
            else -> R.id.chipThemeSystem
        }
        binding.themeGroup.check(id)
    }

    /**
     * Material You: переключатель показываем только там, где динамические цвета реально
     * доступны (Android 12+). Включение пересоздаёт Activity — палитра применяется в
     * `MainActivity.onCreate` до `setContentView`, иначе цвета не подхватятся.
     */
    private fun setupDynamicColors() {
        val available = DynamicColors.isDynamicColorAvailable()
        binding.dynamicColorsSwitch.isVisible = available
        binding.dynamicColorsHint.isVisible = available
        binding.dynamicColorsSwitch.isChecked = Prefs.isDynamicColorsEnabled(requireContext())
        binding.dynamicColorsSwitch.setOnCheckedChangeListener { buttonView, checked ->
            if (suppressListeners) return@setOnCheckedChangeListener
            TunnelUi.hapticTap(buttonView)
            Prefs.setDynamicColorsEnabled(requireContext(), checked)
            activity?.recreate()
        }
    }

    /**
     * Прозрачность «Стекло»: «Выкл» / «Градиент» / «Обои».
     *
     * Режим применяется в `MainActivity.onCreate` (оверлей поверхностей + живой фон),
     * поэтому после сохранения экран пересоздаётся — иначе стекло включилось бы
     * только со следующего запуска.
     */
    private fun setupGlassModeSelector() {
        syncGlassModeChips()
        updateGlassModeHint(Prefs.getGlassMode(requireContext()))
        binding.glassModeGroup.setOnCheckedStateChangeListener { _, checkedIds ->
            if (suppressListeners) return@setOnCheckedStateChangeListener
            val mode = when (checkedIds.firstOrNull()) {
                R.id.chipGlassGradient -> GlassMode.GRADIENT
                R.id.chipGlassWallpaper -> GlassMode.WALLPAPER
                else -> GlassMode.OFF
            }
            TunnelUi.hapticTap(binding.glassModeGroup)
            Prefs.setGlassMode(requireContext(), mode)
            updateGlassModeHint(mode)
            activity?.recreate()
        }
    }

    /** Показывает в группе стиль из prefs (старт экрана и импорт бэкапа). */
    private fun syncGlassModeChips() {
        val id = when (GlassMode.normalize(Prefs.getGlassMode(requireContext()))) {
            GlassMode.GRADIENT -> R.id.chipGlassGradient
            GlassMode.WALLPAPER -> R.id.chipGlassWallpaper
            else -> R.id.chipGlassOff
        }
        binding.glassModeGroup.check(id)
    }

    /** Подсказка под чипами: что именно делает выбранный режим прозрачности. */
    private fun updateGlassModeHint(mode: String) {
        binding.glassModeHint.text = getString(
            when (GlassMode.normalize(mode)) {
                GlassMode.GRADIENT -> R.string.glass_hint_gradient
                GlassMode.WALLPAPER -> R.string.glass_hint_wallpaper
                else -> R.string.glass_hint_off
            }
        )
    }

    /**
     * Ползунок «Матовость обоев» (`0..100 %`).
     *
     * При перетаскивании значение сразу уходит в [MainActivity.updateWallpaperFrostLive] —
     * блюр и scrim пересобираются в текущем окне без `recreate()`. В prefs значение
     * попадает при отпускании пальца (и при программной установке), чтобы ввод не
     * тормозил из-за записи на каждый кадр.
     */
    private fun setupWallpaperFrost() {
        syncWallpaperFrost()
        binding.wallpaperFrostSlider.addOnChangeListener { _, value, fromUser ->
            val frost = GlassFxMath.clampWallpaperFrost(value.toInt())
            updateWallpaperFrostValue(frost)
            if (fromUser) {
                // Живой предпросмотр при перетаскивании, без записи на каждый шаг.
                (activity as? MainActivity)?.updateWallpaperFrostLive(frost)
            } else if (!suppressListeners) {
                // Программная установка (accessibility, импорт): сохраняем сразу.
                Prefs.setWallpaperFrost(requireContext(), frost)
                (activity as? MainActivity)?.updateWallpaperFrostLive(frost)
                // Матовость виджета — тот же ползунок: перерисовываем без троттлинга.
                TunnelWidgetProvider.requestUpdate(requireContext(), force = true)
            }
        }
        binding.wallpaperFrostSlider.addOnSliderTouchListener(
            object : Slider.OnSliderTouchListener {
                override fun onStartTrackingTouch(slider: Slider) = Unit

                override fun onStopTrackingTouch(slider: Slider) {
                    Prefs.setWallpaperFrost(
                        requireContext(),
                        GlassFxMath.clampWallpaperFrost(slider.value.toInt())
                    )
                    // Палец отпущен — итоговое значение матовости уходит и в виджет.
                    TunnelWidgetProvider.requestUpdate(requireContext(), force = true)
                }
            }
        )
    }

    /** Секция матовости видна только в режиме «Обои»: ползунок синхронизируется с prefs. */
    private fun syncWallpaperFrost() {
        val wallpaper = GlassMode.isWallpaper(Prefs.getGlassMode(requireContext()))
        binding.wallpaperFrostContainer.isVisible = wallpaper
        val frost = Prefs.getWallpaperFrost(requireContext())
        suppressListeners = true
        try {
            binding.wallpaperFrostSlider.value = frost.toFloat()
        } finally {
            suppressListeners = false
        }
        updateWallpaperFrostValue(frost)
    }

    /** Подпись значения: «Прозрачно · 0 %», «55 %», «Матовое · 100 %». */
    private fun updateWallpaperFrostValue(frostPercent: Int) {
        val frost = GlassFxMath.clampWallpaperFrost(frostPercent)
        binding.wallpaperFrostValue.text = when {
            frost <= 0 -> getString(R.string.glass_frost_value_clear, frost)
            frost >= 100 -> getString(R.string.glass_frost_value_matte, frost)
            else -> getString(R.string.glass_frost_value_percent, frost)
        }
    }

    /**
     * Контекстная доступность настроек.
     *
     * Внешний движок v2rayNG сам держит подписки, DNS и уведомление, а экран
     * продолжал показывать их «настройками» — пользователь менял то, что ни на что
     * не влияет. В режиме «Только Smart DNS» подписка не нужна вовсе (трафик идёт
     * напрямую), зато появляется блокировка QUIC; Split Tunneling, уведомление и
     * автоотключение продолжают работать по прежним правилам.
     *
     * В режиме `exclude` ([MonitorDecision]) монитор приложений не
     * управляет туннелем, поэтому задержка автоотключения не работает: чипы гасим
     * и объясняем почему.
     */
    private fun updateContextualAvailability() {
        if (_binding == null) return
        val mode = Prefs.getMode(requireContext())
        val v2ray = mode == Prefs.MODE_V2RAYNG
        val smartDns = mode == Prefs.MODE_SMART_DNS

        // Подписки не нужны ни v2rayNG (у него свои), ни Smart DNS (DNS без узлов).
        binding.subscriptionCard.isVisible = !v2ray && !smartDns
        binding.optionsCard.isVisible = !v2ray
        binding.notificationCard.isVisible = !v2ray
        binding.stopModeSection.isVisible = !v2ray
        // Пояснение вместо скрытых блоков: у v2rayNG и Smart DNS причины разные.
        binding.engineOnlyHint.isVisible = v2ray || smartDns
        binding.engineOnlyHint.text = when {
            v2ray -> "В режиме v2rayNG подписки, DNS и уведомление настраиваются внутри v2rayNG"
            smartDns ->
                "Режим Smart DNS: трафик идёт напрямую, подменяется только DNS. " +
                    "Список и проверка серверов — на вкладке «Серверы»"
            else -> ""
        }

        // Реклама блокируется своим DNS (AdGuard) — в Smart DNS DNS задаётся сервером.
        binding.adBlockCheckBox.isVisible = !v2ray && !smartDns
        binding.adBlockDivider.isVisible = !v2ray && !smartDns
        // В Smart DNS закрепление запрещает автопереключение на другой DNS.
        binding.pinNodeCheckBox.isVisible = !v2ray
        binding.smartDnsBlockQuicSwitch.isVisible = smartDns
        binding.smartDnsBlockQuicHint.isVisible = smartDns
        binding.smartDnsBlockQuicDivider.isVisible = smartDns

        val exclude = SplitMode.isExclude(Prefs.getSplitMode(requireContext()))
        // «Автозапуск при открытии приложений» выключен — AppMonitorService
        // не используется: чипы задержки тоже ничего не настраивают.
        val autoMonitor = Prefs.isAutoMonitorEnabled(requireContext())
        binding.autoMonitorSwitch.isChecked = autoMonitor
        binding.autoMonitorSwitch.isEnabled = !exclude
        binding.autoMonitorSwitch.alpha = if (exclude) 0.5f else 1f
        binding.autoMonitorHint.text = if (exclude) {
            "В режиме «Весь телефон, кроме выбранных» не используется"
        } else {
            "Включает и выключает VPN при входе/выходе из выбранных приложений " +
                "(нужны Спецвозможности)"
        }

        val monitorDelayInactive = exclude || !autoMonitor
        binding.monitorDelayGroup.isEnabled = !monitorDelayInactive
        binding.monitorDelayGroup.alpha = if (monitorDelayInactive) 0.5f else 1f
        binding.monitorDelayHint.text = when {
            exclude -> "Не используется в режиме «Весь телефон, кроме выбранных»"
            !autoMonitor -> "Автозапуск по приложениям выключен: задержка не используется"
            else -> "Выключать VPN после ухода из приложения:"
        }

        // Обход локальных доменов имеет смысл только во встроенном VPN-режиме и только
        // в «Кроме выбранных»: в Smart DNS весь трафик и так идёт напрямую.
        binding.bypassLocalDomainsSwitch.isVisible = !v2ray && !smartDns && exclude
        binding.bypassLocalDomainsHint.isVisible = !v2ray && !smartDns && exclude
    }

    /**
     * «Локальные сайты напрямую (.ru, .by)»: значение сохраняется сразу, а туннель
     * пересобирает конфиг по «Применить» — подписки заново не качаются.
     */
    private fun setupBypassLocalDomainsSwitch() {
        binding.bypassLocalDomainsSwitch.isChecked = Prefs.isBypassLocalDomains(requireContext())
        binding.bypassLocalDomainsSwitch.setOnCheckedChangeListener { buttonView, checked ->
            if (suppressListeners) return@setOnCheckedChangeListener
            TunnelUi.hapticTap(buttonView)
            Prefs.setBypassLocalDomains(requireContext(), checked)
            promptApplyRestart()
        }
    }

    private fun setupListeners() {
        binding.pickAppsButton.setOnClickListener { openAppPicker() }
        binding.pasteButton.setOnClickListener { pasteFromClipboard() }
        binding.addSourceButton.setOnClickListener { showAddSourceDialog() }
        // «Текст»: продвинутое массовое редактирование многострочного поля.
        binding.toggleRawSourcesButton.setOnClickListener { toggleRawSourcesEditor() }
        // Разрешения — кликом по строке, без диалога-списка: сразу видно статус
        // и сразу открывается нужный системный экран.
        binding.permissionAccessibilityRow.setOnClickListener {
            TunnelUi.hapticTap(it)
            // В exclude Спецвозможности не требуются, но открыть настройки не мешаем.
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        binding.permissionVpnRow.setOnClickListener {
            TunnelUi.hapticTap(it)
            requestVpnPermission()
        }
        binding.permissionBatteryRow.setOnClickListener {
            TunnelUi.hapticTap(it)
            TunnelUi.openBatteryOptimizationSettings(requireContext())
        }
        binding.permissionAboutRow.setOnClickListener {
            TunnelUi.hapticTap(it)
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.parse("package:${requireContext().packageName}")
                }
            )
        }
        binding.backupButton.setOnClickListener { showBackupDialog() }
        binding.logsButton.setOnClickListener { shareLogs() }

        // Подписки сохраняются сами: отдельной кнопки «СОХРАНИТЬ НАСТРОЙКИ» больше нет.
        binding.proxyInput.doAfterTextChanged {
            if (suppressListeners) return@doAfterTextChanged
            scheduleSubscriptionSave()
        }

        binding.adBlockCheckBox.setOnCheckedChangeListener { buttonView, checked ->
            if (suppressListeners) return@setOnCheckedChangeListener
            TunnelUi.hapticTap(buttonView)
            tunnelPrefs().edit()
                .putBoolean(TunnelVpnService.KEY_ADBLOCK_DNS, checked)
                .apply()
            promptApplyRestart()
        }

        binding.pinNodeCheckBox.setOnCheckedChangeListener { buttonView, checked ->
            if (suppressListeners) return@setOnCheckedChangeListener
            TunnelUi.hapticTap(buttonView)
            tunnelPrefs().edit()
                .putBoolean(TunnelVpnService.KEY_PIN_NODE, checked)
                .apply()
            if (checked && TunnelVpnService.isRunning) {
                TunnelUi.sendServiceAction(
                    requireContext(),
                    TunnelVpnService.ACTION_PIN_NODE
                )
            }
            // Сняли закрепление — значок 🔒 в шторке должен пропасть сразу,
            // без перезапуска VPN: контроллер уведомлений перерисует строку статуса.
            if (!checked && TunnelVpnService.isRunning) {
                TunnelUi.sendServiceAction(
                    requireContext(),
                    TunnelVpnService.ACTION_UPDATE_NOTIFICATION_STYLE
                )
            }
            toast(
                if (checked) "Сервер закреплён: автопереключение отключено"
                else "Автопереключение включено"
            )
        }
    }

    /** Ждём паузу в наборе, чтобы не писать prefs и не показывать Snackbar на каждый символ. */
    private fun scheduleSubscriptionSave() {
        saveHandler.removeCallbacks(saveSubscriptionRunnable)
        saveHandler.postDelayed(saveSubscriptionRunnable, SUBSCRIPTION_SAVE_DELAY_MS)
    }

    /**
     * Автосохранение подписок. Если список источников реально изменился, prefs пишутся
     * и (для работающего VPN) предлагается «Применить» — кэш конфига пересоберётся.
     */
    private fun saveSubscriptionNow() {
        if (_binding == null || !isAdded) return
        val raw = binding.proxyInput.text?.toString().orEmpty()
        val previous = Prefs.getProxyUri(requireContext())
        updateSubscriptionSummary()
        if (SubscriptionParser.sameSourceList(previous, raw)) return
        Prefs.setProxyUri(requireContext(), raw)
        updateSubscriptionSummary()
        renderSourcesList()
        promptApplyRestart()
    }

    /** «Вставить из буфера»: дописывает подписку/ключ без дублей и сразу сохраняет. */
    private fun pasteFromClipboard() {
        val text = clipboardText()
        val sources = SubscriptionParser.extractSources(text)
        if (sources.isEmpty()) {
            toast("В буфере нет ссылки или ключа")
            return
        }
        val added = Prefs.addSubscriptionSources(requireContext(), sources.joinToString("\n"))
        // Поле обновляем по уже сохранённым prefs: слушатель не должен сохранять
        // повторно и предлагать «Применить» на каждую вставку — флаг уже выставлен.
        refreshSourcesUiFromPrefs()
        if (added > 0) {
            toast(
                if (added == 1) "Подписка добавлена"
                else "Добавлено источников: $added"
            )
            promptApplyRestart()
        } else {
            toast("Такая подписка уже есть в списке")
        }
    }

    // --- Список источников подписок: компактные строки вместо длинного EditText ---

    /**
     * Перерисовывает список источников из prefs. Секретные query-токены, UUID и
     * пароли в подписях не показываются — их выносит [SubscriptionSourceFormatter].
     *
     * Слева у каждой строки — тумблер активности: выключенная подписка остаётся
     * в списке (её легко вернуть), но в конфиг больше не попадает.
     */
    private fun renderSourcesList() {
        if (_binding == null || !isAdded) return
        val sources = Prefs.getAllSubscriptionUrls(requireContext())
        val disabled = Prefs.getDisabledSources(requireContext())
        val container = binding.sourcesListContainer
        container.removeAllViews()
        for (raw in sources) {
            container.addView(
                buildSourceRow(
                    SubscriptionSourceFormatter.format(raw),
                    enabled = raw !in disabled
                )
            )
        }
        container.isVisible = sources.isNotEmpty()
        // Многострочное поле показываем, только когда список опустел (или его
        // открыл пользователь кнопкой «Текст»). Иначе список оставался бы скрытым
        // за раскрытым редактором при каждом обновлении.
        if (sources.size != renderedSourceCount) {
            renderedSourceCount = sources.size
            binding.proxyInputLayout.isVisible = sources.isEmpty()
        }
    }

    /**
     * Одна строка списка: тумблер активности, название с приглушённым подзаголовком
     * и «⋮» с действиями («Оставить только эту», «Включить все», «Копировать», «Удалить»).
     * Тап по текстовой области открывает то же меню.
     */
    private fun buildSourceRow(item: SubscriptionSourceFormatter.SourceItem, enabled: Boolean): View {
        val density = resources.displayMetrics.density
        val row = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = (48 * density).toInt()
        }
        val check = MaterialCheckBox(requireContext()).apply {
            isChecked = enabled
            contentDescription = if (enabled) "Подписка включена" else "Подписка выключена"
            setOnClickListener { button ->
                if (!toggleSourceEnabled(item.raw)) {
                    // Последнюю активную подписку выключить нельзя — откатываем тумблер.
                    (button as MaterialCheckBox).isChecked = true
                }
            }
        }
        row.addView(check)
        val texts = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            // Выключенная подписка приглушается целиком: статус виден и без тумблера.
            alpha = if (enabled) 1f else 0.5f
            val padding = (6 * density).toInt()
            setPadding(padding, padding, padding, padding)
            background = rippleBackground()
            isClickable = true
            isFocusable = true
            setOnClickListener { showSourceActions(item, this) }
        }
        val title = TextView(requireContext()).apply {
            text = item.title
            textSize = 14f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurface, 0))
        }
        val subtitle = TextView(requireContext()).apply {
            text = item.subtitle
            textSize = 11f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            alpha = 0.7f
            setTextColor(
                themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant, 0)
            )
        }
        texts.addView(title)
        if (item.subtitle.isNotEmpty()) texts.addView(subtitle)
        row.addView(
            texts,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )

        val more = ImageButton(requireContext()).apply {
            setImageResource(R.drawable.ic_more_vert)
            contentDescription = "Действия с подпиской"
            background = rippleBackground()
            imageTintList = ColorStateList.valueOf(
                themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant, 0)
            )
            setOnClickListener { showSourceActions(item, this) }
        }
        val moreSize = (40 * density).toInt()
        row.addView(more, LinearLayout.LayoutParams(moreSize, moreSize))
        return row
    }

    /**
     * Включает/выключает одну подписку. @return false — выключить нельзя: это
     * последняя активная ссылка, туннелю нечего качать (см. [SubscriptionSourcesState.toggle]).
     */
    private fun toggleSourceEnabled(raw: String): Boolean {
        if (_binding == null || !isAdded) return true
        val all = Prefs.getAllSubscriptionUrls(requireContext())
        val disabled = Prefs.getDisabledSources(requireContext())
        val next = SubscriptionSourcesState.toggle(all, disabled, raw) ?: run {
            toast("Должна быть включена хотя бы одна подписка")
            return false
        }
        Prefs.setDisabledSources(requireContext(), next)
        updateSubscriptionSummary()
        renderSourcesList()
        promptApplyRestart()
        return true
    }

    /** Удаление с «Отменить»: список и prefs возвращаются к прежнему состоянию. */
    private fun removeSource(raw: String) {
        if (_binding == null || !isAdded) return
        val before = Prefs.getAllSubscriptionUrls(requireContext())
        val beforeDisabled = Prefs.getDisabledSources(requireContext())
        val after = before.filterNot { it == raw }
        if (after.size == before.size) return
        // Последний источник не удаляем: пустая строка в prefs означает «поле не
        // заполнено», и Prefs.getProxyUri() молча подставит DEFAULT_SUB_URL — список
        // источников подменился бы без ведома пользователя (см. SmartDnsCatalog.removeEntry).
        if (after.isEmpty()) {
            toast("Нельзя удалить последний источник — сначала добавьте другой")
            return
        }
        applySources(after)
        Snackbar.make(binding.root, "Источник удалён", Snackbar.LENGTH_LONG)
            .setAction("Отменить") {
                applySources(before)
                // Отмена возвращает и прежний набор выключенных подписок: иначе
                // удаление молча включило бы то, что пользователь отключил.
                Prefs.setDisabledSources(requireContext(), beforeDisabled)
                updateSubscriptionSummary()
                renderSourcesList()
            }
            .show()
    }

    /**
     * Единая точка сохранения списка источников: prefs, многострочное поле (под
     * [suppressListeners]), сводка и список всегда меняются вместе.
     */
    private fun applySources(sources: List<String>) {
        if (_binding == null || !isAdded) return
        Prefs.setProxyUri(requireContext(), sources.joinToString("\n"))
        refreshSourcesUiFromPrefs()
        promptApplyRestart()
    }

    /**
     * Обновляет поле, сводку и список по уже сохранённым prefs — ничего не записывая.
     *
     * Нужен там, где источники сохранены сами ([Prefs.addSubscriptionSources]): повторный
     * [Prefs.setProxyUri] вычислил бы `changed = false` и сбросил только что выставленный
     * `KEY_FORCE_REFRESH`, из-за чего кэш конфига не пересобрался бы.
     *
     * Отложенное автосохранение отменяется здесь же: иначе Runnable, поставленный набором
     * в сыром поле, сработал бы уже после перезаписи поля и попытался сохранить ввод,
     * которого пользователь больше не видит.
     */
    private fun refreshSourcesUiFromPrefs() {
        if (_binding == null || !isAdded) return
        saveHandler.removeCallbacks(saveSubscriptionRunnable)
        suppressListeners = true
        try {
            binding.proxyInput.setText(Prefs.getProxyUri(requireContext()))
        } finally {
            suppressListeners = false
        }
        updateSubscriptionSummary()
        renderSourcesList()
    }

    /**
     * Компактное меню действий над подпиской. Пункты, которые сейчас ничего
     * не дают («Оставить только эту» у единственной активной ссылки, «Включить все»
     * без выключенных), просто не показываются.
     */
    private fun showSourceActions(item: SubscriptionSourceFormatter.SourceItem, anchor: View) {
        if (_binding == null || !isAdded) return
        val all = Prefs.getAllSubscriptionUrls(requireContext())
        val disabled = Prefs.getDisabledSources(requireContext())
        val activeCount = SubscriptionSourcesState.activeSources(all, disabled).size
        val isActive = item.raw !in disabled

        val menu = PopupMenu(requireContext(), anchor)
        if (all.size > 1 && !(isActive && activeCount == 1)) {
            menu.menu.add(0, MENU_ACTION_SOLO, 0, "Оставить только эту")
        }
        if (disabled.isNotEmpty()) {
            menu.menu.add(0, MENU_ACTION_ENABLE_ALL, 1, "Включить все")
        }
        menu.menu.add(0, MENU_ACTION_COPY, 2, "Копировать")
        menu.menu.add(0, MENU_ACTION_DELETE, 3, "Удалить")
        menu.setOnMenuItemClickListener { entry ->
            when (entry.itemId) {
                MENU_ACTION_SOLO -> soloSource(item.raw)
                MENU_ACTION_ENABLE_ALL -> enableAllSources()
                MENU_ACTION_COPY -> copySource(item.raw)
                MENU_ACTION_DELETE -> removeSource(item.raw)
                else -> return@setOnMenuItemClickListener false
            }
            true
        }
        menu.show()
    }

    /** «Оставить только эту»: все остальные источники выключаются одним действием. */
    private fun soloSource(raw: String) {
        if (_binding == null || !isAdded) return
        val all = Prefs.getAllSubscriptionUrls(requireContext())
        Prefs.setDisabledSources(requireContext(), SubscriptionSourcesState.solo(all, raw))
        updateSubscriptionSummary()
        renderSourcesList()
        toast("Активна только эта подписка")
        promptApplyRestart()
    }

    /** «Включить все»: снимает все выключения разом. */
    private fun enableAllSources() {
        if (_binding == null || !isAdded) return
        Prefs.setDisabledSources(requireContext(), SubscriptionSourcesState.enableAll())
        updateSubscriptionSummary()
        renderSourcesList()
        promptApplyRestart()
    }

    /** «Копировать»: в буфер кладётся исходная строка (с токеном), а не подпись из списка. */
    private fun copySource(raw: String) {
        val clipboard = requireContext()
            .getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        if (clipboard == null) {
            toast("Буфер обмена недоступен")
            return
        }
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("vpn_source", raw))
        toast("Ссылка скопирована")
    }

    /** Фон «⋮» и текстовой области с ripple из темы: без литеральных цветов. */
    private fun rippleBackground(): android.graphics.drawable.Drawable? {
        val value = TypedValue()
        return if (requireContext().theme.resolveAttribute(
                android.R.attr.selectableItemBackgroundBorderless,
                value,
                true
            )
        ) {
            ContextCompat.getDrawable(requireContext(), value.resourceId)
        } else {
            null
        }
    }

    /**
     * «Добавить»: аккуратный диалог с рамкой вместо ручного ввода в общем поле.
     * Проверка — через [SubscriptionParser.extractSources]: строка считается
     * источником, только если это ссылка или поддерживаемый ключ.
     */
    private fun showAddSourceDialog() {
        if (_binding == null || !isAdded) return
        val corner = (14 * resources.displayMetrics.density).toInt().toFloat()
        val input = TextInputLayout(requireContext()).apply {
            boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
            hint = "Ссылка на подписку или ключ"
            setBoxCornerRadii(corner, corner, corner, corner)
        }
        val editor = TextInputEditText(requireContext()).apply {
            textSize = 13f
            minLines = 1
            maxLines = 3
            gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        input.addView(
            editor,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle("Добавить источник")
            .setView(dialogContent(input))
            .setPositiveButton("Добавить", null)
            .setNegativeButton("Отмена", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val sources = SubscriptionParser.extractSources(editor.text?.toString().orEmpty())
                if (sources.isEmpty()) {
                    input.error =
                        "Нет ссылки или ключа (https://, vless://, trojan://, ss://, hy2://)"
                    return@setOnClickListener
                }
                val added = Prefs.addSubscriptionSources(
                    requireContext(),
                    sources.joinToString("\n")
                )
                if (added > 0) {
                    // Источники уже сохранены addSubscriptionSources: поле и список
                    // обновляем без повторного Prefs.setProxyUri, иначе он затёр бы
                    // выставленный KEY_FORCE_REFRESH (changed = false).
                    refreshSourcesUiFromPrefs()
                    toast(
                        if (added == 1) "Источник добавлен" else "Добавлено источников: $added"
                    )
                    dialog.dismiss()
                    promptApplyRestart()
                    return@setOnClickListener
                }
                toast("Такой источник уже есть в списке")
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    /** «Текст»: показать/скрыть многострочное поле для массового редактирования. */
    private fun toggleRawSourcesEditor() {
        if (_binding == null) return
        val show = !binding.proxyInputLayout.isVisible
        binding.proxyInputLayout.isVisible = show
        if (show) {
            // Поле всегда синхронизировано со списком: правим те же источники.
            suppressListeners = true
            try {
                binding.proxyInput.setText(Prefs.getProxyUri(requireContext()))
            } finally {
                suppressListeners = false
            }
            binding.proxyInput.requestFocus()
        }
    }

    /**
     * Параметры, требующие пересборки TUN/конфига, сохранены. Если VPN работает —
     * предлагаем применить их одним тапом: Snackbar «Настройки изменены» с действием
     * «Применить» отправляет [TunnelVpnService.ACTION_RESTART] (мягкий перезапуск).
     */
    private fun promptApplyRestart() {
        if (_binding == null || !isAdded) return
        if (!TunnelVpnService.isRunning) return
        Snackbar.make(binding.root, R.string.settings_changed, Snackbar.LENGTH_LONG)
            .setAction(R.string.settings_apply) {
                TunnelUi.sendServiceAction(
                    requireContext(),
                    TunnelVpnService.ACTION_RESTART
                )
                toast("Применяю настройки: туннель перезапускается")
            }
            .show()
    }

    private fun updateAppsSummary() {
        val count = Prefs.getTargetPackages(requireContext()).size
        binding.appsSummary.text = if (SplitMode.isExclude(Prefs.getSplitMode(requireContext()))) {
            "Режим: весь телефон, кроме выбранных · исключено приложений: $count"
        } else {
            "Режим: только выбранные приложения · выбрано: $count"
        }
    }

    private fun updateSubscriptionSummary() {
        // Счётчик берём из prefs: список источников и набор выключенных живут там,
        // поэтому сводка не расходится с тумблерами в списке.
        val all = Prefs.getAllSubscriptionUrls(requireContext())
        val disabled = Prefs.getDisabledSources(requireContext())
        val active = SubscriptionSourcesState.activeSources(all, disabled).size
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
        binding.subscriptionSummary.text = if (disabled.isNotEmpty()) {
            "Активных подписок: $active из ${all.size} · " +
                "узлов в кэше проверок: ${cache.size}$fetched"
        } else {
            "Подписок: ${all.size} · узлов в кэше проверок: ${cache.size}$fetched"
        }
    }

    /**
     * Разрешения прямо в карточке «Система»: у каждой строки — цветная плашка статуса.
     *
     * В режиме `exclude` Спецвозможности не используются ([MonitorDecision]), как и при
     * выключенном «Автозапуске при открытии приложений» ([Prefs.isAutoMonitorEnabled]):
     * плашка нейтральная («Не требуется»), а не красная — пугать тем, что и так не
     * нужно, нельзя.
     */
    private fun updatePermissionsStatus() {
        if (_binding == null || !isAdded) return
        val context = requireContext()
        val exclude = SplitMode.isExclude(Prefs.getSplitMode(context))
        val accessibilityNeeded = !exclude && Prefs.isAutoMonitorEnabled(context)
        val accessibilityOn = TunnelUi.isAccessibilityEnabled(context)
        when {
            !accessibilityNeeded -> setStatusPill(
                binding.accessibilityStatus,
                "Не требуется",
                R.color.state_stopped_container,
                R.color.state_stopped
            )
            accessibilityOn -> setStatusPill(
                binding.accessibilityStatus,
                "Включено",
                R.color.state_running_container,
                R.color.state_running
            )
            else -> setStatusPill(
                binding.accessibilityStatus,
                "Выключено",
                R.color.state_blocked_container,
                R.color.state_blocked
            )
        }
        if (TunnelUi.isVpnPermissionGranted(context)) {
            setStatusPill(
                binding.vpnStatus,
                "Выдано",
                R.color.state_running_container,
                R.color.state_running
            )
        } else {
            setStatusPill(
                binding.vpnStatus,
                "Не выдано",
                R.color.state_blocked_container,
                R.color.state_blocked
            )
        }
        if (TunnelUi.isBatteryOptimizationIgnored(context)) {
            setStatusPill(
                binding.batteryStatus,
                "Не ограничена",
                R.color.state_running_container,
                R.color.state_running
            )
        } else {
            // «Ограничена» — предупреждение, а не ошибка: туннель работает,
            // но система может его выгрузить.
            setStatusPill(
                binding.batteryStatus,
                "Ограничена",
                R.color.state_starting_container,
                R.color.state_starting
            )
        }
    }

    /** Плашка статуса: фон и текст — из ресурсов цветов, ночная тема подхватится сама. */
    private fun setStatusPill(
        view: TextView,
        text: String,
        @ColorRes containerColor: Int,
        @ColorRes textColor: Int
    ) {
        val context = requireContext()
        view.text = text
        ViewCompat.setBackgroundTintList(
            view,
            ColorStateList.valueOf(ContextCompat.getColor(context, containerColor))
        )
        view.setTextColor(ContextCompat.getColor(context, textColor))
    }

    private fun requestVpnPermission() {
        val intent = VpnService.prepare(requireContext())
        if (intent != null) {
            vpnPermissionLauncher.launch(intent)
        } else {
            toast("VPN-разрешение уже выдано")
        }
    }

    /**
     * Выбор приложений — отдельный диалог с RecyclerView, иконками, поиском и
     * чипами-пресетами. Выбор сохраняется сразу, поэтому «Сохранить» здесь не нужен.
     */
    private fun openAppPicker() {
        AppPickerDialogFragment().show(parentFragmentManager, AppPickerDialogFragment.TAG)
    }

    /**
     * Экспорт / импорт настроек: файл `.json` (CreateDocument/OpenDocument) либо
     * текст — «Копировать / Вставить» удобно перекинуть через мессенджер.
     */
    private fun showBackupDialog() {
        val items = arrayOf(
            "Экспорт в файл (.json)",
            "Импорт из файла (.json)",
            "Копировать текстом",
            "Вставить текстом"
        )
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("Экспорт / Импорт (JSON)")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> exportBackupLauncher.launch(BACKUP_FILE_NAME)
                    1 -> importBackupLauncher.launch(BACKUP_MIME_TYPES)
                    2 -> copyBackupToClipboard()
                    else -> showPasteBackupDialog()
                }
            }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    /**
     * Все настройки одним JSON-объектом: подписки, движок, Split Tunneling, наборы
     * узлов, автоотключение (режим + задержка) и опции. И файл, и буфер обмена
     * собираются отсюда, поэтому состав бэкапа не может разойтись.
     */
    private fun buildBackupJson(): org.json.JSONObject {
        val prefs = tunnelPrefs()
        val favorites = TunnelUi.loadFavoriteNodes(requireContext())
        val blacklisted = TunnelUi.loadBlacklistedNodes(requireContext())
        return org.json.JSONObject().apply {
            put("packages", Prefs.getTargetPackages(requireContext()).joinToString("\n"))
            put("proxy_uri", Prefs.getProxyUri(requireContext()))
            // Выключенные подписки: без них после импорта включились бы все ссылки,
            // которые пользователь осознанно отключил.
            put(
                "disabled_sources",
                org.json.JSONArray(Prefs.getDisabledSources(requireContext()).toList())
            )
            put("mode", Prefs.getMode(requireContext()))
            // Режим Split Tunneling переживает переустановку и переносится на другое устройство.
            put("split_mode", Prefs.getSplitMode(requireContext()))
            // Обход локальных доменов (.ru, .by) — часть режима «Кроме выбранных».
            put("bypass_local_domains", Prefs.isBypassLocalDomains(requireContext()))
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
            // Задержка автоотключения (5/15/30/60 сек) — новая настройка, тоже в бэкап.
            put("monitor_stop_delay_sec", Prefs.getMonitorStopDelaySec(requireContext()))
            // «Автозапуск при открытии приложений»: без него после импорта монитор
            // снова включал бы VPN, хотя пользователь его выключил осознанно.
            put("auto_monitor_enabled", Prefs.isAutoMonitorEnabled(requireContext()))
            // Стиль уведомления переживает переустановку вместе с остальными настройками.
            put("notification_style", Prefs.getNotificationStyle(requireContext()))
            // Тема и динамические цвета: без них после импорта экран остался бы
            // в теме «по умолчанию», хотя пользователь её выбирал.
            put("theme_mode", Prefs.getThemeMode(requireContext()))
            put("dynamic_colors", Prefs.isDynamicColorsEnabled(requireContext()))
            // Стиль прозрачности «Стекло»: без него после импорта вернулся бы плотный фон.
            put("glass_mode", Prefs.getGlassMode(requireContext()))
            // Матовость обоев: иначе после импорта вернулся бы прежний баланс scrim/blur.
            put("glass_wallpaper_frost", Prefs.getWallpaperFrost(requireContext()))
            // Режим «Только Smart DNS»: каталог серверов, выбранный адрес и блокировка
            // QUIC. Без них после переноса настроек пользователь получил бы пустой
            // список DNS — режим включить было бы нечем.
            put(
                "smart_dns_entries",
                org.json.JSONArray(
                    SmartDnsCatalog.serializeEntries(Prefs.getSmartDnsEntries(requireContext()))
                )
            )
            put("smart_dns_selected", Prefs.getSelectedSmartDns(requireContext()))
            put("smart_dns_block_quic", Prefs.isSmartDnsBlockQuic(requireContext()))
        }
    }

    /**
     * Сохранение в файл, выбранный в `CreateDocument` (имя по умолчанию — [BACKUP_FILE_NAME]).
     *
     * Сериализация — на главном потоке (это prefs), а запись через `ContentResolver` —
     * в фоне: провайдер документа может отвечать медленно, и UI не должен ждать.
     */
    private fun writeBackupFile(uri: Uri) {
        val appContext = requireContext().applicationContext
        val text = buildBackupJson().toString(2)
        viewLifecycleOwner.lifecycleScope.launch {
            val failure = withContext(Dispatchers.IO) {
                try {
                    val output = appContext.contentResolver.openOutputStream(uri)
                        ?: throw IllegalStateException("пустой поток")
                    output.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                    null
                } catch (e: Exception) {
                    e.message ?: e.javaClass.simpleName
                }
            }
            if (_binding == null || !isAdded) return@launch
            if (failure == null) toast("Настройки сохранены в файл")
            else toast("Не удалось сохранить файл: $failure")
        }
    }

    /**
     * Чтение JSON из файла, выбранного в `OpenDocument`.
     *
     * `ContentResolver` читается в фоне, разбор и применение настроек — на главном
     * потоке: [importBackup] трогает UI и prefs.
     */
    private fun readBackupFile(uri: Uri) {
        val appContext = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            val result: Result<String> = withContext(Dispatchers.IO) {
                try {
                    Result.success(
                        appContext.contentResolver.openInputStream(uri)
                            ?.bufferedReader(Charsets.UTF_8)
                            ?.use { it.readText() }
                            .orEmpty()
                    )
                } catch (e: Exception) {
                    Result.failure(e)
                }
            }
            if (_binding == null || !isAdded) return@launch
            result.fold(
                onSuccess = { text ->
                    if (text.isBlank()) toast("Файл пуст") else importBackup(text)
                },
                onFailure = { e -> toast("Не удалось прочитать файл: ${e.message}") }
            )
        }
    }

    private fun copyBackupToClipboard() {
        val clipboard = requireContext()
            .getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        if (clipboard == null) {
            toast("Буфер обмена недоступен")
            return
        }
        clipboard.setPrimaryClip(
            android.content.ClipData.newPlainText("vpn_backup", buildBackupJson().toString(2))
        )
        toast("Настройки скопированы")
    }

    /**
     * «Вставить текстом»: конфиг из мессенджера вставляется в поле и импортируется —
     * настройки можно перекинуть между устройствами без файловых менеджеров.
     */
    private fun showPasteBackupDialog() {
        val fromClipboard = clipboardText()
        // В буфере обычно уже лежит нужный JSON: не заставляем стирать свой экспорт.
        val prefill = if (fromClipboard.trimStart().startsWith("{")) {
            fromClipboard
        } else {
            buildBackupJson().toString(2)
        }
        // Поле — в TextInputLayout: рамка, подпись и скругление 14dp как у полей
        // ввода на экране, а не «голый» EditText у края карточки диалога.
        val corner = (14 * resources.displayMetrics.density).toInt().toFloat()
        val input = TextInputLayout(requireContext()).apply {
            // В material:1.12.0 константа называется BOX_BACKGROUND_OUTLINE (без «D»).
            boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
            hint = "JSON настроек"
            setBoxCornerRadii(corner, corner, corner, corner)
        }
        // JSON удобнее читать моноширинным шрифтом: кавычки и отступы не «плывут».
        val editor = TextInputEditText(requireContext()).apply {
            typeface = Typeface.MONOSPACE
            textSize = 12f
            minLines = 6
            maxLines = 12
            gravity = Gravity.TOP or Gravity.START
            setTextIsSelectable(true)
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setText(prefill)
        }
        input.addView(
            editor,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("Вставить JSON")
            // M3-диалог не добавляет отступов кастомному View: без контейнера
            // поле прилипало бы к скруглённым краям карточки.
            .setView(dialogContent(input))
            .setPositiveButton("Импортировать") { _, _ ->
                importBackup(editor.text.toString())
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    /** Текст из буфера обмена или пустая строка, если буфер недоступен. */
    private fun clipboardText(): String {
        val clipboard = requireContext()
            .getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return ""
        val clip = clipboard.primaryClip ?: return ""
        if (clip.itemCount == 0) return ""
        return clip.getItemAt(0).coerceToText(requireContext()).toString()
    }

    private fun importBackup(raw: String) {
        // Файл могли выбрать, пока экран пересоздавался (поворот/возврат из проводника).
        if (_binding == null || !isAdded) {
            toast("Экран настроек закрыт — откройте его снова и повторите импорт")
            return
        }
        saveHandler.removeCallbacks(saveSubscriptionRunnable)
        // Material You пересоздаёт Activity целиком: значение до импорта запоминаем,
        // чтобы после применения бэкапа понять, нужен ли recreate().
        val prevDynamicColors = Prefs.isDynamicColorsEnabled(requireContext())
        // То же для стиля прозрачности: оверлей стекла ставится только в onCreate.
        val prevGlassMode = Prefs.getGlassMode(requireContext())
        suppressListeners = true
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
            // Выключенные подписки восстанавливаем ПОСЛЕ списка ссылок: набор
            // проверяется на существование источников. Старый бэкап этого поля
            // не содержит — тогда все импортированные ссылки должны быть активны.
            Prefs.setDisabledSources(
                requireContext(),
                SubscriptionSourcesState.parseDisabled(
                    obj.opt("disabled_sources")?.toString()
                )
            )
            val mode = obj.optString("mode", "")
            if (mode.isNotEmpty()) {
                Prefs.setMode(requireContext(), mode)
                // Движок — группа кнопок: выбор выставляется через check(id) в sync.
                syncModeButtons()
            }
            // Старый бэкап без split_mode — безопасный include.
            Prefs.setSplitMode(
                requireContext(),
                SplitMode.normalize(obj.optString("split_mode", SplitMode.DEFAULT))
            )
            syncSplitModeButtons()
            updateAppsSummary()
            // Обход локальных доменов: старый бэкап этого ключа не содержит —
            // тогда текущее значение не сбрасываем.
            if (obj.has("bypass_local_domains")) {
                Prefs.setBypassLocalDomains(
                    requireContext(),
                    obj.optBoolean("bypass_local_domains", true)
                )
                binding.bypassLocalDomainsSwitch.isChecked =
                    Prefs.isBypassLocalDomains(requireContext())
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
            // Задержка автоотключения: бэкап старой версии её не содержит — тогда
            // оставляем текущее значение, а не сбрасываем на 30 секунд.
            val monitorDelaySec = if (obj.has("monitor_stop_delay_sec")) {
                Prefs.normalizeMonitorStopDelaySec(
                    obj.optInt(
                        "monitor_stop_delay_sec",
                        Prefs.DEFAULT_MONITOR_STOP_DELAY_SEC
                    )
                )
            } else {
                Prefs.getMonitorStopDelaySec(requireContext())
            }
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
            Prefs.setMonitorStopDelaySec(requireContext(), monitorDelaySec)
            binding.adBlockCheckBox.isChecked = adBlock
            binding.pinNodeCheckBox.isChecked = pinNode
            // Перерисовываем переключатель из prefs: setChecked сам по себе не сработает,
            // если та же кнопка уже выбрана, и экран остался бы со старым режимом.
            syncStopModeButtons()
            syncMonitorDelayChips()
            // «Автозапуск при открытии приложений»: старый бэкап этого ключа не содержит —
            // тогда текущее значение не сбрасываем (по умолчанию монитор включён).
            if (obj.has("auto_monitor_enabled")) {
                Prefs.setAutoMonitorEnabled(
                    requireContext(),
                    obj.optBoolean("auto_monitor_enabled", true)
                )
            }
            binding.autoMonitorSwitch.isChecked = Prefs.isAutoMonitorEnabled(requireContext())
            // Стиль уведомления: старый бэкап этого поля не содержит — тогда оставляем
            // текущий выбор, а не сбрасываем его на «Минимализм».
            if (obj.has("notification_style")) {
                Prefs.setNotificationStyle(
                    requireContext(),
                    obj.optString("notification_style", NotificationStyle.DEFAULT)
                )
                syncNotificationStyleChips()
                if (TunnelVpnService.isRunning) {
                    TunnelUi.sendServiceAction(
                        requireContext(),
                        TunnelVpnService.ACTION_UPDATE_NOTIFICATION_STYLE
                    )
                }
            }
            // Тема и Material You: старый бэкап этих полей не содержит — тогда текущие
            // настройки не сбрасываются.
            if (obj.has("theme_mode")) {
                Prefs.setThemeMode(
                    requireContext(),
                    obj.optString("theme_mode", AppThemeMode.DEFAULT)
                )
                syncThemeChips()
                applyNightMode(requireContext())
            }
            if (obj.has("dynamic_colors")) {
                Prefs.setDynamicColorsEnabled(
                    requireContext(),
                    obj.optBoolean("dynamic_colors", false)
                )
                binding.dynamicColorsSwitch.isChecked =
                    Prefs.isDynamicColorsEnabled(requireContext())
            }
            // Стиль прозрачности: старый бэкап этого поля не содержит — тогда текущий
            // выбор не сбрасывается (важно для «Выкл», который тоже настройка).
            if (obj.has("glass_mode")) {
                Prefs.setGlassMode(
                    requireContext(),
                    obj.optString("glass_mode", GlassMode.DEFAULT)
                )
                syncGlassModeChips()
                updateGlassModeHint(Prefs.getGlassMode(requireContext()))
            }
            // Матовость обоев: старый бэкап этого поля не содержит — тогда текущий
            // ползунок не сбрасывается, а новый применяется сразу (и живьём, если
            // recreate() из-за смены режима не случится).
            if (obj.has("glass_wallpaper_frost")) {
                Prefs.setWallpaperFrost(
                    requireContext(),
                    obj.optInt(
                        "glass_wallpaper_frost",
                        GlassFxMath.DEFAULT_WALLPAPER_FROST
                    )
                )
                syncWallpaperFrost()
                (activity as? MainActivity)?.updateWallpaperFrostLive(
                    Prefs.getWallpaperFrost(requireContext())
                )
                // Импорт бэкапа меняет матовость и движок — виджет перерисовываем сразу,
                // иначе он жил бы со старым стеклом до следующего события сервиса.
                TunnelWidgetProvider.requestUpdate(requireContext(), force = true)
            }
            // Режим «Только Smart DNS»: каждое поле восстанавливается, только если оно
            // есть в бэкапе — старый бэкап не должен обнулять каталог DNS и QUIC.
            if (obj.has("smart_dns_entries")) {
                Prefs.setSmartDnsEntries(
                    requireContext(),
                    SmartDnsCatalog.parseEntries(obj.opt("smart_dns_entries")?.toString())
                )
            }
            if (obj.has("smart_dns_selected")) {
                Prefs.setSelectedSmartDns(
                    requireContext(),
                    obj.optString("smart_dns_selected", "")
                )
            }
            if (obj.has("smart_dns_block_quic")) {
                Prefs.setSmartDnsBlockQuic(
                    requireContext(),
                    obj.optBoolean("smart_dns_block_quic", true)
                )
                binding.smartDnsBlockQuicSwitch.isChecked =
                    Prefs.isSmartDnsBlockQuic(requireContext())
            }
            // Движок мог прийти из бэкапа (в том числе Smart DNS): группа кнопок и
            // видимость блоков должны догнать prefs.
            syncModeButtons()
            // Движок и Split-режим могли прийти из бэкапа: пересчитываем видимость блоков.
            updateContextualAvailability()
            // Конфиг собран из старых настроек — пересоберём его при следующем запуске.
            java.io.File(requireContext().filesDir, TunnelVpnService.CACHE_FILE_NAME).delete()
            updateSubscriptionSummary()
            // Импортированные подписки сразу видны списком, а не только в поле.
            renderedSourceCount = -1
            renderSourcesList()
        } catch (e: Exception) {
            toast("Ошибка JSON: ${e.message}")
            return
        } finally {
            suppressListeners = false
        }
        toast("Настройки восстановлены")
        // Импортирован внешний движок (v2rayNG): перезапуск встроенного VPN тут ни при
        // чём — если он работает, предлагаем его погасить, а не «применить» настройки.
        if (Prefs.getMode(requireContext()) == Prefs.MODE_V2RAYNG && TunnelVpnService.isRunning) {
            Snackbar.make(binding.root, "Импортирован режим v2rayNG", Snackbar.LENGTH_LONG)
                .setAction("Остановить VPN") {
                    TunnelUi.sendServiceAction(requireContext(), TunnelVpnService.ACTION_STOP)
                    toast("Встроенный VPN остановлен")
                }
                .show()
        } else {
            // Если VPN работает — предлагаем применить восстановленное одним тапом.
            promptApplyRestart()
        }
        if (Prefs.isDynamicColorsEnabled(requireContext()) != prevDynamicColors ||
            Prefs.getGlassMode(requireContext()) != prevGlassMode
        ) {
            // Палитра Material You и оверлей стекла применяются только в onCreate активности.
            activity?.recreate()
        }
    }

    /**
     * Логи: показываем их в диалоге, а копируем/делимся только по явному нажатию.
     *
     * Чтение файлов и очистка секретов идут в фоне: лог бывает до 512 КБ (текущий файл
     * плюс ротация), и на главном потоке это заметное подвисание интерфейса.
     */
    private fun shareLogs() {
        AppLog.init(requireContext().applicationContext)
        // Шапку собираем на главном потоке: она читает ресурсы и состояние туннеля.
        val header = buildLogHeader()
        viewLifecycleOwner.lifecycleScope.launch {
            val prepared = withContext(Dispatchers.IO) {
                val dump = AppLog.dump()
                if (dump.isBlank()) null else LogSharing.prepare(dump, header)
            }
            if (_binding == null || !isAdded) return@launch
            showLogsDialog(prepared, header)
        }
    }

    /**
     * Диалог просмотра логов.
     *
     * @param prepared очищенный и обрезанный лог; `null` — писать ещё нечего
     * @param header шапка, которой начинается [prepared] (её убираем из тела)
     */
    private fun showLogsDialog(prepared: LogSharing.Prepared?, header: String) {
        if (_binding == null || !isAdded) return
        if (prepared == null) {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("Логи")
                .setMessage(
                    "Лог пока пуст: приложение ещё не писало событий.\n" +
                        "Запустите VPN или проверку региона и нажмите кнопку снова."
                )
                .setPositiveButton("Закрыть", null)
                .show()
            return
        }

        // Тело без шапки: в режиме «только ошибки» шапка остаётся на месте.
        val body = prepared.text.removePrefix(header)

        val density = resources.displayMetrics.density
        val innerPadding = (12 * density).toInt()
        val textView = TextView(requireContext()).apply {
            typeface = Typeface.MONOSPACE
            textSize = 11f
            // Выделение текста сохранено: лог можно скопировать вручную.
            setTextIsSelectable(true)
            setPadding(innerPadding, innerPadding, innerPadding, innerPadding)
            // Мягкий фон блока лога (?attr/colorSurfaceContainerHigh) со скруглением:
            // читается и на светлой, и на тёмной теме, не «белое пятно».
            background = GradientDrawable().apply {
                cornerRadius = 12 * density
                setColor(
                    themeColor(
                        com.google.android.material.R.attr.colorSurfaceContainerHigh,
                        0
                    )
                )
            }
        }
        val scroll = ScrollView(requireContext()).apply { addView(textView) }

        /**
         * Перерисовка лога: подсветка уровней и переход в самый низ, чтобы свежие
         * события (и ошибки) были видны сразу после открытия диалога.
         */
        fun renderLog(errorsOnly: Boolean) {
            val text = if (errorsOnly) filterSevereOnly(body) else body
            textView.text = highlightLog(header + text)
            scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        }
        renderLog(errorsOnly = false)

        val errorsOnlyBox = MaterialCheckBox(requireContext()).apply {
            text = "Только ошибки и предупреждения"
            textSize = 12f
            setOnCheckedChangeListener { _, checked -> renderLog(checked) }
        }
        val clearChip = Chip(requireContext()).apply {
            text = "Очистить"
            isCheckable = false
            isClickable = true
            setOnClickListener { }
        }
        val panel = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(
                errorsOnlyBox,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            )
            addView(clearChip, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }
        val content = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            addView(panel)
            addView(
                scroll,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                )
            )
        }

        val sizeNote = if (prepared.truncated) {
            "показаны последние строки (всего ${prepared.totalChars} символов)"
        } else {
            "весь лог (${prepared.totalChars} символов)"
        }
        // Блок лога — не выше половины экрана, иначе кнопки диалога уезжают вниз.
        val logHeight = (resources.displayMetrics.heightPixels * 0.45f).toInt()

        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle("Логи: $sizeNote")
            .setView(dialogContent(content, logHeight))
            // «Поделиться» и «Копировать» отдают уже очищенный текст (LogSharing.prepare).
            .setPositiveButton("Поделиться") { _, _ -> shareLogText(prepared.text) }
            .setNeutralButton("Копировать") { _, _ ->
                if (copyLogsToClipboard(prepared.text)) {
                    toast("Логи в буфере обмена")
                }
            }
            .setNegativeButton("Закрыть", null)
            .create()

        clearChip.setOnClickListener {
            // Чистим и буфер, и файлы: иначе следующий «Поделиться» показал бы старый лог.
            // Удаление файлов — в фоне: диалог уже закрыт, ждать пользователю нечего.
            dialog.dismiss()
            viewLifecycleOwner.lifecycleScope.launch {
                withContext(Dispatchers.IO) { AppLog.clear() }
                if (_binding != null && isAdded) toast("Логи очищены")
            }
        }
        dialog.show()
    }

    /**
     * Подсветка уровней: строки с ` E/` — красным, с ` W/` — жёлтым, остальные —
     * обычным цветом текста темы. Ошибку видно сразу, без чтения всего лога.
     */
    private fun highlightLog(text: String): CharSequence {
        val defaultColor = themeColor(com.google.android.material.R.attr.colorOnSurface, 0)
        val errorColor = ContextCompat.getColor(requireContext(), R.color.state_blocked)
        val warnColor = ContextCompat.getColor(requireContext(), R.color.state_starting)
        val builder = SpannableStringBuilder()
        for (line in text.split('\n')) {
            val start = builder.length
            builder.append(line).append('\n')
            val color = when {
                line.contains(" E/") -> errorColor
                line.contains(" W/") -> warnColor
                else -> defaultColor
            }
            builder.setSpan(
                ForegroundColorSpan(color),
                start,
                builder.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        return builder
    }

    /** Оставляет только ошибки и предупреждения — для фильтра в диалоге логов. */
    private fun filterSevereOnly(text: String): String = text.lines()
        .filter { it.contains(" E/") || it.contains(" W/") }
        .joinToString("\n")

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

    /**
     * Кастомное содержимое M3-диалога в аккуратном контейнере.
     *
     * Material-диалог добавляет отступы только кнопкам, поэтому EditText и
     * ScrollView с логами прилипали к скруглённым краям карточки. Здесь —
     * 20dp по бокам и 12dp сверху; высоту можно ограничить (блок логов).
     */
    private fun dialogContent(
        content: View,
        height: Int = ViewGroup.LayoutParams.WRAP_CONTENT
    ): View {
        val density = resources.displayMetrics.density
        content.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            height
        )
        val horizontal = (20 * density).toInt()
        return FrameLayout(requireContext()).apply {
            setPadding(horizontal, (12 * density).toInt(), horizontal, 0)
            addView(content)
        }
    }

    /** Цвет текущей темы (светлой/ночной) по атрибуту Material3. */
    private fun themeColor(attrRes: Int, fallback: Int): Int {
        val value = TypedValue()
        return if (requireContext().theme.resolveAttribute(attrRes, value, true)) {
            value.data
        } else {
            fallback
        }
    }

    private fun toast(text: String) {
        Toast.makeText(requireContext(), text, Toast.LENGTH_SHORT).show()
    }
}
