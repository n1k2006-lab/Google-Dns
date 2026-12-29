package com.example.googleautotunnel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TunnelWidgetModelTest {

    @Test
    fun selectLayoutTier_maps1x1_2x1_2x2Boundaries() {
        assertEquals(
            TunnelWidgetModel.LayoutTier.COMPACT_1X1,
            TunnelWidgetModel.selectLayoutTier(minWidthDp = 64, minHeightDp = 64)
        )
        assertEquals(
            TunnelWidgetModel.LayoutTier.COMPACT_1X1,
            TunnelWidgetModel.selectLayoutTier(minWidthDp = 114, minHeightDp = 140)
        )
        assertEquals(
            TunnelWidgetModel.LayoutTier.WIDE_2X1,
            TunnelWidgetModel.selectLayoutTier(minWidthDp = 140, minHeightDp = 64)
        )
        assertEquals(
            TunnelWidgetModel.LayoutTier.WIDE_2X1,
            TunnelWidgetModel.selectLayoutTier(minWidthDp = 220, minHeightDp = 114)
        )
        assertEquals(
            TunnelWidgetModel.LayoutTier.EXPANDED_2X2,
            TunnelWidgetModel.selectLayoutTier(minWidthDp = 140, minHeightDp = 120)
        )
        assertEquals(
            TunnelWidgetModel.LayoutTier.EXPANDED_2X2,
            TunnelWidgetModel.selectLayoutTier(minWidthDp = 220, minHeightDp = 180)
        )
    }

    @Test
    fun widgetBackgroundAlpha_clampsAndScalesMonotonically() {
        val atZero = TunnelWidgetModel.widgetBackgroundAlpha(0)
        val atMid = TunnelWidgetModel.widgetBackgroundAlpha(55)
        val atFull = TunnelWidgetModel.widgetBackgroundAlpha(100)

        assertEquals(TunnelWidgetModel.MIN_WIDGET_BG_ALPHA, atZero)
        assertEquals(TunnelWidgetModel.MAX_WIDGET_BG_ALPHA, atFull)
        assertTrue(atZero < atMid && atMid < atFull)
        assertEquals(atZero, TunnelWidgetModel.widgetBackgroundAlpha(-25))
        assertEquals(atFull, TunnelWidgetModel.widgetBackgroundAlpha(150))
    }

    @Test
    fun widgetGrainAlpha_clampsAndScalesMonotonically() {
        val atZero = TunnelWidgetModel.widgetGrainAlpha(0)
        val atMid = TunnelWidgetModel.widgetGrainAlpha(55)
        val atFull = TunnelWidgetModel.widgetGrainAlpha(100)

        assertEquals(TunnelWidgetModel.MIN_WIDGET_GRAIN_ALPHA, atZero)
        assertEquals(TunnelWidgetModel.MAX_WIDGET_GRAIN_ALPHA, atFull)
        assertTrue(atZero < atMid && atMid < atFull)
        assertEquals(atZero, TunnelWidgetModel.widgetGrainAlpha(-10))
        assertEquals(atFull, TunnelWidgetModel.widgetGrainAlpha(200))
    }

    @Test
    fun countryFlagEmoji_convertsIsoCodesAndSkipsInvalidOrEu() {
        assertEquals("\uD83C\uDDE9\uD83C\uDDEA", TunnelWidgetModel.countryFlagEmoji("de"))
        assertEquals("\uD83C\uDDF3\uD83C\uDDF1", TunnelWidgetModel.countryFlagEmoji(" NL "))
        assertEquals("", TunnelWidgetModel.countryFlagEmoji("EU"))
        assertEquals("", TunnelWidgetModel.countryFlagEmoji(""))
        assertEquals("", TunnelWidgetModel.countryFlagEmoji("123"))
        assertEquals("", TunnelWidgetModel.countryFlagEmoji(null))
    }

    @Test
    fun buildState_runningVpnWithGeminiAndMetrics() {
        val state = TunnelWidgetModel.buildState(
            TunnelWidgetModel.WidgetInput(
                phase = TunnelWidgetModel.WidgetPhase.RUNNING,
                countryCode = "de",
                serverLabel = "Германия · DE",
                pingMs = 42L,
                geminiVerified = true,
                downloadSpeedText = "1.8 МБ/с"
            )
        )

        assertEquals("VPN", state.compactLabel)
        assertEquals("Активен", state.statusTitle)
        assertEquals("DE · 42 мс", state.wideSubtitle)
        assertEquals("\uD83C\uDDE9\uD83C\uDDEA", state.flagText)
        assertEquals("Германия · DE", state.expandedServerLabel)
        assertEquals("42 мс", state.pingText)
        assertEquals("↓ 1.8 МБ/с", state.speedText)
        assertTrue(state.showGeminiBadge)
        assertTrue(state.showSwitchButton)
    }

    @Test
    fun buildState_smartDnsHidesSwitchButtonAndShowsDnsLabel() {
        val state = TunnelWidgetModel.buildState(
            TunnelWidgetModel.WidgetInput(
                phase = TunnelWidgetModel.WidgetPhase.RUNNING,
                isSmartDns = true,
                serverLabel = "Xbox DNS (DoT)",
                pingMs = 68L,
                geminiVerified = true
            )
        )

        assertEquals("DNS", state.compactLabel)
        assertEquals("Smart DNS · 68 мс", state.wideSubtitle)
        assertEquals("Xbox DNS (DoT)", state.expandedServerLabel)
        assertEquals("68 мс", state.pingText)
        assertEquals("—", state.speedText)
        assertTrue(state.showGeminiBadge)
        assertFalse(state.showSwitchButton)
    }

    @Test
    fun buildState_stoppedHidesMetricsAndSwitchButton() {
        val state = TunnelWidgetModel.buildState(
            TunnelWidgetModel.WidgetInput(
                phase = TunnelWidgetModel.WidgetPhase.STOPPED,
                countryCode = "DE",
                pingMs = 42L,
                geminiVerified = true,
                downloadSpeedText = "1.8 МБ/с"
            )
        )

        assertEquals("Выкл", state.compactLabel)
        assertEquals("Выключен", state.statusTitle)
        assertEquals("Нажмите для запуска", state.wideSubtitle)
        assertEquals("—", state.pingText)
        assertEquals("—", state.speedText)
        assertFalse(state.showGeminiBadge)
        assertFalse(state.showSwitchButton)
    }
}
