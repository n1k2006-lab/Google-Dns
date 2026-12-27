package com.example.googleautotunnel

import org.json.JSONObject

/**
 * Оффлайн-список серверов из кэшированного конфига sing-box.
 *
 * Пока VPN выключен, локальный Clash API недоступен, но база серверов уже лежит
 * в кэше конфига ([TunnelVpnService.CACHE_FILE_NAME]). Разбирать её умеет только
 * этот объект: экран серверов получает готовый список без Android API и без запуска
 * туннеля, поэтому пользователь может посмотреть базу, отметить избранное и выбрать
 * узел до подключения.
 *
 * Берём только рабочий селектор `proxy` (см. `SubscriptionParser.buildConfig`):
 * первый пункт его `outbounds` — служебная urltest-группа `auto`, остальные — теги
 * серверов. Задержек в конфиге нет, поэтому [ServerPickerModel.Server.delayMs] = -1
 * («ещё не измеряли»), а не 0.
 *
 * Без Android API — покрыто JVM-тестами ([CachedServerListTest]).
 */
object CachedServerList {

    /** Тег рабочего селектора в сгенерированном конфиге. */
    const val SELECTOR_TAG = "proxy"

    /** Служебный пункт селектора: urltest-группа, а не сервер. */
    const val AUTO_TAG = "auto"

    /**
     * Узлы из кэша конфига. Битый, обрезанный или пустой JSON — [emptyList]:
     * экран покажет пустое состояние, но не упадёт.
     */
    fun parse(
        configJson: String?,
        labelOf: (String) -> String
    ): List<ServerPickerModel.Server> {
        if (configJson.isNullOrBlank()) return emptyList()
        val names = try {
            selectorNodes(configJson)
        } catch (_: Exception) {
            return emptyList()
        }
        return names.map { name ->
            ServerPickerModel.Server(name = name, label = labelOf(name), delayMs = -1)
        }
    }

    /** Теги узлов из селектора [SELECTOR_TAG] в порядке конфига. */
    private fun selectorNodes(configJson: String): List<String> {
        val outbounds = JSONObject(configJson).optJSONArray("outbounds") ?: return emptyList()
        for (index in 0 until outbounds.length()) {
            val outbound = outbounds.optJSONObject(index) ?: continue
            if (outbound.optString("tag") != SELECTOR_TAG) continue
            val nodes = outbound.optJSONArray("outbounds") ?: return emptyList()
            val result = ArrayList<String>(nodes.length())
            for (nodeIndex in 0 until nodes.length()) {
                val name = nodes.optString(nodeIndex, "").trim()
                if (name.isEmpty() || name == AUTO_TAG) continue
                result.add(name)
            }
            return result
        }
        // Селектора нет (чужой или очень старый конфиг) — списка тоже нет.
        return emptyList()
    }
}
