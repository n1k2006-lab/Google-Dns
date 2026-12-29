package com.example.googleautotunnel

import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.googleautotunnel.databinding.ActivityGeminiLauncherBinding
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Ярлык «Gemini VPN»: поднимает туннель и открывает Gemini.
 *
 * Раньше это был полностью невидимый экран: пользователь видел пустоту до 7 секунд,
 * пока фоновый поток каждые 150 мс опрашивал `TunnelVpnService.isReady`, и не мог ни
 * отменить запуск, ни открыть Gemini сразу. Теперь внизу экрана висит карточка в
 * стиле нативного Bottom Sheet с живым статусом из [TunnelState], кнопкой «Отмена»
 * (гасит незавершённый запуск) и кнопкой «Открыть сейчас».
 *
 * Ожидание — не поллинг, а подписка: как только сервис публикует готовность,
 * карточка реагирует сразу; таймаут остаётся только страховкой.
 */
class GeminiLauncherActivity : AppCompatActivity() {

    companion object {
        private const val TAG = "GeminiLauncher"
        private const val GEMINI_PKG = "com.google.android.apps.bard"
        private const val GOOGLE_PKG = "com.google.android.googlequicksearchbox"
        /** Сколько ждём готовности туннеля, прежде чем открыть Gemini «как есть». */
        private const val READY_TIMEOUT_MS = 7000L
        /** Пауза после готовности TUN: маршруты должны устаканиться. */
        private const val ROUTES_SETTLE_MS = 350L
        /** Появление карточки: сдвиг снизу на 32dp + alpha 0→1. */
        private const val CARD_ANIMATION_MS = 220L
        private const val CARD_ANIMATION_OFFSET_DP = 32f
    }

    private lateinit var binding: ActivityGeminiLauncherBinding

