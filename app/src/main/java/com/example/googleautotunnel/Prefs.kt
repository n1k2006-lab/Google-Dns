package com.example.googleautotunnel

import android.content.Context

object Prefs {
    private const val PREF_NAME = "auto_tunnel_prefs"
    private const val KEY_MODE = "mode"
    private const val KEY_PACKAGES = "target_packages"
    private const val KEY_PROXY_URI = "proxy_uri"

    const val MODE_V2RAYNG = "v2rayng"
    const val MODE_BUILTIN = "builtin"

    const val DEFAULT_SUB_URL =
        "https://raw.githubusercontent.com/MatinGhanbari/v2ray-configs/main/subscriptions/filtered/subs/vless.txt"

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

    fun setProxyUri(context: Context, uri: String) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_PROXY_URI, uri.trim()).apply()
    }
}
