package com.example.googleautotunnel

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.fragment.app.FragmentTransaction
import androidx.fragment.app.commit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.googleautotunnel.databinding.ActivityMainBinding
import com.google.android.material.color.DynamicColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Контейнер четырёх вкладок: «Главная», «Серверы», «Радар», «Настройки».
 *
 * Раньше весь интерфейс был одной длинной лентой в `ScrollView`, а список серверов
 * открывался AlertDialog'ом с ручной сборкой 80 View. Теперь Activity только держит
 * `FragmentContainerView` и `BottomNavigationView`, а экраны живут во фрагментах:
 * главная карточка туннеля, полноценный список серверов, живой радар соединений и
 * настройки.
 */
class MainActivity : AppCompatActivity() {

    private companion object {
        private const val TAG = "MainActivity"

        /** Радиус системного размытия обоев в режиме «Обои», dp (Android 12+). */
        private const val BLUR_RADIUS_DP = 26f

        /** Толщина верхней линии нижней навигации в стеклянных режимах, dp. */
        private const val NAV_LINE_DP = 1f
    }

    private lateinit var binding: ActivityMainBinding

    /** Живой фон режима «Градиент»: null в остальных режимах и после onDestroy. */
    private var glassBackground: GlassBackgroundDrawable? = null

    /** Системный blur обоев реально включился: от него зависит плотность scrim. */
    private var wallpaperBlurActive = false

