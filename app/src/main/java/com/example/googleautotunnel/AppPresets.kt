package com.example.googleautotunnel

/**
 * Пресеты для списка приложений в туннеле.
 *
 * Раньше в диалоге выбора приложений приходилось искать «Google», «Gemini»,
 * «ChatGPT», «Chrome» в общем списке из сотни строк. Теперь вверху списка есть
 * чипы, которые в один тап отмечают только реально установленные пакеты.
 *
 * Вся логика (что считается установленным, как объединять с текущим выбором,
 * как отменять пресет повторным нажатием) не зависит от Android API и покрыта
 * JVM-тестом [AppPresetsTest]: UI лишь передаёт набор установленных пакетов.
 */
object AppPresets {

    // --- Пакеты, которые знает приложение ---
    const val GOOGLE_APP = "com.google.android.googlequicksearchbox"
    const val GEMINI_APP = "com.google.android.apps.bard"
    const val CHATGPT = "com.openai.chatgpt"
    const val CLAUDE = "com.anthropic.claude"
    const val PERPLEXITY = "ai.perplexity.app.android"
    const val CHROME = "com.android.chrome"
    const val FIREFOX = "org.mozilla.firefox"
    const val EDGE = "com.microsoft.emmx"
    const val OPERA = "com.opera.browser"
    const val BRAVE = "com.brave.browser"

    // --- Подписи чипов (те же строки, что в dialog_app_picker.xml) ---
    const val TITLE_GOOGLE = "Google + Gemini"
    const val TITLE_AI = "AI-приложения"
    const val TITLE_BROWSERS = "Браузеры"
    const val TITLE_RESET = "Сбросить"

    /** Google-приложение (Поиск/Ассистент) и Gemini. */
    val GOOGLE_GEMINI = listOf(GOOGLE_APP, GEMINI_APP)

    /** AI-чаты: Gemini, ChatGPT, Claude, Perplexity. */
    val AI_APPS = listOf(GEMINI_APP, CHATGPT, CLAUDE, PERPLEXITY)

    /** Браузеры: Chrome, Firefox, Edge, Opera, Brave. */
    val BROWSERS = listOf(CHROME, FIREFOX, EDGE, OPERA, BRAVE)

    /** Только установленные пакеты, без дублей и в исходном порядке пресета. */
    fun installedOnly(packages: Collection<String>, installed: Set<String>): List<String> =
        packages.map { it.trim() }
            .filter { it.isNotEmpty() && it in installed }
            .distinct()

    /**
     * Один тап по пресету:
     *  - если ни один пакет пресета ещё не отмечен — отмечаем все установленные;
     *  - если отмечены все установленные — снимаем их (повторный тап отменяет);
     *  - остальной выбор пользователя не трогаем.
     * Если из пресета не установлено ничего, выбор не меняется.
     */
    fun toggle(
        selected: Set<String>,
        preset: Collection<String>,
        installed: Set<String>
    ): Set<String> {
        val available = installedOnly(preset, installed)
        if (available.isEmpty()) return selected.toSet()
        val allSelected = available.all { it in selected }
        return if (allSelected) selected - available.toSet() else selected + available
    }

    /** Добавляет установленные пакеты пресета, не снимая уже отмеченные. */
    fun add(selected: Set<String>, preset: Collection<String>, installed: Set<String>): Set<String> =
        selected + installedOnly(preset, installed)

    /** «Сбросить»: пустой список — в include это «ничего», в exclude — «весь телефон». */
    fun reset(): Set<String> = emptySet()

    /** Нормализует набор пакетов перед записью в prefs: trim, без пустых и дублей. */
    fun normalize(packages: Collection<String>): List<String> =
        packages.map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .sorted()

    /** Текст для `Prefs.setTargetPackages`: по одному пакету в строке. */
    fun serialize(packages: Collection<String>): String = normalize(packages).joinToString("\n")

    /** Разбор текста из prefs/бэкапа в набор пакетов. */
    fun parse(raw: String?): Set<String> {
        if (raw.isNullOrBlank()) return emptySet()
        return raw.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()
    }
}
