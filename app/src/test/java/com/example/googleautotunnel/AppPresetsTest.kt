package com.example.googleautotunnel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM-тесты пресетов выбора приложений.
 *
 * Чипы «Google + Gemini», «AI-приложения» и «Браузеры» должны отмечать только
 * реально установленные пакеты, не терять уже выбранные приложения и снимать
 * себя повторным тапом. Логика не зависит от Android API, поэтому проверяется
 * без эмулятора.
 */
class AppPresetsTest {

    @Test
    fun presetsContainExpectedPackages() {
        assertTrue(AppPresets.GOOGLE_GEMINI.contains(AppPresets.GOOGLE_APP))
        assertTrue(AppPresets.GOOGLE_GEMINI.contains(AppPresets.GEMINI_APP))

        assertTrue(AppPresets.AI_APPS.contains("com.openai.chatgpt"))
        assertTrue(AppPresets.AI_APPS.contains("com.anthropic.claude"))
        assertTrue(AppPresets.AI_APPS.contains("ai.perplexity.app.android"))
        assertTrue(AppPresets.AI_APPS.contains(AppPresets.GEMINI_APP))

        assertEquals(
            listOf(
                "com.android.chrome",
                "org.mozilla.firefox",
                "com.microsoft.emmx",
                "com.opera.browser",
                "com.brave.browser"
            ),
            AppPresets.BROWSERS
        )
    }

    @Test
    fun presetTitlesMatchChips() {
        assertEquals("Google + Gemini", AppPresets.TITLE_GOOGLE)
        assertEquals("AI-приложения", AppPresets.TITLE_AI)
        assertEquals("Браузеры", AppPresets.TITLE_BROWSERS)
        assertEquals("Сбросить", AppPresets.TITLE_RESET)
    }

    @Test
    fun installedOnlyKeepsPresetOrderAndDropsMissing() {
        val installed = setOf(AppPresets.CLAUDE, AppPresets.CHATGPT, AppPresets.PERPLEXITY)

        assertEquals(
            listOf(AppPresets.CHATGPT, AppPresets.CLAUDE, AppPresets.PERPLEXITY),
            AppPresets.installedOnly(AppPresets.AI_APPS, installed)
        )
        // Gemini в этой системе не установлен — в выбор он не попадает.
        assertEquals(emptyList<String>(), AppPresets.installedOnly(AppPresets.GOOGLE_GEMINI, installed))
    }

    @Test
    fun toggleAddsOnlyInstalledPackages() {
        // Установлены Chrome и Firefox; Edge, Opera и Brave — нет.
        val installed = setOf(AppPresets.CHROME, AppPresets.FIREFOX, "com.example.other")

        val result = AppPresets.toggle(emptySet(), AppPresets.BROWSERS, installed)

        assertEquals(setOf(AppPresets.CHROME, AppPresets.FIREFOX), result)
    }

    @Test
    fun secondTapRemovesPresetButKeepsOtherSelection() {
        val installed = setOf(AppPresets.CHATGPT, AppPresets.CLAUDE)
        val other = "com.example.my.app"

        val added = AppPresets.toggle(setOf(other), AppPresets.AI_APPS, installed)
        assertEquals(setOf(other, AppPresets.CHATGPT, AppPresets.CLAUDE), added)

        val removed = AppPresets.toggle(added, AppPresets.AI_APPS, installed)
        assertEquals(setOf(other), removed)
    }

    @Test
    fun partialSelectionCountsAsNotSelectedAndIsCompleted() {
        val installed = setOf(AppPresets.CHROME, AppPresets.FIREFOX, AppPresets.BRAVE)
        val partial = setOf(AppPresets.CHROME)

        val result = AppPresets.toggle(partial, AppPresets.BROWSERS, installed)

        assertEquals(
            setOf(AppPresets.CHROME, AppPresets.FIREFOX, AppPresets.BRAVE),
            result
        )
    }

    @Test
    fun presetWithoutInstalledAppsChangesNothing() {
        val selected = setOf(AppPresets.GOOGLE_APP)

        val result = AppPresets.toggle(selected, AppPresets.BROWSERS, emptySet())

        assertEquals(selected, result)
        assertEquals(emptySet<String>(), AppPresets.add(emptySet(), AppPresets.BROWSERS, emptySet()))
    }

    @Test
    fun addDoesNotRemoveExistingSelection() {
        val installed = setOf(AppPresets.GOOGLE_APP, AppPresets.GEMINI_APP)
        val selected = setOf("com.example.my.app")

        val result = AppPresets.add(selected, AppPresets.GOOGLE_GEMINI, installed)

        assertEquals(
            setOf("com.example.my.app", AppPresets.GOOGLE_APP, AppPresets.GEMINI_APP),
            result
        )
    }

    @Test
    fun resetClearsSelection() {
        assertEquals(emptySet<String>(), AppPresets.reset())
    }

    @Test
    fun serializeNormalizesSortsAndDeduplicates() {
        val raw = listOf(" com.example.b ", "", "com.example.a", "com.example.b")

        assertEquals("com.example.a\ncom.example.b", AppPresets.serialize(raw))
        assertEquals(setOf("com.example.a", "com.example.b"), AppPresets.parse(AppPresets.serialize(raw)))
    }

    @Test
    fun parseIgnoresBlankLines() {
        assertEquals(
            setOf("com.example.a", "com.example.b"),
            AppPresets.parse("\n com.example.a \n\ncom.example.b\n")
        )
        assertEquals(emptySet<String>(), AppPresets.parse(null))
        assertEquals(emptySet<String>(), AppPresets.parse("   "))
    }
}
