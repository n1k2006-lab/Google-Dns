package com.example.googleautotunnel

import android.content.Context

object Prefs {
    private const val PREF_NAME = "auto_tunnel_prefs"
    private const val KEY_MODE = "mode"
    private const val KEY_PACKAGES = "target_packages"
    private const val KEY_PROXY_URI = "proxy_uri"

    const val MODE_V2RAYNG = "v2rayng"
    const val MODE_BUILTIN = "builtin"

    val DEFAULT_PACKAGES = listOf(
        "com.google.android.googlequicksearchbox",
        "com.google.android.apps.bard"
    )

    fun getMode(context: Context): String {
        return context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getString(KEY_MODE, MODE_V2RAYNG) ?: MODE_V2RAYNG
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
        return context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getString(KEY_PROXY_URI, "") ?: ""
    }

    fun setProxyUri(context: Context, uri: String) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_PROXY_URI, uri.trim()).apply()
    }
}
