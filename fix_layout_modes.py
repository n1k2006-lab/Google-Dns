# Скрипт-проверка UI: главный экран собирается в activity_main.xml и подключается через
# ViewBinding (ActivityMainBinding) — id вроде statusText/pickServerButton берутся из
# биндинга, а не ищутся в коде по тексту. Селектор режима автоотключения
# (setupStopModeSelector) по-прежнему собирается в коде: радиокнопки в макете общие,
# а значения режимов живут в TunnelVpnService.
# Скрипт ничего не изменяет, только проверяет согласованность констант и элементов UI.

import os


def read_text(file_path):
    """Файлы проекта в UTF-8: на Windows кодировка по умолчанию (cp1251) их не читает."""
    with open(file_path, "r", encoding="utf-8") as handle:
        return handle.read()

main_path = "app/src/main/java/com/example/googleautotunnel/MainActivity.kt"
service_path = "app/src/main/java/com/example/googleautotunnel/TunnelVpnService.kt"

with open(main_path, "r", encoding="utf-8") as f:
    code = f.read()

with open(service_path, "r", encoding="utf-8") as f:
    service = f.read()

assert "private fun setupStopModeSelector()" in code, "Не найден setupStopModeSelector в MainActivity.kt"
assert "setupStopModeSelector()" in code, "setupStopModeSelector не вызывается в onCreate"

for const in (
    "KEY_STOP_MODE",
    "MODE_SCREEN_OFF",
    "MODE_IDLE",
    "MODE_MANUAL",
    "ACTION_UPDATE_MODE",
):
    assert f"const val {const}" in service, f"В TunnelVpnService нет {const}"
    assert f"TunnelVpnService.{const}" in code, f"MainActivity не использует {const}"

assert 'prefs.getString(\n            TunnelVpnService.KEY_STOP_MODE' in code or \
    "TunnelVpnService.KEY_STOP_MODE" in code, "MainActivity не читает режим из prefs"

# Проверка списка выбора серверов
assert "private fun showServerPickerDialog()" in code, "Не найден showServerPickerDialog в MainActivity.kt"
assert "showServerPickerDialog()" in code, "showServerPickerDialog не вызывается"
assert "private fun selectServer(" in service, "Не найден selectServer в TunnelVpnService"
for const in ("ACTION_SELECT_SERVER", "EXTRA_SERVER_NAME"):
    assert f"const val {const}" in service, f"В TunnelVpnService нет {const}"
    assert f"TunnelVpnService.{const}" in code, f"MainActivity не использует {const}"

# Проверка выбора серверов прямо из шторки уведомления.
# RemoteViews внутри уведомления не поддерживает AdapterView/RemoteViewsService:
# адаптер не привязывается и список остаётся пустым. Поэтому строки фиксированные
# (serverRow0..serverRow4), а содержимое ставится через setTextViewText/setOnClickPendingIntent.
assert "ACTION_PICK_SERVER" in service, "В TunnelVpnService нет ACTION_PICK_SERVER"
assert "private fun showServerPickerNotification()" in service, "Не найден showServerPickerNotification"
assert "showServerPickerNotification()" in service, "showServerPickerNotification не вызывается"
assert "Выбрать сервер" in service, "Кнопка «Выбрать сервер» не добавлена в уведомление"
assert "setOnClickPendingIntent" in service, "Строки списка в шторке не кликабельны"
assert "setRemoteAdapter" not in service, "Адаптерный список в уведомлении не работает — не использовать"
assert "setPendingIntentTemplate" not in service, "PendingIntent-шаблон нужен только адаптерам"
assert "ACTION_PICKER_PAGE" in service, "Нет листания страницами списка в шторке"
assert "serverPagePrev" in service and "serverPageNext" in service, "Нет кнопок листания страниц"
# Шторка должна показывать то же, что экран: пинг, метки ✅/🚫/❔/⛔, сводку и проверку Gemini.
assert "serverPickerCheck" in service and "serverPickerCheck" in read_text("app/src/main/res/layout/notification_server_picker.xml"), "В списке серверов в шторке нет кнопки «Проверить Gemini»"
assert "pickerCheckIntent" in service, "Кнопка в шторке не запускает проверку Gemini"
assert "server_picker_summary" in read_text("app/src/main/res/values/strings.xml"), \
    "Нет сводки проверки для шторки"
assert "verificationSummary" in service, "В строке уведомления нет сводки проверок"
assert "refreshPickerIfVisible" in service, \
    "Метки в шторке не обновляются сами после проверки"

