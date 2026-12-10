package com.example.googleautotunnel

import android.content.Context
import java.util.UUID

object Prefs {
    private const val PREF_NAME = "auto_tunnel_prefs"
    private const val KEY_MODE = "mode"
    private const val KEY_PACKAGES = "target_packages"
    private const val KEY_PROXY_URI = "proxy_uri"
    private const val KEY_FORCE_REFRESH = "force_refresh"
    private const val KEY_LAST_FETCH = "last_fetch_time"
    private const val KEY_NODE_COUNT = "last_node_count"
    private const val KEY_CLASH_SECRET = "clash_secret"
    private const val KEY_BATTERY_PROMPT_DONE = "battery_prompt_done"

    const val MODE_V2RAYNG = "v2rayng"
    const val MODE_BUILTIN = "builtin"

    const val DEFAULT_SUB_URL =
        "https://raw.githubusercontent.com/MatinGhanbari/v2ray-configs/main/subscriptions/filtered/subs/vless.txt"

    val FALLBACK_SUB_URLS = listOf(
        "https://raw.githubusercontent.com/barry-far/V2ray-Config/main/Sub1.txt",
        "https://raw.githubusercontent.com/free-nodes/v2rayfree/main/sub"
    )

    val DEFAULT_PACKAGES = listOf(
        "com.google.android.googlequicksearchbox",
        "com.google.android.apps.bard"
    )

    fun getMode(context: Context): String {
        return context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getString(KEY_MODE, MODE_BUILTIN) ?: MODE_BUILTIN
    }

    fun setMode(context: Context, mode: String) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_MODE, mode).apply()
    }

    fun getTargetPackages(context: Context): Set<String> {
        val raw = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getString(KEY_PACKAGES, DEFAULT_PACKAGES.joinToString("\n"))
            ?: DEFAULT_PACKAGES.joinToString("\n")
        return raw.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()
    }

    fun setTargetPackages(context: Context, rawText: String) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_PACKAGES, rawText).apply()
    }

    fun getProxyUri(context: Context): String {
        val saved = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getString(KEY_PROXY_URI, null)
        return if (saved.isNullOrBlank()) DEFAULT_SUB_URL else saved
    }

    /** Все подписки из настроек: по одной ссылке в строке (пустые строки игнорируются). */
    fun getSubscriptionUrls(context: Context): List<String> {
        val lines = SubscriptionParser.splitSourceUrls(getProxyUri(context))
        return if (lines.isEmpty()) listOf(DEFAULT_SUB_URL) else lines
    }

    fun setProxyUri(context: Context, uri: String) {
        // Храним нормализованный список: по одной ссылке в строке, без пустых строк.
        val normalized = SubscriptionParser.splitSourceUrls(uri).joinToString("\n")
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val previous = prefs.getString(KEY_PROXY_URI, null).orEmpty()
        // Перечитываем подписки только когда они реально изменились: иначе обычное
        // «Сохранить настройки» (и выбор приложений галочками) сбрасывало кэш конфига,
        // а вместе с ним — результаты проверок регионов.
        val changed = !SubscriptionParser.sameSourceList(previous, normalized)
        prefs.edit()
            .putString(KEY_PROXY_URI, normalized)
            .putBoolean(KEY_FORCE_REFRESH, changed)
            .apply()
    }

    fun consumeForceRefresh(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val force = prefs.getBoolean(KEY_FORCE_REFRESH, false)
        if (force) prefs.edit().putBoolean(KEY_FORCE_REFRESH, false).apply()
        return force
    }

    fun getLastFetchTime(context: Context): Long {
        return context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getLong(KEY_LAST_FETCH, 0L)
    }

    fun setLastFetchTime(context: Context, timeMs: Long) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putLong(KEY_LAST_FETCH, timeMs).apply()
    }

    fun getLastNodeCount(context: Context): Int {
        return context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_NODE_COUNT, 0)
    }

    fun setLastNodeCount(context: Context, count: Int) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putInt(KEY_NODE_COUNT, count).apply()
    }

    /**
     * Секрет Clash API (127.0.0.1:9090) и пароль локального HTTP-прокси (127.0.0.1:2080).
     * Без него любое приложение на устройстве могло бы переключать узлы и читать соединения.
     * Генерируется один раз и сохраняется в настройках.
     */
    fun getClashSecret(context: Context): String {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val existing = prefs.getString(KEY_CLASH_SECRET, null)
        if (!existing.isNullOrBlank()) return existing
        val generated = UUID.randomUUID().toString().replace("-", "")
        prefs.edit().putString(KEY_CLASH_SECRET, generated).apply()
        return generated
    }

    /** Спрашивали ли уже про отключение оптимизации батареи (спрашиваем один раз). */
    fun wasBatteryPromptShown(context: Context): Boolean {
        return context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_BATTERY_PROMPT_DONE, false)
    }

    fun markBatteryPromptShown(context: Context) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_BATTERY_PROMPT_DONE, true).apply()
    }
}
