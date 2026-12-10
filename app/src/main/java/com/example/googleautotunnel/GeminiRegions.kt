package com.example.googleautotunnel

import org.json.JSONObject

/**
 * Регионы, где работает Gemini, и проверка «настоящей» страны выходного IP.
 *
 * Ошибка «Gemini isn't available in your country» появляется, когда выходной узел
 * физически стоит в регионе, который Google не поддерживает, — даже если тег подписки
 * обещает «Германию». Теги в бесплатных подписках часто врут, поэтому одного разбора
 * текста мало: сервис ещё спрашивает реальную страну выхода через локальный прокси.
 *
 * Список составлен по справочнику Google «Where you can use the Gemini web app /
 * Gemini mobile app availability»: доступно в 230+ странах, а вне списка — Россия,
 * Беларусь, Китай (личные аккаунты), Иран, КНДР, Сирия, Куба, Афганистан.
 * Гонконг и Макао Google добавил в список в марте 2026.
 * Список легко править: достаточно поменять флаг gemini в таблице ниже.
 *
 * Класс не зависит от Android API, поэтому его проверяют JVM-тесты.
 */
object GeminiRegions {

    enum class Status { OK, UNSUPPORTED, UNKNOWN }

    /** Сервис, который отвечает ISO-кодом страны по IP клиента (JSON). */
    const val COUNTRY_API_URL = "https://api.country.is/"

    /** Резервные способы узнать страну, если основной сервис молчит. */
    val FALLBACK_PROBE_URLS = listOf(
        "https://www.cloudflare.com/cdn-cgi/trace",
        "https://ipinfo.io/country",
        "https://ifconfig.co/country-iso",
        // Разные провайдеры блокируют разные сервисы — чем больше резервов, тем лучше.
        "https://ipwho.is/",
        "https://api.ip.sb/geoip"
    )

    data class Country(
        val code: String,
        val flag: String,
        val name: String,
        val keywords: List<String>,
        val gemini: Boolean = true
    )