assert not os.path.exists(
    "app/src/main/java/com/example/googleautotunnel/ServerPickerService.kt"
), "Адаптерный ServerPickerService больше не нужен"

manifest = read_text("app/src/main/AndroidManifest.xml")
assert ".ServerPickerService" not in manifest, "ServerPickerService не должен быть в манифесте"

picker_layout = read_text("app/src/main/res/layout/notification_server_picker.xml")
for row in range(5):
    assert f"serverRow{row}" in picker_layout, f"В layout нет строки serverRow{row}"
assert "serverPagePrev" in picker_layout and "serverPageNext" in picker_layout, \
    "В layout нет кнопок листания страниц"
assert "ListView" not in picker_layout, "ListView в уведомлении не привязывается — не использовать"
assert not os.path.exists("app/src/main/res/layout/notification_server_item.xml"), \
    "notification_server_item.xml относился к адаптерному списку и больше не нужен"

# Тест пингов в диалоге серверов и экспорт логов
assert "private fun pingNode(" in code, "Нет pingNode в MainActivity"
assert "fun pingAllServers()" in code, "Нет локальной pingAllServers в диалоге"
assert "private fun shareLogs()" in code, "Не найден shareLogs"

main_layout = read_text("app/src/main/res/layout/activity_main.xml")
for view_id in (
    "statusText",
    "modeGroup",
    "packagesInput",
    "proxyInput",
    "saveButton",
    "accessibilityButton",
    "vpnPermissionButton",
    "testVpnButton",
    "stopModeGroup",
    "pickServerButton",
    "pickAppsButton",
    "refreshNodesButton",
    "adBlockCheckBox",
    "backupButton",
    "logsButton",
    "pinNodeCheckBox",
    "geminiCheckButton",
    "trustNodeButton",
):
    assert f"@+id/{view_id}" in main_layout, f"В activity_main.xml нет {view_id}"
assert "ПОДЕЛИТЬСЯ ЛОГАМИ" in main_layout, "Нет кнопки «Поделиться логами»"
assert "по одной ссылке в строке" in main_layout, "Подсказка поля подписки не объясняет несколько ссылок"
assert "textMultiLine" in main_layout, "Поле подписки должно быть многострочным"
assert "splitSourceUrls" in read_text("app/src/main/java/com/example/googleautotunnel/SubscriptionParser.kt"), "Нет разбора нескольких подписок (splitSourceUrls)"
assert "getSubscriptionUrls" in read_text("app/src/main/java/com/example/googleautotunnel/Prefs.kt"), "Prefs не отдаёт список подписок"
assert "ACTION_PIN_NODE" in service, "Нет закрепления сервера (ACTION_PIN_NODE)"
assert "fun switchToNextServer(manual: Boolean)" in service, "Ручное переключение не отделено от авто"

# Проверка Gemini: галочек региона больше нет — вердикт даёт сама страница gemini.google.com.
assert "ACTION_VERIFY_GEMINI" in service, "В TunnelVpnService нет ACTION_VERIFY_GEMINI"
assert "TunnelVpnService.ACTION_VERIFY_GEMINI" in code, "MainActivity не запускает проверку Gemini"
assert 'const val EXTRA_SWEEP_ALL' in service, "Нет полного прохода по серверам (EXTRA_SWEEP_ALL)"
assert "TunnelVpnService.EXTRA_SWEEP_ALL" in code, "MainActivity не просит полный проход"
assert "private fun runGeminiScan(sweepAll: Boolean" in service, \
    "Скан должен уметь проверять все серверы, а не только до первого рабочего"
assert "notifySweepProgress" in service, "Нет прогресса проверки всех серверов в шторке"
assert "ПРОВЕРИТЬ GEMINI" in main_layout, "Кнопка должна называться «ПРОВЕРИТЬ GEMINI»"
assert "ПРОВЕРИТЬ РЕГИОН" not in main_layout, "Кнопки «ПРОВЕРИТЬ РЕГИОН» больше нет"
for removed_id in ("geminiOnlyCheckBox", "geminiStrictCheckBox", "geminiPageCheckCheckBox"):
    assert f"@+id/{removed_id}" not in main_layout, f"Галочки региона убраны: {removed_id}"
    assert removed_id not in code, f"MainActivity всё ещё использует {removed_id}"
# Поведение жёстко включено: галочки больше не могут отключить проверки.
assert "private fun isGeminiOnlyEnabled(): Boolean = true" in service, \
    "Проверка Gemini должна быть включена всегда"
