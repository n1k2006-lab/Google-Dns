package com.example.googleautotunnel

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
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
    }

    private lateinit var binding: ActivityMainBinding

    /** Живой фон режима «Градиент»: null в остальных режимах и после onDestroy. */
    private var glassBackground: GlassBackgroundDrawable? = null

    /** Стеклянный scrim режима «Обои»: живёт столько же, сколько Activity. */
    private var wallpaperScrimDrawable: GlassWallpaperScrimDrawable? = null

    /** Android 12+: системный блюр включили/выключили на ходу — scrim подстраивается. */
    private val glassBlurLiveSync = GlassBlurLiveSync()

    /** Системный blur обоев реально включился: от него зависит плотность scrim. */
    private var wallpaperBlurActive = false

    /**
     * Датчик наклона для живого преломления на гранях карточек: null, пока стекло
     * выключено или экран уже уничтожен. В режиме «Выкл» сенсор не создаётся вовсе.
     */
    private var glassTiltTracker: GlassTiltTracker? = null

    /** Снятие оптического мениска с нижней кромки контейнера вкладок (AGSL-эффект). */
    private var detachScrollMeniscus: (() -> Unit)? = null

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
        // Окно готовится до setContentView: в режиме «Обои» Surface обязан быть
        // полупрозрачным уже на первом кадре, иначе HWUI не очищает буфер и поверх
        // обоев мерцают «призраки» предыдущих вкладок.
        prepareGlassWindow(glassMode)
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
     * Подготовка окна под стиль прозрачности — строго до `setContentView`.
     *
     * «Обои»: оверлей темы с `windowShowWallpaper`, прозрачный `windowBackground` и
     * альфа-формат Surface. `PixelFormat.TRANSLUCENT` — исправление «призраков»:
     * с OPAQUE-поверхностью HWUI/RenderThread не очищает буфер до прозрачного, и в
     * кадре остаются мерцающие следы предыдущих вкладок и других окон.
     *
     * «Выкл»/«Градиент»: окно обязано быть OPAQUE. После переключения «Обои» →
     * «Градиент/Выкл» через `recreate()` прозрачность Activity на уровне
     * ActivityTaskManager снимается явно (`setTranslucent(false)`, Android 11+).
     */
    private fun prepareGlassWindow(mode: String) {
        if (GlassMode.isWallpaper(mode)) {
            theme.applyStyle(R.style.ThemeOverlay_GoogleAutoTunnel_Wallpaper, true)
            window.setFormat(PixelFormat.TRANSLUCENT)
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER)
            window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            return
        }
        window.clearFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER)
        window.setFormat(PixelFormat.OPAQUE)
        resetActivityTranslucency()
    }

    /**
     * Снимает «прозрачность» Activity, оставшуюся от режима «Обои».
     *
     * `setTranslucent(false)` доступен с Android 11: без него система продолжала бы
     * считать Activity прозрачной и после смены режима с `recreate()`.
     */
    private fun resetActivityTranslucency() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        try {
            setTranslucent(false)
        } catch (_: Exception) {
            // Прошивка не поддержала вызов: окно всё равно OPAQUE — мерцания не будет.
        }
    }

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
        // Оптическое преломление живёт только в стеклянных режимах: датчик наклона
        // подсвечивает грани карточек, а нижняя кромка контейнера изгибает пиксели
        // прокручиваемого содержимого (Android 13+ AGSL, ниже — без эффекта).
        glassTiltTracker = GlassTiltTracker(this)
        attachScrollMeniscus(mode)
        GlassLensRefraction.updatePhaseTint(currentPhase())
        // Один коллектор на экран: свечение градиента и тонировка scrim обоев
        // обновляются по фазе туннеля в обоих стеклянных режимах.
        observeGlassState()
    }

    /**
     * Пересобирает оптический мениск под текущий режим и матовость обоев.
     *
     * Сила преломления зависит от ползунка «Матовость обоев»: плотное стекло изгибает
     * содержимое слабее, чем почти прозрачное. Старый эффект снимается первым, иначе
     * на кромке остался бы висеть RenderEffect прежней силы.
     */
    private fun attachScrollMeniscus(mode: String) {
        val strength = GlassLensMath.refractionStrength(mode, Prefs.getWallpaperFrost(this))
        detachScrollMeniscus?.invoke()
        detachScrollMeniscus = GlassLensRefraction.attachScrollMeniscus(
            binding.fragmentContainer,
            strength
        )
    }

    /** «Градиент»: многослойный фон на корне и живое свечение по фазе туннеля. */
    private fun applyGradientGlass() {
        val background = GlassBackgroundDrawable(
            topColor = ContextCompat.getColor(this, R.color.glass_bg_top),
            bottomColor = ContextCompat.getColor(this, R.color.glass_bg_bottom),
            // Первый показ — без анимации: иначе фон «мигал» бы из пустого цвета.
            initialGlowColor = ContextCompat.getColor(this, glowColorRes(currentPhase())),
            // Вторичное контр-свечение в правом нижнем углу: глубина «матового стекла».
            secondaryGlowColor = ContextCompat.getColor(this, R.color.glass_fx_secondary_glow)
        )
        glassBackground = background
        binding.root.background = background
    }

    /**
     * «Обои»: рабочий стол за стеклом.
     *
     * `windowIsTranslucent` в теме не используется (ломает `adjustResize` и анимации
     * окна): полупрозрачность Activity включается `setTranslucent(true)` на Android 11+,
     * иначе система считает окно непрозрачным (`occludesParent = true`) и вообще не
     * выводит слой обоев под ним. Формат Surface и флаги окна выставлены раньше —
     * в [prepareGlassWindow], до `setContentView`.
     *
     * Если прошивка или многооконный режим запретили прозрачность, полупрозрачный scrim
     * на непрозрачном окне дал бы мерцание — тогда честно откатываемся на встроенный
     * градиент и возвращаем окну `PixelFormat.OPAQUE`.
     */
    private fun applyWallpaperGlass() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val becameTranslucent = runCatching { setTranslucent(true) }.getOrDefault(false)
            if (!becameTranslucent) {
                window.clearFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER)
                window.setFormat(PixelFormat.OPAQUE)
                applyGradientGlass()
                return
            }
        }
        val frost = Prefs.getWallpaperFrost(this)
        wallpaperBlurActive = enableWallpaperBlur(GlassFxMath.wallpaperBlurRadiusDp(frost))
        applyWallpaperScrim(wallpaperBlurActive, frost)
        // Android 12+: системный блюр могут включить/выключить на ходу (экономия
        // батареи, настройки) — плотность scrim подстраивается без перезапуска экрана.
        glassBlurLiveSync.attach(this) { systemBlurEnabled ->
            val liveFrost = Prefs.getWallpaperFrost(this)
            val active = if (systemBlurEnabled) {
                enableWallpaperBlur(GlassFxMath.wallpaperBlurRadiusDp(liveFrost))
            } else {
                disableWallpaperBlur()
            }
            wallpaperScrimDrawable?.setScrimColor(
                resolveWallpaperScrimColor(liveFrost, active)
            )
        }
    }

    /**
     * Мягкий scrim поверх обоев: плотность зависит от ползунка «Матовость обоев» и
     * доступности системного блюра, верхняя кромка подсвечивается цветом фазы туннеля.
     */
    private fun applyWallpaperScrim(blurActive: Boolean, frostPercent: Int) {
        val initialPhase = TunnelState.effectivePhase(
            TunnelState.state.value,
            serviceRunning = TunnelVpnService.isRunning
        )
        val scrimDrawable = GlassWallpaperScrimDrawable(
            initialScrimColor = resolveWallpaperScrimColor(frostPercent, blurActive),
            initialTintColor = wallpaperTintForPhase(initialPhase)
        ).apply {
            setBreathing(initialPhase == TunnelState.Phase.STARTING)
        }
        wallpaperScrimDrawable = scrimDrawable
        binding.root.background = scrimDrawable
    }

    /**
     * Системный blur обоев: Android 12+ и только если пользователь не отключил
     * размытие в настройках системы. Радиус приходит из ползунка «Матовость обоев»:
     * `<= 0 dp` означает «обои без блюра». Ошибка прошивки не должна ронять запуск.
     */
    @Suppress("DEPRECATION")
    private fun enableWallpaperBlur(
        radiusDp: Float = GlassFxMath.wallpaperBlurRadiusDp(Prefs.getWallpaperFrost(this))
    ): Boolean {
        if (radiusDp <= 0f) return disableWallpaperBlur()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        return try {
            if (!windowManager.isCrossWindowBlurEnabled) return disableWallpaperBlur()
            val blurPx = dpToPx(radiusDp).coerceIn(1, 150)
            window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
            window.attributes = window.attributes.apply { blurBehindRadius = blurPx }
            // На части прошивок обои сквозь прозрачный windowBackground размывает
            // именно backgroundBlurRadius, а не blurBehindRadius: ставим оба.
            runCatching { window.setBackgroundBlurRadius(blurPx) }
            true
        } catch (_: Exception) {
            false
        }
    }

    /** Снимает системное размытие обоев: флаг и радиусы обнуляются. */
    @Suppress("DEPRECATION")
    private fun disableWallpaperBlur(): Boolean {
        window.clearFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                window.attributes = window.attributes.apply { blurBehindRadius = 0 }
                window.setBackgroundBlurRadius(0)
            }
        }
        return false
    }

    /** dp → px: радиусы блюра задаются в dp из ползунка матовости. */
    private fun dpToPx(dp: Float): Int = (dp * resources.displayMetrics.density).roundToInt()

    /**
     * Цвет scrim обоев: RGB берётся из `glass_scrim_blur` / `glass_scrim_solid`, а альфа —
     * из ползунка «Матовость обоев» (0 % — почти прозрачно, 100 % — плотное стекло).
     */
    private fun resolveWallpaperScrimColor(frostPercent: Int, blurActive: Boolean): Int {
        val base = ContextCompat.getColor(
            this,
            if (blurActive) R.color.glass_scrim_blur else R.color.glass_scrim_solid
        )
        return GlassFxMath.withAlpha(
            base,
            GlassFxMath.wallpaperScrimAlpha(frostPercent, blurActive)
        )
    }

    /**
     * Живой предпросмотр ползунка «Матовость обоев»: блюр и scrim текущего окна
     * пересобираются сразу, без `recreate()`. Работает только в режиме «Обои» и только
     * если окно реально прозрачное (не было отката на градиент).
     */
    fun updateWallpaperFrostLive(frostPercent: Int) {
        if (!GlassMode.isWallpaper(Prefs.getGlassMode(this))) return
        if (wallpaperScrimDrawable == null) return
        val frost = GlassFxMath.clampWallpaperFrost(frostPercent)
        val blurActive = enableWallpaperBlur(GlassFxMath.wallpaperBlurRadiusDp(frost))
        wallpaperBlurActive = blurActive
        wallpaperScrimDrawable?.setScrimColor(resolveWallpaperScrimColor(frost, blurActive))
        // Мениск на кромке следует за ползунком: чем прозрачнее стекло, тем сильнее изгиб.
        attachScrollMeniscus(GlassMode.WALLPAPER)
    }

    /**
     * Полупрозрачная подложка нижней навигации: матовый градиент и светящаяся верхняя
     * линия. Общая для «Градиента» и «Обоев» — рисует [GlassBottomNavDrawable].
     */
    private fun applyGlassBottomNav() {
        binding.bottomNav.background = GlassSurfaceDrawables.createBottomNavBackground(this)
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

    /** Тонировка верхней кромки scrim по фазе: работающий / подключающийся / выключенный. */
    private fun wallpaperTintForPhase(phase: TunnelState.Phase): Int = ContextCompat.getColor(
        this,
        when (phase) {
            TunnelState.Phase.RUNNING -> R.color.glass_fx_wallpaper_tint_running
            TunnelState.Phase.STARTING -> R.color.glass_fx_wallpaper_tint_starting
            TunnelState.Phase.STOPPED -> R.color.glass_fx_wallpaper_tint_stopped
        }
    )

    /**
     * Оба стеклянных режима следуют за фазой туннеля, пока экран виден: свечение
     * градиента и тонировка scrim обоев плавно перекрашиваются, а в фазе STARTING
     * мягко «дышат».
     */
    private fun observeGlassState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                TunnelState.state.collect { snapshot ->
                    val phase = TunnelState.effectivePhase(
                        snapshot,
                        serviceRunning = TunnelVpnService.isRunning,
                        serviceReady = TunnelVpnService.isReady
                    )
                    val connecting = phase == TunnelState.Phase.STARTING
                    glassBackground?.let { background ->
                        background.setGlowColor(
                            ContextCompat.getColor(this@MainActivity, glowColorRes(phase)),
                            animate = true
                        )
                        background.setBreathing(connecting)
                    }
                    wallpaperScrimDrawable?.let { scrim ->
                        scrim.setStatusTintColor(wallpaperTintForPhase(phase), animate = true)
                        scrim.setBreathing(connecting)
                    }
                    // Акцент преломления на гранях карточек — того же цвета, что и фаза.
                    GlassLensRefraction.updatePhaseTint(phase)
                }
            }
        }
    }

    /**
     * Датчик наклона включается только на видимом экране: в фоне сенсор не должен
     * ни будить процесс, ни жечь батарею. В режиме «Выкл» трекера нет вовсе.
     */
    override fun onResume() {
        super.onResume()
        glassTiltTracker?.start()
    }

    /** Любой уход с экрана (в том числе переход в фон) гасит сенсор. */
    override fun onPause() {
        glassTiltTracker?.stop()
        super.onPause()
    }

    override fun onDestroy() {
        // Аниматоры держат ссылку на Activity: без остановки жили бы после смерти экрана.
        glassBackground?.stopAnimation()
        wallpaperScrimDrawable?.stopAnimation()
        glassBlurLiveSync.detach(this)
        glassBackground = null
        wallpaperScrimDrawable = null
        // Сенсор и AGSL-эффект тоже держат ссылки на окно: снимаем их до super.
        glassTiltTracker?.stop()
        glassTiltTracker = null
        detachScrollMeniscus?.invoke()
        detachScrollMeniscus = null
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
