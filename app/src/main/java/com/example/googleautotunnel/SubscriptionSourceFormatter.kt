package com.example.googleautotunnel

import java.net.URLDecoder

/**
 * Компактное представление источника подписки для списка в «Настройках».
 *
 * Длинные `https://…?token=…` и `vless://uuid@host` в одном многострочном поле
 * читать неудобно, а секретные токены вообще нельзя показывать в списке. Здесь
 * источник превращается в пару строк: название и приглушённый подзаголовок без
 * query-параметров, UUID и паролей.
 *
 * Без Android API — покрыто JVM-тестами ([SubscriptionSourceFormatterTest]).
 */
object SubscriptionSourceFormatter {

    /** Одна строка списка источников. [raw] нужен для удаления/повторного сохранения. */
    data class SourceItem(
        val raw: String,
        val title: String,
        val subtitle: String,
        val isKey: Boolean
    )

    /** Максимальная длина подзаголовка: длинный путь обрезаем, чтобы не ломать строку. */
    private const val MAX_SUBTITLE_CHARS = 34

    /** Показываем хвост пути: он информативнее начала («…/vless.txt»). */
    private const val PATH_TAIL_CHARS = 24

    fun format(raw: String): SourceItem {
        val value = raw.trim()
        if (value.isEmpty()) return SourceItem(raw, "", "", false)
        return when {
            isHttpUrl(value) -> formatHttp(value)
            isKey(value) -> formatKey(value)
            else -> SourceItem(
                raw = raw,
                title = shorten(value, MAX_SUBTITLE_CHARS),
                subtitle = "",
                isKey = false
            )
        }
    }

    private fun isHttpUrl(value: String): Boolean {
        val lower = value.lowercase()
        return lower.startsWith("http://") || lower.startsWith("https://")
    }

    private fun isKey(value: String): Boolean =
        SubscriptionParser.NODE_SCHEMES.any { value.startsWith(it, ignoreCase = true) }

    /**
     * `https://sub.example.com/path/vless.txt?token=secret` → название «sub.example.com»,
     * подзаголовок «/path/vless.txt». Query-параметры не попадают никуда: в них живут
     * секретные токены подписки.
     */
    private fun formatHttp(raw: String): SourceItem {
        val withoutQuery = raw.substringBefore('?').substringBefore('#')
        val schemeEnd = withoutQuery.indexOf("://")
        val afterScheme = if (schemeEnd >= 0) withoutQuery.substring(schemeEnd + 3) else withoutQuery
        val slash = afterScheme.indexOf('/')
        val host = (if (slash >= 0) afterScheme.substring(0, slash) else afterScheme).trim()
        val path = if (slash >= 0) afterScheme.substring(slash) else ""
        val title = host.ifEmpty { shorten(withoutQuery, MAX_SUBTITLE_CHARS) }
        val subtitle = if (path.isEmpty() || path == "/") {
            if (raw.contains('?')) "ссылка с параметрами" else "подписка"
        } else {
            shortenPath(path)
        }
        return SourceItem(raw, title, subtitle, isKey = false)
    }

    /**
     * Ключ узла: название — декодированный remark после `#` (или `host:port`),
     * подзаголовок — протокол и `host:port`. UUID и пароль остаются только в [raw].
     */
    private fun formatKey(raw: String): SourceItem {
        val schemeEnd = raw.indexOf("://")
        val scheme = if (schemeEnd > 0) raw.substring(0, schemeEnd).uppercase() else ""
        val body = if (schemeEnd > 0) raw.substring(schemeEnd + 3) else raw
        val hash = body.indexOf('#')
        val remark = if (hash >= 0) decode(body.substring(hash + 1)) else ""
        val withoutRemark = if (hash >= 0) body.substring(0, hash) else body
        val withoutQuery = withoutRemark.substringBefore('?')
        val at = withoutQuery.lastIndexOf('@')
        val hostPort = if (at in 0 until withoutQuery.length - 1) {
            withoutQuery.substring(at + 1).trim()
        } else {
            // Полностью закодированный ss:// (без «@») — адрес не показываем,
            // чтобы случайно не вывести учётные данные.
            ""
        }
        val title = remark.trim().ifEmpty {
            hostPort.ifEmpty { if (scheme.isEmpty()) "ключ" else scheme.lowercase() }
        }
        val subtitle = if (hostPort.isEmpty()) {
            if (scheme.isEmpty()) "" else "$scheme · ключ"
        } else {
            "$scheme · $hostPort"
        }
        return SourceItem(raw, shorten(title, MAX_SUBTITLE_CHARS), subtitle, isKey = true)
    }

    /** Хвост пути без query: «/a/b/c/vless.txt» → «…/c/vless.txt». */
    private fun shortenPath(path: String): String {
        if (path.length <= MAX_SUBTITLE_CHARS) return path
        val tail = path.takeLast(PATH_TAIL_CHARS)
        val cleanTail = tail.substringAfter('/', tail)
        return "…/$cleanTail"
    }

    private fun shorten(value: String, limit: Int): String =
        if (value.length <= limit) value else value.take(limit - 1) + "…"

    private fun decode(value: String): String = try {
        URLDecoder.decode(value, "UTF-8")
    } catch (_: Exception) {
        value
    }
}