assert "private fun isStrictMode(): Boolean = true" in service, \
    "Авто-переключение сервера должно быть включено всегда"
assert "private fun isGeminiPageCheckEnabled(): Boolean = true" in service, \
    "Страница gemini.google.com проверяется всегда"
for forbidden in ("getBoolean(KEY_GEMINI_ONLY", "getBoolean(KEY_GEMINI_STRICT", "getBoolean(KEY_GEMINI_PAGE_CHECK"):
    assert forbidden not in service, f"{forbidden}: проверки Gemini больше не выключаются настройкой"
# Константы остаются: их читают JSON-бэкапы старых версий.
for const in ("KEY_GEMINI_ONLY", "KEY_GEMINI_STRICT", "KEY_GEMINI_PAGE_CHECK"):
    assert f"const val {const}" in service, f"В TunnelVpnService нет {const}"
assert 'const val ACTION_TRUST_NODE' in service, "Нет действия «Gemini здесь работает»"
assert "TunnelVpnService.ACTION_TRUST_NODE" in code, "MainActivity не отправляет ACTION_TRUST_NODE"
assert "private fun probeNodeState(" in service, "Нет комбинированной проверки узла (страница + гео)"
assert "private fun fetchGeminiVerdict(" in service, "Нет запроса к gemini.google.com"
assert "GeminiProbe.verdict(" in service, "Не используется правило разбора ответа Gemini"
assert "GeminiProbe.decide(" in service, "Вердикт должен браться из страницы Gemini, гео-IP — резерв"
assert "startGeminiHealthWatch" in service, "Нет фоновой перепроверки страницы Gemini (health-watch)"
assert "⛔ не отвечает" in code, "В списке серверов нет метки для узла без пинга"
assert "triggerAutoPing" in code, "Пинг должен считаться сразу при открытии списка серверов"
assert "NodeStatusView.badge(" in code, "В списке серверов нет меток статуса"
assert os.path.exists("app/src/main/java/com/example/googleautotunnel/GeminiProbe.kt"), \
    "Нет GeminiProbe.kt (правило 200/302 + маркеры заглушки)"
assert os.path.exists("app/src/test/java/com/example/googleautotunnel/GeminiProbeTest.kt"), \
    "Нет тестов GeminiProbe"
assert os.path.exists("app/src/main/java/com/example/googleautotunnel/NodeStatusView.kt"), \
    "Нет NodeStatusView.kt (метки ✅/🚫/❔ для списка серверов)"
assert os.path.exists("app/src/test/java/com/example/googleautotunnel/NodeStatusViewTest.kt"), \
    "Нет тестов NodeStatusView"
assert os.path.exists("app/src/main/java/com/example/googleautotunnel/LogSharing.kt"), \
    "Нет LogSharing.kt (защита от слишком большого лога)"
assert os.path.exists("app/src/test/java/com/example/googleautotunnel/LogSharingTest.kt"), \
    "Нет тестов LogSharing"
assert "LogSharing.prepare(" in code, "Логи не обрезаются перед отправкой"
assert "NodeStatusView.badge(" in code, "В списке серверов нет меток статуса"
assert "ACTION_TRUST_NODE" in code and "EXTRA_SERVER_NAME" in code, \
    "Нельзя доверять выбранному серверу из списка"
assert "private fun verifyGeminiAsync(" in service, "Нет автоподбора Gemini-совместимого узла"
assert "private fun probeExitCountry(" in service, "Нет проверки реальной страны выхода"
assert "private fun measureNodeDelays(" in service, "Нет предварительного отсева мёртвых узлов"
assert "GEMINI_SCAN_BUDGET_MS" in service, "Нет лимита времени на скан регионов"
assert "reportGeminiFailure" in service, "Нет понятного отчёта, почему регион не найден"
assert os.path.exists("app/src/main/java/com/example/googleautotunnel/GeminiRegions.kt"), \
    "Нет списка регионов Gemini (GeminiRegions.kt)"
assert os.path.exists("app/src/main/java/com/example/googleautotunnel/NodeCountryCache.kt"), \
    "Нет кэша стран узлов (NodeCountryCache.kt)"
assert os.path.exists("app/src/main/java/com/example/googleautotunnel/GeminiRegionPicker.kt"), \
    "Нет порядка перебора узлов (GeminiRegionPicker.kt)"
assert os.path.exists("app/src/test/java/com/example/googleautotunnel/GeminiRegionsTest.kt"), \
    "Нет тестов регионов Gemini"