    private val countryList = listOf(
        // --- Регионы, где Gemini не работает (проверяются первыми) ---
        Country("RU", "🇷🇺", "Россия", listOf("russia", "moscow", "spb", "petersburg", "novosibirsk", "россия", "москва", "питер", "новосибирск"), gemini = false),
        Country("BY", "🇧🇾", "Беларусь", listOf("belarus", "minsk", "беларусь", "минск"), gemini = false),
        Country("CN", "🇨🇳", "Китай", listOf("china", "chinese", "beijing", "shanghai", "guangzhou", "shenzhen", "китай", "пекин", "шанхай"), gemini = false),
        // Гонконг и Макао Google добавил в список Gemini (март 2026) — не блокируем.
        Country("HK", "🇭🇰", "Гонконг", listOf("hong kong", "hongkong", "гонконг")),
        Country("MO", "🇲🇴", "Макао", listOf("macau", "macao", "макао")),
        Country("IR", "🇮🇷", "Иран", listOf("iran", "tehran", "иран", "тегеран"), gemini = false),
        Country("KP", "🇰🇵", "КНДР", listOf("north korea", "dprk", "северная корея", "кндр"), gemini = false),
        Country("SY", "🇸🇾", "Сирия", listOf("syria", "damascus", "сирия", "дамаск"), gemini = false),
        Country("CU", "🇨🇺", "Куба", listOf("cuba", "havana", "куба", "гавана"), gemini = false),
        Country("AF", "🇦🇫", "Афганистан", listOf("afghanistan", "kabul", "афганистан", "кабул"), gemini = false),
        // --- Регионы, где Gemini доступен ---
        Country("EU", "🇪🇺", "Европа", listOf("europe", "европа", "евросоюз")),
        Country("DE", "🇩🇪", "Германия", listOf("germany", "frankfurt", "berlin", "munich", "nuremberg", "германия", "франкфурт", "берлин", "мюнхен")),
        Country("NL", "🇳🇱", "Нидерланды", listOf("netherlands", "amsterdam", "holland", "нидерланды", "амстердам")),
        Country("PL", "🇵🇱", "Польша", listOf("poland", "warsaw", "krakow", "gdansk", "польша", "варшава")),
        Country("FI", "🇫🇮", "Финляндия", listOf("finland", "helsinki", "финляндия", "хельсинки")),
        Country("SE", "🇸🇪", "Швеция", listOf("sweden", "stockholm", "швеция", "стокгольм")),
        Country("NO", "🇳🇴", "Норвегия", listOf("norway", "oslo", "норвегия", "осло")),
        Country("DK", "🇩🇰", "Дания", listOf("denmark", "copenhagen", "дания", "копенгаген")),
        Country("FR", "🇫🇷", "Франция", listOf("france", "paris", "marseille", "франция", "париж")),
        Country("GB", "🇬🇧", "Великобритания", listOf("united kingdom", "london", "britain", "england", "великобритания", "лондон", "англия")),
        Country("IE", "🇮🇪", "Ирландия", listOf("ireland", "dublin", "ирландия", "дублин")),
        Country("IT", "🇮🇹", "Италия", listOf("italy", "milan", "италия", "милан", "рим")),
        Country("ES", "🇪🇸", "Испания", listOf("spain", "madrid", "barcelona", "испания", "мадрид", "барселона")),
        Country("PT", "🇵🇹", "Португалия", listOf("portugal", "lisbon", "португалия", "лиссабон")),
        Country("CH", "🇨🇭", "Швейцария", listOf("switzerland", "zurich", "geneva", "швейцария", "цюрих")),
        Country("AT", "🇦🇹", "Австрия", listOf("austria", "vienna", "австрия", "вена")),
        Country("BE", "🇧🇪", "Бельгия", listOf("belgium", "brussels", "бельгия", "брюссель")),
        Country("LU", "🇱🇺", "Люксембург", listOf("luxembourg", "люксембург")),
        Country("CZ", "🇨🇿", "Чехия", listOf("czech", "prague", "чехия", "прага")),
        Country("SK", "🇸🇰", "Словакия", listOf("slovakia", "bratislava", "словакия")),
        Country("HU", "🇭🇺", "Венгрия", listOf("hungary", "budapest", "венгрия", "будапешт")),
        Country("RO", "🇷🇴", "Румыния", listOf("romania", "bucharest", "румыния", "бухарест")),
        Country("BG", "🇧🇬", "Болгария", listOf("bulgaria", "sofia", "болгария", "софия")),
        Country("GR", "🇬🇷", "Греция", listOf("greece", "athens", "греция", "афины")),
        Country("HR", "🇭🇷", "Хорватия", listOf("croatia", "zagreb", "хорватия", "загреб")),
        Country("SI", "🇸🇮", "Словения", listOf("slovenia", "ljubljana", "словения")),
        Country("RS", "🇷🇸", "Сербия", listOf("serbia", "belgrade", "сербия", "белград")),
        Country("MD", "🇲🇩", "Молдова", listOf("moldova", "chisinau", "молдова", "кишинёв")),
        Country("UA", "🇺🇦", "Украина", listOf("ukraine", "kyiv", "kiev", "lviv", "украина", "киев", "львов")),
        Country("LT", "🇱🇹", "Литва", listOf("lithuania", "vilnius", "литва", "вильнюс")),
        Country("LV", "🇱🇻", "Латвия", listOf("latvia", "riga", "латвия", "рига")),
        Country("EE", "🇪🇪", "Эстония", listOf("estonia", "tallinn", "эстония", "таллин")),
        Country("IS", "🇮🇸", "Исландия", listOf("iceland", "reykjavik", "исландия")),
        Country("MT", "🇲🇹", "Мальта", listOf("malta", "мальта")),
        Country("CY", "🇨🇾", "Кипр", listOf("cyprus", "nicosia", "кипр")),
        Country("TR", "🇹🇷", "Турция", listOf("turkey", "turkiye", "istanbul", "ankara", "турция", "стамбул")),
        Country("GE", "🇬🇪", "Грузия", listOf("georgia", "tbilisi", "грузия", "тбилиси")),
        Country("AM", "🇦🇲", "Армения", listOf("armenia", "yerevan", "армения", "ереван")),
        Country("KZ", "🇰🇿", "Казахстан", listOf("kazakhstan", "almaty", "astana", "казахстан", "алматы")),
        Country("US", "🇺🇸", "США", listOf("united states", "usa", "new york", "dallas", "ashburn", "los angeles", "seattle", "miami", "сша", "нью-йорк")),
        Country("CA", "🇨🇦", "Канада", listOf("canada", "toronto", "montreal", "vancouver", "канада", "торонто")),
        Country("MX", "🇲🇽", "Мексика", listOf("mexico", "мексика")),
        Country("BR", "🇧🇷", "Бразилия", listOf("brazil", "sao paulo", "бразилия")),
        Country("AR", "🇦🇷", "Аргентина", listOf("argentina", "buenos aires", "аргентина")),
        Country("CL", "🇨🇱", "Чили", listOf("chile", "santiago", "чили")),
        Country("CO", "🇨🇴", "Колумбия", listOf("colombia", "bogota", "колумбия")),
        Country("PE", "🇵🇪", "Перу", listOf("peru", "lima", "перу")),
        Country("JP", "🇯🇵", "Япония", listOf("japan", "tokyo", "osaka", "япония", "токио")),
        Country("KR", "🇰🇷", "Южная Корея", listOf("south korea", "korea", "seoul", "корея", "сеул")),
        Country("TW", "🇹🇼", "Тайвань", listOf("taiwan", "taipei", "тайвань", "тайбэй")),
        Country("SG", "🇸🇬", "Сингапур", listOf("singapore", "сингапур")),
        Country("TH", "🇹🇭", "Таиланд", listOf("thailand", "bangkok", "таиланд", "бангкок")),
        Country("VN", "🇻🇳", "Вьетнам", listOf("vietnam", "hanoi", "вьетнам")),
        Country("MY", "🇲🇾", "Малайзия", listOf("malaysia", "kuala lumpur", "малайзия")),
        Country("PH", "🇵🇭", "Филиппины", listOf("philippines", "manila", "филиппины")),
        Country("ID", "🇮🇩", "Индонезия", listOf("indonesia", "jakarta", "индонезия")),
        Country("IN", "🇮🇳", "Индия", listOf("india", "mumbai", "delhi", "индия", "мумбаи")),
        Country("IL", "🇮🇱", "Израиль", listOf("israel", "tel aviv", "израиль")),
        Country("AE", "🇦🇪", "ОАЭ", listOf("united arab emirates", "dubai", "uae", "оаэ", "дубай")),
        Country("SA", "🇸🇦", "Саудовская Аравия", listOf("saudi", "riyadh", "саудовская")),
        Country("QA", "🇶🇦", "Катар", listOf("qatar", "doha", "катар")),
        Country("AU", "🇦🇺", "Австралия", listOf("australia", "sydney", "melbourne", "австралия")),
        Country("NZ", "🇳🇿", "Новая Зеландия", listOf("new zealand", "auckland", "новая зеландия")),
        Country("ZA", "🇿🇦", "ЮАР", listOf("south africa", "johannesburg", "юар")),
        Country("NG", "🇳🇬", "Нигерия", listOf("nigeria", "lagos", "нигерия")),
        Country("KE", "🇰🇪", "Кения", listOf("kenya", "nairobi", "кения")),
        Country("EG", "🇪🇬", "Египет", listOf("egypt", "cairo", "египет", "каир")),
        Country("MA", "🇲🇦", "Марокко", listOf("morocco", "casablanca", "марокко")),
        Country("TN", "🇹🇳", "Тунис", listOf("tunisia", "тунис")),
        Country("AL", "🇦🇱", "Албания", listOf("albania", "tirana", "албания")),
        Country("BA", "🇧🇦", "Босния", listOf("bosnia", "sarajevo", "босния")),
        Country("MK", "🇲🇰", "Северная Македония", listOf("macedonia", "skopje", "македония")),
        Country("ME", "🇲🇪", "Черногория", listOf("montenegro", "подгорица", "черногория")),
    )

