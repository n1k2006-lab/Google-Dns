package com.example.googleautotunnel

import kotlin.math.roundToInt

/**
 * Pure JVM model for the adaptive frosted-glass home screen widget (1x1, 2x1, 2x2).
 * Keeps layout selection, opacity/grain math, and display formatting 100% unit-testable.
 */
object TunnelWidgetModel {

    enum class LayoutTier {
        COMPACT_1X1,
        WIDE_2X1,
        EXPANDED_2X2
    }

    enum class WidgetPhase {
        RUNNING,
        STARTING,
        STOPPED
    }

    data class WidgetInput(
        val phase: WidgetPhase,
        val isSmartDns: Boolean = false,
        val isV2rayNg: Boolean = false,
        val countryCode: String? = null,
        val serverLabel: String? = null,
        val pingMs: Long? = null,
        val geminiVerified: Boolean = false,
        val downloadSpeedText: String? = null
    )

    data class WidgetUiState(
        val phase: WidgetPhase,
        val compactLabel: String,
        val statusTitle: String,
        val wideSubtitle: String,
        val flagText: String,
        val expandedServerLabel: String,
        val pingText: String,
        val speedText: String,
        val showGeminiBadge: Boolean,
        val showSwitchButton: Boolean
    )

    const val WIDE_MIN_WIDTH_DP = 115
    const val EXPANDED_MIN_WIDTH_DP = 135
    const val EXPANDED_MIN_HEIGHT_DP = 115

    const val MIN_WIDGET_BG_ALPHA = 38   // ~15% at frost = 0%
    const val MAX_WIDGET_BG_ALPHA = 228  // ~89% at frost = 100%

    const val MIN_WIDGET_GRAIN_ALPHA = 22  // delicate optical shimmer at frost = 0%
    const val MAX_WIDGET_GRAIN_ALPHA = 76  // tactile thick-lens frosted grain at frost = 100%

    private const val GLOBE_EMOJI = "\uD83C\uDF10"

    /** Selects the best widget tier from launcher-reported minWidth/minHeight in dp. */
    fun selectLayoutTier(minWidthDp: Int, minHeightDp: Int): LayoutTier {
        return when {
            minWidthDp >= EXPANDED_MIN_WIDTH_DP && minHeightDp >= EXPANDED_MIN_HEIGHT_DP ->
                LayoutTier.EXPANDED_2X2
            minWidthDp >= WIDE_MIN_WIDTH_DP ->
                LayoutTier.WIDE_2X1
            else ->
                LayoutTier.COMPACT_1X1
        }
    }

    /**
     * Maps the user's `glass_wallpaper_frost` setting (`0..100`) to the frosted glass
     * background fill alpha (`0..255`) for `RemoteViews.setImageAlpha`.
     */
    fun widgetBackgroundAlpha(frostPercent: Int): Int {
        val clamped = frostPercent.coerceIn(0, 100)
        val t = clamped / 100f
        return (MIN_WIDGET_BG_ALPHA + (MAX_WIDGET_BG_ALPHA - MIN_WIDGET_BG_ALPHA) * t)
            .roundToInt()
            .coerceIn(0, 255)
    }

    /**
     * Maps the same frost slider to the alpha of the procedural lens micro-grain texture
     * (`R.drawable.tex_widget_lens_grain`): the thicker the glass, the more tactile the grain.
     */
    fun widgetGrainAlpha(frostPercent: Int): Int {
        val clamped = frostPercent.coerceIn(0, 100)
        val t = clamped / 100f
        return (MIN_WIDGET_GRAIN_ALPHA + (MAX_WIDGET_GRAIN_ALPHA - MIN_WIDGET_GRAIN_ALPHA) * t)
            .roundToInt()
            .coerceIn(0, 255)
    }

    /** Converts a 2-letter ISO country code (`DE`, `NL`) into a flag emoji; returns empty for invalid codes. */
    fun countryFlagEmoji(countryCode: String?): String {
        val code = countryCode?.trim()?.uppercase().orEmpty()
        if (code.length != 2 || code == "EU") return ""
        val first = code[0]
        val second = code[1]
        if (first !in 'A'..'Z' || second !in 'A'..'Z') return ""
        val base = 0x1F1E6
        val c1 = Character.toChars(base + (first - 'A'))
        val c2 = Character.toChars(base + (second - 'A'))
        return String(c1) + String(c2)
    }

    fun formatPing(pingMs: Long?): String {
        val p = pingMs ?: return "—"
        if (p <= 0L) return "—"
        return "$p мс"
    }

    fun buildState(input: WidgetInput): WidgetUiState {
        val cleanCode = input.countryCode?.trim()?.uppercase()?.takeIf { it.length == 2 }
        val cleanServer = input.serverLabel?.trim().orEmpty()
        val pingStr = formatPing(input.pingMs)
        val hasPing = pingStr != "—"

        val statusTitle = when (input.phase) {
            WidgetPhase.RUNNING -> "Активен"
            WidgetPhase.STARTING -> "Подключение…"
            WidgetPhase.STOPPED -> "Выключен"
        }

        val compactLabel = when {
            input.phase == WidgetPhase.STOPPED -> "Выкл"
            input.isSmartDns -> "DNS"
            else -> "VPN"
        }

        val wideSubtitle = when (input.phase) {
            WidgetPhase.STOPPED -> when {
                input.isV2rayNg -> "Режим v2rayNG"
                input.isSmartDns -> "Smart DNS · выкл"
                else -> "Нажмите для запуска"
            }
            WidgetPhase.STARTING -> "Запуск туннеля…"
            WidgetPhase.RUNNING -> {
                val lead = when {
                    input.isSmartDns -> "Smart DNS"
                    cleanCode != null -> cleanCode
                    cleanServer.isNotEmpty() -> cleanServer
                    else -> "Авто"
                }
                if (hasPing) "$lead · $pingStr" else lead
            }
        }

        val flagText = when {
            input.phase == WidgetPhase.STOPPED -> ""
            input.isSmartDns -> GLOBE_EMOJI
            else -> countryFlagEmoji(cleanCode).ifEmpty { GLOBE_EMOJI }
        }

        val expandedServerLabel = when (input.phase) {
            WidgetPhase.STOPPED -> when {
                input.isV2rayNg -> "Режим v2rayNG"
                input.isSmartDns -> "Smart DNS выключен"
                else -> "Нажмите для запуска"
            }
            WidgetPhase.STARTING -> "Подбор узла…"
            WidgetPhase.RUNNING -> when {
                cleanServer.isNotEmpty() -> cleanServer
                input.isSmartDns -> "Smart DNS"
                cleanCode != null -> cleanCode
                else -> "Автовыбор узла"
            }
        }

        val speedText = when {
            input.phase != WidgetPhase.RUNNING -> "—"
            !input.downloadSpeedText.isNullOrBlank() -> "↓ ${input.downloadSpeedText.trim()}"
            else -> "—"
        }

        val showGeminiBadge = input.phase == WidgetPhase.RUNNING && input.geminiVerified
        val showSwitchButton = input.phase == WidgetPhase.RUNNING && !input.isV2rayNg && !input.isSmartDns

        return WidgetUiState(
            phase = input.phase,
            compactLabel = compactLabel,
            statusTitle = statusTitle,
            wideSubtitle = wideSubtitle,
            flagText = flagText,
            expandedServerLabel = expandedServerLabel,
            pingText = if (input.phase == WidgetPhase.RUNNING) pingStr else "—",
            speedText = speedText,
            showGeminiBadge = showGeminiBadge,
            showSwitchButton = showSwitchButton
        )
    }
}
