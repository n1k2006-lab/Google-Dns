package com.example.googleautotunnel

import java.net.URLEncoder

/**
 * Имя узла в URL Clash API: `/proxies/{name}/delay`.
 *
 * `URLEncoder.encode()` кодирует строку как *query*-параметр: пробел превращается в `+`.
 * Но в сегменте пути Go-сервер (net/http, на котором написан sing-box) `+` обратно
 * в пробел НЕ декодирует — узел «DE 01» ищется как «DE+01» и API отвечает 404.
 * Из-за этого пинги и отсев мёртвых узлов молча переставали работать.
 *
 * Класс не зависит от Android API — покрыт JVM-тестами.
 */
object ClashApiPath {

    /** Кодирует имя узла как сегмент пути: пробел → `%20`, слэш → `%2F`. */
    fun encodeSegment(name: String): String =
        URLEncoder.encode(name, "UTF-8").replace("+", "%20")
}