# Главный экран больше не ищет view по тексту
for hack in ("hideLegacyViews", "findSaveButton", "findPackagesEditText", "findVerticalContainer"):
    assert hack not in code, f"В MainActivity остался хак {hack}"
assert "ActivityMainBinding" in code, "MainActivity должен использовать ViewBinding"
assert "viewBinding = true" in read_text("app/build.gradle.kts"), "ViewBinding не включён"

assert os.path.exists("app/src/main/java/com/example/googleautotunnel/AppLog.kt"), "Нет AppLog.kt"
assert os.path.exists("app/src/test/java/com/example/googleautotunnel/SubscriptionParserTest.kt"), \
    "Нет unit-тестов парсера подписок"

# --- Доверенные узлы и кэш стран не должны слетать сами ---
cache_code = read_text("app/src/main/java/com/example/googleautotunnel/NodeCountryCache.kt")
assert "retainTrustedOnly" in cache_code, \
    "Нет retainTrustedOnly: доверенные узлы сотрутся при обновлении подписки"
assert "PAGE_VERIFIED_TTL_MS" in cache_code, \
    "Вердикт страницы Gemini должен жить 30 дней, иначе каждый запуск — новый скан"
assert "pruneCountryCacheKeepTrusted" in service, \
    "Обновление подписки должно сохранять доверенные узлы"
assert "clearCountryCache" not in service, "Полная очистка кэша стран больше не используется"
assert "!isFresh(entry, now) && !isTrusted(entry, now)" in cache_code, \
    "serialize() не должен выбрасывать доверенные записи раньше TRUSTED_TTL_MS"
assert "trusted = isTrusted(previous, now)" in cache_code, \
    "put() обязан сохранять флаг trusted при повторной проверке"
assert "pageBlocked = verdict == GeminiProbe.Verdict.BLOCKED" in service, \
    "pageBlocked ставится только по ответу страницы Gemini"
assert "verdict == GeminiProbe.Verdict.BLOCKED ||" not in service, \
    "Гео-IP нельзя кэшировать как подтверждённую блокировку страницы"
status_view = read_text("app/src/main/java/com/example/googleautotunnel/NodeStatusView.kt")
assert "byPage" in status_view and "по гео-IP" in status_view, \
    "Метки должны отличать вердикт страницы от вердикта гео-IP"

# --- Подписка перечитывается только при реальном изменении ---
prefs_code = read_text("app/src/main/java/com/example/googleautotunnel/Prefs.kt")
assert "sameSourceList" in prefs_code, "setProxyUri должен сравнивать список подписок"
assert "putBoolean(KEY_FORCE_REFRESH, true)" not in prefs_code, \
    "force_refresh нельзя ставить безусловно: это стирает кэш при каждом сохранении"
assert "sameSourceList" in read_text("app/src/main/java/com/example/googleautotunnel/SubscriptionParser.kt"), "Нет сравнения списков подписок (sameSourceList)"

# --- Имя узла в Clash API кодируется как сегмент пути (пробел = %20, не '+') ---
for path in (main_path, service_path):
    assert "URLEncoder.encode(" not in read_text(path), \
        f"{path}: используйте ClashApiPath.encodeSegment вместо URLEncoder.encode"
assert "ClashApiPath.encodeSegment" in code, "MainActivity: пинги узлов без кодирования пути"
assert "ClashApiPath.encodeSegment" in service, "Сервис: задержки узлов без кодирования пути"
assert os.path.exists("app/src/main/java/com/example/googleautotunnel/ClashApiPath.kt"), \
    "Нет ClashApiPath.kt"
assert os.path.exists("app/src/test/java/com/example/googleautotunnel/ClashApiPathTest.kt"), \
    "Нет тестов ClashApiPath"

# --- Дедлайн скана доходит до сетевых проб ---
assert os.path.exists("app/src/main/java/com/example/googleautotunnel/ProbeBudget.kt"), \
    "Нет ProbeBudget.kt"
assert os.path.exists("app/src/test/java/com/example/googleautotunnel/ProbeBudgetTest.kt"), \
    "Нет тестов ProbeBudget"
assert "ProbeBudget.canProbe" in service, "Сетевые пробы должны учитывать дедлайн скана"
assert "probeExitCountry(deadlineMs" in service, "probeExitCountry должен принимать дедлайн"
assert "probeNodeState(candidate.name, deadlineMs)" in service, \
    "Скан должен передавать дедлайн в проверку узла"