    private val byCode: Map<String, Country> = countryList.associateBy { it.code }

    /** ISO-коды, откуда Gemini гарантированно откажет. */
    val UNSUPPORTED: Set<String> = countryList.filter { !it.gemini }.map { it.code }.toSet()

    private val codeRegexes: Map<String, Regex> = countryList.associate {
        // Только верхний регистр: иначе код IN совпал бы с английским предлогом "in".
        it.code to Regex("(?<![A-Za-z])${it.code}(?![A-Za-z])")
    }

    private val blockedTlds = listOf(".ru", ".by", ".su", ".cn", ".hk", ".ir", ".kp", ".sy", ".cu", ".af")

    /** Тег узла вида "DE-3" → "DE"; пустая строка, если в теге нет ISO-кода. */
    fun codeOfTag(nodeTag: String): String = normalize(nodeTag.substringBefore('-')) ?: ""

    /** OK — Gemini работает, UNSUPPORTED — регион закрыт, UNKNOWN — нет данных. */
    fun status(countryCode: String?): Status {
        val code = normalize(countryCode) ?: return Status.UNKNOWN
        return if (code in UNSUPPORTED) Status.UNSUPPORTED else Status.OK
    }

    fun isSupported(countryCode: String?): Boolean = status(countryCode) == Status.OK

