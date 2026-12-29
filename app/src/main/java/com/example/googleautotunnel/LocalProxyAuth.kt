package com.example.googleautotunnel

import java.net.HttpURLConnection
import java.util.Base64

/**
 * Basic-авторизация локального HTTP-прокси (`127.0.0.1:2080`).
 *
 * sing-box поднимает `http-in` с паролем (см. `SubscriptionParser.fetchAndBuildConfig`)
 * и на запрос без `Proxy-Authorization` отвечает `407 Proxy Authentication Required`.
 * Рассчитывать только на глобальный `Authenticator.setDefault` нельзя:
 *  - он один на процесс, и его может перетереть любой другой код;
 *  - он срабатывает лишь после 407, то есть каждый запрос — это лишний круг;
 *  - для HTTPS (CONNECT-туннель) он вызывается не всегда, а пробы страны и страницы
 *    Gemini идут как раз по https.
 * Поэтому заголовок ставим руками на каждый запрос ([headerValue]/[authorize]).
 * Глобальный `Authenticator.setDefault` приложение больше не устанавливает: все
 * обращения к `127.0.0.1:2080` идут через [LocalProxyHttpClient], который отправляет
 * `Proxy-Authorization` в первом же пакете.
 *
 * Без Android API — покрыто JVM-тестами ([LocalProxyAuthTest]).
 */
object LocalProxyAuth {

    /** Имя заголовка прокси-авторизации (RFC 7235). */
    const val HEADER = "Proxy-Authorization"

    /**
     * Значение заголовка `Basic base64(user:password)`.
     *
     * null — пароля нет (прокси без авторизации), заголовок добавлять не нужно:
     * иначе sing-box отверг бы запрос с «мусорными» учётными данными.
     */
    fun headerValue(user: String, password: String): String? {
        if (password.isEmpty()) return null
        val raw = "$user:$password".toByteArray(Charsets.UTF_8)
        return "Basic " + Base64.getEncoder().encodeToString(raw)
    }

    /** Ставит заголовок на [conn]; без пароля соединение не меняется. */
    fun authorize(conn: HttpURLConnection, user: String, password: String) {
        val value = headerValue(user, password) ?: return
        conn.setRequestProperty(HEADER, value)
    }
}
