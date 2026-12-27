package com.example.googleautotunnel

/**
 * Подготовка логов к отправке: большой файл нельзя целиком класть в Intent —
 * на части устройств это падает (TransactionTooLargeException).
 *
 * Оставляем шапку с версией/моделью и последние строки лога, добавляя пометку
 * об обрезке. Перед отправкой из текста вырезаются секреты ([redactSecrets]):
 * лог уходит в мессенджеры и трекеры, а в нём бывают ключи подписок, UUID узлов
 * и токены локального Clash API.
 *
 * Без Android API — покрыто JVM-тестами.
 */
object LogSharing {

    const val DEFAULT_LIMIT = 48_000

    /** Чем заменяются секреты: видно, что значение было, но само оно скрыто. */
    private const val MASK = "***"

    data class Prepared(val text: String, val truncated: Boolean, val totalChars: Int)

    /**
     * Ссылки, где между `scheme://` и `@` лежат ключ/UUID/пароль:
     * `vless://…@host`, `trojan://…@`, `ss://…@`, `hy2://…@`, `hysteria2://…@`,
     * `tuic://uuid:password@`.
     */
    private val CREDENTIAL_LINK = Regex(
        """(vless|trojan|ss|hy2|hysteria2|tuic)://[^@\s]+@""",
        RegexOption.IGNORE_CASE
    )

    /**
     * `vmess://<base64>`: внутри base64-JSON зашиты UUID узла и адрес сервера,
     * а в самой ссылке нет ни `@`, ни `#` — поэтому маскируем тело целиком.
     */
    private val VMESS_LINK = Regex("""vmess://[^\s"'<>]+""", RegexOption.IGNORE_CASE)

    /** `Proxy-Authorization: …` — маскируем весь остаток строки, там обычно base64-пара. */
    private val PROXY_AUTHORIZATION = Regex(
        """(proxy-authorization:\s*)\S[^\n]*""",
        RegexOption.IGNORE_CASE
    )

    /** `Authorization: Bearer <token>` → `Bearer ***`. */
    private val BEARER = Regex("""(bearer\s+)[A-Za-z0-9._~+/=\-]+""", RegexOption.IGNORE_CASE)

    /** `Authorization: Basic <base64>` → `Basic ***`. */
    private val BASIC = Regex("""(basic\s+)[A-Za-z0-9+/=._\-]+""", RegexOption.IGNORE_CASE)

    /** UUID (id узла Reality/VMess): уходит в [MASK_UUID]. */
    private val UUID_PATTERN = Regex(
        """[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"""
    )

    private const val MASK_UUID = "[UUID]"

    /**
     * Чувствительные query-параметры ссылок: `token=`, `key=`, `secret=`,
     * `password=`, `pass=`, `auth=`, `pbk=`, `sid=`. Регистр не важен, значение
     * скрывается до `&`/пробела/кавычки. `password` стоит раньше `pass`, иначе
     * остался бы хвост «word=…».
     */
    private val SENSITIVE_QUERY = Regex(
        """(?i)\b(token|key|secret|password|pass|auth|pbk|sid)=[^&\s"'<>]+"""
    )

    /**
     * Маскирует секреты, не ломая остальной лог.
     *
     * Стабильные теги узлов (`DE-a1b2c3d4`) и временные метки (`12-27 10:11:12.345`)
     * остаются как есть: по ним ищут проблемный сервер, и маскировать их значило бы
     * сделать лог бесполезным.
     */
    fun redactSecrets(text: String): String {
        if (text.isEmpty()) return text
        var result = text
        // Сначала заголовок целиком: внутри него может быть «Basic …».
        result = PROXY_AUTHORIZATION.replace(result) { match -> match.groupValues[1] + MASK }
        result = BEARER.replace(result) { match -> match.groupValues[1] + MASK }
        result = BASIC.replace(result) { match -> match.groupValues[1] + MASK }
        // vmess-ссылка маскируется целиком: UUID и адрес сервера зашиты в base64-теле.
        result = VMESS_LINK.replace(result, "vmess://$MASK")
        result = CREDENTIAL_LINK.replace(result) { match ->
            match.groupValues[1] + "://" + MASK + "@"
        }
        result = UUID_PATTERN.replace(result, MASK_UUID)
        result = SENSITIVE_QUERY.replace(result) { match ->
            match.groupValues[1] + "=" + MASK
        }
        return result
    }

    /**
     * @param redact по умолчанию секреты маскируются: лог уходит наружу, и ключи
     *   подписок не должны попадать в чужой чат. `false` — только для внутренних
     *   проверок, где нужен исходный текст.
     */
    fun prepare(
        dump: String,
        header: String,
        limit: Int = DEFAULT_LIMIT,
        redact: Boolean = true
    ): Prepared {
        val safeHeader = if (redact) redactSecrets(header) else header
        val safeDump = if (redact) redactSecrets(dump) else dump
        val total = safeHeader.length + safeDump.length
        if (total <= limit) {
            return Prepared(safeHeader + safeDump, truncated = false, totalChars = safeDump.length)
        }
        val note = "\n…обрезано: показаны последние строки лога\n"
        val tailLength = (limit - safeHeader.length - note.length).coerceAtLeast(1_000)
        return Prepared(
            text = safeHeader + note + safeDump.takeLast(tailLength),
            truncated = true,
            totalChars = safeDump.length
        )
    }
}