    /**
     * Запрос VPN-разрешения через Activity Result API: устаревший API запроса
     * больше не используется, а колбэк получает результат даже после пересоздания Activity.
     */
    private val vpnPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            AppLog.i(TAG, "VPN-разрешение выдано пользователем")
            startVpnAndLaunchGemini()
        } else {
            // Toast через applicationContext: Activity может быть уже уничтожена.
            AppLog.w(TAG, "VPN-разрешение не выдано (resultCode=${result.resultCode})")
            Toast.makeText(applicationContext, "Нужно VPN-разрешение", Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    /** Ожидание готовности туннеля: отменяется кнопками «Отмена» / «Открыть сейчас». */
    private var waitJob: Job? = null

    /** Пользователь уже решил: результат ожидания не нужен, приложение откроет он сам. */
    private var launchCancelled = false

    /** Туннель запустили мы: при отмене его надо погасить, если он не успел подняться. */
    private var startedByThisActivity = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Пишем в файл логов: действие часто запускается ярлыком/плиткой и падает без следов.
        AppLog.init(applicationContext)
        binding = ActivityGeminiLauncherBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // Карточка появляется плавно только при первом создании: при повороте
        // экрана она уже на месте и анимация не должна проигрываться заново.
        if (savedInstanceState == null) {
            animateCardIn()
        }
        // Тап мимо карточки закрывает ярлык — не нужно ждать таймаута, чтобы уйти.
        setFinishOnTouchOutside(true)

        binding.geminiCancel.setOnClickListener { cancelLaunch() }
        binding.geminiOpenNow.setOnClickListener { openGeminiNow() }

        observeTunnelState()

        val prep = VpnService.prepare(this)
        if (prep != null) {
            AppLog.i(TAG, "Нет VPN-разрешения — показываем системный запрос")
            vpnPermissionLauncher.launch(prep)
        } else {
            startVpnAndLaunchGemini()
        }
    }

    /**
     * Карточка не «выпрыгивает» резко на экран: сдвиг снизу на 32dp и проявление
     * за 220 мс с DecelerateInterpolator — как появление нативного Bottom Sheet.
     */
    private fun animateCardIn() {
        val card = binding.geminiCard
        val offsetPx = CARD_ANIMATION_OFFSET_DP * resources.displayMetrics.density
        card.translationY = offsetPx
        card.alpha = 0f
        card.animate()
            .translationY(0f)
            .alpha(1f)
            .setDuration(CARD_ANIMATION_MS)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    /**
     * Подписка на живой статус: карточка перерисовывается событием из [TunnelState],
     * поэтому таймер опроса не нужен — ни здесь, ни в ожидании готовности.
     */
    private fun observeTunnelState() {
        lifecycleScope.launch {
            TunnelState.state.collect { snapshot -> render(snapshot) }
        }
    }

    /** Показывает текущий шаг запуска: «Запускаю туннель...» → «Готово: 🇩🇪 64 мс». */
    private fun render(snapshot: TunnelState.Snapshot) {
        val phase = phaseOf(snapshot)
        binding.geminiStatus.text = TunnelState.launcherStatus(snapshot, phase)
        // Готовый туннель больше не «крутится»: пользователь видит, что ждать незачем.
        binding.geminiProgress.visibility =
            if (phase == TunnelState.Phase.RUNNING) View.INVISIBLE else View.VISIBLE
    }

    private fun phaseOf(snapshot: TunnelState.Snapshot): TunnelState.Phase =
        TunnelState.effectivePhase(snapshot, TunnelVpnService.isRunning, TunnelVpnService.isReady)

    /**
     * Запускает туннель и открывает Gemini, как только сервис опубликует готовность.
     *
     * Всё, что делает корутина, привязано к `applicationContext`: Activity может быть уже
     * уничтожена (пользователь ушёл из ярлыка), и тогда Toast/startActivity через `this`
     * молча терялись.
     */
    private fun startVpnAndLaunchGemini() {
        if (TunnelVpnService.isReady) {
            AppLog.i(TAG, "Туннель уже готов — открываем Gemini без ожидания")
            openGemini()
            return
        }

        AppLog.i(TAG, "Запускаем TunnelVpnService (ACTION_START) перед открытием Gemini")
        startedByThisActivity = true
        val intent = Intent(this, TunnelVpnService::class.java).apply {
            action = TunnelVpnService.ACTION_START
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
        } catch (e: Exception) {
            AppLog.e(TAG, "Не удалось запустить TunnelVpnService", e)
        }

        waitJob = lifecycleScope.launch {
            // Ждём событие «туннель готов», а не дёргаем isReady каждые 150 мс.
            val ready = withTimeoutOrNull(READY_TIMEOUT_MS) {
                TunnelState.state.first { it.isReady || TunnelVpnService.isReady }
            }
            if (launchCancelled || isFinishing || isDestroyed) return@launch
            if (ready != null) {
                AppLog.i(TAG, "Туннель готов, ждём стабилизации маршрутов")
                // Небольшая пауза, чтобы маршруты TUN устаканились
                delay(ROUTES_SETTLE_MS)
            } else {
                AppLog.w(TAG, "Туннель не стал готовым за $READY_TIMEOUT_MS мс — открываем как есть")
            }
            if (launchCancelled || isFinishing || isDestroyed) return@launch
            openGemini()
        }
    }

    /** Открывает Gemini (или приложение Google) и закрывает ярлык. */
    private fun openGemini() {
        // Решение уже принято: пользователь уходит в Gemini. Незавершённый запуск
        // туннеля гасить нельзя — он понадобится через мгновение (см. onDestroy).
        launchCancelled = true
        if (isFinishing || isDestroyed) {
            // Activity уже закрывается: запуск приложения отсюда не сработает.
            AppLog.w(TAG, "Activity завершается — открытие Gemini отменено")
            return
        }
        val appContext = applicationContext
        val geminiIntent = packageManager.getLaunchIntentForPackage(GEMINI_PKG)
        val launchIntent = geminiIntent
            ?: packageManager.getLaunchIntentForPackage(GOOGLE_PKG)

        if (launchIntent == null) {
            AppLog.w(TAG, "Ни $GEMINI_PKG, ни $GOOGLE_PKG не установлены")
            Toast.makeText(appContext, "Приложение Gemini не найдено", Toast.LENGTH_SHORT).show()
        } else {
            val pkg = if (geminiIntent != null) GEMINI_PKG else GOOGLE_PKG
            AppLog.i(TAG, "Открываем целевое приложение: $pkg")
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                // applicationContext + FLAG_ACTIVITY_NEW_TASK: не зависим от жизненного цикла Activity.
                appContext.startActivity(launchIntent)
            } catch (e: Exception) {
                AppLog.e(TAG, "Не удалось открыть $pkg", e)
                Toast.makeText(
                    appContext,
                    "Не удалось открыть приложение: ${e.message}",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
        finish()
    }

    /** «Открыть сейчас»: не ждём готовности, но и не гасим уже поднимающийся туннель. */
    private fun openGeminiNow() {
        AppLog.i(TAG, "Пользователь открывает Gemini, не дожидаясь туннеля")
        launchCancelled = true
        waitJob?.cancel()
        openGemini()
    }

    /**
     * Ярлык закрывается не только кнопками: `setFinishOnTouchOutside(true)` и системная
     * «Назад» закрывают Activity в обход [cancelLaunch]. Если туннель поднимали мы и он
     * ещё не готов, запуск нужно погасить — иначе sing-box всплывёт в фоне без Gemini,
     * и пользователь получит работающий VPN, которого не просил.
     *
     * Conditions:
     *  - `isChangingConfigurations` — поворот экрана, туннель не трогаем;
     *  - `launchCancelled` — «Отмена» и «Открыть сейчас» уже приняли решение сами.
     */
    override fun onDestroy() {
        if (isFinishing && !isChangingConfigurations &&
            startedByThisActivity && !launchCancelled
        ) {
            val ready = TunnelState.snapshot().isReady || TunnelVpnService.isReady
            if (!ready) {
                AppLog.i(TAG, "Ярлык закрыт до готовности туннеля — останавливаем запуск")
                try {
                    // applicationContext: Activity уже завершается.
                    applicationContext.startService(
                        Intent(applicationContext, TunnelVpnService::class.java).apply {
                            action = TunnelVpnService.ACTION_STOP
                        }
                    )
                } catch (e: Exception) {
                    AppLog.w(TAG, "Не удалось остановить TunnelVpnService", e)
                }
            }
        }
        super.onDestroy()
    }

    /**
     * «Отмена»: закрывает ярлык и гасит запуск, если туннель ещё не готов.
     *
     * Уже работающий туннель не трогаем: пользователь мог открыть ярлык поверх
     * подключённого VPN и просто передумал ждать.
     */
    private fun cancelLaunch() {
        launchCancelled = true
        waitJob?.cancel()
        val ready = TunnelState.snapshot().isReady || TunnelVpnService.isReady
        if (startedByThisActivity && !ready) {
            AppLog.i(TAG, "Запуск отменён пользователем — останавливаем туннель")
            try {
                startService(Intent(this, TunnelVpnService::class.java).apply {
                    action = TunnelVpnService.ACTION_STOP
                })
            } catch (e: Exception) {
                AppLog.w(TAG, "Не удалось остановить TunnelVpnService", e)
            }
        } else {
            AppLog.i(TAG, "Ярлык закрыт: туннель оставляем как есть")
        }
        finish()
    }
}

