package com.example.googleautotunnel

/**
 * Состояние карточки «Требуется настройка» на главной.
 *
 * Сами проверки разрешений требуют Android API (`VpnService.prepare`,
 * `AccessibilityManager`, `PowerManager`), а вот «что показать и что написать» —
 * чистая функция. Она вынесена из [HomeFragment], чтобы комбинации разрешений
 * проверялись JVM-тестами ([HomeSetupStateTest]) без устройства.
 *
 * Правила:
 *  - VPN-разрешение нужно всегда, пока не выдано ([State.showVpn]);
 *  - Спецвозможности нужны только в режиме [SplitMode.INCLUDE]: в
 *    [SplitMode.EXCLUDE] список приложений — это исключения, и [AppMonitorService]
 *    не используется вовсе (см. [MonitorDecision.decide]);
 *  - если пользователь выключил «Автозапуск при открытии приложений»
 *    ([Prefs.isAutoMonitorEnabled]), Спецвозможности тоже не нужны: VPN включают
 *    вручную, ярлыком Gemini или плиткой шторки;
 *  - оптимизацию батареи предлагаем один раз: после «Батареи» или «Скрыть»
 *    отметка в [Prefs] гасит напоминание навсегда.
 */
object HomeSetupState {

    /**
     * Что именно показать в карточке.
     *
     * [visible] — карточка целиком; отдельные кнопки управляются своими флагами,
     * поэтому в карточке никогда не остаётся «пустого» места и лишних действий.
     */
    data class State(
        val visible: Boolean,
        val showAccessibility: Boolean,
        val showVpn: Boolean,
        val showBattery: Boolean,
        /** «Скрыть» у батареи: нужен, только когда больше ничего не осталось. */
        val showBatteryDismiss: Boolean,
        val hint: String
    )

    /**
     * @param vpnGranted `TunnelUi.isVpnPermissionGranted`.
     * @param accessibilityEnabled `TunnelUi.isAccessibilityEnabled`.
     * @param excludeSplitMode текущий режим Split Tunneling — [SplitMode.EXCLUDE].
     * @param batteryIgnored оптимизация батареи уже отключена для приложения.
     * @param batteryPromptDismissed про батарею уже напоминали ([Prefs.wasBatteryPromptShown]).
     * @param autoMonitorEnabled «Автозапуск при открытии приложений» ([Prefs.isAutoMonitorEnabled]):
     *   выключен — [AppMonitorService] не используется, Спецвозможности не нужны.
     */
    fun compute(
        vpnGranted: Boolean,
        accessibilityEnabled: Boolean,
        excludeSplitMode: Boolean,
        batteryIgnored: Boolean,
        batteryPromptDismissed: Boolean,
        autoMonitorEnabled: Boolean = true
    ): State {
        val showAccessibility =
            autoMonitorEnabled && !excludeSplitMode && !accessibilityEnabled
        val showVpn = !vpnGranted
        val showBattery = !batteryIgnored && !batteryPromptDismissed
        // «Скрыть» у батареи имеет смысл, только если карточка после этого исчезнет
        // целиком: иначе осталась бы висеть с одной кнопкой «Батарея».
        val showBatteryDismiss = showBattery && !showVpn && !showAccessibility
        return State(
            visible = showVpn || showAccessibility || showBattery,
            showAccessibility = showAccessibility,
            showVpn = showVpn,
            showBattery = showBattery,
            showBatteryDismiss = showBatteryDismiss,
            hint = hintOf(showVpn, showAccessibility, showBattery)
        )
    }

    /** Подсказка под заголовком: перечисляет только то, чего действительно не хватает. */
    private fun hintOf(
        showVpn: Boolean,
        showAccessibility: Boolean,
        showBattery: Boolean
    ): String = when {
        showVpn && showAccessibility && showBattery ->
            "Включите Спецвозможности, выдайте разрешение VPN и отключите " +
                "оптимизацию батареи."
        showVpn && showAccessibility ->
            "Включите Спецвозможности и выдайте разрешение VPN."
        showVpn && showBattery ->
            "Выдайте разрешение VPN и отключите оптимизацию батареи, чтобы туннель " +
                "не засыпал в фоне."
        showAccessibility && showBattery ->
            "Включите Спецвозможности и отключите оптимизацию батареи."
        showVpn ->
            "Осталось выдать разрешение VPN."
        showAccessibility ->
            "Осталось включить Спецвозможности: без них VPN не выключится " +
                "при выходе из Gemini."
        showBattery ->
            "Отключите оптимизацию батареи: иначе система может выгрузить туннель."
        // Всё выдано — карточка скрыта целиком (visible = false), подсказка не нужна.
        else -> ""
    }
}