    /**
     * Запрос разрешения на уведомления через Activity Result API: устаревший
     * `requestPermissions` с кодом запроса в API 30+ помечен deprecated, а результат
     * здесь приходит корректно даже после пересоздания Activity.
     */
    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            AppLog.i(TAG, "Разрешение на уведомления выдано")
        } else {
            AppLog.w(TAG, "Разрешение на уведомления не выдано")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Стиль прозрачности читается до setContentView: оверлей стекла и живой фон
        // должны быть применены раньше, чем инфлейтится разметка.
        val glassMode = Prefs.getGlassMode(this)
        // Material You: палитра из обоев. Применяется до setContentView, только если
        // пользователь включил её сам и Android 12+ умеет динамические цвета.
        if (Prefs.isDynamicColorsEnabled(this) && DynamicColors.isDynamicColorAvailable()) {
            DynamicColors.applyToActivityIfAvailable(this)
        }
        // Оверлей стекла — строго после Material You: полупрозрачные поверхности
        // перекрывают плотные контейнеры динамической палитры, а акцентные цвета
        // кнопок и индикаторов остаются динамическими.
        if (GlassMode.isEnabled(glassMode)) {
            theme.applyStyle(R.style.ThemeOverlay_GoogleAutoTunnel_Glass, true)
        }
        // Edge-to-Edge: контент уходит под статус-бар и полосу навигации,
        // а отступы расставляет applySystemBarInsets() по реальным инсетам.
        enableEdgeToEdge()
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applySystemBarInsets()
        // В режиме «Выкл» ничего не делаем: визуал остаётся прежним.
        applyGlassMode(glassMode)

        // Уведомления спрашиваем при старте, а про оптимизацию батареи — только
        // карточкой на главной (HomeFragment): два системных окна подряд на первом
        // запуске выглядели как навязчивый онбординг.
        requestNotificationPermissionIfNeeded()

        binding.bottomNav.setOnItemSelectedListener { item ->
            showTab(item.itemId)
            true
        }
        // Повторное нажатие на активную вкладку не пересоздаёт фрагмент:
        // иначе сбрасывались бы поиск и прокрутка списка серверов. Вместо этого
        // содержимое плавно возвращается к началу (TabScrollable).
        binding.bottomNav.setOnItemReselectedListener {
            val active = supportFragmentManager.fragments.firstOrNull { fragment ->
                fragment.id == R.id.fragmentContainer && !fragment.isHidden
            }
            (active as? TabScrollable)?.scrollToTop()
        }

        if (savedInstanceState == null) {
            showTab(R.id.nav_home)
            // Из другого приложения пришла подписка или ключ (ACTION_SEND / ACTION_VIEW).
            handleIncomingIntent(intent)
        }
    }

    /**
     * Отступы Edge-to-Edge: контент не заезжает под системные бары, а клавиатура
     * не перекрывает поле подписки и поиск серверов.
     *
     * Инсеты не превращаются в `CONSUMED`: слушатель возвращает их дальше, поэтому
     * IME по-прежнему доставляется дочерним View (вместе с
     * `android:windowSoftInputMode="adjustResize"` в манифесте).
     *
     * У панели `BottomNavigationView` есть собственный обработчик нижнего инсета —
     * он добавил бы отступ второй раз. Поэтому слушатель ставится прямо на панель
     * и считает padding от исходного значения из XML: панель остаётся ровно над
     * полосой навигации и в портретной, и в ландшафтной ориентации с вырезом.
     */
    private fun applySystemBarInsets() {
        val container = binding.fragmentContainer
        val containerLeft = container.paddingLeft
        val containerTop = container.paddingTop
        val containerRight = container.paddingRight
        val containerBottom = container.paddingBottom

        val bottomNav = binding.bottomNav
        val navLeft = bottomNav.paddingLeft
        val navRight = bottomNav.paddingRight
        val navBottom = bottomNav.paddingBottom

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            // В edge-to-edge окно не сжимается под клавиатуру: поднимаем контент
            // сами ровно на ту часть IME, что выходит за системную панель.
            val imeBottom = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            val barsBottom = insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom
            container.updatePadding(
                left = containerLeft + bars.left,
                top = containerTop + bars.top,
                right = containerRight + bars.right,
                bottom = containerBottom + (imeBottom - barsBottom).coerceAtLeast(0)
            )
            insets
        }

        ViewCompat.setOnApplyWindowInsetsListener(bottomNav) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            bottomNav.updatePadding(
                left = navLeft + bars.left,
                right = navRight + bars.right,
                bottom = navBottom + bars.bottom
            )
            insets
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    /**
     * Приём подписки/ключа из другого приложения: «Поделиться» (`ACTION_SEND`, text/plain)
     * или клик по ссылке `vless://`, `vmess://`, `trojan://`, `ss://`, `hy2://`,
     * `hysteria2://`, `tuic://`.
     *
     * В prefs ничего не пишется без согласия: сначала диалог «Добавить подписку/ключ
     * в список?». После добавления для работающего VPN показывается Snackbar
     * с кнопкой «Применить» — туннель пересоберётся одним тапом.
     */
    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        val raw = when (intent.action) {
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
            Intent.ACTION_VIEW -> intent.dataString.orEmpty()
            else -> return
        }
        val sources = SubscriptionParser.extractSources(raw)
        if (sources.isEmpty()) return
        confirmAddSources(sources)
    }

    private fun confirmAddSources(sources: List<String>) {
        val preview = if (sources.size <= 3) {
            sources.joinToString("\n")
        } else {
            sources.take(3).joinToString("\n") + "\n… ещё ${sources.size - 3}"
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Добавить подписку/ключ в список?")
            .setMessage(preview)
            .setPositiveButton("Добавить") { _, _ -> addSources(sources) }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun addSources(sources: List<String>) {
        // addSubscriptionSources дописывает без дублей и сразу сохраняет в Prefs.
        val added = Prefs.addSubscriptionSources(this, sources.joinToString("\n"))
        if (added == 0) {
            Toast.makeText(this, "Эта подписка уже есть в списке", Toast.LENGTH_SHORT).show()
            return
        }
        val text = if (added == 1) "Подписка добавлена" else "Добавлено источников: $added"
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
        if (TunnelVpnService.isRunning) {
            Snackbar.make(binding.root, R.string.settings_changed, Snackbar.LENGTH_LONG)
                .setAction(R.string.settings_apply) {
                    TunnelUi.sendServiceAction(this, TunnelVpnService.ACTION_RESTART)
                }
                .show()
        }
    }

    /**
     * Переключение вкладки из фрагментов: «Сменить сервер» на главной открывает список.
     */
    fun openTab(tabId: Int) {
        if (binding.bottomNav.selectedItemId != tabId) {
            binding.bottomNav.selectedItemId = tabId
        }
    }

    /**
     * Переключение вкладки через add/show/hide, а не replace.
     *
     * `replace` уничтожал ServersFragment при каждом переходе, и вместе с ним терялись
     * результаты пингов, поиск, фильтр и прокрутка — при возврате список грузился
     * и пинговался заново. Теперь фрагменты живут в контейнере под своими тегами,
     * а вкладка лишь скрывает остальные.
     *
     * Диалоги (например [AppPickerDialogFragment]) идут без id контейнера, поэтому
     * цикл их не трогает: скрываются только вкладки в `fragmentContainer`.
     */
    private fun showTab(tabId: Int) {
        val tag = when (tabId) {
            R.id.nav_servers -> "tab_servers"
            R.id.nav_radar -> "tab_radar"
            R.id.nav_settings -> "tab_settings"
            else -> "tab_home"
        }
        val fm = supportFragmentManager
        val target = fm.findFragmentByTag(tag) ?: when (tabId) {
            R.id.nav_servers -> ServersFragment()
            R.id.nav_radar -> RadarFragment()
            R.id.nav_settings -> SettingsFragment()
            else -> HomeFragment()
        }
        fm.commit {
            setReorderingAllowed(true)
            // Мягкий fade вместо резкой подмены экрана: переключение вкладок
            // читается как переход, а не как «мигание» контента.
            setTransition(FragmentTransaction.TRANSIT_FRAGMENT_FADE)
            for (fragment in fm.fragments) {
                if (fragment.id == R.id.fragmentContainer && fragment != target && !fragment.isHidden) {
                    hide(fragment)
                }
            }
            if (target.isAdded) {
                show(target)
            } else {
                add(R.id.fragmentContainer, target, tag)
            }
        }
    }

    // --- Стиль прозрачности «Стекло» ---

    /**
     * Включает выбранный стиль прозрачности.
     *
     * Режим «Выкл» ничего не меняет: контейнер вкладок и навигация остаются как в
     * базовой теме. В обоих стеклянных режимах контейнер вкладок становится
     * прозрачным, а подложку рисует корневой layout (градиент либо обои + scrim).
     */
    private fun applyGlassMode(mode: String) {
        when {
            GlassMode.isGradient(mode) -> applyGradientGlass()
            GlassMode.isWallpaper(mode) -> applyWallpaperGlass()
            else -> return
        }
        binding.fragmentContainer.setBackgroundColor(Color.TRANSPARENT)
        applyGlassBottomNav()
    }

    /** «Градиент»: свой фон на корне и живое свечение по фазе туннеля. */
    private fun applyGradientGlass() {
        val background = GlassBackgroundDrawable(
            topColor = ContextCompat.getColor(this, R.color.glass_bg_top),
            bottomColor = ContextCompat.getColor(this, R.color.glass_bg_bottom),
            // Первый показ — без анимации: иначе фон «мигал» бы из пустого цвета.
            glowColor = ContextCompat.getColor(this, glowColorRes(currentPhase()))
        )
        glassBackground = background
        binding.root.background = background
        observeGlassPhase()
    }

    /**
     * «Обои»: рабочий стол за стеклом.
     *
     * Вместо запрещённого `windowIsTranslucent` (ломает `adjustResize` и анимации окна)
     * используются `FLAG_SHOW_WALLPAPER` и прозрачный `windowBackground`. На Android 12+
     * с включённым системным размытием добавляется `FLAG_BLUR_BEHIND`; если размытие
     * недоступно — scrim плотнее, чтобы мелкий текст читался поверх любых обоев.
     */
    private fun applyWallpaperGlass() {
        window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER)
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        wallpaperBlurActive = enableWallpaperBlur()
        val scrim = if (wallpaperBlurActive) {
            R.color.glass_scrim_blur
        } else {
            R.color.glass_scrim_solid
        }
        binding.root.setBackgroundColor(ContextCompat.getColor(this, scrim))
    }

    /**
     * Системный blur обоев: Android 12+ и только если пользователь не отключил
     * размытие в настройках системы. Ошибка прошивки не должна ронять запуск.
     */
    @Suppress("DEPRECATION")
    private fun enableWallpaperBlur(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        return try {
            if (!windowManager.isCrossWindowBlurEnabled) return false
            val blurPx = (BLUR_RADIUS_DP * resources.displayMetrics.density).roundToInt()
            window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
            window.attributes = window.attributes.apply { blurBehindRadius = blurPx }
            true
        } catch (_: Exception) {
            false
        }
    }

    /** Полупрозрачная подложка нижней навигации с тонкой верхней линией стекла. */
    private fun applyGlassBottomNav() {
        val navColor = ContextCompat.getColor(this, R.color.glass_nav_surface)
        val outline = ContextCompat.getColor(this, R.color.glass_outline)
        val lineWidth = (NAV_LINE_DP * resources.displayMetrics.density)
            .roundToInt()
            .coerceAtLeast(1)
        val fill = GradientDrawable().apply { setColor(navColor) }
        val topLine = GradientDrawable().apply {
            setColor(outline)
            setSize(0, lineWidth)
        }
        binding.bottomNav.background = LayerDrawable(arrayOf(fill, topLine)).apply {
            // Линия стоит сверху и растягивается по всей ширине панели.
            setLayerGravity(1, Gravity.TOP or Gravity.FILL_HORIZONTAL)
        }
    }

    /** Фаза туннеля с учётом флагов сервиса — как на главной карточке. */
    private fun currentPhase(): TunnelState.Phase = TunnelState.effectivePhase(
        TunnelState.snapshot(),
        serviceRunning = TunnelVpnService.isRunning,
        serviceReady = TunnelVpnService.isReady
    )

    /** Цвет свечения фона под фазу: работающий / подключающийся / выключенный. */
    private fun glowColorRes(phase: TunnelState.Phase): Int = when (phase) {
        TunnelState.Phase.RUNNING -> R.color.glass_glow_running
        TunnelState.Phase.STARTING -> R.color.glass_glow_starting
        TunnelState.Phase.STOPPED -> R.color.glass_glow_stopped
    }

    /** Фон «Градиент» следует за фазой туннеля, пока экран виден. */
    private fun observeGlassPhase() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                TunnelState.state.collect { snapshot ->
                    val background = glassBackground ?: return@collect
                    val phase = TunnelState.effectivePhase(
                        snapshot,
                        serviceRunning = TunnelVpnService.isRunning,
                        serviceReady = TunnelVpnService.isReady
                    )
                    background.setGlowColor(
                        ContextCompat.getColor(this@MainActivity, glowColorRes(phase)),
                        animate = true
                    )
                }
            }
        }
    }

    override fun onDestroy() {
        // Аниматор держит ссылку на Activity: без остановки он жил бы до конца анимации.
        glassBackground?.stopAnimation()
        glassBackground = null
        super.onDestroy()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
}