# --- Стабильные теги узлов и постоянный чёрный список ---
# Раньше тег был позиционным (DE-0, US-1): при обновлении подписки номера «съезжали»,
# и кэш стран/избранное указывали на чужие серверы. Теперь тег — <CODE>-<hash8>.
node_id_path = "app/src/main/java/com/example/googleautotunnel/NodeId.kt"
assert os.path.exists(node_id_path), "Нет NodeId.kt (стабильный ID узла)"
node_id_code = read_text(node_id_path)
assert "MessageDigest" in node_id_code and "SHA-256" in node_id_code, \
    "Стабильный ID должен считаться как SHA-256 от отпечатка сервера"
assert "const val LENGTH = 8" in node_id_code, "ID узла — первые 8 hex-символов SHA-256"
parser_code = read_text("app/src/main/java/com/example/googleautotunnel/SubscriptionParser.kt")
assert "NodeId.tag(" in parser_code, "Тег узла должен строиться из стабильного NodeId"
assert "-$index" not in parser_code, "Позиционные теги вида DE-0 в парсере больше не нужны"
assert "serverKeyOf(" in parser_code, "Отпечаток сервера должен считаться один раз (serverKeyOf)"

selection_code = read_text("app/src/main/java/com/example/googleautotunnel/NodeSelection.kt")
for const in ("KEY_LAST_NODE", "KEY_FAVORITE_NODE", "KEY_FAVORITE_NODES", "KEY_BLACKLISTED_NODES"):
    assert f"const val {const}" in selection_code, f"В NodeSelection нет {const}"
assert "fun parseSet(" in selection_code and "fun serializeSet(" in selection_code, \
    "Избранное и чёрный список хранятся наборами (JSON-массив)"
assert "fun merge(" in selection_code, "Нет обратной миграции старого favorite_node"
assert "fun preferredOnStart(lastNode: String?, favorites: Collection<String>)" in selection_code, \
    "Избранных может быть несколько: preferredOnStart принимает набор"
assert "fun keysToResetOnRefresh(): List<String> = listOf(KEY_LAST_NODE)" in selection_code, \
    "При обновлении базы сбрасываем только last_node, а не избранное"

for const in ("KEY_FAVORITE_NODES", "KEY_BLACKLISTED_NODES", "ACTION_TOGGLE_BLACKLIST"):
    assert f"const val {const}" in service, f"В TunnelVpnService нет {const}"
assert "ACTION_TOGGLE_BLACKLIST ->" in service, "Действие чёрного списка не обрабатывается"
assert "private fun toggleBlacklistAsync(" in service, "Нет переключения чёрного списка"
assert "private fun favoriteNodes(" in service, "Сервис не читает набор избранных"
assert "private fun getBlacklistedNodes(" in service, "Сервис не читает чёрный список"
assert "getBlacklistedNodes()" in service, "Чёрный список должен применяться в автопереключении"
assert "retainKnownTags" in service, \
    "Обновление подписки должно сохранять проверки узлов со стабильными тегами"
assert "retainKnownTags" in cache_code, "Нет NodeCountryCache.retainKnownTags"

assert "TunnelVpnService.KEY_BLACKLISTED_NODES" in code, "MainActivity не сохраняет чёрный список"
assert "TunnelVpnService.KEY_FAVORITE_NODES" in code, "MainActivity не сохраняет набор избранных"
assert "private fun loadFavoriteNodes(" in code, "Нет чтения избранного с миграцией"
assert 'put("favorite_nodes"' in code and 'put("blacklisted_nodes"' in code, \
    "Экспорт JSON должен сохранять favorite_nodes и blacklisted_nodes"
assert 'opt("favorite_node")' in code or '"favorite_node"' in code, \
    "Импорт JSON должен понимать старый ключ favorite_node"
assert "setOnLongClickListener" in code, "Долгое нажатие по узлу не переключает чёрный список"
assert "ACTION_SWITCH_SERVER" in code, "После скрытия текущего узла туннель не переключается"
assert "ServerPickerModel.HIDDEN_BADGE" in service or "HIDDEN_BADGE" in service, \
    "В шторке нет метки «🙈 скрыт»"
assert "HIDDEN_BADGE = \"🙈 скрыт\"" in read_text("app/src/main/java/com/example/googleautotunnel/ServerPickerModel.kt"), "Метка скрытого узла должна быть «🙈 скрыт»"

print("OK: режимы автоотключения и выбор серверов (экран + строки в шторке) согласованы")
