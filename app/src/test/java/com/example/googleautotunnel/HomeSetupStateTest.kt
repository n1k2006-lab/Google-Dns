package com.example.googleautotunnel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM-тесты карточки «Требуется настройка» на главной.
 *
 * Карточка не должна требовать лишнего: Спецвозможности не нужны в режиме
 * [SplitMode.EXCLUDE], про батарею напоминаем один раз, а «Скрыть» у батареи
 * появляется, только когда карточка после этого исчезнет целиком.
 */
class HomeSetupStateTest {

    @Test
    fun everythingMissingShowsAllActions() {
        val state = HomeSetupState.compute(
            vpnGranted = false,
            accessibilityEnabled = false,
            excludeSplitMode = false,
            batteryIgnored = false,
            batteryPromptDismissed = false
        )

        assertTrue(state.visible)
        assertTrue(state.showVpn)
        assertTrue(state.showAccessibility)
        assertTrue(state.showBattery)
        // Пока есть другие кнопки, отдельное «Скрыть» у батареи не нужно.
        assertFalse(state.showBatteryDismiss)
        assertTrue(state.hint.contains("Спецвозможности"))
        assertTrue(state.hint.contains("VPN"))
        assertTrue(state.hint.contains("батареи"))
    }

    @Test
    fun everythingGrantedHidesCard() {
        val state = HomeSetupState.compute(
            vpnGranted = true,
            accessibilityEnabled = true,
            excludeSplitMode = false,
            batteryIgnored = true,
            batteryPromptDismissed = true
        )

        assertFalse(state.visible)
        assertFalse(state.showVpn)
        assertFalse(state.showAccessibility)
        assertFalse(state.showBattery)
        assertFalse(state.showBatteryDismiss)
        assertEquals("", state.hint)
    }

    @Test
    fun excludeSplitModeDoesNotRequireAccessibility() {
        val state = HomeSetupState.compute(
            vpnGranted = true,
            accessibilityEnabled = false,
            excludeSplitMode = true,
            batteryIgnored = true,
            batteryPromptDismissed = false
        )

        // Спецвозможности в exclude-режиме не используются (MonitorDecision.IGNORE),
        // поэтому карточка не должна про них напоминать.
        assertFalse(state.showAccessibility)
        assertFalse(state.visible)
        assertEquals("", state.hint)
    }

    @Test
    fun excludeSplitModeKeepsVpnHintOnly() {
        val state = HomeSetupState.compute(
            vpnGranted = false,
            accessibilityEnabled = false,
            excludeSplitMode = true,
            batteryIgnored = true,
            batteryPromptDismissed = false
        )

        assertTrue(state.visible)
        assertTrue(state.showVpn)
        assertFalse(state.showAccessibility)
        assertEquals("Осталось выдать разрешение VPN.", state.hint)
    }

    @Test
    fun dismissedBatteryPromptIsNotShownAgain() {
        val state = HomeSetupState.compute(
            vpnGranted = true,
            accessibilityEnabled = true,
            excludeSplitMode = false,
            batteryIgnored = false,
            batteryPromptDismissed = true
        )

        assertFalse(state.showBattery)
        assertFalse(state.visible)
    }

    @Test
    fun batteryDismissAppearsOnlyWhenNothingElseIsPending() {
        val onlyBattery = HomeSetupState.compute(
            vpnGranted = true,
            accessibilityEnabled = true,
            excludeSplitMode = false,
            batteryIgnored = false,
            batteryPromptDismissed = false
        )

        assertTrue(onlyBattery.showBattery)
        assertTrue(onlyBattery.showBatteryDismiss)
        assertEquals(
            "Отключите оптимизацию батареи: иначе система может выгрузить туннель.",
            onlyBattery.hint
        )

        val vpnAndBattery = HomeSetupState.compute(
            vpnGranted = false,
            accessibilityEnabled = true,
            excludeSplitMode = false,
            batteryIgnored = false,
            batteryPromptDismissed = false
        )

        assertTrue(vpnAndBattery.showBattery)
        assertFalse(vpnAndBattery.showBatteryDismiss)
    }