    fun isUnsupported(countryCode: String?): Boolean = status(countryCode) == Status.UNSUPPORTED

    /** "DE" → "🇩🇪 Германия"; незнакомый код — флаг из букв ISO и сам код. */
    fun label(countryCode: String?): String {
        val code = normalize(countryCode) ?: return "🌍"
        val country = byCode[code] ?: return "${flagOf(code)} $code"
        return "${country.flag} ${country.name}"
    }

    /** Короткая пометка для списков серверов. */
    fun badge(status: Status, countryCode: String? = null): String {
        return when (status) {
            Status.OK -> "✅ Gemini"
            Status.UNSUPPORTED -> "🚫 ${normalize(countryCode) ?: "регион"} — Gemini нет"
            Status.UNKNOWN -> "❔ регион не проверен"
        }
    }

    /** ISO-код в региональные индикаторы (флаг): "DE" → "🇩🇪". */
    fun flagOf(code: String): String {
        val normalized = normalize(code) ?: return "🌍"
        val first = Character.codePointAt(normalized, 0) - 0x41 + 0x1F1E6
        val second = Character.codePointAt(normalized, 1) - 0x41 + 0x1F1E6
        return String(Character.toChars(first)) + String(Character.toChars(second))
    }

    /**
     * Ищет страну в тексте (комментарий подписки): сначала флаг, затем англо/русское
     * название или город, затем ISO-код. Возвращает null, если понять не удалось.
     */
    fun detect(text: String): String? {
        if (text.isBlank()) return null

        for (country in countryList) {
            if (text.contains(country.flag)) return country.code
        }

        val lower = text.lowercase()
        for (country in countryList) {
            if (country.keywords.any { lower.contains(it) }) return country.code
        }

        for (country in countryList) {
            val regex = codeRegexes[country.code] ?: continue
            if (regex.containsMatchIn(text)) return country.code
        }
        return null
    }

    /** Подписка прямо помечает узел закрытым регионом? */
    fun isUnsupportedHint(remark: String): Boolean = isUnsupported(detect(remark))

    /** Домен узла в закрытом TLD (.ru/.by/...). */
    fun isUnsupportedHost(host: String): Boolean {
        val lower = host.lowercase()
        return lower.isNotEmpty() && blockedTlds.any { lower.endsWith(it) }
    }

    /**
     * Разбирает ответ probe-сервиса в ISO-код.
     * api.country.is → JSON, cloudflare trace → строка "loc=XX", ipinfo.io/country → просто код.
     */
    fun parseProbeResponse(url: String, body: String): String? {
        if (body.isBlank()) return null
        if (url.contains("cdn-cgi/trace")) {
            for (line in body.lineSequence()) {
                val trimmed = line.trim()
                if (trimmed.startsWith("loc=")) return normalize(trimmed.removePrefix("loc="))
            }
            return null
        }
        if (url.contains("ipinfo.io") || url.contains("ifconfig.co")) return normalize(body)
        return try {
            val obj = JSONObject(body)
            // api.country.is → country; ipwho.is и api.ip.sb → country_code; ip-api → countryCode.
            normalize(
                obj.optString("country").ifEmpty { obj.optString("country_code") }
                    .ifEmpty { obj.optString("countryCode") }
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun normalize(raw: String?): String? {
        val code = raw?.trim()?.uppercase().orEmpty()
        if (code.length != 2) return null
        if (!code.all { it in 'A'..'Z' }) return null
        return code
    }
}