    /**
     * «Автозапуск при открытии приложений» выключен: Спецвозможности не нужны, и
     * карточка требований не должна просить их включать (банковские приложения,
     * батарея — пользователь поднимает VPN вручную).
     */
    @Test
    fun disabledAutoMonitorDoesNotRequireAccessibility() {
        val state = HomeSetupState.compute(
            vpnGranted = true,
            accessibilityEnabled = false,
            excludeSplitMode = false,
            batteryIgnored = true,
            batteryPromptDismissed = false,
            autoMonitorEnabled = false
        )

        assertFalse("Спецвозможности не нужны без автозапуска", state.showAccessibility)
        assertFalse("VPN выдан, батарея в норме — карточка скрыта", state.visible)
        assertEquals("", state.hint)
    }

    @Test
    fun disabledAutoMonitorStillShowsVpnAndBattery() {
        val state = HomeSetupState.compute(
            vpnGranted = false,
            accessibilityEnabled = false,
            excludeSplitMode = false,
            batteryIgnored = false,
            batteryPromptDismissed = false,
            autoMonitorEnabled = false
        )

        assertTrue(state.showVpn)
        assertTrue(state.showBattery)
        assertFalse(state.showAccessibility)
        // «Скрыть» у батареи нужно, только когда карточка после этого исчезнет.
        assertFalse(state.showBatteryDismiss)
        assertTrue(state.hint.contains("VPN"))
        assertTrue(state.hint.contains("батареи"))
        assertFalse(state.hint.contains("Спецвозможности"))
    }

    @Test
    fun hintsListOnlyMissingItems() {
        val vpnAndAccessibility = HomeSetupState.compute(
            vpnGranted = false,
            accessibilityEnabled = false,
            excludeSplitMode = false,
            batteryIgnored = true,
            batteryPromptDismissed = false
        )
        assertEquals("Включите Спецвозможности и выдайте разрешение VPN.", vpnAndAccessibility.hint)

        val accessibilityOnly = HomeSetupState.compute(
            vpnGranted = true,
            accessibilityEnabled = false,
            excludeSplitMode = false,
            batteryIgnored = true,
            batteryPromptDismissed = false
        )
        assertTrue(accessibilityOnly.hint.startsWith("Осталось включить Спецвозможности"))

        val vpnAndBattery = HomeSetupState.compute(
            vpnGranted = false,
            accessibilityEnabled = true,
            excludeSplitMode = false,
            batteryIgnored = false,
            batteryPromptDismissed = false
        )
        assertTrue(vpnAndBattery.hint.startsWith("Выдайте разрешение VPN"))
        assertTrue(vpnAndBattery.hint.contains("батареи"))

        val accessibilityAndBattery = HomeSetupState.compute(
            vpnGranted = true,
            accessibilityEnabled = false,
            excludeSplitMode = false,
            batteryIgnored = false,
            batteryPromptDismissed = false
        )
        assertEquals(
            "Включите Спецвозможности и отключите оптимизацию батареи.",
            accessibilityAndBattery.hint
        )
    }

    @Test
    fun everyCombinationKeepsInvariants() {
        val flags = booleanArrayOf(true, false)
        for (vpnGranted in flags) {
            for (accessibilityEnabled in flags) {
                for (excludeSplitMode in flags) {
                    for (batteryIgnored in flags) {
                        for (batteryPromptDismissed in flags) {
                            for (autoMonitorEnabled in flags) {
                                val state = HomeSetupState.compute(
                                    vpnGranted = vpnGranted,
                                    accessibilityEnabled = accessibilityEnabled,
                                    excludeSplitMode = excludeSplitMode,
                                    batteryIgnored = batteryIgnored,
                                    batteryPromptDismissed = batteryPromptDismissed,
                                    autoMonitorEnabled = autoMonitorEnabled
                                )
                                val pending =
                                    state.showVpn || state.showAccessibility || state.showBattery
                                // Карточка видна ровно тогда, когда есть что показать,
                                // и подсказка не бывает пустой у видимой карточки.
                                assertEquals(pending, state.visible)
                                assertEquals(pending, state.hint.isNotEmpty())
                                assertEquals(!vpnGranted, state.showVpn)
                                assertEquals(
                                    autoMonitorEnabled && !excludeSplitMode && !accessibilityEnabled,
                                    state.showAccessibility
                                )
                                assertEquals(
                                    !batteryIgnored && !batteryPromptDismissed,
                                    state.showBattery
                                )
                                assertEquals(
                                    state.showBattery && !state.showVpn && !state.showAccessibility,
                                    state.showBatteryDismiss
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
