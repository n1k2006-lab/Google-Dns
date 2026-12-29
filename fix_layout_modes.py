# Скрипт-проверка UI: приложение собрано из трёх фрагментов (главная, серверы, настройки)
# в BottomNavigationView, а не из одной длинной ленты ScrollView. id элементов берутся
# из ViewBinding (ActivityMainBinding / FragmentHomeBinding / FragmentServersBinding /
# FragmentSettingsBinding / DialogAppPickerBinding / ItemAppBinding), а не ищутся в коде
# по тексту. Проверки согласованности констант TunnelVpnService и списка серверов в
# шторке уведомлений сохранены.
# Скрипт ничего не изменяет, только проверяет согласованность констант и элементов UI.
# Инварианты проверок Gemini смотрят в GeminiScanner.kt: логика скана вынесена из
# сервиса, но сами требования (probe-селектор, дедлайн, отчёты, «Стоп скан») сохранены.
# Часть 5: проверяем экономию батареи в urltest (interval/idle_timeout), чистые классы
# ConnectivityWatchdog и SubscriptionHealthPolicy (плюс их JVM-тесты), склейку
# SubscriptionAutoRefresh и опциональность Спецвозможностей (autoMonitorSwitch).
# Часть 7: проверяем активность отдельных ссылок подписок — чистую модель
# SubscriptionSourcesState (тумблер, «Оставить только эту», сериализация), выдачу
# только активных источников из Prefs/TunnelVpnService/SubscriptionAutoRefresh,
# отсутствие подмешивания FALLBACK_SUB_URLS при рабочей своей ссылке и UI списка
# источников в SettingsFragment (тумблер + ⋮ меню).
# Часть 8: проверяем быстрый TCP-отсев подписок (TcpReachabilityFilter + interleave
# по странам), лимит 120 узлов и квоту 12, пинги 3000 мс / 8 потоков из констант
# ClashApiClient и кнопку «Скрыть мёртвые» с откатом на экране серверов.
# Часть 9: проверяем чистое ядро режима «Только Smart DNS» — разбор адресов и каталог
# серверов (SmartDnsCatalog), кэш проверок с TTL (SmartDnsResultCache), минимальный
# конфиг sing-box v1.11.15 с bootstrap-резолвером (SmartDnsConfigBuilder), RFC 1035
# кодек (DnsWireCodec) и честную DNS+HTTPS-пробу Gemini (SmartDnsProbe) вместе с их
# JVM-тестами; сам сервис и экраны подключаются в Частях 10–11 и здесь не меняются.
# Часть 10: проверяем интеграцию режима «Только Smart DNS» — чистый выбор сервера
# (SmartDnsSelector: старт, переключение, порядок списка), настройки в Prefs
# (MODE_SMART_DNS, каталог, выбранный адрес, блокировка QUIC, кэш), обратно совместимые
# поля TunnelState (smartDnsMode/currentNodeLabel и нейтральный флаг вместо разбора URL
# как тега узла), bootstrap-DNS TUN в LibboxPlatformAdapter и ветки TunnelVpnService
# (минимальный конфиг без подписок, скан SmartDnsProbe, health-check без measureDelay).
# UI вкладок и бэкап остаются на Часть 11.
# Часть 11: проверяем UI режима «Только Smart DNS» — чистую модель строк
# (SmartDnsListModel: порядок, поиск, фильтры, сводка) и отдельный адаптер
# SmartDnsAdapter с карточкой item_smart_dns (item_server и ServerAdapter остаются
# для обычного VPN), третий движок rbSmartDns и тумблер QUIC в настройках, экран
# серверов (кнопка «Добавить DNS», проверка каталога без VPN, меню ⋮ с удалением и
# откатом), главную вкладку (флаг 🌐 и имя Smart DNS), список серверов в шторке
# уведомлений и поля smart_dns_* в JSON-бэкапе.
# Часть 16: проверяем четвёртую вкладку «Радар соединений» — разбор `GET /connections`
# с вложенным metadata (ConnectionRadarModel: категории, страны, скорости по дельте,
# фильтры), живой опрос Clash API только с видимой вкладки (pollJob + syncPolling),
# закрытие одного соединения и всех сразу, мини-график TrafficSparklineView и тексты
# радара в strings.xml.
# Часть 17: проверяем стиль прозрачности «Стекло» — чистую модель GlassMode, prefs
# (KEY_GLASS_MODE), симметричные цвета glass_* в обеих палитрах, ThemeOverlay
# полупрозрачных поверхностей, живой фон GlassBackgroundDrawable (свечение 320 мс),
# применение режимов в MainActivity (FLAG_SHOW_WALLPAPER + scrim + blur на Android 12+,
# без windowIsTranslucent), полупрозрачные Hero-карточку и активные строки списков,
# чипы «Выкл / Градиент / Обои» в настройках и поле glass_mode в JSON-бэкапе.
# Часть 17 (фикс рендеринга «Обоев»): Surface окна переводится в PixelFormat.TRANSLUCENT,
# Activity — в setTranslucent(true) (иначе HWUI не очищает буфер и поверх обоев мерцают
# «призраки» предыдущих вкладок), при запрете прозрачности — откат на градиент и OPAQUE,
# в OFF/GRADIENT прозрачность снимается setTranslucent(false).
# Часть 18: проверяем пакет стеклянных эффектов google_dns_glass_fx_v2 — чистую математику
# (GlassFxMath + тест), блики карточек через overlay (attachGlassHighlight), одноразовый
# пробег света при переходе в RUNNING (playGlassGlint), матовую нижнюю навигацию
# (GlassBottomNavDrawable), живой scrim обоев с тонировкой статуса (GlassWallpaperScrimDrawable)
# и подписку на системный блюр (GlassBlurLiveSync).
# Часть 19: проверяем ползунок «Матовость обоев» (GlassFxMath.wallpaperBlurRadiusDp /
# wallpaperScrimAlpha / withAlpha, KEY_WALLPAPER_FROST, секция настроек, живой предпросмотр
# через MainActivity.updateWallpaperFrostLive без recreate(), поле glass_wallpaper_frost в
# бэкапе) и фикс зависшего статуса «Активен»: stopTunnel() гасит isRunning/isReady ДО
# публикации TunnelState.stopped(), а главная перерисовывается сразу после «Стоп».
# Часть 20: проверяем адаптивный стеклянный виджет 1×1/2×1/2×2 — чистую модель
# (TunnelWidgetModel: выбор раскладки по dp, альфа по матовости, флаг страны, строки
# состояний) и рендерер (TunnelWidgetRenderer: RemoteViews без raw hex и Material-вьюх,
# адаптивная карта размеров на Android 12+), регистрацию TunnelWidgetProvider в манифесте
# с экшенами .action.WIDGET_TOGGLE / .WIDGET_SWITCH, троттлинг requestUpdate(force) и
# триггеры из TunnelVpnService/SettingsFragment, а также симметрию палитры values-night.
# Часть 21: проверяем «толстую оптическую линзу» виджета — процедурную текстуру зерна
# (tex_widget_lens_grain + widgetLensGrain в трёх макетах + widgetGrainAlpha в модели и
# рендерере) и симметричные цвета widget_lens_* в обеих палитрах, — а также настоящее
# GPU-преломление внутри приложения: чистую математику GlassLensMath с JVM-тестом,
# GlassLensRefraction (RuntimeShader/RenderEffect на Android 13+ и Canvas-фолбэк),
# GlassTiltTracker строго в onResume/onPause, оптический мениск на нижней кромке
# fragmentContainer и фаски карточек на всех четырёх вкладках со снятием в onDestroyView.
# Часть 22: проверяем мгновенную реакцию на «Отключить» — stopForeground(REMOVE) и явный
# cancel обоих ID шторки сразу после сброса флагов (до вотчеров, монитора и закрытия
# libbox), защиту уведомления от «воскрешения» (флаг stopping + silenced()), освобождение
# дескриптора TUN ДО boxService.close(), отсутствие join()/cancelAndJoin() в остановке,
# страховочный stopSelf по таймауту и то, что ACTION_STOP везде идёт через startService.


import os
import re
import sys

# Консоль Windows по умолчанию cp1251: итоговая строка отчёта содержит «×» и «ё»,
# и print() падал бы с UnicodeEncodeError уже после всех проверок. Непечатаемые
# для консоли символы заменяются, сам отчёт остаётся читаемым.
if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(errors="replace")

BASE = "app/src/main/java/com/example/googleautotunnel"


def read_text(file_path):
    """Файлы проекта в UTF-8: на Windows кодировка по умолчанию (cp1251) их не читает."""
    with open(file_path, "r", encoding="utf-8") as handle:
        return handle.read()


main_path = f"{BASE}/MainActivity.kt"
service_path = f"{BASE}/TunnelVpnService.kt"
home_path = f"{BASE}/HomeFragment.kt"
servers_path = f"{BASE}/ServersFragment.kt"
settings_path = f"{BASE}/SettingsFragment.kt"
adapter_path = f"{BASE}/ServerAdapter.kt"
helper_path = f"{BASE}/TunnelUi.kt"
app_picker_path = f"{BASE}/AppPickerDialogFragment.kt"
app_adapter_path = f"{BASE}/AppPickerAdapter.kt"
app_presets_path = f"{BASE}/AppPresets.kt"
split_mode_path = f"{BASE}/SplitMode.kt"

main_code = read_text(main_path)
service = read_text(service_path)
# Уведомления и мост с libbox вынесены из сервиса: проверки шторки и TUN смотрят
# в новые файлы, а не ослабляются. `tunnel_code` — всё «ядро туннеля» целиком.
notifications_path = f"{BASE}/TunnelNotificationController.kt"
platform_adapter_path = f"{BASE}/LibboxPlatformAdapter.kt"
gemini_scanner_path = f"{BASE}/GeminiScanner.kt"
notifications_code = read_text(notifications_path)
platform_adapter_code = read_text(platform_adapter_path)
# Проверки Gemini вынесены из сервиса: инварианты скана смотрят в GeminiScanner,
# а не ослабляются. `tunnel_code` — всё «ядро туннеля» целиком.
gemini_scanner_code = read_text(gemini_scanner_path)
tunnel_code = "\n".join((service, notifications_code, platform_adapter_code, gemini_scanner_code))
home_code = read_text(home_path)
servers_code = read_text(servers_path)
settings_code = read_text(settings_path)
adapter_code = read_text(adapter_path)
helper_code = read_text(helper_path)
app_picker_code = read_text(app_picker_path)
app_adapter_code = read_text(app_adapter_path)
app_presets_code = read_text(app_presets_path)
split_mode_code = read_text(split_mode_path)

# Всё, что относится к интерфейсу: старые проверки «в MainActivity» теперь смотрят сюда.
ui_code = "\n".join(
    (
        main_code,
        home_code,
        servers_code,
        settings_code,
        adapter_code,
        helper_code,
        app_picker_code,
        app_adapter_code,
    )
)
# Экран серверов: фрагмент, адаптер строк и общие действия из TunnelUi.
server_ui_code = "\n".join((servers_code, adapter_code, helper_code))

build_gradle = read_text("app/build.gradle.kts")
main_layout = read_text("app/src/main/res/layout/activity_main.xml")
home_layout = read_text("app/src/main/res/layout/fragment_home.xml")
servers_layout = read_text("app/src/main/res/layout/fragment_servers.xml")
settings_layout = read_text("app/src/main/res/layout/fragment_settings.xml")
item_layout = read_text("app/src/main/res/layout/item_server.xml")
picker_layout_new = read_text("app/src/main/res/layout/dialog_app_picker.xml")
item_app_layout = read_text("app/src/main/res/layout/item_app.xml")
bottom_sheet_layout = read_text("app/src/main/res/layout/bottom_sheet_server_actions.xml")
all_layouts = "\n".join(
    (
        main_layout,
        home_layout,
        servers_layout,
        settings_layout,
        item_layout,
        picker_layout_new,
        item_app_layout,
        bottom_sheet_layout,
    )
)

# --- Три вкладки вместо одной длинной ленты ---
for path in (
    home_path,
    servers_path,
    settings_path,
    adapter_path,
    helper_path,
    app_picker_path,
    app_adapter_path,
    app_presets_path,
    split_mode_path,
):
    assert os.path.exists(path), f"Нет {path}"
for layout_name in (
    "fragment_home",
    "fragment_servers",
    "fragment_settings",
    "item_server",
    "dialog_app_picker",
    "item_app",
    "bottom_sheet_server_actions",
):
    assert os.path.exists(f"app/src/main/res/layout/{layout_name}.xml"), \
        f"Нет layout {layout_name}.xml"


assert "FragmentContainerView" in main_layout, "Нет контейнера фрагментов в activity_main.xml"
assert "@+id/fragmentContainer" in main_layout, "У контейнера фрагментов нет id fragmentContainer"
assert "BottomNavigationView" in main_layout, "Нет BottomNavigationView"
assert "@+id/bottomNav" in main_layout, "У BottomNavigationView нет id bottomNav"
assert "@menu/menu_main" in main_layout, "BottomNavigationView не подключён к menu_main"

menu_layout = read_text("app/src/main/res/menu/menu_main.xml")
for tab_id in ("nav_home", "nav_servers", "nav_radar", "nav_settings"):
    assert f"@+id/{tab_id}" in menu_layout, f"В меню вкладок нет {tab_id}"
for tab_title in ("Главная", "Серверы", "Настройки"):
    assert tab_title in menu_layout, f"В меню вкладок нет «{tab_title}»"

assert "class HomeFragment" in home_code, "Нет HomeFragment"
assert "class ServersFragment" in servers_code, "Нет ServersFragment"
assert "class SettingsFragment" in settings_code, "Нет SettingsFragment"
assert "ActivityMainBinding" in main_code, "MainActivity должна держать вкладки через ViewBinding"
assert "viewBinding = true" in build_gradle, "ViewBinding не включён"
assert "fragment-ktx:1.8.2" in build_gradle, "Нет androidx.fragment:fragment-ktx:1.8.2"
assert "recyclerview:1.3.2" in build_gradle, "Нет androidx.recyclerview:recyclerview:1.3.2"

# --- Release-сборка: R8, ABI libbox.aar и защита JNI/рефлексии ---
assert "isMinifyEnabled = true" in build_gradle, "Release должен собираться с включённым R8"
assert "isShrinkResources = true" in build_gradle, \
    "Release должен сжимать неиспользуемые ресурсы"
assert 'abiFilters += "arm64-v8a"' in build_gradle, \
    "libbox.aar собран только под arm64-v8a — ABI нужно зафиксировать"
assert 'create("release")' in build_gradle, \
    "Нет release signingConfig из переменных окружения"
for env_var in (
    "RELEASE_KEYSTORE_PATH",
    "RELEASE_STORE_PASSWORD",
    "RELEASE_KEY_ALIAS",
    "RELEASE_KEY_PASSWORD",
):
    assert env_var in build_gradle, f"Release-подпись не читает {env_var}"
# R8 не видит JNI-биндинги gomobile, динамический Proxy PlatformInterface и
# рефлексию updateDefaultInterface: без keep-правил туннель упадёт только в release.
proguard_rules = read_text("app/proguard-rules.pro")
for keep_rule in ("-keep class go.**", "-keep class io.nekohasekai.**"):
    assert keep_rule in proguard_rules, \
        f"В proguard-rules.pro нет {keep_rule}: R8 сломает JNI/Proxy/рефлексию libbox"
assert "-keepattributes SourceFile,LineNumberTable" in proguard_rules, \
    "Без SourceFile/LineNumberTable стектрейсы в AppLog нечитаемы"

# --- Настройки: группировка по карточкам и режим автоотключения ---
assert "MaterialCardView" in settings_layout, "Настройки должны быть сгруппированы в карточки"
assert "private fun setupStopModeSelector()" in settings_code, \
    "Не найден setupStopModeSelector в SettingsFragment.kt"
assert "setupStopModeSelector()" in settings_code, \
    "setupStopModeSelector не вызывается в onViewCreated"
for const in (
    "KEY_STOP_MODE",
    "MODE_SCREEN_OFF",
    "MODE_IDLE",
    "MODE_MANUAL",
    "ACTION_UPDATE_MODE",
):
    assert f"const val {const}" in service, f"В TunnelVpnService нет {const}"
    assert f"TunnelVpnService.{const}" in settings_code, f"Настройки не используют {const}"
assert "TunnelVpnService.KEY_STOP_MODE" in settings_code, "Настройки не читают режим из prefs"

# Задержка автоотключения AppMonitorService: 5 / 15 / 30 / 60 секунд.
for chip in ("chipDelay5", "chipDelay15", "chipDelay30", "chipDelay60"):
    assert f"@+id/{chip}" in settings_layout, f"В настройках нет чипа {chip}"
assert "getMonitorStopDelaySec" in settings_code, "Настройки не читают задержку автоотключения"
assert "setMonitorStopDelaySec" in settings_code, "Настройки не сохраняют задержку автоотключения"

# Разрешения — кликабельные строки в карточке «Система» с цветными плашками статуса:
# диалог-список «Разрешения» больше не нужен.
assert "ACTION_ACCESSIBILITY_SETTINGS" in settings_code, "Нет перехода в Спецвозможности"
assert "ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS" in helper_code, \
    "Нет перехода в настройки батареи"
assert "ACTION_APPLICATION_DETAILS_SETTINGS" in settings_code, \
    "Нет перехода в системные настройки приложения"
for row_id in ("permissionAccessibilityRow", "permissionVpnRow",
               "permissionBatteryRow", "permissionAboutRow"):
    assert f"@+id/{row_id}" in settings_layout, f"Нет кликабельной строки {row_id}"
    assert f"binding.{row_id}.setOnClickListener" in settings_code, \
        f"Строка {row_id} не обрабатывает клик"
for pill_id in ("accessibilityStatus", "vpnStatus", "batteryStatus"):
    assert f"@+id/{pill_id}" in settings_layout, f"Нет плашки статуса {pill_id}"
assert 'android:background="?attr/selectableItemBackground"' in settings_layout, \
    "Строки разрешений должны быть кликабельными (ripple)"
assert "setStatusPill(" in settings_code, \
    "Плашки статусов должны окрашиваться из ресурсов цветов"
assert 'Не требуется' in settings_code and 'R.color.state_starting_container' in settings_code, \
    "Плашки: «Не требуется» для exclude и жёлтая «Ограничена» для батареи"
assert "showPermissionsDialog()" not in settings_code, \
    "Диалог-список «Разрешения» заменён кликабельными строками"

# --- Экран серверов вместо AlertDialog ---
assert "RecyclerView" in servers_layout, "Список серверов должен быть RecyclerView"
assert "ListAdapter" in adapter_code, "Строки списка серверов должны идти через ListAdapter"
assert "DiffUtil" in adapter_code, "ListAdapter должен сравнивать строки через DiffUtil"
assert "submitList" in servers_code, "Список серверов не обновляется через submitList"
assert "ServerPickerState" in servers_code, "Состояние списка должно жить в ServerPickerState"
assert "removeAllViews()" not in servers_code, \
    "Список серверов нельзя пересоздавать через removeAllViews"
assert "private fun showServerPickerDialog()" not in ui_code, \
    "Старый AlertDialog со списком серверов больше не нужен"
assert "private fun selectServer(" in service, "Не найден selectServer в TunnelVpnService"
for const in ("ACTION_SELECT_SERVER", "EXTRA_SERVER_NAME"):
    assert f"const val {const}" in service, f"В TunnelVpnService нет {const}"
    assert f"TunnelVpnService.{const}" in server_ui_code, f"Экран серверов не использует {const}"

# Сводка и пустое состояние списка.
for view_id in ("serversSummary", "serversList", "serversEmpty", "serversEmptyText"):
    assert f"@+id/{view_id}" in servers_layout, f"В fragment_servers.xml нет {view_id}"
assert "Запустить VPN" in servers_layout, "В пустом состоянии нет кнопки «Запустить VPN»"
assert "@+id/serversStartVpn" in servers_layout, "У кнопки пустого состояния нет id"
assert "VPN выключен" in servers_layout, "Пустое состояние не объясняет выключенный VPN"

# Поиск и быстрые фильтры. Базовые подписи без эмодзи: счётчики в чипах
# добавляет ServersFragment.updateFilterChips, а цвет несут сами Chip-стили.
assert "@+id/serverSearch" in servers_layout, "Нет строки поиска сервера"
for chip, label in (
    ("chipAll", "Все"),
    ("chipGemini", "Gemini"),
    ("chipFavorites", "Избранные"),
    ("chipFast", "&lt;150 мс"),
    ("chipHidden", "Скрытые"),
):
    assert f"@+id/{chip}" in servers_layout, f"Нет фильтра {chip}"
    assert label in servers_layout, f"Фильтр {chip} должен называться «{label}»"
assert "setOnCheckedStateChangeListener" in servers_code, "Фильтры ChipGroup не обрабатываются"

# Строка списка: карточка, индикатор текущего узла, флаг, имя, бейдж, тег, пинг,
# ⭐, ✅ и «⋮». Активный узел подсвечивает карточку целиком (ServerAdapter).
for view_id in (
    "serverCard",
    "rowCurrent",
    "rowFlag",
    "rowName",
    "rowBadge",
    "rowTag",
    "rowPing",
    "rowFavorite",
    "rowMore",
):
    assert f"@+id/{view_id}" in item_layout, f"В item_server.xml нет {view_id}"
for attr in ('app:cardCornerRadius="16dp"', 'app:cardElevation="0dp"',
             'android:layout_marginBottom="8dp"',
             'android:clickable="true"', 'android:focusable="true"'):
    assert attr in item_layout, f"Карточка сервера: нет {attr}"
assert "@drawable/bg_pill" in item_layout, \
    "Индикатор узла и плашка статуса должны использовать bg_pill"
for icon in ("@drawable/ic_star_border", "@drawable/ic_more_vert"):
    assert icon in item_layout, f"В строке сервера нет иконки {icon}"
# Правая часть строки очищена: «Доверять» (Gemini здесь работает) живёт только
# в шторке действий (⋮ / долгое нажатие), а статус виден на цветной плашке.
assert "rowTrust" not in item_layout, "Кнопка «Доверять» убрана из строки сервера"
assert "rowTrust" not in adapter_code, \
    "ServerAdapter больше не держит кнопку «Доверять»: действие в шторке"
# Тег узла лёгкий: моноширинный, мелкий и приглушённый — взгляд цепляет страну и пинг.
assert 'android:alpha="0.75"' in item_layout, "Тег узла должен быть приглушён (alpha 0.75)"
assert 'android:fontFamily="monospace"' in item_layout, \
    "Тег узла (rowTag) должен быть моноширинным"
for color in ("ping_fast", "ping_medium", "ping_slow"):
    assert f"R.color.{color}" in helper_code, f"Пинг не окрашивается через {color}"
# Цвет пинга живёт в одном месте (TunnelUi): два одинаковых метода в экранах
# расходились при правках порогов.
assert "fun pingColor(delayMs: Int): Int" in helper_code, \
    "Цвет пинга должен считаться в TunnelUi.pingColor"
assert "TunnelUi.pingColor(row.delayMs)" in adapter_code, \
    "Строка списка серверов должна брать цвет пинга из TunnelUi"
assert "TunnelUi.pingColor(snapshot.pingMs)" in home_code, \
    "Главная должна брать цвет пинга из TunnelUi"
for screen_code, screen_name in ((home_code, "HomeFragment.kt"), (adapter_code, "ServerAdapter.kt")):
    assert "private fun pingColor(" not in screen_code, \
        f"{screen_name}: pingColor продублирован — используйте TunnelUi.pingColor"
assert "setOnLongClickListener" in adapter_code, "Долгое нажатие не переключает чёрный список"
assert "serverSearch.doAfterTextChanged" in servers_code, "Поиск не фильтрует список"

# --- Главный экран: карточка требований, Вкл/Выкл, соединение, скан, быстрые действия ---
for view_id in (
    "setupCard",
    "setupTitle",
    "setupHint",
    "setupAccessibilityButton",
    "setupVpnPermissionButton",
    "vpnToggleCard",
    "vpnIconContainer",
    "vpnPowerIcon",
    "vpnProgress",
    "vpnStateTitle",
    "vpnStateSubtitle",
    "connectionCard",
    "connFlag",
    "connNode",
    "connGeminiPill",
    "connGeminiIcon",
    "connGemini",
    "connPing",
    "connSpeed",
    "scanBox",
    "scanText",
    "scanBar",
    "quickActions",
    "quickSwitchServer",
    "quickTrust",
    "quickOpenGemini",
):
    assert f"@+id/{view_id}" in home_layout, f"В fragment_home.xml нет {view_id}"
assert "Требуется настройка" in home_layout, "Нет карточки «Требуется настройка»"
# Hero-карточка: круг с иконкой питания (иконка тонируется цветом фазы из кода),
# поверх него кольцо ожидания, справа — фаза и подсказка.
assert "@drawable/ic_power" in home_layout, "В Hero-карточке нет иконки питания ic_power"
assert "@drawable/bg_circle_badge" in home_layout, \
    "Под иконкой питания должен быть круглый фон bg_circle_badge"
assert 'app:cardCornerRadius="24dp"' in home_layout, \
    "Hero-карточка должна быть скруглена на 24dp"
assert 'app:cardCornerRadius="20dp"' in home_layout and \
    'app:cardBackgroundColor="?attr/colorSurfaceContainer"' in home_layout and \
    'app:strokeColor="?attr/colorOutlineVariant"' in home_layout, \
    "Карточка соединения: скругление 20dp, фон colorSurfaceContainer и обводка colorOutlineVariant"
# Pill-бейдж Gemini: заливка и свёрнутый текст приходят из кода, фон — bg_pill.
assert "@drawable/bg_pill" in home_layout, "У плашки Gemini нет фона bg_pill"
assert "@drawable/ic_help_outline" in home_layout, \
    "У плашки Gemini нет иконки статуса ic_help_outline"
# Быстрые действия — три равные TonalButton с иконкой над подписью: эмодзи из подписей
# убраны, смысл несут векторные иконки.
for label, icon in (
    ("Серверы", "@drawable/ic_tab_servers"),
    ("Доверять", "@drawable/ic_verified_user"),
    ("Gemini", "@drawable/ic_sparkle"),
):
    assert f'android:text="{label}"' in home_layout, f"Нет быстрого действия «{label}»"
    assert f'app:icon="{icon}"' in home_layout, \
        f"У быстрого действия «{label}» нет иконки {icon}"
assert 'style="@style/Widget.Material3.Button.TonalButton"' in home_layout, \
    "Быстрые действия должны быть TonalButton"
assert 'app:iconGravity="top"' in home_layout, \
    "Иконка быстрых действий должна стоять над подписью"

# Иконки главного экрана: 24×24dp, цвет — только tint/iconTint из layout и кода,
# поэтому внутри векторов стоит нейтральный android:fillColor="#FF000000".
for icon_name in (
    "ic_power",
    "ic_check_circle",
    "ic_block",
    "ic_help_outline",
    "ic_verified_user",
    "ic_sparkle",
    # UI-блок 3: звезда, меню, глаз и действия списка серверов.
    "ic_star",
    "ic_star_border",
    "ic_more_vert",
    "ic_visibility",
    "ic_visibility_off",
    "ic_speed",
    "ic_refresh",
    # Часть 11: «Добавить DNS» в списке Smart DNS.
    "ic_add",
):
    icon_path = f"app/src/main/res/drawable/{icon_name}.xml"
    assert os.path.exists(icon_path), f"Нет иконки {icon_name}.xml"
    icon_code = read_text(icon_path)
    assert 'android:width="24dp"' in icon_code and 'android:height="24dp"' in icon_code, \
        f"{icon_name}.xml должен быть 24×24dp"
    assert 'android:fillColor="#FF000000"' in icon_code, \
        f"{icon_name}.xml: цвет задаётся tint'ом, внутри вектора — #FF000000"
for shape_name in ("bg_pill", "bg_circle_badge"):
    shape_path = f"app/src/main/res/drawable/{shape_name}.xml"
    assert os.path.exists(shape_path), f"Нет фона {shape_name}.xml"
    shape_code = read_text(shape_path)
    assert "@android:color/white" in shape_code, \
        f"{shape_name}.xml заливается через backgroundTintList и должен оставаться белым"
assert "setupCard.isVisible" in home_code, \
    "Карточка требований должна скрываться целиком, когда всё выдано"
assert "setupAccessibilityButton.isVisible" in home_code and \
    "setupVpnPermissionButton.isVisible" in home_code, \
    "В карточке требований должны оставаться только нужные кнопки"
assert "TunnelState.state" in home_code, "Главная не подписана на живое состояние TunnelState"
assert "repeatOnLifecycle" in home_code, "Подписка на TunnelState не привязана к жизненному циклу"
assert "TunnelState.formatSpeed(" in home_code, "Нет живой скорости ↓ / ↑"
assert "connGemini" in home_code and "pageVerified" in home_code, \
    "Статус Gemini на главной не различает «Проверено страницей»"
assert "scanBox.isVisible" in home_code, "Прогресс скана не показывается на главной"
assert "scanChecked" in home_code and "scanOk" in home_code, \
    "В прогрессе скана нет checked/total · ✅ ok"
assert "quickActions.isVisible" in home_code, \
    "Быстрые действия должны быть видны только при активном VPN"
assert "TunnelUi.sendServiceAction" in home_code, "Кнопка Вкл/Выкл не управляет сервисом"
for state_title in ("Выключен", "Подключение", "Активен"):
    assert state_title in home_code, f"Нет состояния «{state_title}»"

# Pill-бейдж Gemini: эмодзи заменены иконками, текст короткий и однозначный.
for pill_text in ("Не проверено", "Gemini доступен", "Gemini подтверждён", "Gemini недоступен"):
    assert pill_text in home_code, f"Плашка Gemini не умеет показывать «{pill_text}»"
for pill_icon in ("R.drawable.ic_help_outline", "R.drawable.ic_check_circle", "R.drawable.ic_block"):
    assert pill_icon in home_code, f"Плашка Gemini не использует {pill_icon}"
assert "state_blocked_container" in home_code and "state_blocked" in home_code, \
    "Недоступный регион должен окрашиваться парой state_blocked_container / state_blocked"
assert "🚫" not in home_code and "❔" not in home_code, \
    "Эмодзи в плашке Gemini заменены векторными иконками"

# Hero-карточка: плавная смена фазы, пульсация при STARTING и никаких перезапусков
# аниматоров на тиках скорости (они приходят с той же фазой).
assert "private var lastRenderedPhase: TunnelState.Phase? = null" in home_code, \
    "Нет lastRenderedPhase: цвета пересчитывались бы на каждом тике скорости"
assert "if (lastRenderedPhase == phase) return" in home_code, \
    "Рендер Hero-карточки обязан пропускать неизменившуюся фазу"
assert "ValueAnimator.ofFloat(0f, 1f)" in home_code and "ArgbEvaluator" in home_code, \
    "Смена цвета Hero-карточки должна идти через ValueAnimator + ArgbEvaluator"
assert "colorAnimator?.cancel()" in home_code, \
    "Предыдущая анимация цвета должна отменяться"
assert "COLOR_ANIMATION_MS = 260L" in home_code, "Длительность перекраски — 260 мс"
assert "ColorUtils.setAlphaComponent(contentColor, ICON_BADGE_ALPHA)" in home_code, \
    "Круг под иконкой питания должен быть полупрозрачным оттенком цвета фазы"
assert "ImageViewCompat.setImageTintList(binding.vpnPowerIcon" in home_code, \
    "Иконка питания должна краситься цветом фазы"
assert "AnimatorSet" in home_code and "repeatMode = ValueAnimator.REVERSE" in home_code, \
    "Пульсация в фазе STARTING должна идти через AnimatorSet с REPEAT_REVERSE"
assert "PULSE_ANIMATION_MS = 750L" in home_code, "Длительность пульсации — 750 мс"
destroy_body = home_code.split("override fun onDestroyView()")[1][:700]
for cleanup in (
    "colorAnimator?.cancel()",
    "pulseAnimator?.cancel()",
    "colorAnimator = null",
    "pulseAnimator = null",
    "lastRenderedPhase = null",
    "currentCardBgColor = null",
    "currentContentColor = null",
):
    assert cleanup in destroy_body, f"onDestroyView не сбрасывает «{cleanup}»"

# --- Настройки: id полей, подсказка подписок, логи ---
for view_id in (
    "modeGroup",
    "rbBuiltin",
    "rbV2rayNg",
    "rbSmartDns",
    "smartDnsBlockQuicSwitch",
    "smartDnsBlockQuicHint",
    "splitModeGroup",
    "rbSplitInclude",
    "rbSplitExclude",
    "appsSummary",
    "pickAppsButton",
    "bypassLocalDomainsSwitch",
    "bypassLocalDomainsHint",
    "proxyInput",
    "proxyInputLayout",
    "sourcesListContainer",
    "sourcesActionsRow",
    "subscriptionSummary",
    "pasteButton",
    "addSourceButton",
    "toggleRawSourcesButton",
    "stopModeGroup",
    "rbStopScreenOff",
    "rbStopIdle",
    "rbStopManual",
    "autoMonitorSwitch",
    "autoMonitorHint",
    "monitorDelayGroup",
    "notificationStyleGroup",
    "chipNotifMinimal",
    "chipNotifCompact",
    "chipNotifDetailed",
    "notificationStyleHint",
    "pinNodeCheckBox",
    "adBlockCheckBox",
    "themeGroup",
    "chipThemeSystem",
    "chipThemeLight",
    "chipThemeDark",
    "dynamicColorsSwitch",
    "subscriptionCard",
    "optionsCard",
    "notificationCard",
    "stopModeSection",
    "monitorDelayHint",
    "engineOnlyHint",
    "permissionAccessibilityRow",
    "permissionVpnRow",
    "permissionBatteryRow",
    "permissionAboutRow",
    "accessibilityStatus",
    "vpnStatus",
    "batteryStatus",
    "backupButton",
    "logsButton",
):
    assert f"@+id/{view_id}" in settings_layout, f"В fragment_settings.xml нет {view_id}"
assert "ПОДЕЛИТЬСЯ ЛОГАМИ" in settings_layout, "Нет кнопки «Поделиться логами»"
assert "по одной ссылке в строке" in settings_layout, \
    "Подсказка поля подписки не объясняет несколько ссылок"
assert "textMultiLine" in settings_layout, "Поле подписки должно быть многострочным"
assert "Prefs.setTargetPackages(" in app_picker_code, "Выбор приложений не сохраняется в prefs"
assert "appsSummary" in settings_code, "Нет счётчика выбранных приложений"
assert "splitSourceUrls" in read_text(f"{BASE}/SubscriptionParser.kt"), \
    "Нет разбора нескольких подписок (splitSourceUrls)"
assert "getSubscriptionUrls" in read_text(f"{BASE}/Prefs.kt"), "Prefs не отдаёт список подписок"
assert "private fun shareLogs()" in settings_code, "Не найден shareLogs в настройках"
assert "LogSharing.prepare(" in settings_code, "Логи не обрезаются перед отправкой"

# --- Автосохранение настроек, мягкий перезапуск и Split Tunneling ---
assert "saveButton" not in settings_layout, "Кнопка «Сохранить настройки» должна быть убрана"
assert "СОХРАНИТЬ НАСТРОЙКИ" not in settings_layout, "Отдельной кнопки сохранения больше нет"
assert "private fun saveSettings()" not in settings_code, "Ручное сохранение настроек больше не нужно"
assert "setFragmentResultListener" in settings_code, "Настройки не узнают о выборе приложений"
assert "AppPickerDialogFragment" in settings_code, \
    "Старый AlertDialog не заменён на AppPickerDialogFragment"
assert "private fun showAppPickerDialog()" not in ui_code, \
    "Старый showAppPickerDialog должен быть удалён"

# Все переключатели сохраняются сами.
for auto_save in (
    "doAfterTextChanged",
    "Prefs.setProxyUri(",
    "Prefs.setSplitMode(",
    "Prefs.setTargetPackages(",
):
    assert auto_save in ui_code, f"Автосохранение не найдено: {auto_save}"

strings_xml = read_text("app/src/main/res/values/strings.xml")
assert "Snackbar.make(" in settings_code, "Нет Snackbar «Настройки изменены»"
assert "Настройки изменены" in strings_xml, "Нет текста Snackbar «Настройки изменены»"
assert "Применить" in strings_xml, "У Snackbar нет действия «Применить»"
assert "TunnelVpnService.ACTION_RESTART" in settings_code, \
    "Snackbar «Применить» не отправляет ACTION_RESTART"
assert "const val ACTION_RESTART" in service, "В TunnelVpnService нет ACTION_RESTART"
assert "ACTION_RESTART -> restartTunnel()" in service, "ACTION_RESTART не обрабатывается"
assert "private fun restartTunnel()" in service, "Нет мягкого перезапуска туннеля"
assert "stopTunnel(restart = true" in service, "Перезапуск должен идти через stopTunnel"
assert "lifecycle.isCurrent(stopToken)" in service, \
    "Перезапуск не учитывает TunnelLifecycle"

prefs_code = read_text(f"{BASE}/Prefs.kt")
assert "const val KEY_SPLIT_MODE" in prefs_code, "В Prefs нет KEY_SPLIT_MODE"
assert "fun getSplitMode(" in prefs_code, "Prefs не отдаёт режим split"
assert "fun setSplitMode(" in prefs_code, "Prefs не сохраняет режим split"
assert "object SplitMode" in split_mode_code, "Нет нормализации режима SplitMode"
assert 'const val INCLUDE = "include"' in split_mode_code, "Режим include потерян"
assert 'const val EXCLUDE = "exclude"' in split_mode_code, "Режим exclude потерян"
assert "builder.addAllowedApplication(pkg)" in tunnel_code, "include-режим должен разрешать пакеты"
assert "builder.addDisallowedApplication(pkg)" in tunnel_code, \
    "exclude-режим должен запрещать пакеты"
assert "builder.addDisallowedApplication(vpnService.packageName)" in tunnel_code, \
    "Свой процесс обязан исключаться из exclude-туннеля (иначе VPN зациклится)"
assert "private fun isExcludeSplitMode()" in service, "Сервис не читает режим split"
assert "fun createPlatformProxy(" in platform_adapter_code, \
    "Мост с libbox (PlatformInterface) должен жить в LibboxPlatformAdapter"
assert "fun detachTunLocked(" in platform_adapter_code, \
    "Дескриптор TUN закрывается только через LibboxPlatformAdapter"
assert "fun registerNetworkMonitor(" in platform_adapter_code, \
    "Единый NetworkCallback физических сетей — в LibboxPlatformAdapter"

# --- Выбор приложений: RecyclerView, иконки в фоне, пресеты ---
assert "RecyclerView" in picker_layout_new, "Список приложений должен быть RecyclerView"
assert "ProgressBar" in picker_layout_new, "Нет ProgressBar на время загрузки приложений"
assert "appSearch" in picker_layout_new, "Нет поиска по приложениям"
for view_id in ("appIcon", "appName", "appPackage", "appCheck"):
    assert f"@+id/{view_id}" in item_app_layout, f"В item_app.xml нет {view_id}"
assert "ListAdapter" in app_adapter_code and "DiffUtil" in app_adapter_code, \
    "Список приложений должен идти через ListAdapter/DiffUtil"
assert "Dispatchers.IO" in app_picker_code, "Список приложений и иконки грузятся не в фоне"
assert "pm.getApplicationIcon(" in app_picker_code, "Строки списка должны показывать иконки"
for chip in ("chipPresetGoogle", "chipPresetAi", "chipPresetBrowsers", "chipPresetReset"):
    assert f"@+id/{chip}" in picker_layout_new, f"Нет чипа-пресета {chip}"
for label in ("Google + Gemini", "AI-приложения", "Браузеры", "Сбросить"):
    assert label in picker_layout_new or label in strings_xml, \
        f"В пресетах нет «{label}»"
for pkg in (
    "com.openai.chatgpt",
    "com.anthropic.claude",
    "ai.perplexity.app.android",
    "com.android.chrome",
    "org.mozilla.firefox",
    "com.microsoft.emmx",
    "com.opera.browser",
    "com.brave.browser",
):
    assert pkg in app_presets_code, f"В пресетах нет пакета {pkg}"
assert "fun installedOnly(" in app_presets_code, \
    "Пресеты не фильтруют установленные пакеты"
assert "fun toggle(" in app_presets_code, "Повторный тап по пресету не снимает выбор"

# --- Импорт подписок: буфер обмена, ACTION_SEND и VIEW-схемы ---
assert 'android:text="Вставить"' in settings_layout, "Нет кнопки «Вставить»"
assert "private fun pasteFromClipboard()" in settings_code, "Кнопка буфера не обрабатывается"
assert "Prefs.addSubscriptionSources(" in settings_code, "Вставка из буфера не сохраняется"
assert "Prefs.addSubscriptionSources(" in main_code, "Принятая извне подписка не сохраняется"
assert "Добавить подписку/ключ в список?" in main_code, "Нет диалога подтверждения ссылки"
assert "SubscriptionParser.extractSources(" in main_code, "Входящий Intent не разбирается"
parser_code = read_text(f"{BASE}/SubscriptionParser.kt")
assert "fun extractSources(" in parser_code, "Нет разбора ссылок из текста"
assert "fun mergeSourceUrls(" in parser_code, "Нет добавления без дублей"
assert "addSubscriptionSources" in prefs_code, "Prefs не дописывает подписки"
manifest_code = read_text("app/src/main/AndroidManifest.xml")
assert "android.intent.action.SEND" in manifest_code, "Нет приёма ACTION_SEND"
assert 'android:mimeType="text/plain"' in manifest_code, \
    "ACTION_SEND должен принимать text/plain"
assert "android.intent.action.VIEW" in manifest_code, "Нет приёма ACTION_VIEW"
for scheme in ("vless", "vmess", "trojan", "ss", "hy2", "hysteria2", "tuic"):
    assert f'android:scheme="{scheme}"' in manifest_code, f"Нет схемы {scheme}://"

# Пинги и статусы серверов.
assert "fun pingNode(" in helper_code, "Нет pingNode в TunnelUi"
assert "fun pingAllServers(fromSwipe: Boolean = false)" in servers_code, \
    "Нет pingAllServers с режимом Pull-to-Refresh на экране серверов"
assert "fun pingAllNodes(" in helper_code, "Нет пула пингов (pingAllNodes)"
assert "ACTION_PIN_NODE" in service, "Нет закрепления сервера (ACTION_PIN_NODE)"
assert "fun switchToNextServer(manual: Boolean)" in service, \
    "Ручное переключение не отделено от авто"

# --- Список серверов в шторке уведомлений (старые проверки сохранены) ---
# RemoteViews внутри уведомления не поддерживает AdapterView/RemoteViewsService:
# адаптер не привязывается и список остаётся пустым. Поэтому строки фиксированные
# (serverRow0..serverRow4), а содержимое ставится через setTextViewText/setOnClickPendingIntent.
assert "ACTION_PICK_SERVER" in service, "В TunnelVpnService нет ACTION_PICK_SERVER"
assert "fun showServerPicker(" in notifications_code, \
    "Не найден showServerPicker в TunnelNotificationController"
assert "notifications.showServerPicker(" in service, \
    "Действие «Выбрать сервер» не открывает список серверов"
assert "Выбрать сервер" in notifications_code, \
    "Кнопка «Выбрать сервер» не добавлена в уведомление"
assert "setOnClickPendingIntent" in notifications_code, "Строки списка в шторке не кликабельны"
assert "setRemoteAdapter" not in notifications_code, \
    "Адаптерный список в уведомлении не работает — не использовать"
assert "setPendingIntentTemplate" not in notifications_code, \
    "PendingIntent-шаблон нужен только адаптерам"
assert "ACTION_PICKER_PAGE" in service, "Нет листания страницами списка в шторке"
assert "serverPagePrev" in notifications_code and "serverPageNext" in notifications_code, \
    "Нет кнопок листания страниц"
# Шторка должна показывать то же, что экран: пинг, метки ✅/🚫/❔/⛔, сводку и проверку Gemini.
assert "serverPickerCheck" in notifications_code and \
    "serverPickerCheck" in read_text("app/src/main/res/layout/notification_server_picker.xml"), \
    "В списке серверов в шторке нет кнопки «Проверить Gemini»"
assert "pickerCheckIntent" in notifications_code, "Кнопка в шторке не запускает проверку Gemini"
assert "fun updateStats(" in notifications_code, \
    "Скорость и пинг в шторке обновляет TunnelNotificationController"
assert "fun setStarredPrefix(" in notifications_code, \
    "Пометка ★ в шторке живёт в TunnelNotificationController"
assert "fun cancelServerPicker(" in notifications_code, \
    "Список серверов в шторке закрывается через TunnelNotificationController"
assert "server_picker_summary" in read_text("app/src/main/res/values/strings.xml"), \
    "Нет сводки проверки для шторки"
assert "formatVerificationSummary(loadCountryCache()" in gemini_scanner_code, \
    "В строке уведомления нет сводки проверок"
assert "refreshPickerIfVisible" in service and "refreshPickerIfVisible" in gemini_scanner_code, \
    "Метки в шторке не обновляются сами после проверки"

# --- Стиль уведомления: «Невидимое» / «Минимализм» / «Подробное» ---
# Компактные стили идут в канал IMPORTANCE_MIN (Android не рисует вторую иконку сервиса
# в верхней полоске статус-бара), «Подробное» — в IMPORTANCE_LOW. Старый канал удаляется:
# его importance уже закэширован системой по ID.
notification_style_code = read_text(f"{BASE}/NotificationStyle.kt")
assert "object NotificationStyle" in notification_style_code, "Нет модели стиля уведомления"
for style_const in (
    'const val MINIMAL = "minimal"',
    'const val COMPACT = "compact"',
    'const val DETAILED = "detailed"',
):
    assert style_const in notification_style_code, f"В NotificationStyle нет {style_const}"
assert "const val DEFAULT = COMPACT" in notification_style_code, \
    "Стиль по умолчанию — «Минимализм» (COMPACT)"
assert "fun normalize(raw: String?)" in notification_style_code, \
    "Неизвестный стиль должен нормализоваться в NotificationStyle"
assert "const val KEY_NOTIFICATION_STYLE" in prefs_code, "В Prefs нет KEY_NOTIFICATION_STYLE"
assert "fun getNotificationStyle(" in prefs_code, "Prefs не отдаёт стиль уведомления"
assert "fun setNotificationStyle(" in prefs_code, "Prefs не сохраняет стиль уведомления"
assert "private fun setupNotificationStyleSelector()" in settings_code, \
    "Не найден setupNotificationStyleSelector в SettingsFragment.kt"
assert "setupNotificationStyleSelector()" in settings_code, \
    "setupNotificationStyleSelector не вызывается в onViewCreated"
assert "private fun syncNotificationStyleChips()" in settings_code, \
    "Чипы стиля не синхронизируются с prefs"
assert "private fun updateNotificationStyleHint(" in settings_code, \
    "Нет подсказки под чипами стиля"
for label in ("Невидимое", "Минимализм", "Подробное"):
    assert label in settings_layout, f"Нет подписи стиля «{label}»"
assert 'put("notification_style"' in settings_code, \
    "Экспорт JSON должен сохранять notification_style"
assert '"notification_style"' in settings_code, \
    "Импорт JSON должен читать notification_style"

assert 'const val CHANNEL_ID_MIN = "tunnel_channel_min"' in notifications_code, \
    "Нет канала IMPORTANCE_MIN для компактных стилей"
assert 'const val CHANNEL_ID_LOW = "tunnel_channel_low"' in notifications_code, \
    "Нет канала IMPORTANCE_LOW для «Подробного» стиля"
assert "NotificationManager.IMPORTANCE_MIN" in notifications_code, \
    "Компактные стили должны публиковаться в канал IMPORTANCE_MIN"
assert 'manager.deleteNotificationChannel("tunnel_channel")' in notifications_code, \
    "Устаревший канал tunnel_channel должен удаляться"
assert "fun renderNotification(" in notifications_code and \
    "enum class ActionKind" in notifications_code, \
    "Содержимое шторки собирает чистая renderNotification"
assert "fun onStyleChanged()" in notifications_code, \
    "Смена стиля/снятие закрепления не перерисовывают шторку"
assert "setShowWhen(false)" in notifications_code, \
    "Постоянное уведомление не должно показывать отметку времени"
assert "setContentTitle(rendered.title)" in notifications_code, \
    "Заголовок должен приходить из renderNotification, без хардкода «Google Auto-Tunnel»"
assert "composeStatsNotification" not in notifications_code, \
    "Старая сборка «статус + скорость» больше не нужна: её заменил renderNotification"
assert "const val ACTION_UPDATE_NOTIFICATION_STYLE" in service, \
    "В TunnelVpnService нет ACTION_UPDATE_NOTIFICATION_STYLE"
assert "ACTION_UPDATE_NOTIFICATION_STYLE ->" in service, \
    "ACTION_UPDATE_NOTIFICATION_STYLE не обрабатывается в onStartCommand"
assert "notifications.onStyleChanged()" in service, \
    "Сервис не перерисовывает шторку при смене стиля"
assert "TunnelVpnService.ACTION_UPDATE_NOTIFICATION_STYLE" in settings_code, \
    "Настройки не просят сервис перерисовать шторку"
assert "onNodeStatusUpdated" in gemini_scanner_code, \
    "Сканер не отдаёт установившийся статус узла в шторку"
assert "onNodeStatusUpdated = " in service, \
    "Сервис не передаёт сканеру колбэк статуса узла"
assert "pingStr" not in gemini_scanner_code, \
    "Пинг в строке статуса не должен дублироваться: он уже есть в TunnelState"
assert "Активен · " not in service, \
    "Префикс «Активен · » в строке статуса больше не нужен"

assert not os.path.exists(f"{BASE}/ServerPickerService.kt"), \
    "Адаптерный ServerPickerService больше не нужен"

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

# Проверка Gemini: галочек региона больше нет — вердикт даёт сама страница gemini.google.com.
assert "ACTION_VERIFY_GEMINI" in service, "В TunnelVpnService нет ACTION_VERIFY_GEMINI"
assert "TunnelVpnService.ACTION_VERIFY_GEMINI" in servers_code, \
    "Экран серверов не запускает проверку Gemini"
assert "const val EXTRA_SWEEP_ALL" in service, "Нет полного прохода по серверам (EXTRA_SWEEP_ALL)"
assert "TunnelVpnService.EXTRA_SWEEP_ALL" in servers_code, \
    "Экран серверов не просит полный проход"
assert "private fun runGeminiScan(sweepAll: Boolean" in gemini_scanner_code, \
    "Скан должен уметь проверять все серверы, а не только до первого рабочего"
assert "notifySweepProgress" in gemini_scanner_code, \
    "Нет прогресса проверки всех серверов в шторке"
assert 'android:text="Gemini"' in servers_layout, \
    "Кнопка скана в шапке должна называться «Gemini»"
assert '"Стоп скан"' in servers_code, "Во время скана кнопка должна называться «Стоп скан»"
assert "ПРОВЕРИТЬ РЕГИОН" not in all_layouts, "Кнопки «ПРОВЕРИТЬ РЕГИОН» больше нет"
for removed_id in ("geminiOnlyCheckBox", "geminiStrictCheckBox", "geminiPageCheckCheckBox"):
    assert removed_id not in all_layouts, f"Галочки региона убраны: {removed_id}"
    assert removed_id not in ui_code, f"Интерфейс всё ещё использует {removed_id}"
# Поведение жёстко включено: заглушек-переключателей больше нет — сканер проверяет
# страницу Gemini и регион безусловно, а ключи старых версий никто не читает.
for removed_toggle in ("isGeminiOnlyEnabled", "isStrictMode", "isGeminiPageCheckEnabled"):
    assert removed_toggle not in service and removed_toggle not in gemini_scanner_code, \
        f"Заглушка {removed_toggle} больше не нужна: проверка Gemini включена всегда"
assert "fetchGeminiVerdict(GeminiProbe.PAGE_URL)" in gemini_scanner_code, \
    "Страница gemini.google.com проверяется всегда"
for forbidden in (
    "getBoolean(KEY_GEMINI_ONLY",
    "getBoolean(KEY_GEMINI_STRICT",
    "getBoolean(KEY_GEMINI_PAGE_CHECK",
):
    assert forbidden not in service and forbidden not in gemini_scanner_code, \
        f"{forbidden}: проверки Gemini больше не выключаются настройкой"
for legacy_key in ("gemini_only", "gemini_strict", "gemini_page_check"):
    assert legacy_key not in service and legacy_key not in gemini_scanner_code, \
        f"Настройка {legacy_key} больше не управляет проверками Gemini"
assert "const val ACTION_TRUST_NODE" in service, "Нет действия «Gemini здесь работает»"
assert "TunnelVpnService.ACTION_TRUST_NODE" in server_ui_code, \
    "Экран серверов не отправляет ACTION_TRUST_NODE"
assert "ACTION_TRUST_NODE" in server_ui_code and "EXTRA_SERVER_NAME" in server_ui_code, \
    "Нельзя доверять выбранному серверу из списка"
assert "private fun probeNodeState(" in gemini_scanner_code, \
    "Нет комбинированной проверки узла (страница + гео)"
assert "private fun fetchGeminiVerdict(" in gemini_scanner_code, \
    "Нет запроса к gemini.google.com"
assert "GeminiProbe.verdict(" in gemini_scanner_code, \
    "Не используется правило разбора ответа Gemini"
assert "GeminiProbe.decide(" in gemini_scanner_code, \
    "Вердикт должен браться из страницы Gemini, гео-IP — резерв"
assert "fun startHealthWatch()" in gemini_scanner_code, \
    "Нет фоновой перепроверки страницы Gemini (health-watch)"
assert "geminiScanner.startHealthWatch()" in service, \
    "health-watch не запускается при старте туннеля"
assert "⛔ не отвечает" in helper_code, "Нет метки для узла без пинга"
assert "triggerAutoPing" in servers_code, "Пинг должен считаться сразу при загрузке списка"
assert "NodeStatusView.badge(" in helper_code, "Нет меток статуса ✅/🚫/❔"
assert "fun verifyGeminiAsync(" in gemini_scanner_code and \
    "geminiScanner.verifyGeminiAsync(" in service, \
    "Нет автоподбора Gemini-совместимого узла"
assert "private fun probeExitCountry(" in gemini_scanner_code, \
    "Нет проверки реальной страны выхода"
assert "clashApi.measureDelays(" in gemini_scanner_code, \
    "Нет предварительного отсева мёртвых узлов"
assert "GEMINI_SCAN_BUDGET_MS" in gemini_scanner_code, \
    "Нет лимита времени на скан регионов"
assert "reportGeminiFailure" in gemini_scanner_code, \
    "Нет понятного отчёта, почему регион не найден"
for path in (
    "GeminiProbe.kt",
    "NodeStatusView.kt",
    "LogSharing.kt",
    "GeminiRegions.kt",
    "NodeCountryCache.kt",
    "GeminiRegionPicker.kt",
    "AppLog.kt",
    "ClashApiPath.kt",
    "ClashApiClient.kt",
    "ProbeBudget.kt",
    "NodeId.kt",
    "NodeSelection.kt",
    "TunnelNotificationController.kt",
    "LibboxPlatformAdapter.kt",
    "GeminiScanner.kt",
    "NotificationStyle.kt",
    "NodeQuotaSelector.kt",
    "ConfigRoutePatcher.kt",
    "SubscriptionSourceFormatter.kt",
    "SubscriptionSourcesState.kt",
    "TcpReachabilityFilter.kt",
):
    assert os.path.exists(f"{BASE}/{path}"), f"Нет {path}"
for path in (
    "GeminiProbeTest.kt",
    "NodeStatusViewTest.kt",
    "LogSharingTest.kt",
    "GeminiRegionsTest.kt",
    "ClashApiPathTest.kt",
    "ClashApiClientTest.kt",
    "ProbeBudgetTest.kt",
    "NodeIdTest.kt",
    "NodeSelectionTest.kt",
    "SubscriptionParserTest.kt",
    "SplitModeTest.kt",
    "AppPresetsTest.kt",
    "TunnelNotificationControllerTest.kt",
    "LibboxPlatformAdapterTest.kt",
    "GeminiScannerTest.kt",
    "NotificationStyleTest.kt",
    "ServerAdapterTest.kt",
    "NodeQuotaSelectorTest.kt",
    "ConfigRoutePatcherTest.kt",
    "SubscriptionSourceFormatterTest.kt",
    "SubscriptionSourcesStateTest.kt",
    "TcpReachabilityFilterTest.kt",
):
    assert os.path.exists(f"app/src/test/java/com/example/googleautotunnel/{path}"), \
        f"Нет тестов {path}"

# Главные экраны больше не ищут view по тексту и не строят интерфейс вручную.
for hack in ("hideLegacyViews", "findSaveButton", "findPackagesEditText", "findVerticalContainer"):
    assert hack not in ui_code, f"Остался хак {hack}"

# --- Доверенные узлы и кэш стран не должны слетать сами ---
cache_code = read_text(f"{BASE}/NodeCountryCache.kt")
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
assert "pageBlocked = verdict == GeminiProbe.Verdict.BLOCKED" in gemini_scanner_code, \
    "pageBlocked ставится только по ответу страницы Gemini"
assert "verdict == GeminiProbe.Verdict.BLOCKED ||" not in gemini_scanner_code and \
    "verdict == GeminiProbe.Verdict.BLOCKED ||" not in service, \
    "Гео-IP нельзя кэшировать как подтверждённую блокировку страницы"
status_view = read_text(f"{BASE}/NodeStatusView.kt")
assert "byPage" in status_view and "по гео-IP" in status_view, \
    "Метки должны отличать вердикт страницы от вердикта гео-IP"

# --- Подписка перечитывается только при реальном изменении ---
prefs_code = read_text(f"{BASE}/Prefs.kt")
# Часть 7: сравнивается не текст поля, а реально активный набор источников:
# выключенная тумблером подписка кэш конфига не сбрасывает.
assert "sameActiveSources" in prefs_code, \
    "setProxyUri/setDisabledSources должны сравнивать активные подписки"
assert "putBoolean(KEY_FORCE_REFRESH, changed)" in prefs_code and \
    "if (changed) editor.putBoolean(KEY_FORCE_REFRESH, true)" in prefs_code, \
    "force_refresh ставится только при реальном изменении активного набора"
assert "sameSourceList" in read_text(f"{BASE}/SubscriptionParser.kt"), \
    "Нет сравнения списков подписок (sameSourceList)"

# --- Имя узла в Clash API кодируется как сегмент пути (пробел = %20, не '+') ---
for path in (main_path, service_path, home_path, servers_path, settings_path,
             adapter_path, helper_path, notifications_path, platform_adapter_path,
             gemini_scanner_path):
    assert "URLEncoder.encode(" not in read_text(path), \
        f"{path}: используйте ClashApiPath.encodeSegment вместо URLEncoder.encode"
client_code = read_text(f"{BASE}/ClashApiClient.kt")
assert "ClashApiPath.encodeSegment" in client_code, "Пинги узлов без кодирования пути"

# --- Дедлайн скана доходит до сетевых проб ---
assert "ProbeBudget.canProbe" in gemini_scanner_code, \
    "Сетевые пробы должны учитывать дедлайн скана"
assert "probeExitCountry(deadlineMs" in gemini_scanner_code, \
    "probeExitCountry должен принимать дедлайн"
assert "probeNodeState(" in gemini_scanner_code and \
    "fastReturnOnPageOk = !sweepAll" in gemini_scanner_code, \
    "Скан должен передавать дедлайн и быстрый путь в проверку узла"

# --- Стабильные теги узлов и постоянный чёрный список ---
node_id_code = read_text(f"{BASE}/NodeId.kt")
assert "MessageDigest" in node_id_code and "SHA-256" in node_id_code, \
    "Стабильный ID должен считаться как SHA-256 от отпечатка сервера"
assert "const val LENGTH = 8" in node_id_code, "ID узла — первые 8 hex-символов SHA-256"
parser_code = read_text(f"{BASE}/SubscriptionParser.kt")
assert "NodeId.tag(" in parser_code, "Тег узла должен строиться из стабильного NodeId"
assert "-$index" not in parser_code, "Позиционные теги вида DE-0 в парсере больше не нужны"
assert "serverKeyOf(" in parser_code, "Отпечаток сервера должен считаться один раз (serverKeyOf)"

selection_code = read_text(f"{BASE}/NodeSelection.kt")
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
assert "retainKnownTags" in gemini_scanner_code, \
    "Обновление подписки должно сохранять проверки узлов со стабильными тегами"
assert "retainKnownTags" in cache_code, "Нет NodeCountryCache.retainKnownTags"

assert "TunnelVpnService.KEY_BLACKLISTED_NODES" in helper_code, \
    "Интерфейс не сохраняет чёрный список"
assert "TunnelVpnService.KEY_FAVORITE_NODES" in helper_code, \
    "Интерфейс не сохраняет набор избранных"
assert "fun loadFavoriteNodes(" in helper_code, "Нет чтения избранного с миграцией"
assert 'put("favorite_nodes"' in settings_code and 'put("blacklisted_nodes"' in settings_code, \
    "Экспорт JSON должен сохранять favorite_nodes и blacklisted_nodes"
assert 'opt("favorite_node")' in settings_code or '"favorite_node"' in settings_code, \
    "Импорт JSON должен понимать старый ключ favorite_node"
assert "ACTION_SWITCH_SERVER" in server_ui_code, \
    "После скрытия текущего узла туннель не переключается"
assert "ServerPickerModel.HIDDEN_BADGE" in notifications_code, \
    "В шторке нет метки «🙈 скрыт»"
assert "HIDDEN_BADGE = \"🙈 скрыт\"" in read_text(f"{BASE}/ServerPickerModel.kt"), \
    "Метка скрытого узла должна быть «🙈 скрыт»"

# --- «Стоп скан» на вкладке серверов ---
assert "const val ACTION_CANCEL_SCAN" in service, "В TunnelVpnService нет ACTION_CANCEL_SCAN"
assert "geminiScanner.cancelGeminiScan()" in service, \
    "ACTION_CANCEL_SCAN не обрабатывается в onStartCommand"
assert "fun cancelGeminiScan()" in gemini_scanner_code, "Нет отмены скана Gemini"
assert "workers.cancel(WORKER_SCAN)" in gemini_scanner_code, \
    "Отмена скана должна прерывать только поток scanThread"
cancel_body = gemini_scanner_code.split("fun cancelGeminiScan()")[1][:600]
assert "TunnelState.scanFinished()" in cancel_body, \
    "После отмены скана прогресс должен гаснуть"
# Скан и сетевые пробы не должны запускаться «в никуда»: только через BackgroundWorkers.
assert "}.start()" not in service, \
    "Неуправляемые Thread { ... }.start() в сервисе должны идти через BackgroundWorkers"
workers_code = read_text(f"{BASE}/BackgroundWorkers.kt")
assert "fun cancel(name: String)" in workers_code, "BackgroundWorkers не умеет гасить один слот"
assert "TunnelVpnService.ACTION_CANCEL_SCAN" in servers_code, \
    "Кнопка «Стоп скан» не отправляет ACTION_CANCEL_SCAN"
assert '"Стоп скан"' in servers_code, "Кнопка во время скана должна называться «Стоп скан»"

# --- Ярлык Gemini: VPN-разрешение через Activity Result API, без устаревшего API ---
launcher_code = read_text(f"{BASE}/GeminiLauncherActivity.kt")
assert "ActivityResultContracts.StartActivityForResult()" in launcher_code, \
    "Запрос VPN-разрешения в ярлыке должен идти через Activity Result API"
assert "vpnPermissionLauncher.launch(prep)" in launcher_code, \
    "Системный запрос VPN не запускается через лаунчер"
assert "startActivityForResult" not in launcher_code, \
    "Устаревший startActivityForResult в ярлыке больше не используется"
assert "REQ_VPN" not in launcher_code, "Код запроса REQ_VPN больше не нужен"
assert "override fun onActivityResult" not in launcher_code, \
    "Колбэк onActivityResult заменён ActivityResultContracts"

# --- UI-полировка: Edge-to-Edge, ночная палитра, M3-диалоги, tnum и хаптика ---
# Тёмная тема не должна оставлять «белых пятен»: каждый цвет из values/colors.xml
# обязан иметь ночной аналог с тем же именем (иначе Android возьмёт светлый).
night_colors_path = "app/src/main/res/values-night/colors.xml"
assert os.path.exists(night_colors_path), \
    "Нет values-night/colors.xml: в тёмной теме останутся светлые «пятна»"
colors_xml = read_text("app/src/main/res/values/colors.xml")
night_colors_xml = read_text(night_colors_path)
light_color_names = set(re.findall(r'<color name="([^"]+)"', colors_xml))
night_color_names = set(re.findall(r'<color name="([^"]+)"', night_colors_xml))
assert light_color_names, "В values/colors.xml нет ни одного цвета"
missing_night_colors = sorted(light_color_names - night_color_names)
assert not missing_night_colors, \
    f"В values-night/colors.xml нет цветов: {', '.join(missing_night_colors)}"
for night_value in (
    "#7CE8A6", "#143524", "#FFD166", "#3B2B0D", "#B4BCC8", "#262A30",
    "#6EE7A8", "#FBBF24", "#F87171",
    # Заблокированный регион: pill-бейдж Gemini «недоступен».
    "#3B181C", "#FCA5A5",
):
    assert night_value in night_colors_xml, f"В тёмной палитре нет {night_value}"
for light_value in ("#FDE8E8", "#B91C1C"):
    assert light_value in colors_xml, f"В светлой палитре нет {light_value}"

themes_xml = read_text("app/src/main/res/values/themes.xml")
assert "Theme.Material3.DayNight.NoActionBar" in themes_xml, \
    "Базовая тема должна наследоваться от DayNight"
for hardcoded_bar in ("android:statusBarColor", "android:navigationBarColor",
                      "android:windowLightStatusBar"):
    assert hardcoded_bar not in themes_xml, \
        f"{hardcoded_bar} мешает enableEdgeToEdge(): цвета баров задаются в коде"

# Светлые литералы в экранных layout'ах — прямой источник «белых пятен» в ночном
# режиме. Уведомление и виджет рисует SystemUI (RemoteViews), там литералы допустимы.
for layout_name in (
    "activity_main",
    "fragment_home",
    "fragment_servers",
    "fragment_settings",
    "item_server",
    "item_smart_dns",
    "item_app",
    "dialog_app_picker",
    "activity_gemini_launcher",
    "bottom_sheet_server_actions",
):
    layout_text = read_text(f"app/src/main/res/layout/{layout_name}.xml")
    for light_color in ("#FFFFFF", "#ffffff", "#F5F5F5", "#000000",
                        "@android:color/white", "@android:color/black"):
        assert light_color not in layout_text, \
            f"{layout_name}.xml: захардкожен светлый цвет {light_color}"

# Edge-to-Edge: контент живёт под барами, отступы считаются из живых инсетов.
assert "import androidx.activity.enableEdgeToEdge" in main_code, \
    "Нет импорта enableEdgeToEdge в MainActivity"
assert "enableEdgeToEdge()" in main_code, "MainActivity не включает Edge-to-Edge"
assert "activity-ktx:1.9.2" in build_gradle, \
    "enableEdgeToEdge приходит из androidx.activity:activity-ktx:1.9.2"
assert "ViewCompat.setOnApplyWindowInsetsListener(binding.root)" in main_code, \
    "Инсеты системных баров не применяются к контейнеру вкладок"
assert "ViewCompat.setOnApplyWindowInsetsListener(bottomNav)" in main_code, \
    "Нижняя панель должна получать инсет сама, без двойного отступа"
assert "WindowInsetsCompat.Type.displayCutout()" in main_code, \
    "Вырез экрана не учитывается в отступах"
assert "WindowInsetsCompat.CONSUMED" not in main_code, \
    "Инсеты нельзя «съедать»: сломается клавиатура в полях ввода"
assert 'android:windowSoftInputMode="adjustResize"' in manifest_code, \
    "MainActivity должен ресайзиться под клавиатуру (adjustResize)"

# Все диалоги — Material3: android.app.AlertDialog в приложении больше нет.
for dialog_source_path in (main_path, settings_path):
    assert "android.app.AlertDialog" not in read_text(dialog_source_path), \
        f"{dialog_source_path}: остался android.app.AlertDialog вместо Material3"
assert "MaterialAlertDialogBuilder(" in main_code, \
    "Диалог подтверждения подписки должен идти через MaterialAlertDialogBuilder"
assert settings_code.count("MaterialAlertDialogBuilder(") >= 4, \
    "Все диалоги настроек должны идти через MaterialAlertDialogBuilder"
assert "private fun dialogContent(" in settings_code, \
    "Кастомные View диалогов (JSON и логи) не обёрнуты в контейнер с отступами"
assert "dialogContent(input)" in settings_code and \
    "dialogContent(content, logHeight)" in settings_code, \
    "Контейнер с отступами не применён к EditText и логам (панель + прокрутка)"
assert "colorSurfaceContainerHigh" in settings_code, \
    "У блока логов нет мягкого фона (?attr/colorSurfaceContainerHigh)"
assert "Typeface.MONOSPACE" in settings_code and \
    "setTextIsSelectable(true)" in settings_code, \
    "Логи должны остаться моноширинными и с выделением текста"

gemini_layout = read_text("app/src/main/res/layout/activity_gemini_launcher.xml")

# Табличные цифры: живые метрики не «дёргаются» по горизонтали при обновлении.
def assert_tnum(layout_text, view_id, layout_name):
    marker = f"@+id/{view_id}"
    start = layout_text.find(marker)
    assert start >= 0, f"В {layout_name} нет {view_id}"
    end = layout_text.find("/>", start)
    if end == -1:
        end = layout_text.find("</", start)
    element = layout_text[start:end]
    assert 'android:fontFeatureSettings="tnum"' in element, \
        f"{layout_name}: у {view_id} нет табличных цифр (fontFeatureSettings=tnum)"


assert_tnum(home_layout, "connPing", "fragment_home.xml")
assert_tnum(home_layout, "connSpeed", "fragment_home.xml")
assert_tnum(home_layout, "scanText", "fragment_home.xml")
assert_tnum(servers_layout, "serversSummary", "fragment_servers.xml")
assert_tnum(servers_layout, "serversScanText", "fragment_servers.xml")
assert_tnum(item_layout, "rowPing", "item_server.xml")
assert_tnum(gemini_layout, "geminiStatus", "activity_gemini_launcher.xml")

# --- UI-блок 3: редизайн вкладки «Серверы» ---
# Pull-to-Refresh: зависимость, контейнер и сброс индикатора.
assert "swiperefreshlayout:1.1.0" in build_gradle, \
    "Нет androidx.swiperefreshlayout:swiperefreshlayout:1.1.0"
assert "androidx.swiperefreshlayout.widget.SwipeRefreshLayout" in servers_layout, \
    "Список серверов должен быть обёрнут в SwipeRefreshLayout"
assert "@+id/serversSwipeRefresh" in servers_layout, \
    "У SwipeRefreshLayout нет id serversSwipeRefresh"
assert 'android:clipToPadding="false"' in servers_layout and \
    'android:paddingBottom="12dp"' in servers_layout, \
    "serversList должен прокручиваться под низ с отступом 12dp"
assert "serversSwipeRefresh.setColorSchemeResources(R.color.state_running)" in servers_code, \
    "Индикатор обновления красится state_running"
assert "setProgressBackgroundColorSchemeColor(" in servers_code and \
    "colorSurfaceContainerHigh" in servers_code, \
    "Фон индикатора обновления — ?attr/colorSurfaceContainerHigh"
assert "serversSwipeRefresh.setOnRefreshListener" in servers_code, \
    "Свайп вниз не запускает пинги"
assert "pingAllServers(fromSwipe = true)" in servers_code, \
    "Pull-to-Refresh должен звать pingAllServers(fromSwipe = true)"
assert servers_code.count("serversSwipeRefresh.isRefreshing = false") >= 3, \
    "Индикатор обновления должен сбрасываться и в finally, и при раннем выходе"
assert "binding.serversSwipeRefresh.isVisible = loaded && hasRows" in servers_code and \
    "binding.serversList.isVisible = loaded && hasRows" in servers_code, \
    "Список и Pull-to-Refresh прячутся вместе с пустым состоянием"
assert "binding.serversSwipeRefresh.isEnabled =" in servers_code, \
    "Во время скана Pull-to-Refresh должен отключаться"

# Оффлайн-режим: список серверов читается из кэша конфига и доступен без VPN,
# а тап по серверу поднимает туннель сразу на выбранном узле.
assert "CachedServerList.parse(" in servers_code, \
    "Оффлайн-список серверов должен собираться из кэша конфига"
assert "TunnelVpnService.CACHE_FILE_NAME" in servers_code, \
    "Оффлайн-режим читает кэш конфига (CACHE_FILE_NAME)"
assert "binding.serversOfflineBanner.isVisible = !running && loaded && hasRows" in servers_code, \
    "Баннер «VPN выключен» показывается только без VPN и при непустом списке"
assert "TunnelVpnService.ACTION_START" in servers_code and \
    "TunnelVpnService.EXTRA_SERVER_NAME" in servers_code, \
    "Тап по серверу без VPN должен стартовать туннель с выбранным узлом"
assert "loadedFromCache" in servers_code, \
    "Оффлайн-кэш должен перечитываться живыми данными после подъёма туннеля"

# Батчевый пинг: тонкий прогресс-бар и постепенные обновления вместо одного ожидания.
assert "@+id/serversPingBar" in servers_layout, "Нет прогресс-бара пингов"
assert "serversPingBar.isVisible = true" in servers_code and \
    "serversPingBar.isVisible = false" in servers_code, \
    "Прогресс пингов показывается на время замера и прячется в finally"
assert "onProgress" in helper_code, \
    "TunnelUi.pingAllNodes должен прокидывать колбэк прогресса"
assert "state.applyDelays(batch)" in servers_code, \
    "Результаты пингов должны применяться пачками"

# Компактная шапка: три TonalButton с векторными иконками и короткими подписями.
for button_id, icon in (
    ("pingButton", "@drawable/ic_speed"),
    ("geminiScanButton", "@drawable/ic_sparkle"),
    ("refreshBaseButton", "@drawable/ic_refresh"),
):
    assert f"@+id/{button_id}" in servers_layout, f"Нет кнопки {button_id}"
    assert f'app:icon="{icon}"' in servers_layout, f"У {button_id} нет иконки {icon}"
assert 'app:cornerRadius="14dp"' in servers_layout, "Кнопки шапки скругляются на 14dp"
assert 'app:iconSize="18dp"' in servers_layout and 'app:iconPadding="6dp"' in servers_layout, \
    "Иконки кнопок шапки — 18dp с отступом 6dp"

# Счётчики в чипах: чистая модель + подписи из фрагмента.
picker_model_code = read_text(f"{BASE}/ServerPickerModel.kt")
assert "data class FilterCounts(" in picker_model_code, "Нет модели FilterCounts"
assert "fun filterCounts(rows: List<Row>): FilterCounts" in picker_model_code, \
    "Нет подсчёта счётчиков фильтров"
assert "ServerPickerModel.filterCounts(rows)" in servers_code, \
    "Чипы фильтров не получают счётчики"
for chip_label in ("Все · ", "Gemini · ", "Избранные · ", "<150 мс · ", "Скрытые · "):
    assert chip_label in servers_code, f"Нет подписи чипа со счётчиком «{chip_label}»"
assert "fun updateFilterChips(counts: ServerPickerModel.FilterCounts?)" in servers_code, \
    "Нет updateFilterChips для подписей чипов"
assert "updateFilterChips(null)" in servers_code, \
    "При выключенном VPN чипы должны сбрасываться к базовым подписям"
assert "Показано $visible из ${summary.total}" in servers_code, \
    "Сводка должна оставаться одной аккуратной строкой"

# Сортировка списка: компактная кнопка-цикл рядом со сводкой и три режима в модели.
assert "@+id/sortButton" in servers_layout, "Нет кнопки сортировки рядом со сводкой"
assert "enum class SortMode { SMART, PING, COUNTRY }" in picker_model_code, \
    "Нет режимов сортировки в ServerPickerModel"
assert "sortMode: SortMode = SortMode.SMART" in picker_model_code, \
    "SMART должен оставаться режимом сортировки по умолчанию"
assert "sortMode: ServerPickerModel.SortMode = ServerPickerModel.SortMode.SMART" in \
    read_text(f"{BASE}/ServerPickerState.kt"), \
    "ServerPickerState.rows должен принимать sortMode с дефолтом SMART"
assert "private fun cycleSortMode()" in servers_code, "Кнопка сортировки не переключает режим"
for sort_label in ("Умная", "По пингу", "По стране"):
    assert sort_label in servers_code, f"Нет подписи сортировки «{sort_label}»"

# Отмена действий: скрытие узла и снятие звезды откатываются из Snackbar.
assert "Snackbar.make(" in servers_code, \
    "Скрытие/снятие звезды должно откатываться через Snackbar"
assert '.setAction("Отменить")' in servers_code, "У Snackbar нет кнопки «Отменить»"
assert "private fun restoreSelection(" in servers_code, \
    "«Отменить» должен возвращать избранное и чёрный список"
# Сообщения для пользователя — без эмодзи: смысл несут иконки и цвет плашки.
assert "🙈 Скрыт" not in servers_code and "⭐ Добавлено" not in servers_code, \
    "Сообщения списка серверов больше не начинаются с эмодзи"
assert "· найдено ${snapshot.scanOk}" in servers_code, \
    "Прогресс скана Gemini пишется без эмодзи"

# Плашка статуса: чистая функция badgeStyle + цвета из палитры (обе темы).
assert "fun badgeStyle(row: ServerPickerModel.Row)" in adapter_code, \
    "Нет ServerAdapter.badgeStyle для unit-тестов"
assert "favorite_active" in colors_xml and "favorite_active" in night_colors_xml, \
    "Цвет активной звезды должен быть в обеих палитрах"
assert "R.color.state_running_container" in adapter_code and \
    "R.color.state_blocked_container" in adapter_code and \
    "R.color.state_stopped_container" in adapter_code, \
    "Плашка статуса должна использовать контейнеры state_*"
assert "ViewCompat.setBackgroundTintList(" in adapter_code, \
    "Фон плашки красится через setBackgroundTintList"
assert "binding.rowTag.text = row.name" in adapter_code, \
    "Тег узла выводится в rowTag"
assert "R.drawable.ic_star_border" in adapter_code and \
    "R.drawable.ic_star" in adapter_code, \
    "Звезда избранного должна менять залитую/контурную иконку"

# Шторка действий по серверу: шапка, разделитель и четыре строки.
for view_id in (
    "sheetFlag",
    "sheetTitle",
    "sheetSubtitle",
    "actionConnect",
    "actionConnectTitle",
    "actionFavorite",
    "actionFavoriteIcon",
    "actionFavoriteTitle",
    "actionTrust",
    "actionBlacklist",
    "actionBlacklistIcon",
    "actionBlacklistTitle",
):
    assert f"@+id/{view_id}" in bottom_sheet_layout, \
        f"В bottom_sheet_server_actions.xml нет {view_id}"
assert "BottomSheetDragHandleView" in bottom_sheet_layout, "У шторки нет drag handle"
assert "MaterialDivider" in bottom_sheet_layout, "В шторке нет разделителя"
assert 'android:minHeight="52dp"' in bottom_sheet_layout, \
    "Строки шторки должны быть не ниже 52dp"
assert "private fun showServerActionsSheet(" in servers_code, \
    "Нет шторки действий по серверу"
assert "onLongPress = ::showServerActionsSheet" in servers_code, \
    "Долгое нажатие/«⋮» должны открывать шторку"
assert "actionsSheet?.dismiss()" in servers_code, "onDestroyView не закрывает шторку"
assert "R.drawable.ic_visibility_off" in servers_code and \
    "R.drawable.ic_visibility" in servers_code, \
    "Строка «Скрыть/Вернуть в автовыбор» должна менять иконку"
assert "Доверять для Gemini (30 дней)" in bottom_sheet_layout, \
    "Нет строки «Доверять для Gemini (30 дней)»"


# Хаптика: лёгкий тик на переключениях и подтверждение основного действия.
assert "fun hapticTap(view: View)" in helper_code, "Нет TunnelUi.hapticTap"
assert "fun hapticConfirm(view: View)" in helper_code, "Нет TunnelUi.hapticConfirm"
assert "HapticFeedbackConstants.CLOCK_TICK" in helper_code, \
    "Лёгкий отклик должен идти через CLOCK_TICK"
assert "HapticFeedbackConstants.CONFIRM" in helper_code, \
    "Подтверждение действия должно идти через CONFIRM"
assert "TunnelUi.hapticConfirm(" in home_code, \
    "Вкл/Выкл VPN и «Доверять» должны давать тактильный отклик"
assert "TunnelUi.hapticTap(" in adapter_code, \
    "Строки списка серверов должны давать тактильный отклик"
assert "HapticFeedbackConstants.LONG_PRESS" in adapter_code, \
    "Долгое нажатие (чёрный список) должно давать отклик LONG_PRESS"
assert "TunnelUi.hapticTap(" in app_adapter_code, \
    "Выбор приложения должен давать тактильный отклик"

# Карточка ярлыка Gemini — как нативный Bottom Sheet (28dp, поверхность, обводка).
assert 'app:cardCornerRadius="28dp"' in gemini_layout, \
    "Карточка ярлыка Gemini должна быть скруглена на 28dp"
assert 'app:cardBackgroundColor="?attr/colorSurfaceContainerHigh"' in gemini_layout, \
    "Фон карточки Gemini должен быть ?attr/colorSurfaceContainerHigh"
assert 'app:strokeColor="?attr/colorOutlineVariant"' in gemini_layout, \
    "У карточки Gemini нет обводки ?attr/colorOutlineVariant"
assert 'app:strokeWidth="1dp"' in gemini_layout, "Обводка карточки Gemini — 1dp"
assert "@drawable/ic_tunnel" in gemini_layout, \
    "Рядом с заголовком нет иконки ic_tunnel"
assert 'style="@style/Widget.Material3.Button.TextButton"' in gemini_layout, \
    "«Отмена» должна быть TextButton"
assert 'style="@style/Widget.Material3.Button.TonalButton"' in gemini_layout, \
    "«Открыть сейчас» должна быть TonalButton"
for view_id in ("geminiStatus", "geminiProgress", "geminiCancel", "geminiOpenNow"):
    assert f"@+id/{view_id}" in gemini_layout, f"В ярлыке Gemini нет {view_id}"
assert "animateCardIn()" in launcher_code, "Карточка Gemini появляется без анимации"
assert "savedInstanceState == null" in launcher_code, \
    "Анимация должна играть только при первом создании Activity"
assert "DecelerateInterpolator" in launcher_code, \
    "Появление карточки должно идти с DecelerateInterpolator"
assert "CARD_ANIMATION_MS = 220L" in launcher_code, "Длительность появления — 220 мс"

# --- UI-блок 4: настройки на сегментированных кнопках и шторка выбора приложений ---
def assert_element_tag(layout_text, view_id, tag, layout_name):
    """Тег элемента с данным id: id сохранили, а класс могли подменить незаметно."""
    marker = f'android:id="@+id/{view_id}"'
    start = layout_text.find(marker)
    assert start >= 0, f"В {layout_name} нет {view_id}"
    tag_start = layout_text.rfind("<", 0, start)
    element = layout_text[tag_start:start]
    assert tag in element, \
        f"{layout_name}: {view_id} должен быть {tag}, а не {element.strip()}"


# Карточки настроек: единый ритм M3 — 20dp, поверхность и обводка вместо тени.
for card_attr in (
    'app:cardCornerRadius="20dp"',
    'app:cardElevation="0dp"',
    'app:cardBackgroundColor="?attr/colorSurfaceContainer"',
    'app:strokeColor="?attr/colorOutlineVariant"',
    'app:strokeWidth="1dp"',
):
    assert card_attr in settings_layout, f"Карточки настроек: нет {card_attr}"
assert settings_layout.count('app:cardCornerRadius="20dp"') >= 6, \
    "Все шесть карточек настроек должны быть скруглены на 20dp"
assert 'android:padding="16dp"' in settings_layout, \
    "Внутренние отступы карточек настроек — 16dp"

# Вертикальные RadioGroup заменены сегментированными MaterialButtonToggleGroup.
assert "<RadioGroup" not in settings_layout, \
    "Вертикальные RadioGroup должны быть заменены MaterialButtonToggleGroup"
assert settings_layout.count(
    "<com.google.android.material.button.MaterialButtonToggleGroup"
) == 3, "Все три переключателя — MaterialButtonToggleGroup"
for group_id in ("modeGroup", "splitModeGroup", "stopModeGroup"):
    assert_element_tag(
        settings_layout, group_id,
        "com.google.android.material.button.MaterialButtonToggleGroup",
        "fragment_settings.xml"
    )
assert settings_layout.count('app:singleSelection="true"') >= 3 and \
    settings_layout.count('app:selectionRequired="true"') >= 3, \
    "Группы кнопок: singleSelection + selectionRequired"
for button_id in (
    "rbBuiltin", "rbV2rayNg", "rbSmartDns",
    "rbSplitInclude", "rbSplitExclude",
    "rbStopScreenOff", "rbStopIdle", "rbStopManual",
):
    assert_element_tag(
        settings_layout, button_id,
        "com.google.android.material.button.MaterialButton",
        "fragment_settings.xml"
    )
assert settings_layout.count('style="?attr/materialButtonOutlinedStyle"') == 8, \
    "У каждой из восьми кнопок групп — outlined-стиль"
for short_label in ("Встроенный", "v2rayNG", "Smart DNS",
                    "Только выбранные", "Кроме выбранных",
                    "Экран", "Простой", "Вручную"):
    assert f'android:text="{short_label}"' in settings_layout, \
        f"Нет подписи кнопки «{short_label}»"

# Подсказка под группой автоотключения: короткие подписи кнопок читались бы двояко.
hint_start = settings_layout.find("@+id/stopModeHint")
assert hint_start >= 0, "Нет подсказки stopModeHint"
stop_hint_element = settings_layout[hint_start:settings_layout.find("/>", hint_start)]
assert 'android:textSize="12sp"' in stop_hint_element, "Подсказка режима — 12sp"
assert 'android:textColor="?attr/colorOnSurfaceVariant"' in stop_hint_element, \
    "Подсказка режима — ?attr/colorOnSurfaceVariant"
assert 'android:layout_marginTop="6dp"' in stop_hint_element, \
    "Отступ подсказки режима — 6dp"

# CheckBox заменены на MaterialSwitch, id сохранены.
for switch_id in ("adBlockCheckBox", "pinNodeCheckBox", "dynamicColorsSwitch",
                  "bypassLocalDomainsSwitch", "autoMonitorSwitch",
                  "smartDnsBlockQuicSwitch"):
    assert_element_tag(
        settings_layout, switch_id,
        "com.google.android.material.materialswitch.MaterialSwitch",
        "fragment_settings.xml"
    )
assert "com.google.android.material.checkbox.MaterialCheckBox" not in settings_layout, \
    "Галочки в настройках должны быть заменены MaterialSwitch"
assert settings_layout.count(
    "com.google.android.material.materialswitch.MaterialSwitch"
) == 6, ("Шесть нативных переключателей — закрепление, реклама, Material You, "
         "локальные сайты, автозапуск по приложениям и блокировка QUIC в Smart DNS")
assert "com.google.android.material.divider.MaterialDivider" in settings_layout, \
    "Между строками переключателей нужен MaterialDivider"
for switch_attr in ('android:minHeight="48dp"', 'android:textSize="14sp"'):
    assert switch_attr in settings_layout, f"У MaterialSwitch нет {switch_attr}"

# Поле подписок — в TextInputLayout с мягким скруглением, текст — моноширинный.
assert 'app:boxCornerRadiusTopStart="14dp"' in settings_layout, \
    "У поля подписок нет скругления 14dp"
assert_element_tag(
    settings_layout, "proxyInput",
    "com.google.android.material.textfield.TextInputEditText",
    "fragment_settings.xml"
)
assert 'android:fontFamily="monospace"' in settings_layout, "Поле подписок — моноширинное"
assert 'android:minLines="3"' in settings_layout and 'android:maxLines="6"' in settings_layout, \
    "Поле подписок: от 3 до 6 строк"
assert 'android:textSize="13sp"' in settings_layout, "Поле подписок — 13sp"

# Кнопки действий: векторные иконки 18dp и единое скругление 14dp.
for button_id, icon in (
    ("pickAppsButton", "@drawable/ic_apps"),
    ("pasteButton", "@drawable/ic_content_paste"),
    ("backupButton", "@drawable/ic_backup"),
    ("logsButton", "@drawable/ic_article"),
):
    button_start = settings_layout.find(f"@+id/{button_id}")
    assert button_start >= 0, f"Нет кнопки {button_id}"
    button_element = settings_layout[button_start:settings_layout.find("/>", button_start)]
    assert f'app:icon="{icon}"' in button_element, f"У {button_id} нет иконки {icon}"
    assert 'app:iconSize="18dp"' in button_element, f"У {button_id} иконка не 18dp"
assert 'app:cornerRadius="14dp"' in settings_layout, "Кнопки скруглены на 14dp"

# Пять новых векторных иконок: 24×24dp, цвет — только tint.
for icon_name in ("ic_apps", "ic_content_paste", "ic_security", "ic_backup", "ic_article"):
    icon_path = f"app/src/main/res/drawable/{icon_name}.xml"
    assert os.path.exists(icon_path), f"Нет иконки {icon_name}.xml"
    icon_code = read_text(icon_path)
    assert 'android:width="24dp"' in icon_code and 'android:height="24dp"' in icon_code, \
        f"{icon_name}.xml должен быть 24×24dp"
    assert 'android:fillColor="#FF000000"' in icon_code, \
        f"{icon_name}.xml: цвет задаётся tint'ом, внутри вектора — #FF000000"

# Слушатели и синхронизация — под MaterialButtonToggleGroup.
for group in ("modeGroup", "splitModeGroup", "stopModeGroup"):
    assert f"binding.{group}.addOnButtonCheckedListener" in settings_code, \
        f"{group}: нет addOnButtonCheckedListener"
    assert f"binding.{group}.setOnCheckedChangeListener" not in settings_code, \
        f"{group} больше не RadioGroup: setOnCheckedChangeListener не нужен"
    assert f"binding.{group}.check(" in settings_code, \
        f"{group}: выбор выставляется через check(id), а не isChecked"
for sync_fun in ("private fun syncModeButtons()", "private fun syncSplitModeButtons()",
                 "private fun syncStopModeButtons()"):
    assert sync_fun in settings_code, f"Нет {sync_fun}"
for legacy_check in ("binding.rbV2rayNg.isChecked", "binding.rbBuiltin.isChecked",
                     "binding.rbSplitExclude.isChecked", "binding.rbSplitInclude.isChecked",
                     "binding.rbStopIdle.isChecked", "binding.rbStopManual.isChecked",
                     "binding.rbStopScreenOff.isChecked"):
    assert legacy_check not in settings_code, \
        f"Кнопки группы не переключаются вручную: {legacy_check}"
assert "private fun updateStopModeHint(mode: String)" in settings_code, \
    "Нет подсказки выбранного режима автоотключения"
for hint_text in ("Отключится через 3 минуты без трафика",
                  "Работает, пока не выключите вручную",
                  "Отключится через 60 сек после выключения экрана"):
    assert hint_text in settings_code, f"Подсказка режима не знает «{hint_text}»"
import_backup_body = settings_code.split("private fun importBackup(")[1]
assert "syncModeButtons()" in import_backup_body, \
    "Импорт бэкапа не синхронизирует переключатель движка"

# Тактильный отклик у нативных переключателей.
for switch_name in ("adBlockCheckBox", "pinNodeCheckBox", "bypassLocalDomainsSwitch",
                    "smartDnsBlockQuicSwitch"):
    switch_listener = settings_code.split(
        f"binding.{switch_name}.setOnCheckedChangeListener"
    )[1][:400]
    assert "TunnelUi.hapticTap(buttonView)" in switch_listener, \
        f"{switch_name}: переключатель должен давать лёгкий отклик"

# «Вставить JSON»: TextInputLayout с рамкой + моноширинный TextInputEditText.
paste_body = settings_code.split("private fun showPasteBackupDialog()")[1].split(
    "private fun clipboardText()")[0]
for paste_marker in (
    "TextInputLayout(requireContext())",
    "TextInputLayout.BOX_BACKGROUND_OUTLINE",
    "setBoxCornerRadii(",
    "TextInputEditText(requireContext())",
    "Typeface.MONOSPACE",
    "Gravity.TOP or Gravity.START",
    "dialogContent(input)",
):
    assert paste_marker in paste_body, f"В диалоге «Вставить JSON» нет {paste_marker}"

# Выбор приложений — нативная нижняя шторка вместо ручного размера окна.
assert "class AppPickerDialogFragment : BottomSheetDialogFragment()" in app_picker_code, \
    "Выбор приложений должен быть BottomSheetDialogFragment"
assert "BottomSheetBehavior.from(sheet)" in app_picker_code, \
    "Шторка не настраивается через BottomSheetBehavior"
for behavior in ("BottomSheetBehavior.STATE_EXPANDED", "skipCollapsed = true",
                 "isDraggable = true"):
    assert behavior in app_picker_code, f"У шторки нет {behavior}"
assert "window.setLayout(" not in app_picker_code, \
    "Ручной window.setLayout для шторки больше не нужен"
assert "com.google.android.material.R.id.design_bottom_sheet" in app_picker_code, \
    "Высота шторки задаётся у design_bottom_sheet"
for preset_fun in ("private fun applyPreset(", "private fun resetSelection()"):
    preset_body = app_picker_code.split(preset_fun)[1][:700]
    assert "TunnelUi.hapticTap(" in preset_body, \
        f"{preset_fun}: пресет должен давать тактильный отклик"

# Layout шторки: drag handle, шапка с «Готово», поиск с очисткой, прокрутка списка.
assert "com.google.android.material.bottomsheet.BottomSheetDragHandleView" in picker_layout_new, \
    "У шторки нет drag handle"
assert "@+id/appsDone" in picker_layout_new and 'android:text="Готово"' in picker_layout_new, \
    "В шапке шторки нет кнопки «Готово»"
assert 'app:endIconMode="clear_text"' in picker_layout_new, \
    "У поиска нет кнопки очистки (clear_text)"
assert "HorizontalScrollView" in picker_layout_new and \
    'app:singleLine="true"' in picker_layout_new, \
    "Чипы-пресеты — одна строка с горизонтальным скроллом"
assert 'android:clipToPadding="false"' in picker_layout_new and \
    'android:paddingBottom="16dp"' in picker_layout_new and \
    'android:nestedScrollingEnabled="true"' in picker_layout_new, \
    "appsList прокручивается под низ с отступом 16dp"

# Строка приложения — карточка с подсветкой выбранного (как в ServerAdapter).
assert "@+id/appCard" in item_app_layout, "В item_app.xml нет карточки appCard"
for app_card_attr in ('app:cardCornerRadius="14dp"', 'app:cardElevation="0dp"',
                      'android:layout_marginBottom="6dp"', 'android:clickable="true"',
                      'android:focusable="true"'):
    assert app_card_attr in item_app_layout, f"Карточка приложения: нет {app_card_attr}"
assert 'android:layout_width="40dp"' in item_app_layout and \
    'android:layout_height="40dp"' in item_app_layout, "Иконка приложения — 40×40dp"
assert 'android:fontFamily="monospace"' in item_app_layout, "Пакет — моноширинный"
assert "com.google.android.material.checkbox.MaterialCheckBox" in item_app_layout, \
    "Галочка выбора должна быть MaterialCheckBox"
assert "R.color.state_running_container" in app_adapter_code and \
    "R.color.state_running" in app_adapter_code, \
    "Выбранная строка подсвечивается парой state_running_container / state_running"
assert "colorSurfaceContainer" in app_adapter_code and \
    "colorOutlineVariant" in app_adapter_code, \
    "Невыбранная строка — поверхность и обводка темы"

# Локальные настройки VS Code не должны попадать в git status.
assert ".vscode/" in read_text(".gitignore"), "В .gitignore нет .vscode/"

# --- Оформление: тема приложения и Material You ---
app_code = read_text(f"{BASE}/App.kt")
theme_code = read_text(f"{BASE}/AppThemeMode.kt")
assert "object AppThemeMode" in theme_code, "Нет чистой модели темы AppThemeMode"
for const in ('const val SYSTEM = "system"', 'const val LIGHT = "light"',
              'const val DARK = "dark"'):
    assert const in theme_code, f"В AppThemeMode нет {const}"
assert "const val DEFAULT = SYSTEM" in theme_code, "Тема по умолчанию — системная"
assert "fun normalize(raw: String?): String" in theme_code, \
    "Неизвестная тема должна нормализоваться в системную"
assert "fun applyNightMode(" in app_code and "applyNightMode(this)" in app_code, \
    "Тема не применяется при старте приложения"
for night_mode in ("AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM",
                   "AppCompatDelegate.MODE_NIGHT_NO",
                   "AppCompatDelegate.MODE_NIGHT_YES"):
    assert night_mode in app_code, f"Нет режима ночной темы {night_mode}"
assert "KEY_THEME_MODE" in prefs_code and "KEY_DYNAMIC_COLORS" in prefs_code, \
    "Prefs не хранит тему и динамические цвета"
assert "fun getThemeMode(" in prefs_code and "fun setThemeMode(" in prefs_code, \
    "Prefs не читает/не сохраняет тему"
assert "fun isDynamicColorsEnabled(" in prefs_code and \
    "fun setDynamicColorsEnabled(" in prefs_code, \
    "Prefs не читает/не сохраняет динамические цвета"
assert "DynamicColors.isDynamicColorAvailable()" in settings_code, \
    "Переключатель Material You не проверяет доступность"
assert "DynamicColors.applyToActivityIfAvailable(" in main_code, \
    "Material You не применяется в MainActivity"
assert "private fun setupThemeSelector()" in settings_code, \
    "Нет выбора темы в настройках"
assert "private fun setupDynamicColors()" in settings_code, \
    "Нет переключателя динамических цветов"
for theme_chip in ("chipThemeSystem", "chipThemeLight", "chipThemeDark"):
    assert f"@+id/{theme_chip}" in settings_layout, f"Нет чипа темы {theme_chip}"
    assert f"R.id.{theme_chip}" in settings_code, f"{theme_chip} не обрабатывается"
assert '"theme_mode"' in settings_code and '"dynamic_colors"' in settings_code, \
    "Экспорт/импорт бэкапа не сохраняет тему и динамические цвета"

# --- Контекстная доступность настроек ---
assert "private fun updateContextualAvailability()" in settings_code, \
    "Нет переключения доступности настроек под режим"
# Подписка не нужна ни v2rayNG (у него свои), ни Smart DNS (DNS без узлов).
assert "binding.subscriptionCard.isVisible = !v2ray && !smartDns" in settings_code, \
    "Подписки скрываются в v2rayNG и в режиме Smart DNS"
for card in ("optionsCard", "notificationCard", "stopModeSection"):
    assert f"binding.{card}.isVisible = !v2ray" in settings_code, \
        f"В режиме v2rayNG блок {card} должен скрываться"
assert "binding.engineOnlyHint.isVisible = v2ray || smartDns" in settings_code, \
    "В v2rayNG и Smart DNS нужен короткий поясняющий текст вместо скрытых блоков"
assert "binding.monitorDelayGroup.isEnabled = !monitorDelayInactive" in settings_code and \
    "binding.monitorDelayGroup.alpha = if (monitorDelayInactive) 0.5f else 1f" in settings_code, \
    "Чипы задержки автоотключения должны гаснуть в exclude и при выключенном автозапуске"
assert "val monitorDelayInactive = exclude || !autoMonitor" in settings_code, \
    "Задержка автоотключения не зависит от режима Split и автозапуска по приложениям"
assert "Не используется в режиме «Весь телефон, кроме выбранных»" in settings_code, \
    "Нет пояснения, почему задержка не работает в exclude"

# --- Логи: маскировка секретов, очистка и просмотрщик ---
log_sharing_code = read_text(f"{BASE}/LogSharing.kt")
assert "fun redactSecrets(text: String): String" in log_sharing_code, \
    "Нет маскировки секретов в логах"
assert "redact: Boolean = true" in log_sharing_code, \
    "Маскировка должна быть включена по умолчанию"
for marker in ("vless", "trojan", "hysteria2", "[UUID]", "pbk"):
    assert marker in log_sharing_code, f"redactSecrets не покрывает {marker}"
assert "fun clear()" in read_text(f"{BASE}/AppLog.kt"), "Нет очистки логов в AppLog"
assert "AppLog.clear()" in settings_code, "Кнопка «Очистить» не чистит логи"
assert "highlightLog(" in settings_code and "filterSevereOnly(" in settings_code, \
    "Просмотрщик логов без подсветки уровней и фильтра ошибок"
assert "scroll.fullScroll(View.FOCUS_DOWN)" in settings_code, \
    "Лог должен открываться на последних строках"
assert "Только ошибки и предупреждения" in settings_code, "Нет фильтра «только ошибки»"


# --- Часть 4: квоты по странам, докачка через прокси, локальные домены и список источников ---
quota_code = read_text(f"{BASE}/NodeQuotaSelector.kt")
assert "PER_COUNTRY_QUOTA = 12" in quota_code, "Мягкая квота на страну — 12 узлов"
assert "DEFAULT_MAX_NODES = 120" in quota_code, "Лимит узлов конфига — 120"
assert "fun <T> interleaveByCountry(" in quota_code, \
    "Нет чередования стран перед TCP-отсевом (interleaveByCountry)"
assert "fun select(" in quota_code, "Нет чистого отбора узлов по квотам"
assert "overflow" in quota_code, "Добор overflow по кругу потерян"
assert "NodeQuotaSelector.select(" in parser_code, "Парсер не применяет квоты по странам"
assert "directNodes" in parser_code and "regionalNodes" in parser_code, \
    "Прямые ключи должны собираться отдельно от узлов подписок"
assert "useLocalProxyFallback: Boolean = false" in parser_code, \
    "Нет резервной докачки через локальный прокси"
# Резервная докачка идёт своим CONNECT-туннелем: HttpURLConnection не кладёт
# Proxy-Authorization в первый CONNECT, и sing-box (`http-in`) рвёт сокет.
assert "downloadViaLocalProxy(" in parser_code and \
    "LocalProxyHttpClient.get(" in parser_code, \
    "Докачка через локальный прокси должна идти через LocalProxyHttpClient"
download_proxy_body = parser_code.split("private fun downloadViaLocalProxy(", 1)[1] \
    .split("private fun", 1)[0]
assert "proxyPassword = httpProxyPassword" in download_proxy_body and \
    "maxBodyBytes = MAX_SUBSCRIPTION_BYTES" in download_proxy_body, \
    "Докачка обязана передавать пароль http-in и лимит размера подписки"
assert "URL(urlStr).openConnection(proxy)" not in parser_code, \
    "HttpURLConnection с NetProxy больше не используется: заголовок терялся в CONNECT"

# --- Часть 12: ручной CONNECT-туннель и надёжность проб Gemini ---
# HttpURLConnection не кладёт Proxy-Authorization в первый CONNECT: sing-box
# (`http-in`) пишет «authentication failed, no Proxy-Authorization header» и рвёт
# сокет, а Android отдавал «unexpected end of stream on null». Свой клиент пишет
# CONNECT вручную и уходит в TLS только после ответа 200.
proxy_client_path = f"{BASE}/LocalProxyHttpClient.kt"
proxy_client_test_path = \
    "app/src/test/java/com/example/googleautotunnel/LocalProxyHttpClientTest.kt"
for part12_path in (proxy_client_path, proxy_client_test_path):
    assert os.path.exists(part12_path), f"Часть 12: нет {part12_path}"
proxy_client_code = read_text(proxy_client_path)
assert "import android" not in proxy_client_code, \
    "LocalProxyHttpClient должен быть без Android API (JVM-тесты)"
assert "fun get(" in proxy_client_code and "followRedirects: Boolean = true" in proxy_client_code, \
    "Нет LocalProxyHttpClient.get с поддержкой редиректов"
assert 'append("CONNECT ")' in proxy_client_code and \
    "append(LocalProxyAuth.HEADER)" in proxy_client_code, \
    "CONNECT должен нести Proxy-Authorization уже в первом запросе"
assert "readHeadBytes(" in proxy_client_code and "CONNECT_READ_LIMIT" in proxy_client_code, \
    "Ответ прокси на CONNECT читается побайтово (после заголовков уже может идти TLS)"
assert "SSLFactory" not in proxy_client_code and "SSLSocketFactory.getDefault()" in proxy_client_code, \
    "После CONNECT сокет оборачивается в SSLSocket штатной фабрикой"
assert "SNIHostName(" in proxy_client_code and \
    "getDefaultHostnameVerifier().verify(" in proxy_client_code, \
    "TLS-проба обязана выставлять SNI и проверять сертификат"
assert "Transfer-Encoding" in proxy_client_code and "decodeChunked(" in proxy_client_code, \
    "chunked-ответы должны раскодироваться"
assert "HTTP 407" in proxy_client_code, "407 от прокси обязан быть IOException, а не телом"
assert '"Connection: close"' in proxy_client_code or "Connection: close" in proxy_client_code, \
    "Соединение закрывается после ответа"
# Сканер проб и резервная докачка ходят только через свой клиент.
assert "LocalProxyHttpClient.get(" in gemini_scanner_code and \
    "openConnection(proxy)" not in gemini_scanner_code and \
    "NetProxy" not in gemini_scanner_code, \
    "GeminiScanner должен ходить через LocalProxyHttpClient, а не HttpURLConnection"
assert "private fun fetchGeminiVerdict(" in gemini_scanner_code and \
    "followRedirects = false" in gemini_scanner_code.split("private fun fetchGeminiVerdict(", 1)[1][:900], \
    "fetchGeminiVerdict обязан видеть 3xx и Location (followRedirects = false)"
assert "val error = describeProxyError(e, url)" in gemini_scanner_code, \
    "Ошибка пробы Gemini должна возвращаться локально, без общего lastProbeError"
assert '"HTTP 407 (прокси-авторизация)"' in gemini_scanner_code, \
    "407 должен называться понятной причиной, а не «unexpected end of stream»"
assert 'val error = "Gemini HTTP $code"' in gemini_scanner_code, \
    "403/429/5xx должны попадать в локальную ошибку пробы"
assert "private var lastProbeError" not in gemini_scanner_code, \
    "Общее поле lastProbeError давало гонку между health-watch и ручным сканом"
# Стабильность проб: прогрев, таймауты и порог неудач.
for const_line in (
    "private const val PROBE_WARMUP_DELAY_MS = 80L",
    "private const val COUNTRY_PROBE_TIMEOUT_MS = 6_000",
    "private const val PAGE_PROBE_TIMEOUT_MS = 7_000",
    "private const val MAX_PROBE_FAILURES = 8",
):
    assert const_line in gemini_scanner_code, f"GeminiScanner: нет {const_line}"
assert "val failureLimit = if (sweepAll) Int.MAX_VALUE else MAX_PROBE_FAILURES" in \
    gemini_scanner_code, \
    "Полный проход не должен обрываться из-за нескольких неудачных узлов подряд"
assert "ensureLocalProxyAuth()" in gemini_scanner_code and \
    "installLocalProxyAuth()" in gemini_scanner_code and \
    "geminiScanner.installLocalProxyAuth()" in service, \
    "Авторизация локального прокси включается до первых проб"
assert "alignLocalProxyPassword(configJson)" in service and \
    "SubscriptionParser.ensureLocalProxyPassword(" in service, \
    "Пароль http-in в конфиге (включая старый кэш) синхронизируется с настройками"
assert "fun ensureLocalProxyPassword(" in parser_code and \
    "fun localProxyPasswordOf(" in parser_code, \
    "Нет сверки/исправления пароля http-in в готовом конфиге"
# Показ реальной страны из кэша вместо «Европа».
assert "val countryCode: String? = null" in picker_model_code, \
    "ServerPickerModel.Row должен нести реальную страну из кэша"
assert "countryCode = state.country" in picker_model_code, \
    "Строка списка обязана заполнять countryCode из NodeStatusView.State"
assert "row.countryCode" in adapter_code and \
    "GeminiRegions.flagOf(countryCode)" in adapter_code and \
    '"Страна не определена"' in adapter_code, \
    "ServerAdapter должен показывать реальную страну, а EU — «Страна не определена»"
assert "snapshot.countryCode" in home_code, \
    "Главная должна брать реальную страну из снимка TunnelState"

route_code = read_text(f"{BASE}/ConfigRoutePatcher.kt")
assert 'val LOCAL_DOMAIN_SUFFIXES = listOf(".ru", ".by", ".su", ".xn--p1ai")' in route_code, \
    "Список локальных суффиксов потерян"
assert "fun patchLocalDomains(configJson: String, bypassLocalDomains: Boolean): String" in route_code, \
    "Нет идемпотентной правки локальных доменов"
assert "ip_is_private" in route_code, \
    "Правило локальных доменов ставится рядом с ip_is_private"
assert "ConfigRoutePatcher.patchLocalDomains(" in service, \
    "Сервис не применяет обход локальных доменов при сборке конфига"
assert "isBypassLocalDomainsActive()" in service, \
    "Обход локальных доменов должен зависеть от Split EXCLUDE и галочки"

assert "const val KEY_BYPASS_LOCAL_DOMAINS" in prefs_code, \
    "В Prefs нет KEY_BYPASS_LOCAL_DOMAINS"
assert "fun isBypassLocalDomains(" in prefs_code and \
    "fun setBypassLocalDomains(" in prefs_code, \
    "Prefs не читает/не сохраняет обход локальных доменов"
assert "binding.bypassLocalDomainsSwitch.isVisible = !v2ray && !smartDns && exclude" in \
    settings_code, \
    "Переключатель локальных сайтов виден только во встроенном VPN и EXCLUDE"
assert "setupBypassLocalDomainsSwitch()" in settings_code, \
    "Нет обработчика переключателя локальных сайтов"
assert 'put("bypass_local_domains"' in settings_code and \
    'obj.has("bypass_local_domains")' in settings_code, \
    "Обход локальных доменов должен попадать в бэкап и восстанавливаться"

assert "const val ACTION_REFRESH_SUBSCRIPTION" in service, \
    "В TunnelVpnService нет ACTION_REFRESH_SUBSCRIPTION"
assert "ACTION_REFRESH_SUBSCRIPTION ->" in service, \
    "ACTION_REFRESH_SUBSCRIPTION не обрабатывается в onStartCommand"
assert "private fun refreshSubscriptionInBackground()" in service, \
    "Нет безопасного обновления базы при работающем VPN"
assert "useLocalProxyFallback = true" in service, \
    "Обновление базы должно пробовать локальный прокси"
assert "TunnelVpnService.ACTION_REFRESH_SUBSCRIPTION" in helper_code, \
    "Кнопка «Обновить базу» не отправляет ACTION_REFRESH_SUBSCRIPTION"
assert "fun refreshNodeBase(context: Context): Boolean" in helper_code, \
    "refreshNodeBase должен сообщать, что обновление идёт в фоне"
assert "if (refreshing) return@setOnClickListener" in servers_code, \
    "Список серверов нельзя стирать, пока идёт фоновое обновление"

formatter_code = read_text(f"{BASE}/SubscriptionSourceFormatter.kt")
assert "data class SourceItem(" in formatter_code, "Нет модели строки источника"
assert "fun format(raw: String): SourceItem" in formatter_code, \
    "Нет форматирования источника подписки"
assert "SubscriptionSourceFormatter.format(" in settings_code, \
    "Список источников не использует SubscriptionSourceFormatter"
assert "private fun showAddSourceDialog()" in settings_code, \
    "Нет диалога «Добавить источник»"
assert "private fun renderSourcesList()" in settings_code, \
    "Список источников не перерисовывается"
assert "SubscriptionParser.extractSources(" in settings_code, \
    "Ручной ввод источника не проверяется парсером"
assert 'Snackbar.make(binding.root, "Источник удалён"' in settings_code, \
    "Удаление источника должно предлагать «Отменить»"
assert 'android:visibility="gone"' in settings_layout, \
    "Многострочное поле подписок по умолчанию скрыто (список источников)"
assert "Локальные сайты напрямую" in settings_layout, \
    "Нет переключателя «Локальные сайты напрямую (.ru, .by)»"

# --- Часть 5: батарея, watchdog связности, автообновление и опциональные Спецвозможности ---
# urltest больше не пингует узлы каждые 3 минуты: при выбранном сервере группа `auto`
# не используется, поэтому интервал 10 минут и сон после 30 минут простоя.
# idle_timeout МЕНЬШЕ interval (было 5m < 10m) — это ошибка sing-box v1.11.15
# `initialize outbound`: туннель не поднимался вообще.
assert 'put("interval", "10m")' in parser_code, \
    "urltest должен пинговать узлы раз в 10 минут (экономия батареи)"
assert 'put("idle_timeout", "30m")' in parser_code, \
    "urltest: idle_timeout не может быть меньше interval (30m >= 10m)"
assert 'put("idle_timeout", "5m")' not in parser_code, \
    "idle_timeout 5m < interval 10m ломал запуск sing-box (`initialize outbound`)"
assert 'put("interval", "3m")' not in parser_code, \
    "Прежний интервал 3m у urltest больше не нужен"
urltest_block = parser_code.split('put("type", "urltest")', 1)[1].split(
    "tolerance", 1
)[0]
urltest_interval = int(
    urltest_block.split('put("interval", "', 1)[1].split('")', 1)[0].rstrip("m")
)
urltest_idle = int(
    urltest_block.split('put("idle_timeout", "', 1)[1].split('")', 1)[0].rstrip("m")
)
assert urltest_idle >= urltest_interval, \
    "idle_timeout обязан быть >= interval, иначе sing-box отвергает конфиг"

parser_test_code = read_text("app/src/test/java/com/example/googleautotunnel/SubscriptionParserTest.kt")
assert 'assertEquals("10m", urltest.getString("interval"))' in parser_test_code and \
    'assertEquals("30m", urltest.getString("idle_timeout"))' in parser_test_code, \
    "Тест парсера должен проверять interval/idle_timeout у urltest"
assert "fun urltestIdleTimeoutIsNotShorterThanInterval(" in parser_test_code and \
    "idleTimeout >= interval" in parser_test_code, \
    "Нет теста на соотношение idle_timeout >= interval"

# --- Строгая валидация узлов: мусорный ключ из подписки не должен ронять конфиг ---
# Ошибка `initialize outbound` в sing-box v1.11.15 появляется уже после разбора JSON,
# поэтому невалидные узлы отбрасываются на этапе парсинга, а не сборки конфига.
assert "private val UUID_REGEX = Regex(" in parser_code and \
    "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}" \
    in parser_code, \
    "Нет строгой проверки UUID узлов (8-4-4-4-12)"
assert "private fun isValidUuid(raw: String): Boolean" in parser_code, \
    "Нет isValidUuid для VLESS/VMess/TUIC"
assert "if (!isValidUuid(link.userInfo)) return null" in parser_code, \
    "VLESS с битым UUID должен отбрасываться на разборе"
assert "if (!isValidUuid(uuid)) return null" in parser_code, \
    "VMess/TUIC с битым UUID должны отбрасываться на разборе"
assert 'private const val REALITY_SECURITY = "reality"' in parser_code and \
    'private const val TLS_SECURITY = "tls"' in parser_code, \
    "security=tls/reality должны быть константами, а не магическими строками"
vless_parse_body = parser_code.split("private fun parseVlessUri(", 1)[1] \
    .split("private fun parseQuery(", 1)[0]
assert "security == REALITY_SECURITY" in vless_parse_body and \
    "isValidRealityKey(publicKey)" in vless_parse_body and \
    "isValidRealityShortId(shortId)" in vless_parse_body, \
    "VLESS-Reality без валидного pbk/sid должен отбрасываться"
trojan_parse_body = parser_code.split("private fun parseTrojanUri(", 1)[1] \
    .split("// --- ss://", 1)[0]
assert "REALITY_SECURITY" in trojan_parse_body and \
    "isValidRealityKey(" in trojan_parse_body and \
    "isValidRealityShortId(" in trojan_parse_body, \
    "Trojan-Reality должен проверять pbk/sid"
trojan_builder_body = parser_code.split("private fun buildTrojanOutbound(", 1)[1] \
    .split("private fun buildShadowsocksOutbound(", 1)[0]
assert 'put("reality", JSONObject()' in trojan_builder_body and \
    'put("public_key", uri.publicKey.trim())' in trojan_builder_body, \
    "Trojan-Reality не собирает блок reality"
# flow переносится только на tcp+tls/reality (иначе sing-box отвергает outbound).
assert 'uri.flow in validFlows && tlsEnabled && uri.type == "tcp"' in parser_code, \
    "flow (vision) должен переноситься только на tcp + tls/reality"
assert "private val supportedTuicAlpns = setOf(\"h3\", \"h2\", \"http/1.1\")" in parser_code, \
    "ALPN TUIC должен быть ограничен значениями sing-box v1.11.15"
tuic_parse_body = parser_code.split("private fun parseTuicUri(", 1)[1] \
    .split("private fun alpnOf(", 1)[0]
assert "password.isBlank()" in tuic_parse_body, \
    "TUIC без пароля не должен попадать в конфиг"
assert "serverName.isBlank()" in tuic_parse_body, \
    "У TUIC должен быть непустой tls.server_name"
assert "alterId.coerceIn(0, 65535)" in parser_code, \
    "Мусорный alter_id у VMess должен ограничиваться диапазоном"

# Watchdog связности: чистая логика без Android API, чтобы её покрывали JVM-тесты.
watchdog_path = f"{BASE}/ConnectivityWatchdog.kt"
assert os.path.exists(watchdog_path), "Нет ConnectivityWatchdog.kt"
watchdog_code = read_text(watchdog_path)
for const in ("const val FAILURE_THRESHOLD = 3", "const val SWITCH_COOLDOWN_MS = 45_000L"):
    assert const in watchdog_code, f"В ConnectivityWatchdog нет {const}"
assert "enum class Decision" in watchdog_code and "SWITCH_NODE" in watchdog_code, \
    "Watchdog должен возвращать KEEP / SWITCH_NODE"
assert "fun onProbeResult(" in watchdog_code, "Нет пробы ConnectivityWatchdog.onProbeResult"
assert "hasPhysicalInternet: Boolean" in watchdog_code and "scanActive: Boolean" in watchdog_code, \
    "Watchdog должен знать про физический интернет и скан Gemini"
assert "fun reset()" in watchdog_code, "Нет ConnectivityWatchdog.reset"
assert "import android" not in watchdog_code, \
    "ConnectivityWatchdog должен быть без Android API (иначе не проверить на JVM)"

assert "private val watchdog = ConnectivityWatchdog()" in service, \
    "TunnelVpnService не держит watchdog связности"
assert "watchdog.onProbeResult(" in service, "Сервис не сообщает watchdog результат пробы"
assert "ConnectivityWatchdog.Decision.SWITCH_NODE" in service, \
    "Watchdog не переключает узел при стабильных сбоях"
assert "private const val WATCHDOG_INTERVAL_MS" in service, \
    "Проба связности должна быть редкой (не чаще раза в 20-30 сек)"
assert service.count("watchdog.reset()") >= 4, \
    "watchdog.reset() нужен при остановке туннеля, смене сети и ручном выборе узла"

# Политика автообновления выгоревших подписок.
policy_path = f"{BASE}/SubscriptionHealthPolicy.kt"
assert os.path.exists(policy_path), "Нет SubscriptionHealthPolicy.kt"
policy_code = read_text(policy_path)
for const in ("const val MIN_TOTAL_NODES = 10", "const val MIN_ALIVE_NODES = 4",
              "const val AUTO_REFRESH_COOLDOWN_MS = 6L * 60L * 60L * 1000L"):
    assert const in policy_code, f"В SubscriptionHealthPolicy нет {const}"
assert "fun shouldAutoRefresh(" in policy_code and "hasHttpSubscription: Boolean" in policy_code, \
    "Политика автообновления должна учитывать HTTP-подписку"
assert "import android" not in policy_code, \
    "SubscriptionHealthPolicy должен быть без Android API (иначе не проверить на JVM)"

assert "const val KEY_LAST_AUTO_REFRESH" in prefs_code, "В Prefs нет KEY_LAST_AUTO_REFRESH"
assert "fun getLastAutoRefreshTime(" in prefs_code and \
    "fun setLastAutoRefreshTime(" in prefs_code, \
    "Prefs не читает/не сохраняет время автообновления подписок"

auto_refresh_path = f"{BASE}/SubscriptionAutoRefresh.kt"
assert os.path.exists(auto_refresh_path), "Нет SubscriptionAutoRefresh.kt"
auto_refresh_code = read_text(auto_refresh_path)
assert "SubscriptionHealthPolicy.shouldAutoRefresh(" in auto_refresh_code, \
    "Склейка автообновления должна спрашивать политику, а не дублировать правила"
assert "TunnelVpnService.ACTION_REFRESH_SUBSCRIPTION" in auto_refresh_code, \
    "Автообновление должно идти через безопасный ACTION_REFRESH_SUBSCRIPTION"
assert "Мало живых серверов — обновляю подписки в фоне" in auto_refresh_code, \
    "Нет короткого сообщения «Мало живых серверов — обновляю подписки в фоне»"
assert "SubscriptionAutoRefresh.maybeRefresh(" in servers_code, \
    "Массовый пинг на экране серверов не проверяет выгорание подписки"
assert "SubscriptionAutoRefresh.maybeRefresh(" in gemini_scanner_code, \
    "Скан Gemini не проверяет выгорание подписки"

# «Автозапуск при открытии приложений» можно выключить: Спецвозможности становятся
# необязательными (VPN поднимают вручную, ярлыком Gemini или плиткой шторки).
assert 'const val KEY_AUTO_MONITOR_ENABLED = "auto_monitor_enabled"' in prefs_code, \
    "В Prefs нет KEY_AUTO_MONITOR_ENABLED"
assert "fun isAutoMonitorEnabled(" in prefs_code and "fun setAutoMonitorEnabled(" in prefs_code, \
    "Prefs не читает/не сохраняет переключатель автозапуска по приложениям"
assert ".getBoolean(KEY_AUTO_MONITOR_ENABLED, true)" in prefs_code, \
    "По умолчанию автозапуск должен быть включён (текущее поведение сохраняется)"

monitor_decision_code = read_text(f"{BASE}/MonitorDecision.kt")
assert "autoMonitorEnabled: Boolean = true" in monitor_decision_code, \
    "MonitorDecision.decide должен принимать autoMonitorEnabled"
assert "if (!autoMonitorEnabled)" in monitor_decision_code, \
    "Выключенный автозапуск должен вести себя как exclude (RELEASE/IGNORE)"

app_monitor_code = read_text(f"{BASE}/AppMonitorService.kt")
assert "autoMonitorEnabled = autoMonitorEnabled" in app_monitor_code, \
    "AppMonitorService не передаёт кэшированную настройку автозапуска в решение"
assert "registerOnSharedPreferenceChangeListener" in app_monitor_code and \
    "unregisterOnSharedPreferenceChangeListener" in app_monitor_code, \
    "Кэш настроек монитора должен обновляться по prefs и отписываться в onDestroy"
assert "ignoredPackages = SYSTEM_WINDOWS + packageName + keyboards" in app_monitor_code, \
    "Свой пакет добавляется в ignoredPackages динамически, без хардкода"

home_setup_code = read_text(f"{BASE}/HomeSetupState.kt")
assert "autoMonitorEnabled: Boolean = true" in home_setup_code, \
    "HomeSetupState.compute должен принимать autoMonitorEnabled"
assert "autoMonitorEnabled && !excludeSplitMode && !accessibilityEnabled" in home_setup_code, \
    "Без автозапуска карточка требований не должна просить Спецвозможности"
assert "autoMonitorEnabled = Prefs.isAutoMonitorEnabled(requireContext())" in home_code, \
    "HomeFragment не передаёт настройку автозапуска в карточку требований"

assert "@+id/autoMonitorSwitch" in settings_layout and "@+id/autoMonitorHint" in settings_layout, \
    "В настройках нет переключателя «Автозапуск при открытии приложений»"
assert 'android:text="Автозапуск при открытии приложений"' in settings_layout, \
    "Переключатель автозапуска должен называться «Автозапуск при открытии приложений»"
assert "нужны Спецвозможности" in settings_layout, \
    "Подсказка автозапуска не объясняет, что нужны Спецвозможности"
assert "private fun setupAutoMonitorSwitch()" in settings_code and \
    "setupAutoMonitorSwitch()" in settings_code, \
    "Нет обработчика переключателя автозапуска"
assert "binding.autoMonitorSwitch.isEnabled = !exclude" in settings_code and \
    "binding.autoMonitorSwitch.alpha = if (exclude) 0.5f else 1f" in settings_code, \
    "В exclude переключатель автозапуска должен гаснуть"
assert "val accessibilityNeeded = !exclude && Prefs.isAutoMonitorEnabled(context)" in settings_code, \
    "Плашка «Спецвозможности» должна показывать «Не требуется» без автозапуска"
assert 'put("auto_monitor_enabled"' in settings_code and \
    'obj.has("auto_monitor_enabled")' in settings_code, \
    "Автозапуск по приложениям должен попадать в бэкап и восстанавливаться"

# Новые классы и тесты: у каждой части есть JVM-проверка без устройства.
for test_name in ("ConnectivityWatchdogTest", "SubscriptionHealthPolicyTest"):
    test_path = f"app/src/test/java/com/example/googleautotunnel/{test_name}.kt"
    assert os.path.exists(test_path), f"Нет {test_name}.kt"
for checked_file in ("MonitorDecisionTest", "HomeSetupStateTest", "SubscriptionParserTest"):
    assert os.path.exists(
        f"app/src/test/java/com/example/googleautotunnel/{checked_file}.kt"
    ), f"Нет {checked_file}.kt"
monitor_test_code = read_text(
    "app/src/test/java/com/example/googleautotunnel/MonitorDecisionTest.kt"
)
assert "autoMonitorEnabled = false" in monitor_test_code, \
    "MonitorDecisionTest не проверяет выключенный автозапуск"
home_setup_test_code = read_text(
    "app/src/test/java/com/example/googleautotunnel/HomeSetupStateTest.kt"
)
assert "autoMonitorEnabled = false" in home_setup_test_code, \
    "HomeSetupStateTest не проверяет выключенный автозапуск"

# --- Часть 6: транспорт httpupgrade и протоколы vmess:// / tuic:// ---
# Ядро — sing-box v1.11.15 (build-apk.yml клонирует этот тег): httpupgrade в нём есть
# нативно, TUIC — из-за with_quic, а vmess собирается обычным outbound.
assert 'private const val TRANSPORT_HTTPUPGRADE = "httpupgrade"' in parser_code, \
    "Нет константы транспорта httpupgrade"
assert "TRANSPORT_HTTPUPGRADE" in parser_code.split("SUPPORTED_TRANSPORTS", 1)[1][:160], \
    "httpupgrade должен входить в SUPPORTED_TRANSPORTS: иначе узел отбросится"
assert '"httpupgrade", "http-upgrade" -> TRANSPORT_HTTPUPGRADE' in parser_code, \
    "transportOf не нормализует httpupgrade"
assert 'put("type", "httpupgrade")' in parser_code, "putTransport не собирает httpupgrade"
assert 'put("host", wsHost)' in parser_code, \
    "httpupgrade: host добавляется отдельным полем (не headers.Host)"

assert 'private const val VMESS_SCHEME = "vmess://"' in parser_code, "Нет схемы vmess://"
assert 'private const val TUIC_SCHEME = "tuic://"' in parser_code, "Нет схемы tuic://"
assert "vmess://|trojan://" in parser_code, "vmess:// не попал в SOURCE_TOKEN_REGEX"
assert "|tuic://" in parser_code, "tuic:// не попал в SOURCE_TOKEN_REGEX"
for scheme_const in ("VMESS_SCHEME", "TUIC_SCHEME"):
    assert f"        {scheme_const}" in parser_code, f"{scheme_const} не добавлен в NODE_SCHEMES"
assert "private fun parseVmessUri(" in parser_code, "Нет разбора vmess://"
assert "private fun parseTuicUri(" in parser_code, "Нет разбора tuic://"
assert "private fun buildVmessOutbound(" in parser_code, "Нет сборки outbound vmess"
assert "private fun buildTuicOutbound(" in parser_code, "Нет сборки outbound tuic"
assert 'put("alter_id", uri.alterId)' in parser_code, "У vmess нет обязательного alter_id"
assert 'put("congestion_control", uri.congestionControl)' in parser_code, \
    "У tuic нет congestion_control"
assert 'put("udp_relay_mode", uri.udpRelayMode)' in parser_code, \
    "У tuic нет udp_relay_mode"
# Страна vmess живёт в поле ps внутри base64-JSON: комментарий обязан браться из узла.
assert "uri.remark" in parser_code and "buildVmessOutbound(uri, tag)" in parser_code, \
    "vmess-узел не передаёт ps как комментарий: страна потеряется"
assert "GeminiRegions.detect(node.remark)" in parser_code, \
    "Фильтр регионов должен получать комментарий из разобранного узла"
tuic_builder_body = parser_code.split("private fun buildTuicOutbound(", 1)[1] \
    .split("private fun putTransport(", 1)[0]
assert "utls" not in tuic_builder_body, \
    "TUIC — QUIC-протокол: utls в tls-блок добавлять нельзя"
vmess_builder_body = parser_code.split("private fun buildVmessOutbound(", 1)[1] \
    .split("private fun buildTuicOutbound(", 1)[0]
assert "utls" in vmess_builder_body, "Обычный TLS vmess должен нести uTLS-отпечаток"
assert "VLESS, VMess, Trojan, Shadowsocks, Hysteria2, TUIC" in parser_code, \
    "Текст ошибки при 0 узлов должен упоминать VMess и TUIC"

assert "private fun formatVmess(" in formatter_code, \
    "SubscriptionSourceFormatter не умеет показывать vmess://"
assert '"VMESS · ' in formatter_code, "Подзаголовок vmess должен быть «VMESS · add:port»"
assert 'optString("ps")' in formatter_code, "Название vmess берётся из ps"

log_sharing_code = read_text(f"{BASE}/LogSharing.kt")
assert "|tuic)://" in log_sharing_code, "redactSecrets не маскирует tuic://uuid:pass@"
assert 'vmess://[^\\s"' in log_sharing_code, \
    "redactSecrets не маскирует vmess://base64 целиком"
assert 'result = VMESS_LINK.replace(result, "vmess://$MASK")' in log_sharing_code, \
    "Маскировка vmess:// должна заменять всю ссылку на vmess://***"

for expected in (
    "fun buildsHttpUpgradeTransportForVless(",
    "fun parsesVmessWebSocketWithTlsAndCountryFromPs(",
    "fun vmessAcceptsStringPortAndHttpUpgrade(",
    "fun dropsVmessFromBlockedRegionAndUnsupportedTransport(",
    "fun parsesTuicWithCongestionControlAndAlpn(",
    "fun tuicFallsBackToBbrAndH3AndSkipsUnknownUdpRelay(",
    "fun extractsVmessAndTuicSourcesFromText(",
    # Строгая валидация узлов (initialize outbound): UUID, flow, Reality, TUIC.
    "fun dropsNodesWithMalformedUuid(",
    "fun rejectsVlessWithMalformedUuidOnly(",
    "fun buildsTrojanRealityOnlyWithValidKeyAndShortId(",
    "fun tuicValidatesUuidPasswordAndAlpn(",
):
    assert expected in parser_test_code, f"SubscriptionParserTest: нет {expected}"

# Тесты Части 12: ручной CONNECT-туннель, пароль http-in и реальная страна.
for expected in (
    "fun ensureLocalProxyPasswordFixesStaleConfigPassword(",
    "fun ensureLocalProxyPasswordAddsUsersToLegacyConfig(",
    "fun probeDnsResolvesLocallyWithoutWaitingForProxy(",
):
    assert expected in parser_test_code, f"SubscriptionParserTest: нет {expected}"

proxy_client_test_code = read_text(proxy_client_test_path)
for expected in (
    "fun connectCarriesProxyAuthorizationInFirstRequest(",
    "fun wrongPasswordGetsHttp407(",
    "fun emptyPasswordSendsNoAuthorizationHeader(",
    "fun plainHttpGetSendsAbsoluteUriAndParsesBody(",
    "fun plainHttp407IsReportedAsIoError(",
    "fun redirectIsFollowedOnlyWhenAsked(",
    "fun chunkedBodyIsDecoded(",
    "fun bodyIsLimitedByMaxBodyBytes(",
):
    assert expected in proxy_client_test_code, f"LocalProxyHttpClientTest: нет {expected}"

picker_test_code = read_text(
    "app/src/test/java/com/example/googleautotunnel/ServerPickerModelTest.kt"
)
assert "fun rowCountryComesFromCacheInsteadOfEuTag(" in picker_test_code, \
    "ServerPickerModelTest: нет проверки реальной страны из кэша вместо EU-тега"
formatter_test_code = read_text(
    "app/src/test/java/com/example/googleautotunnel/SubscriptionSourceFormatterTest.kt"
)
for expected in (
    "fun vmessUsesPsAsTitleAndHidesUuid(",
    "fun vmessWithoutPsFallsBackToHostPort(",
    "fun brokenVmessDoesNotCrashAndShowsSchemeOnly(",
    "fun tuicUsesRemarkAndHidesCredentials(",
):
    assert expected in formatter_test_code, \
        f"SubscriptionSourceFormatterTest: нет {expected}"
log_sharing_test_code = read_text(
    "app/src/test/java/com/example/googleautotunnel/LogSharingTest.kt"
)
for expected in (
    "fun redactSecrets_masksTuicCredentials(",
    "fun redactSecrets_masksWholeVmessLink(",
):
    assert expected in log_sharing_test_code, f"LogSharingTest: нет {expected}"


# --- Часть 7: активность отдельных ссылок подписок (тумблер и «Оставить только эту») ---
# Чистая модель без Android API: тумблер, «оставить только эту» и сериализация
# выключенных источников проверяются JVM-тестами, а не эмулятором.
sources_state_path = f"{BASE}/SubscriptionSourcesState.kt"
assert os.path.exists(sources_state_path), "Нет SubscriptionSourcesState.kt"
sources_state_code = read_text(sources_state_path)
assert "import android" not in sources_state_code, \
    "SubscriptionSourcesState должен быть без Android API (иначе не проверить на JVM)"
for expected in (
    "fun activeSources(",
    "fun prune(",
    "fun toggle(",
    "fun solo(",
    "fun enableAll(",
    "fun serializeDisabled(",
    "fun parseDisabled(",
    "fun sameActiveSources(",
):
    assert expected in sources_state_code, f"В SubscriptionSourcesState нет {expected}"

assert 'const val KEY_DISABLED_SOURCES = "disabled_sources"' in prefs_code, \
    "В Prefs нет KEY_DISABLED_SOURCES"
for expected in (
    "fun getAllSubscriptionUrls(",
    "fun getDisabledSources(",
    "fun setDisabledSources(",
    "fun getActiveSubscriptionUrls(",
    "fun getActiveProxyUri(",
):
    assert expected in prefs_code, f"Prefs не умеет {expected}"
assert "SubscriptionSourcesState.prune(" in prefs_code and \
    "SubscriptionSourcesState.sameActiveSources(" in prefs_code, \
    "Prefs не сверяет активные источники перед сбросом кэша конфига"
# Уже выставленный «перекачать» не сбрасывается повторным сохранением тумблеров.
set_disabled_body = prefs_code.split("fun setDisabledSources(")[1].split(
    "fun getActiveSubscriptionUrls(")[0]
assert "if (changed) editor.putBoolean(KEY_FORCE_REFRESH, true)" in set_disabled_body, \
    "setDisabledSources должен выставлять KEY_FORCE_REFRESH только при смене активного набора"

# Сервис качает только активные источники и не подставляет дефолт вместо выключенных.
assert "Prefs.getActiveProxyUri(this)" in service, \
    "TunnelVpnService должен собирать конфиг из активных подписок"
assert "Prefs.getSubscriptionUrls(this).joinToString" not in service, \
    "Старт туннеля не должен брать все подписки вместе с выключенными"
assert "const val ERROR_ALL_SUBSCRIPTIONS_DISABLED" in service, \
    "Нет понятной ошибки «Все подписки выключены»"
assert "Все подписки выключены — включите хотя бы одну в настройках" in service, \
    "Текст ошибки про выключенные подписки потерян"
assert "Prefs.getActiveSubscriptionUrls(this)" in service, \
    "Снимок подписок для фонового обновления должен брать активные источники"
assert "Prefs.FALLBACK_SUB_URLS" in service, \
    "Резервные подписки остаются на случай, когда свои источники не дали узлов"

# Автообновление «выгоревших» подписок смотрит только на активные ссылки.
assert "Prefs.getActiveSubscriptionUrls(context)" in auto_refresh_code, \
    "SubscriptionAutoRefresh должен проверять активные HTTP-подписки"

# Бесплатные резервные подписки не подмешиваются к рабочей пользовательской ссылке:
# раньше они доливались, как только своих узлов было меньше 60.
assert "MAX_COLLECTED" not in parser_code, \
    "Резервные подписки больше не ограничиваются числом узлов: при своих они не нужны"
assert "srcIndex == primaryCount" in parser_code, \
    "Резервные подписки должны качаться, только когда свои источники не дали узлов"
for expected in (
    "fun fallbackSubscriptionsAreNotMixedIntoWorkingUserSubscription(",
    "fun fallbackSubscriptionsAreUsedWhenUserSourcesGiveNoNodes(",
):
    assert expected in parser_test_code, f"SubscriptionParserTest: нет {expected}"

# UI: тумблер на каждую ссылку и меню «Оставить только эту / Включить все / Копировать / Удалить».
for expected in (
    "private fun toggleSourceEnabled(",
    "private fun showSourceActions(",
    "private fun soloSource(",
    "private fun enableAllSources(",
    "private fun copySource(",
    "SubscriptionSourcesState.toggle(",
    "SubscriptionSourcesState.solo(",
    "SubscriptionSourcesState.enableAll()",
    "Должна быть включена хотя бы одна подписка",
    "Активна только эта подписка",
    "Ссылка скопирована",
):
    assert expected in settings_code, f"SettingsFragment: нет {expected}"
assert "R.drawable.ic_more_vert" in settings_code, \
    "Кнопка меню подписки должна использовать иконку «⋮»"
assert "MaterialCheckBox" in settings_code, "Строка подписки должна иметь тумблер включения"
assert "alpha = if (enabled) 1f else 0.5f" in settings_code, \
    "Выключенная подписка должна приглушаться"
assert "Активных подписок: " in settings_code, \
    "Сводка должна показывать, сколько подписок активно"
assert '"disabled_sources"' in settings_code and \
    'obj.opt("disabled_sources")' in settings_code, \
    "Экспорт/импорт бэкапа не сохраняет выключенные подписки"
assert 'Snackbar.make(binding.root, "Источник удалён", Snackbar.LENGTH_LONG)' in settings_code and \
    "Prefs.setDisabledSources(requireContext(), beforeDisabled)" in settings_code, \
    "«Отменить» при удалении должен возвращать и набор выключенных подписок"
assert "Квадрат слева включает и выключает подписку" in settings_layout, \
    "Нет подсказки, что тумблер слева управляет подпиской"

sources_state_test_code = read_text(
    "app/src/test/java/com/example/googleautotunnel/SubscriptionSourcesStateTest.kt"
)
for expected in (
    "fun activeSourcesKeepsOrderAndSkipsDisabled(",
    "fun toggleReturnsNullForLastActiveSource(",
    "fun soloLeavesOnlySelectedSourceActive(",
    "fun pruneDropsRemovedSources(",
    "fun serializeAndParseRoundTrip(",
    "fun parseDisabledHandlesNullEmptyAndBrokenJson(",
    "fun sameActiveSourcesDetectsChangedActiveSet(",
    "fun sameActiveSourcesIgnoresDisabledReorder(",
):
    assert expected in sources_state_test_code, \
        f"SubscriptionSourcesStateTest: нет {expected}"


# --- Часть 8: быстрый TCP-отсев, лимит 120 узлов, пинги 3000 мс / 8 потоков и «Скрыть мёртвые» ---
# Чистый фильтр без Android API: реальный сокет-зонд + инъектируемая проба для JVM-тестов.
tcp_filter_path = f"{BASE}/TcpReachabilityFilter.kt"
assert os.path.exists(tcp_filter_path), "Нет TcpReachabilityFilter.kt"
tcp_filter_code = read_text(tcp_filter_path)
assert "import android" not in tcp_filter_code, \
    "TcpReachabilityFilter должен быть без Android API (иначе не проверить на JVM)"
for const in (
    "const val DEFAULT_TIMEOUT_MS = 1_200",
    "const val DEFAULT_PARALLELISM = 24",
    "const val DEFAULT_BUDGET_MS = 8_000L",
    "const val MAX_PROBE_CANDIDATES = 400",
):
    assert const in tcp_filter_code, f"В TcpReachabilityFilter нет {const}"
assert "data class Endpoint(val host: String, val port: Int, val usesTcp: Boolean)" in \
    tcp_filter_code, "Нет модели Endpoint(host, port, usesTcp)"
assert "fun probeTcp(" in tcp_filter_code and "Socket(Proxy.NO_PROXY)" in tcp_filter_code, \
    "TCP-зонд должен открывать сокет напрямую (Proxy.NO_PROXY)"
assert "InetSocketAddress(host, port)" in tcp_filter_code and "timeoutMs.coerceAtLeast(1)" in \
    tcp_filter_code, "TCP-зонд должен подключаться с таймаутом"
assert "System.nanoTime()" in tcp_filter_code, "Задержка должна замеряться через System.nanoTime"
assert "fun <T> filterAndRank(" in tcp_filter_code and \
    "probe: (host: String, port: Int, timeoutMs: Int) -> Int = ::probeTcp" in tcp_filter_code, \
    "filterAndRank должен принимать инъектируемую пробу (тесты без сети)"
assert "pool.shutdownNow()" in tcp_filter_code, \
    "По истечении бюджета пул проб должен останавливаться"
# Защитный fallback: живых TCP-узлов не нашлось — исходный список не выбрасываем.
assert "if (reachable.isEmpty()) return items" in tcp_filter_code, \
    "При нуле живых TCP-узлов база не должна схлопываться в пустой список"

# Парсер: пробы включаются только сервисом, юнит-тесты ходят без сети.
assert "val port: Int" in parser_code and "val usesTcp: Boolean" in parser_code, \
    "ParsedNode должен знать порт и транспорт узла для TCP-отсева"
assert "tcpProber: ((host: String, port: Int, timeoutMs: Int) -> Int)? = null" in parser_code, \
    "fetchAndBuildConfig должен принимать tcpProber с дефолтом null"
assert "TcpReachabilityFilter.filterAndRank(" in parser_code, \
    "Парсер не прогоняет узлы подписок через TCP-отсев"
assert "NodeQuotaSelector.interleaveByCountry(nodes)" in parser_code, \
    "Перед пробами страны должны чередоваться, иначе проверятся только первые строки"
assert "private const val MAX_NODES = 120" in parser_code, \
    "Лимит узлов конфига должен быть поднят до 120"
assert "usesTcp = false" in parser_code and "usesTcp = true" in parser_code, \
    "QUIC-узлы (hy2/tuic) не должны проверяться TCP-пробой"

# Сервис передаёт пробу при старте, в фоновой докачке и в «Обновить базу».
assert service.count("tcpProber = TcpReachabilityFilter::probeTcp") >= 3, \
    "Все сборки конфига в TunnelVpnService должны отсеивать мёртвые TCP-узлы"


# Пинги: 3000 мс и 8 потоков из единой константы ClashApiClient.
clash_code = read_text(f"{BASE}/ClashApiClient.kt")
assert "const val DEFAULT_DELAY_TIMEOUT_MS = 3_000" in clash_code, \
    "Таймаут замера задержки должен быть 3000 мс"
assert "const val DEFAULT_DELAY_PARALLELISM = 8" in clash_code, \
    "Параллельность замеров задержки должна быть 8"
assert "parallelism: Int = DEFAULT_DELAY_PARALLELISM" in clash_code, \
    "measureDelays должен брать параллельность из константы"
assert "timeoutMs = 2_000" not in helper_code and "parallelism = 5" not in helper_code, \
    "TunnelUi.pingAllNodes не должен держать свои 2000 мс и 5 потоков"
assert "ClashApiClient.DEFAULT_DELAY_TIMEOUT_MS" in helper_code and \
    "ClashApiClient.DEFAULT_DELAY_PARALLELISM" in helper_code, \
    "Пинги UI должны брать таймаут и параллельность из ClashApiClient"
assert "ClashApiClient.DEFAULT_DELAY_TIMEOUT_MS" in service and \
    "ClashApiClient.DEFAULT_DELAY_PARALLELISM" in service, \
    "Сервис должен брать параметры пингов из ClashApiClient"

# «Скрыть мёртвые»: чистое состояние + компактная кнопка с откатом.
assert "fun deadNotBlacklisted(): Set<String>" in read_text(f"{BASE}/ServerPickerState.kt"), \
    "ServerPickerState не отдаёт неотвечающие и не скрытые узлы"
assert "@+id/hideDeadButton" in servers_layout, "Нет кнопки «Скрыть мёртвые» в fragment_servers.xml"
assert 'android:text="Скрыть мёртвые"' in servers_layout, \
    "Кнопка должна называться «Скрыть мёртвые»"
assert 'android:visibility="gone"' in servers_layout, \
    "«Скрыть мёртвые» по умолчанию скрыта: показывать нечего"
assert "binding.hideDeadButton.isVisible = deadCount > 0" in servers_code, \
    "Кнопка «Скрыть мёртвые» должна появляться, только когда есть что скрывать"
assert '"Скрыть мёртвые · $deadCount"' in servers_code, \
    "Подпись кнопки должна показывать количество мёртвых узлов"
assert servers_code.count("state.deadNotBlacklisted()") >= 3, \
    "Мёртвые узлы считаются при отрисовке строк, пустом состоянии и по клику"
assert "private fun hideDeadServers()" in servers_code, "Нет действия «Скрыть мёртвые»"
assert 'TunnelUi.hapticTap(it)' in servers_code, "Кнопка должна давать тактильный отклик"
assert "TunnelUi.saveBlacklistedNodes(requireContext(), nextBlacklisted)" in servers_code and \
    "TunnelUi.saveFavoriteNodes(requireContext(), nextFavorites)" in servers_code, \
    "«Скрыть мёртвые» должна сохранять чёрный список и снимать избранное"
assert '"Скрыто мёртвых серверов: ${deadToHide.size}"' in servers_code, \
    "Нет сообщения «Скрыто мёртвых серверов»"
assert '.setAction("Отменить") { restoreSelection(previousFavorites, previousBlacklisted) }' in \
    servers_code, "«Скрыть мёртвые» должна откатываться кнопкой «Отменить»"
assert "TunnelVpnService.ACTION_SWITCH_SERVER" in servers_code and \
    "TunnelVpnService.EXTRA_MANUAL to true" in servers_code, \
    "При скрытии текущего узла сервис должен переключиться на живой"

# Тесты части 8.
tcp_filter_test_code = read_text(
    "app/src/test/java/com/example/googleautotunnel/TcpReachabilityFilterTest.kt"
)
for expected in (
    "fun dropsUnreachableAndSortsByTcpLatency(",
    "fun udpNodesAreNotProbedAndNotDropped(",
    "fun probesSharedHostPortOnlyOnce(",
    "fun keepsOriginalListWhenEveryProbeFails(",
    "fun respectsMaxProbeCandidates(",
    "fun slowProbesDoNotHangTheBuildBudget(",
):
    assert expected in tcp_filter_test_code, f"TcpReachabilityFilterTest: нет {expected}"
quota_test_code = read_text(
    "app/src/test/java/com/example/googleautotunnel/NodeQuotaSelectorTest.kt"
)
for expected in (
    "fun defaultsAllowMoreLiveNodesAndCountryBalance(",
    "fun interleavingBalancesCountriesOfBigLists(",
):
    assert expected in quota_test_code, f"NodeQuotaSelectorTest: нет {expected}"
for expected in (
    "fun tcpProberDropsDeadSubscriptionNodesAndKeepsDirectKeysAndUdp(",
    "fun withoutTcpProberNodesAreNotProbedAndStayInSubscriptionOrder(",
):
    assert expected in parser_test_code, f"SubscriptionParserTest: нет {expected}"
picker_state_test_code = read_text(
    "app/src/test/java/com/example/googleautotunnel/ServerPickerStateTest.kt"
)
assert "fun deadNotBlacklistedListsOnlyUnhiddenDeadNodes(" in picker_state_test_code, \
    "ServerPickerStateTest: нет теста deadNotBlacklisted"
clash_test_code = read_text(
    "app/src/test/java/com/example/googleautotunnel/ClashApiClientTest.kt"
)
assert "fun defaultDelayTimeoutAndParallelismMatchFastMobileHandshake(" in clash_test_code, \
    "ClashApiClientTest: нет проверки 3000 мс и 8 потоков"


# --- Часть 9: чистое ядро режима «Только Smart DNS» ---
# Всё новое — без Android API: ядро покрывается быстрыми JVM-тестами, а интеграция
# в TunnelVpnService и экраны идёт отдельными частями (10–11).
smart_dns_paths = {
    "SmartDnsCatalog.kt": f"{BASE}/SmartDnsCatalog.kt",
    "SmartDnsResultCache.kt": f"{BASE}/SmartDnsResultCache.kt",
    "SmartDnsConfigBuilder.kt": f"{BASE}/SmartDnsConfigBuilder.kt",
    "DnsWireCodec.kt": f"{BASE}/DnsWireCodec.kt",
    "SmartDnsProbe.kt": f"{BASE}/SmartDnsProbe.kt",
    # Часть 10: чистый выбор сервера (старт, переключение, порядок списка).
    "SmartDnsSelector.kt": f"{BASE}/SmartDnsSelector.kt",
}
for name, path in smart_dns_paths.items():
    assert os.path.exists(path), f"Часть 9: нет {name}"

catalog_code = read_text(smart_dns_paths["SmartDnsCatalog.kt"])
result_cache_code = read_text(smart_dns_paths["SmartDnsResultCache.kt"])
smart_config_code = read_text(smart_dns_paths["SmartDnsConfigBuilder.kt"])
dns_codec_code = read_text(smart_dns_paths["DnsWireCodec.kt"])
smart_probe_code = read_text(smart_dns_paths["SmartDnsProbe.kt"])

for pure_code, pure_name in (
    (catalog_code, "SmartDnsCatalog.kt"),
    (result_cache_code, "SmartDnsResultCache.kt"),
    (smart_config_code, "SmartDnsConfigBuilder.kt"),
    (dns_codec_code, "DnsWireCodec.kt"),
    (smart_probe_code, "SmartDnsProbe.kt"),
):
    assert "import android" not in pure_code, \
        f"{pure_name}: ядро Smart DNS должно быть без Android API (иначе нет JVM-тестов)"

# Каталог: три протокола, разбор «как есть» из буфера обмена и список по умолчанию.
assert "enum class SmartDnsProtocol { UDP, DOH, DOT }" in catalog_code, \
    "Нет SmartDnsProtocol { UDP, DOH, DOT }"
assert "fun parseAddress(raw: String): ParsedSmartDns?" in catalog_code, \
    "Нет разбора адреса Smart DNS"
assert "fun serializeEntries(entries: List<SmartDnsEntry>): String" in catalog_code, \
    "Нет сериализации каталога в JSON"
assert "fun parseEntries(raw: String?): List<SmartDnsEntry>" in catalog_code, \
    "Нет чтения каталога из JSON с откатом на пресеты"
assert "fun addEntry(" in catalog_code and "fun removeEntry(" in catalog_code, \
    "Каталог должен уметь добавлять и удалять серверы"
assert "fun protocolLabel(protocol: SmartDnsProtocol): String" in catalog_code, \
    "Нет подписей протоколов UDP/DoH/DoT"
for preset in (
    "https://xbox-dns.ru/dns-query",
    "tls://xbox-dns.ru",
    "111.88.96.54",
    "https://dns.malw.link/dns-query",
    "tls://dns.malw.link",
):
    assert preset in catalog_code, f"В стартовых пресетах Smart DNS нет {preset}"
assert 'private const val DEFAULT_UDP_PORT = 53' in catalog_code and \
    'private const val DEFAULT_DOT_PORT = 853' in catalog_code and \
    'private const val DEFAULT_DOH_PORT = 443' in catalog_code, \
    "Порты по умолчанию: 53 (UDP), 853 (DoT), 443 (DoH)"
assert "if (remaining.isEmpty()) return null" in catalog_code, \
    "Последний Smart DNS удалять нельзя: список не должен стать пустым"
assert "assertNull(\"невалидный IPv4 не должен стать доменом\"" in read_text(
    "app/src/test/java/com/example/googleautotunnel/SmartDnsCatalogTest.kt"
), "Тест каталога должен проверять отказ «999.1.1.1»"

# Кэш проверок: 6 часов, статус и порядок выбора лучшего сервера.
assert "const val TTL_MS = 6L * 60L * 60L * 1000L" in result_cache_code, \
    "Кэш проверок Smart DNS должен жить 6 часов"
assert "fun geminiStatus(entry: Entry?, now: Long): GeminiRegions.Status" in result_cache_code, \
    "Нет статуса Gemini по записи кэша"
assert "fun rankForPick(entry: Entry?, now: Long): Int" in result_cache_code, \
    "Нет порядка выбора лучшего Smart DNS"
assert "fun totalLatencyMs(entry: Entry?): Int" in result_cache_code, \
    "Нет основной задержки сервера"
assert "fun isFresh(entry: Entry?, now: Long): Boolean" in result_cache_code, \
    "Нет проверки свежести записи"

# Сборщик конфига sing-box v1.11.15.
# Bootstrap ходит по TCP: провайдерский перехват UDP/53 иначе ломает резолв DoH/DoT.
assert 'const val BOOTSTRAP_DNS_ADDRESS = "tcp://1.1.1.1"' in smart_config_code, \
    "Bootstrap-резолвер должен ходить по TCP (tcp://1.1.1.1): UDP/53 перехватывает провайдер"
# DNS VPN-интерфейса в Smart DNS — виртуальный адрес TUN, а не 1.1.1.1: у Cloudflare
# есть DoT (порт 853), и Android в режиме «Частный DNS: Авто» уводил запросы мимо.
assert 'const val TUN_DNS_ADDRESS = "172.19.0.2"' in smart_config_code, \
    "Нет TUN_DNS_ADDRESS (172.19.0.2): Android видел DoT у 1.1.1.1 и обходил Smart DNS"
assert '.put("port", 53)' in smart_config_code and \
    'put("action", ACTION_HIJACK_DNS)' in smart_config_code, \
    "Нет резервного перехвата порта 53 (sniff может не пометить пакет как dns)"
dot_rule_block = smart_config_code.split('.put("port", 853)', 1)[-1][:200]
assert '.put("action", ACTION_REJECT)' in dot_rule_block, \
    "Входящий DoT из tun-in на порт 853 должен резаться (иначе обход Smart DNS)"
assert 'put("ip_version", 6)' in smart_config_code, \
    "Прямой IPv6 из TUN должен блокироваться (иначе обход IPv4 SNI-прокси)"
assert 'DOH_BLOCKED_DOMAINS' in smart_config_code and 'DOH_BLOCKED_IPS' in smart_config_code, \
    "Браузерный DoH (dns.google, cloudflare-dns.com) должен блокироваться из TUN"
assert 'const val BOOTSTRAP_DNS_ADDRESS' in smart_config_code and \
    'put("detour", DIRECT_TAG)' in smart_config_code, \
    "bootstrap-резолвер обязан идти через direct, иначе DNS-петля"
assert "fun buildConfig(" in smart_config_code and \
    "dnsAddress: String" in smart_config_code and \
    "blockQuic: Boolean = true" in smart_config_code and \
    "bootstrapDns: String = BOOTSTRAP_DNS_ADDRESS" in smart_config_code, \
    "buildConfig должен принимать адрес, секрет, blockQuic и bootstrap"
assert "SubscriptionParser.CLASH_API_ADDRESS" in smart_config_code, \
    "Clash API должен слушать тот же адрес, что и полный конфиг"
assert 'put("strategy", "ipv4_only")' in smart_config_code, \
    "DNS-стратегия обязана быть ipv4_only (иначе IPv6 обходит SNI-прокси)"
assert 'put("address_resolver", BOOTSTRAP_TAG)' in smart_config_code, \
    "DoH/DoT-домены должны разрешаться bootstrap-сервером"
assert 'put("protocol", "quic")' in smart_config_code and "blockQuic" in smart_config_code and \
    '.put("action", ACTION_REJECT)' in smart_config_code, \
    "QUIC должен резаться, чтобы HTTP/3 не обходил Smart DNS"
for tag in ('"direct"', '"tun-in"', '"gvisor"',
            "ACTION_SNIFF", "ACTION_HIJACK_DNS", "ACTION_REJECT"):
    assert tag in smart_config_code, f"В конфиге Smart DNS нет {tag}"
# v1.11: специальные outbound'ы dns/block удалены — вместо них действия правил.
assert "DNS_OUT_TAG" not in smart_config_code and "BLOCK_TAG" not in smart_config_code, \
    "Удалённые outbound'ы dns/block обязаны быть заменены действиями правил"
assert 'put("sniff", true)' not in smart_config_code, \
    "sniff у tun-in удалён: протоколы распознаёт первое правило {\"action\":\"sniff\"}"
assert "Некорректный адрес Smart DNS" in smart_config_code, \
    "Невалидный адрес должен давать понятную ошибку"

# RFC 1035 кодек.
assert "fun encodeAQuery(domain: String, transactionId: Int): ByteArray" in dns_codec_code, \
    "Нет сборки A-запроса"
assert "fun decodeFirstIpv4Answer(packet: ByteArray, expectedTransactionId: Int? = null): String?" \
    in dns_codec_code, "Нет разбора первого IPv4-адреса из ответа"
assert "0x0100" in dns_codec_code and "0x8000" in dns_codec_code, \
    "Заголовок: RD=1 в запросе и проверка QR-бита в ответе"
assert "private fun skipName(packet: ByteArray, start: Int): Int?" in dns_codec_code and \
    "MAX_COMPRESSION_JUMPS" in dns_codec_code, \
    "Указатели сжатия должны пропускаться с защитой от петель"
assert "MAX_LABEL_LENGTH = 63" in dns_codec_code, "Метка DNS — максимум 63 байта"

# Проба Gemini через конкретный DNS: DNS-запрос, HTTPS по IP с настоящим SNI, параллельный прогон.
for const in (
    'const val TARGET_HOST = "gemini.google.com"',
    'const val TARGET_PATH = "/app"',
    "const val DEFAULT_DNS_TIMEOUT_MS = 2_500",
    "const val DEFAULT_HTTP_TIMEOUT_MS = 4_500",
    "const val MAX_BODY_BYTES = 64 * 1024",
):
    assert const in smart_probe_code, f"В SmartDnsProbe нет {const}"
assert "fun parseHttpResponse(rawBytes: ByteArray): HttpProbeResponse?" in smart_probe_code, \
    "Разбор HTTP-ответа должен быть отдельной функцией (тесты без сети)"
assert "fun resolveIpv4(" in smart_probe_code, "Нет DNS-запроса через конкретный сервер"
assert "fun probeGeminiOverIp(" in smart_probe_code, "Нет HTTPS-пробы по IP с настоящим SNI"
assert "fun probe(" in smart_probe_code and "fun probeAll(" in smart_probe_code, \
    "Нет оркестрации пробы и параллельного прогона"
assert "Proxy.NO_PROXY" in smart_probe_code, \
    "Пробы должны идти мимо системного прокси"
assert "application/dns-message" in smart_probe_code, "DoH обязан использовать RFC 8484"
assert "SNIHostName(targetHost)" in smart_probe_code, "HTTPS-проба обязана выставлять SNI"
assert "HttpsURLConnection.getDefaultHostnameVerifier()" in smart_probe_code and \
    ".verify(targetHost, socket.session)" in smart_probe_code, \
    "Сертификат должен проверяться штатным HostnameVerifier по настоящему имени"
assert "Mozilla/5.0 (Linux; Android 14)" in smart_probe_code, \
    "HTTPS-проба должна представляться мобильным Chrome"
assert "pool.shutdownNow()" in smart_probe_code, \
    "Отмена прогона должна останавливать пул потоков"
assert "регион заблокирован Google" in smart_probe_code, \
    "Для BLOCKED нужна понятная причина"

# Тесты части 9: ядро проверено без реального выхода в интернет.
smart_dns_test_names = {
    "SmartDnsCatalogTest.kt": (
        "fun parsesUdpIpv4Addresses(",
        "fun parsesDohAddressesAndResolverFlag(",
        "fun dohWithoutPathNormalizesToDnsQuery(",
        "fun parsesDotAddressesIncludingBareHosts(",
        "fun rejectsGarbageAddresses(",
        "fun entriesRoundTripThroughJson(",
        "fun addEntryNormalizesAndDoesNotDuplicate(",
        "fun removeEntryKeepsAtLeastOneEntry(",
        "fun protocolLabelsMatchUi(",
    ),
    "SmartDnsResultCacheTest.kt": (
        "fun roundTripKeepsFreshEntries(",
        "fun entryExpiresAfterSixHours(",
        "fun geminiStatusMapsVerdicts(",
        "fun rankForPickOrdersOkBeforeUnknownBeforeUnsupported(",
        "fun totalLatencyPrefersHttpOverDns(",
        "fun brokenJsonGivesEmptyCache(",
    ),
    "SmartDnsConfigBuilderTest.kt": (
        "fun dohConfigAddsBootstrapResolverAndNoProxyOutbounds(",
        "fun dotConfigAlsoNeedsBootstrapResolver(",
        "fun ipv4UdpConfigHasNoAddressResolver(",
        "fun quicRuleCanBeDisabled(",
        "fun dotOnPort853FromTunIsBlocked(",
        "fun port53IsCapturedEvenWithoutDnsSniffing(",
        "fun bootstrapResolverUsesTcpDns(",
        "fun browserDohOn443FromTunIsBlocked(",
        "fun ipv6TrafficFromTunIsBlocked(",
        "fun tunDnsAddressIsVirtualAndNotCloudflare(",
        "fun secretIsWrittenIntoClashApi(",
        "fun invalidAddressThrows(",
    ),
    "DnsWireCodecTest.kt": (
        "fun encodesAQueryHeaderAndQuestion(",
        "fun decodesDirectAnswer(",
        "fun decodesCnameChainWithCompressedName(",
        "fun rejectsNonZeroRcode(",
        "fun rejectsWrongTransactionId(",
        "fun truncatedPacketReturnsNull(",
        "fun compressionPointerLoopReturnsNull(",
    ),
    "SmartDnsProbeTest.kt": (
        "fun parsesStatusCodeAndBody(",
        "fun parsesRedirectLocation(",
        "fun parsesChunkedBody(",
        "fun brokenResponseGivesNull(",
        "fun probeReturnsOkForHealthyPage(",
        "fun probeReturnsBlockedForRegionStub(",
        "fun probeReturnsUnknownForFailures(",
        "fun probeAllReportsProgressAndCollectsResults(",
        "fun probeAllStopsOnCancel(",
    ),
}
for test_name, expected_functions in smart_dns_test_names.items():
    test_path = f"app/src/test/java/com/example/googleautotunnel/{test_name}"
    assert os.path.exists(test_path), f"Часть 9: нет теста {test_name}"
    test_code = read_text(test_path)
    for expected in expected_functions:
        assert expected in test_code, f"{test_name}: нет {expected}"


# --- Часть 10: режим «Только Smart DNS» в настройках, состоянии и сервисе ---
# Выбор сервера — чистый объект без Android API (покрыт JVM-тестами), сервис лишь
# применяет результат и поднимает минимальный конфиг sing-box.
selector_code = read_text(smart_dns_paths["SmartDnsSelector.kt"])
for signature in ("fun pickOnStart(", "fun pickNext(", "fun orderForDisplay("):
    assert signature in selector_code, f"В SmartDnsSelector нет {signature}"
assert "SmartDnsResultCache.rankForPick(" in selector_code, \
    "Порядок перебора Smart DNS должен идти через rankForPick (OK → UNKNOWN → UNSUPPORTED)"
assert "GeminiRegions.Status.UNSUPPORTED" in selector_code, \
    "Заблокированный (UNSUPPORTED) сервер должен обходиться ради свежего OK"
assert "SmartDnsCatalog.parseAddress(" in selector_code, \
    "Адреса Smart DNS сравниваются в нормализованном виде"

# Prefs: режим, каталог, выбранный адрес, блокировка QUIC и кэш проверок.
for const in (
    'const val MODE_SMART_DNS = "smart_dns"',
    'const val KEY_SMART_DNS_ENTRIES = "smart_dns_entries"',
    'const val KEY_SMART_DNS_SELECTED = "smart_dns_selected"',
    'const val KEY_SMART_DNS_BLOCK_QUIC = "smart_dns_block_quic"',
    'const val KEY_SMART_DNS_CACHE = "smart_dns_cache"',
):
    assert const in prefs_code, f"В Prefs нет {const}"
for function in (
    "fun isSmartDnsMode(",
    "fun getSmartDnsEntries(",
    "fun setSmartDnsEntries(",
    "fun getSelectedSmartDns(",
    "fun setSelectedSmartDns(",
    "fun isSmartDnsBlockQuic(",
    "fun setSmartDnsBlockQuic(",
    "fun getSmartDnsCache(",
    "fun saveSmartDnsCache(",
):
    assert function in prefs_code, f"Prefs не умеет {function}"
assert "fun isSmartDnsMode(context: Context): Boolean = getMode(context) == MODE_SMART_DNS" \
    in prefs_code, "isSmartDnsMode должен сравнивать режим с MODE_SMART_DNS"
assert "SmartDnsCatalog.parseEntries(" in prefs_code, \
    "Каталог Smart DNS читается через SmartDnsCatalog.parseEntries (пресеты при первом чтении)"
assert "SmartDnsCatalog.serializeEntries(" in prefs_code, \
    "Каталог Smart DNS сохраняется через SmartDnsCatalog.serializeEntries"
assert "SmartDnsResultCache.serialize(entries, now)" in prefs_code, \
    "Кэш проверок сохраняется через SmartDnsResultCache.serialize"
assert "getBoolean(KEY_SMART_DNS_BLOCK_QUIC, true)" in prefs_code, \
    "QUIC блокируется по умолчанию: HTTP/3 иначе обходит Smart DNS"
assert "TunnelState.notifyCacheUpdated()" in prefs_code, \
    "Запись кэша проверок должна перерисовывать список серверов событием"

# TunnelState: обратно совместимые поля и подписи без битого флага.
state_code = read_text(f"{BASE}/TunnelState.kt")
assert "val smartDnsMode: Boolean = false" in state_code, \
    "В Snapshot нет обратно совместимого smartDnsMode"
assert 'val currentNodeLabel: String = ""' in state_code, \
    "В Snapshot нет currentNodeLabel (имя сервера Smart DNS)"
assert "smartDnsMode: Boolean = false," in state_code and 'nodeLabel: String = ""' in state_code, \
    "nodeChanged должен принимать smartDnsMode и nodeLabel с дефолтами"
assert "fun stopped() = update { Snapshot() }" in state_code, \
    "stopped() обязан сбрасывать smartDnsMode и currentNodeLabel"
assert 'const val SMART_DNS_FLAG = "🌐"' in state_code, \
    "В Smart DNS плитка и виджет получают нейтральный флаг"
assert "if (snapshot.smartDnsMode) return SMART_DNS_FLAG" in state_code, \
    "flag(snapshot) не должен разбирать адрес DoH/DoT как ISO-код страны"
assert "snapshot.currentNodeLabel.ifEmpty { snapshot.currentNode }" in state_code, \
    "launcherStatus показывает имя сервера Smart DNS (с фолбэком на адрес)"

# Шторка: имя сервера вместо разбора URL как тега узла.
assert "snapshot.smartDnsMode -> snapshot.currentNodeLabel" in notifications_code, \
    "Уведомление в Smart DNS должно показывать currentNodeLabel, а не URL"

# TUN: DNS интерфейса — виртуальный адрес TUN, иначе Android уйдёт на DoT мимо Smart DNS.
assert "isSmartDnsMode: () -> Boolean = { false }" in platform_adapter_code, \
    "LibboxPlatformAdapter должен знать про режим Smart DNS"
assert "isSmartDnsMode() -> SmartDnsConfigBuilder.TUN_DNS_ADDRESS" in platform_adapter_code, \
    "В Smart DNS DNS VPN-интерфейса должен быть TUN_DNS_ADDRESS (172.19.0.2), " \
    "а не 1.1.1.1: у Cloudflare есть DoT на 853, и запросы уходили мимо"
assert "isSmartDnsMode() -> SmartDnsConfigBuilder.BOOTSTRAP_DNS_ADDRESS" \
    not in platform_adapter_code, \
    "1.1.1.1 в Smart DNS открывает DoT-обход: TUN должен отдавать 172.19.0.2"

# Сервис: минимальный конфиг без подписок, свой скан и health-check без группы `proxy`.
for const in ("activeSmartDnsSession", "activeSmartDnsAddress"):
    assert const in service, f"В TunnelVpnService нет {const}"
assert "SMART_DNS_HEALTH_INTERVAL_MS = 5 * 60 * 1000L" in service, \
    "Проверка Smart DNS идёт раз в 5 минут (вместо measureDelay по группе proxy)"
assert "SmartDnsSelector.pickOnStart(" in service, \
    "Старт Smart DNS должен выбирать сервер через SmartDnsSelector.pickOnStart"
assert "SmartDnsSelector.pickNext(" in service, \
    "Переключение Smart DNS должно идти через SmartDnsSelector.pickNext"
assert "SmartDnsConfigBuilder.buildConfig(" in service, \
    "Сервис не собирает минимальный конфиг Smart DNS"
assert "Smart DNS: адрес " in service and \
    "bootstrap ${SmartDnsConfigBuilder.BOOTSTRAP_DNS_ADDRESS}" in service, \
    "Ошибка разбора/резолва адреса Smart DNS должна попадать в лог с причиной"
assert "Prefs.isSmartDnsBlockQuic(this)" in service, \
    "Блокировка QUIC должна браться из настроек"
assert "fun scanSmartDnsAsync(sweepAll: Boolean)" in service, \
    "Нет скана Smart DNS (ACTION_VERIFY_GEMINI / ACTION_REFRESH_SUBSCRIPTION)"
assert "SmartDnsProbe.probeAll(" in service, "Скан Smart DNS не использует параллельную пробу"
assert "SmartDnsProbe.probe(" in service, "Активный Smart DNS не проверяется честной пробой"
assert "TunnelState.scanStarted(entries.size)" in service, \
    "Прогресс скана Smart DNS не публикуется"
assert "TunnelState.scanProgress(completed, total, okCount.get())" in service, \
    "Нет живого прогресса скана Smart DNS"
assert "Prefs.saveSmartDnsCache(" in service, "Результаты проб не сохраняются в кэш"
assert "smartDnsMode = true" in service and \
    "nodeLabel = entry.name.ifEmpty { entry.address }" in service, \
    "Сервис должен публиковать режим Smart DNS и имя сервера в TunnelState"
assert "Список Smart DNS пуст" in service, "Нет понятной ошибки для пустого каталога"
assert "Ни один Smart DNS не открыл Gemini" in service, \
    "Нет отчёта, когда ни один Smart DNS не открыл Gemini"
assert "В списке только один Smart DNS" in service, \
    "Кнопка «Сменить» при одном сервере должна объяснять причину"
assert "В режиме Smart DNS доступность проверяется напрямую" in service, \
    "ACTION_TRUST_NODE в Smart DNS не должен дёргать GeminiScanner"
assert "if (activeSmartDnsSession) {" in service, \
    "Ветки Smart DNS должны отделяться от обычного режима с подпиской"
assert 'activeSmartDnsAddress = ""' in service, \
    "stopTunnel() обязан сбрасывать адрес активного Smart DNS"
assert 'clashApi.measureDelay("proxy"' in service, \
    "Обычный режим по-прежнему меряет пинг через группу proxy"

# AppMonitorService: MODE_SMART_DNS — это TunnelVpnService, а не v2rayNG.
monitor_code = read_text(f"{BASE}/AppMonitorService.kt")
assert "mode == Prefs.MODE_V2RAYNG" in monitor_code, \
    "Автозапуск должен отправлять Smart DNS в ветку TunnelVpnService, а не v2rayNG"

# Тесты части 10: чистый выбор сервера и подписи состояния.
selector_test_code = read_text(
    "app/src/test/java/com/example/googleautotunnel/SmartDnsSelectorTest.kt"
)
for expected in (
    "fun pickOnStartUsesAddressFromServerListFirst(",
    "fun pickOnStartKeepsAddressEvenIfNotInCatalog(",
    "fun pickOnStartKeepsSelectedWhenOkOrUnknown(",
    "fun pickOnStartBypassesBlockedSelectedForFreshOk(",
    "fun pickOnStartKeepsBlockedSelectedWithoutWorkingAlternative(",
    "fun pickOnStartIgnoresStaleVerdicts(",
    "fun pickOnStartChoosesFastestOkWithoutSelection(",
    "fun pickOnStartFallsBackToFirstEntryWithoutCache(",
    "fun pickOnStartReturnsNullForEmptyCatalog(",
    "fun pickNextSkipsCurrentAddress(",
    "fun pickNextPrefersOkThenUnknownThenUnsupported(",
    "fun pickNextSortsByFastestLatencyWithinStatus(",
    "fun pickNextReturnsNullForSingleServer(",
    "fun orderForDisplayKeepsCurrentFirst(",
    "fun orderForDisplaySortsByStatusThenLatency(",
):
    assert expected in selector_test_code, f"SmartDnsSelectorTest: нет {expected}"
state_test_code = read_text(
    "app/src/test/java/com/example/googleautotunnel/TunnelStateTest.kt"
)
for expected in (
    "fun smartDnsModeUsesNeutralFlagAndLabel(",
    "fun smartDnsLauncherStatusOmitsUnknownPing(",
    "fun stoppedResetsSmartDnsState(",
):
    assert expected in state_test_code, f"TunnelStateTest: нет {expected}"
assert "fun smartDnsUsesServerLabelInAllCompactStyles(" in read_text(
    "app/src/test/java/com/example/googleautotunnel/TunnelNotificationControllerTest.kt"
), "TunnelNotificationControllerTest: нет проверки имени сервера Smart DNS в шторке"



# --- Часть 11: UI режима «Только Smart DNS» на трёх вкладках и в шторке ---
# Чистая модель строк и отдельный адаптер: обычный режим остаётся на
# ServerAdapter/item_server, а Smart DNS получает свой список и карточку.
smart_model_path = f"{BASE}/SmartDnsListModel.kt"
smart_adapter_path = f"{BASE}/SmartDnsAdapter.kt"
smart_item_layout_path = "app/src/main/res/layout/item_smart_dns.xml"
smart_model_test_path = \
    "app/src/test/java/com/example/googleautotunnel/SmartDnsListModelTest.kt"
for part11_path in (smart_model_path, smart_adapter_path,
                    smart_item_layout_path, smart_model_test_path,
                    "app/src/main/res/drawable/ic_add.xml"):
    assert os.path.exists(part11_path), f"Часть 11: нет {part11_path}"

smart_model_code = read_text(smart_model_path)
assert "import android" not in smart_model_code, \
    "SmartDnsListModel должен оставаться без Android API (JVM-тесты)"
assert "enum class Filter { ALL, GEMINI, FAST }" in smart_model_code, \
    "В SmartDnsListModel нет фильтров ALL/GEMINI/FAST"
for smart_data in ("data class Row(", "data class FilterCounts(", "data class Summary("):
    assert smart_data in smart_model_code, f"SmartDnsListModel: нет {smart_data}"
for row_field in (
    "val address: String",
    "val name: String",
    "val protocolLabel: String",
    "val builtIn: Boolean",
    "val status: GeminiRegions.Status",
    "val badgeText: String",
    "val latencyMs: Int",
    "val resolvedIp: String?",
    "val reason: String?",
    "val isCurrent: Boolean",
    "val isSelected: Boolean",
):
    assert row_field in smart_model_code, f"SmartDnsListModel.Row: нет поля {row_field}"
assert "SmartDnsSelector.orderForDisplay(entries, highlight, cache, now)" in smart_model_code, \
    "Порядок строк обязан приходить из SmartDnsSelector.orderForDisplay"
assert "SmartDnsResultCache.isFresh(" in smart_model_code, \
    "Просроченный кэш должен сбрасывать задержку и IP"
assert "SmartDnsResultCache.geminiStatus(" in smart_model_code, \
    "Статус строки берётся из кэша проверок"
assert "SmartDnsCatalog.protocolLabel(" in smart_model_code, \
    "Подпись протокола DoH/DoT/UDP — из каталога"
for smart_badge in ("Gemini OK", "Заблокирован", "Не проверен", "Недоступен"):
    assert f'"{smart_badge}"' in smart_model_code, \
        f"Плашка Smart DNS не умеет показывать «{smart_badge}»"
for smart_fun in ("fun rows(", "fun filterRows(", "fun filterCounts(", "fun summary("):
    assert smart_fun in smart_model_code, f"SmartDnsListModel: нет {smart_fun}"

smart_adapter_code = read_text(smart_adapter_path)
for adapter_marker in ("ListAdapter<SmartDnsListModel.Row",
                       "DiffUtil.ItemCallback<SmartDnsListModel.Row>",
                       "TunnelUi.pingColor(row.latencyMs)",
                       "BadgeStyle(R.color.state_running_container",
                       "onActions(row)"):
    assert adapter_marker in smart_adapter_code, f"SmartDnsAdapter: нет {adapter_marker}"
for smart_color in ("R.color.state_running_container", "R.color.state_blocked_container",
                    "R.color.state_stopped_container"):
    assert smart_color in smart_adapter_code, f"SmartDnsAdapter не использует {smart_color}"

smart_item_layout = read_text(smart_item_layout_path)
for smart_view in ("smartDnsCard", "smartDnsCurrent", "smartDnsProtocol",
                   "smartDnsName", "smartDnsAddress", "smartDnsDetails",
                   "smartDnsPing", "smartDnsBadge", "smartDnsMore"):
    assert f"@+id/{smart_view}" in smart_item_layout, \
        f"В item_smart_dns.xml нет {smart_view}"
assert "@drawable/bg_pill" in smart_item_layout, \
    "Плашка протокола и статуса в item_smart_dns.xml должны использовать bg_pill"
assert 'android:fontFamily="monospace"' in smart_item_layout and \
    'android:alpha="0.75"' in smart_item_layout, \
    "Адрес Smart DNS — моноширинный и приглушённый (alpha 0.75)"
assert "@drawable/ic_more_vert" in smart_item_layout, \
    "В строке Smart DNS нет кнопки «⋮»"

# Обычный режим не тронут: у него остаются свой адаптер и своя карточка.
assert "class ServerAdapter(" in adapter_code and "@+id/serverCard" in item_layout, \
    "Smart DNS не должен заменять ServerAdapter/item_server.xml обычного режима"

# Экран серверов: кнопка добавления, отдельный список и проверка без VPN.
assert "@+id/addSmartDnsButton" in servers_layout and \
    'android:text="Добавить DNS"' in servers_layout, \
    "В fragment_servers.xml нет кнопки «Добавить DNS»"
assert "private fun syncDisplayMode()" in servers_code, \
    "Нет переключения списка между узлами и каталогом Smart DNS"
assert "binding.serversList.adapter = expected" in servers_code, \
    "syncDisplayMode обязан переключать адаптер списка"
for smart_hide in ("binding.pingButton.isVisible = !smart",
                   "binding.refreshBaseButton.isVisible = !smart",
                   "binding.sortButton.isVisible = !smart",
                   "binding.chipFavorites.isVisible = !smart",
                   "binding.chipHidden.isVisible = !smart",
                   "binding.addSmartDnsButton.isVisible = smart"):
    assert smart_hide in servers_code, f"Smart DNS: нет {smart_hide}"
assert '"Smart DNS выключен · нажмите на сервер для подключения"' in servers_code, \
    "Баннер выключенного Smart DNS не объясняет, что список всё равно рабочий"
assert "SmartDnsProbe.probeAll(" in servers_code and \
    "Prefs.saveSmartDnsCache(" in servers_code, \
    "Проверка каталога без VPN должна писать результаты в кэш"
assert "smartDnsProbeJob?.cancel()" in servers_code and \
    "singleSmartDnsProbeJob?.cancel()" in servers_code, \
    "Фоновые пробы Smart DNS отменяются при уходе с экрана"
for smart_action in ("private fun selectSmartDnsServer(",
                     "private fun showSmartDnsActions(",
                     "private fun showAddSmartDnsDialog(",
                     "private fun removeSmartDns(",
                     "private fun probeSmartDns("):
    assert smart_action in servers_code, f"ServersFragment: нет {smart_action}"
assert '"Нельзя удалить последний Smart DNS"' in servers_code, \
    "Удаление последнего Smart DNS должно быть запрещено"
assert "SmartDnsCatalog.removeEntry(" in servers_code and \
    "SmartDnsCatalog.addEntry(" in servers_code, \
    "Удаление и добавление идут через чистый каталог"
assert "TunnelVpnService.ACTION_RESTART" in servers_code, \
    "Тап по Smart DNS в обычном работающем режиме должен перезапускать туннель"
assert "SmartDnsCatalog.DEFAULT_ENTRIES" in servers_code, \
    "«Сбросить пресеты» возвращает стартовый каталог"

# Настройки: третий движок, тумблер QUIC и бэкап.
assert "@+id/rbSmartDns" in settings_layout and 'android:text="Smart DNS"' in settings_layout, \
    "В modeGroup нет третьей кнопки «Smart DNS»"
assert "Prefs.MODE_SMART_DNS -> R.id.rbSmartDns" in settings_code, \
    "syncModeButtons не знает про режим Smart DNS"
assert "R.id.rbSmartDns -> Prefs.MODE_SMART_DNS" in settings_code, \
    "setupModeSelector не сохраняет режим Smart DNS"
assert "Prefs.isSmartDnsBlockQuic(requireContext())" in settings_code and \
    "Prefs.setSmartDnsBlockQuic(requireContext(), checked)" in settings_code, \
    "Тумблер QUIC не читает и не сохраняет настройку"
assert "binding.smartDnsBlockQuicSwitch.isVisible = smartDns" in settings_code and \
    "binding.smartDnsBlockQuicHint.isVisible = smartDns" in settings_code, \
    "Тумблер и подсказка QUIC видны только в режиме Smart DNS"
assert "binding.adBlockCheckBox.isVisible = !v2ray && !smartDns" in settings_code, \
    "В Smart DNS блокировка рекламы скрыта: DNS задаётся сервером"
export_body = settings_code.split("private fun buildBackupJson(")[1].split(
    "private fun importBackup("
)[0]
for backup_key in ('"smart_dns_entries"', '"smart_dns_selected"', '"smart_dns_block_quic"'):
    assert backup_key in export_body, f"Экспорт JSON не сохраняет {backup_key}"
    assert f"obj.has({backup_key})" in settings_code, \
        f"Импорт JSON не восстанавливает {backup_key} (обратная совместимость)"
assert "SmartDnsCatalog.serializeEntries(Prefs.getSmartDnsEntries(requireContext()))" in \
    settings_code, "Каталог Smart DNS в бэкап сохраняется через SmartDnsCatalog"
assert "SmartDnsCatalog.parseEntries(" in settings_code, \
    "Импорт каталога идёт через SmartDnsCatalog.parseEntries"
backup_body = settings_code.split("private fun importBackup(")[1]
for restored in ("syncModeButtons()", "updateContextualAvailability()",
                 "binding.smartDnsBlockQuicSwitch.isChecked"):
    assert restored in backup_body, f"Импорт бэкапа не обновляет {restored}"

# Главная: нейтральный флаг и имя Smart DNS вместо разбора URL как тега узла.
assert "TunnelState.SMART_DNS_FLAG" in home_code, \
    "Главная не показывает нейтральный флаг Smart DNS"
assert "snapshot.currentNodeLabel.ifEmpty { snapshot.currentNode }" in home_code, \
    "Главная должна показывать имя Smart DNS, а не разбирать URL как тег страны"
assert "SmartDnsSelector.pickOnStart(" in home_code and \
    '"Smart DNS: ${it.name}"' in home_code, \
    "При выключенном VPN главная показывает сервер следующего запуска"
assert "binding.quickTrust.isVisible = running && !smartDns" in home_code, \
    "В Smart DNS кнопка «Доверять» не нужна: проверка идёт напрямую"

# Шторка: в Smart DNS её строки — DNS-серверы с тем же ACTION_SELECT_SERVER.
assert "isSmartDnsActive()" in notifications_code and \
    "smartDnsAddress()" in notifications_code, \
    "Список серверов в шторке не умеет режим Smart DNS"
assert "SmartDnsListModel.rows(" in notifications_code, \
    "Строки шторки Smart DNS строятся той же моделью, что и экран"
assert "isSmartDnsActive = { activeSmartDnsSession }" in service and \
    "smartDnsAddress = { activeSmartDnsAddress }" in service, \
    "Сервис не передаёт шторке состояние Smart DNS"

smart_test_code = read_text(smart_model_test_path)
for smart_test in (
    "fun rowsBuildStatusLatencyAndProtocolLabels(",
    "fun rowsShowShortErrorBadgeForFreshFailure(",
    "fun rowsSearchMatchesNameAddressProtocolAndResolvedIp(",
    "fun fastFilterUsesDnsLatencyNotFullHttpsTime(",
    "fun fastFilterFallsBackToTotalLatencyWhenDnsIsUnknown(",
    "fun summaryCountsStatusesAndAveragesMeasuredLatency(",
):
    assert smart_test in smart_test_code, f"SmartDnsListModelTest: нет {smart_test}"


# --- Часть 13: фоновые операции UI, ротация логов и правила переноса данных ---
app_log_code = read_text(f"{BASE}/AppLog.kt")
assert "private const val OLD_FILE_NAME" in app_log_code, "Нет имени предыдущей ротации лога"
assert "old.readText()" in app_log_code and "file.readText()" in app_log_code, \
    "dump() обязан склеивать предыдущий файл ротации с текущим"
for log_async in ("viewLifecycleOwner.lifecycleScope.launch", "Dispatchers.IO",
                  "AppLog.dump()", "LogSharing.prepare(", "showLogsDialog("):
    assert log_async in settings_code, f"shareLogs должен работать в фоне: нет {log_async}"
assert "withContext(Dispatchers.IO) { AppLog.clear() }" in settings_code, \
    "Кнопка «Очистить» должна чистить логи в фоне"
assert "Нельзя удалить последний источник" in settings_code, \
    "Последний источник подписки нельзя удалять: prefs молча подменят его дефолтным"
assert "val prevDynamicColors = Prefs.isDynamicColorsEnabled(requireContext())" in settings_code and \
    "activity?.recreate()" in settings_code, \
    "Импорт бэкапа обязан пересоздать Activity при смене Material You"
assert "Импортирован режим v2rayNG" in settings_code and \
    "TunnelVpnService.ACTION_STOP" in settings_code, \
    "Импорт режима v2rayNG не должен предлагать перезапуск встроенного VPN"
assert "refreshCacheSnapshotAsync()" in servers_code, \
    "onResume списка серверов не должен читать кэш конфига синхронно"
assert "ActivityResultContracts.RequestPermission()" in main_code and \
    "notificationPermissionLauncher.launch(" in main_code and \
    "requestPermissions(" not in main_code, \
    "Разрешение на уведомления запрашивается через Activity Result API"
assert "override fun onDestroy()" in launcher_code and \
    "isChangingConfigurations" in launcher_code and \
    "TunnelVpnService.ACTION_STOP" in launcher_code, \
    "Закрытие ярлыка мимо карточки должно гасить незавершённый запуск туннеля"

rules_path = "app/src/main/res/xml/data_extraction_rules.xml"
assert os.path.exists(rules_path), "Нет правил переноса данных (data_extraction_rules.xml)"
rules_xml = read_text(rules_path)
assert rules_xml.count('<exclude domain="sharedpref" path="." />') >= 2 and \
    rules_xml.count('<exclude domain="file" path="." />') >= 2, \
    "sharedpref и file обязаны исключаться из cloud-backup и device-transfer"
assert 'android:dataExtractionRules="@xml/data_extraction_rules"' in manifest_code, \
    "Манифест не ссылается на data_extraction_rules (Android 12+)"
assert 'android:allowBackup="false"' in manifest_code, \
    "allowBackup=false нужен для старых версий Android"

# --- Часть 14: параллельный скан Gemini на четырёх probe-слотах ---
# Скан проверяет 3–4 узла одновременно. Для этого конфиг держит столько же независимых
# пар «selector + локальный http-вход» на портах 2080..2083: два воркера никогда не
# переключают один `probe` друг у друга, а пробы не стоят в одной очереди.
assert "const val PROBE_SLOT_COUNT = 4" in parser_code, \
    "Слотов проб должно быть 4: скан ускоряется в 3–4 раза"
for helper in (
    "fun probeOutboundTag(slotIndex: Int): String",
    "fun probeInboundTag(slotIndex: Int): String",
    "fun probeProxyPort(slotIndex: Int): Int",
):
    assert helper in parser_code, f"SubscriptionParser: нет {helper}"
assert parser_code.count("for (slotIndex in 0 until PROBE_SLOT_COUNT)") >= 4, \
    "Селекторы, http-входы, DNS- и route-правила обязаны собираться циклом по слотам"
for expected in (
    'put("tag", probeOutboundTag(slotIndex))',
    'put("tag", probeInboundTag(slotIndex))',
    'put("listen_port", probeProxyPort(slotIndex))',
    "put(probeInboundTag(slotIndex))",
    '.put("outbound", probeOutboundTag(slotIndex))',
):
    assert expected in parser_code, f"Слоты проб: нет {expected}"
assert parser_code.count('put("type", "http")') == 1, \
    "HTTP-входы слотов собираются одним циклом, а не копипастой"
# Пароль синхронизируется на всех http-входах: иначе проба на 2081..2083 получает 407.
assert "private fun applyLocalProxyPassword(" in parser_code and \
    'if (inbound.optString("type") != "http") continue' in parser_code and \
    "return if (changed) root.toString() else configJson" in parser_code, \
    "ensureLocalProxyPassword обязан править все http-входы и не пересобирать конфиг зря"

# Кэш конфига обязан пересобраться: в старых файлах остался формат sing-box v1.10.
assert 'const val CACHE_FILE_NAME = "singbox_config_v15.json"' in service, \
    "Кэш конфига должен быть пересобран под четыре слота и формат v1.11 (v15)"
assert "private val LEGACY_CACHE_FILE_NAMES = listOf(" in service, \
    "Нет списка старых имён кэша — их нечем удалять"
legacy_cache_v13 = "singbox_config_" + "v13.json"
legacy_cache_v14 = "singbox_config_" + "v14.json"
for legacy_cache_name in (legacy_cache_v13, legacy_cache_v14):
    assert f'"{legacy_cache_name}"' in service, \
        f"Старый кэш {legacy_cache_name} не удаляется"
    assert service.count(legacy_cache_name) == 1, \
        f"Имя {legacy_cache_name} должно встречаться только в списке для удаления"
assert service.count("deleteLegacyCacheFile()") >= 2, \
    "Старые кэши удаляются при старте и при записи нового"
for checked_path in (
    "app/src/main/java/com/example/googleautotunnel/SubscriptionParser.kt",
    "app/src/test/java/com/example/googleautotunnel/SubscriptionParserTest.kt",
    "app/src/test/java/com/example/googleautotunnel/GeminiScannerTest.kt",
):
    checked_text = read_text(checked_path)
    for legacy_cache_name in (legacy_cache_v13, legacy_cache_v14):
        assert legacy_cache_name not in checked_text, \
            f"Старое имя кэша осталось в {checked_path}"

# Сканер: слот протаскивается в пробу, параллельный проход держит поток за слотом.
assert "data class ProbeSlot(val outboundTag: String, val proxyPort: Int)" in \
    gemini_scanner_code, "Нет модели ProbeSlot"
assert "val DEFAULT_PROBE_SLOT = ProbeSlot(" in gemini_scanner_code, \
    "Нет слота по умолчанию для одиночных операций"
assert "fun availableProbeSlots(proxies: JSONObject): List<ProbeSlot>" in \
    gemini_scanner_code, "Нет проверки доступных слотов по Clash API"
assert "slot: ProbeSlot = DEFAULT_PROBE_SLOT" in gemini_scanner_code, \
    "Слот должен быть необязательным параметром проб"
assert "clashApi.selectProxy(slot.outboundTag, node)" in gemini_scanner_code and \
    "proxyPort = slot.proxyPort" in gemini_scanner_code, \
    "Проба обязана переключать селектор слота и идти на его порт"
assert "val slots = availableProbeSlots(proxies).ifEmpty { listOf(DEFAULT_PROBE_SLOT) }" in \
    gemini_scanner_code, \
    "Скан обязан брать слоты из Clash API, а без них — падать на слот 0"
assert "if (slots.size > 1 && scanTotal > 1)" in gemini_scanner_code, \
    "Один слот или один узел — последовательный проход без пула"
assert "Executors.newFixedThreadPool(workerCount)" in gemini_scanner_code and \
    "isDaemon = true" in gemini_scanner_code and \
    "val index = nextIndex.getAndIncrement()" in gemini_scanner_code, \
    "Параллельный скан: пул daemon-потоков и AtomicInteger-раздача узлов"
for counter in ("AtomicBoolean(false)", "AtomicReference<String?>(null)",
                "ConcurrentHashMap.newKeySet()", "synchronized(bestLock)"):
    assert counter in gemini_scanner_code, f"Параллельный скан: нет {counter}"
assert "pool.awaitTermination(PROBE_POOL_WAIT_STEP_MS, TimeUnit.MILLISECONDS)" in \
    gemini_scanner_code and "pool.shutdownNow()" in gemini_scanner_code and \
    "if (interrupted) Thread.currentThread().interrupt()" in gemini_scanner_code, \
    "«Стоп скан» и остановка VPN обязаны обрывать все слоты"
assert "pool.shutdown()" in gemini_scanner_code, \
    "Пул закрывается для новых задач: иначе awaitTermination ждёт до конца бюджета"
assert "val switched = clashApi.currentSelectedNode() == best.name || selectNode(best.name)" in \
    gemini_scanner_code, \
    "Рабочий селектор переключается один раз и с проверкой Boolean"
assert "fastReturnOnPageOk = !sweepAll" in gemini_scanner_code, \
    "Обычный скан должен оставаться быстрым (fastReturnOnPageOk)"

for expected in (
    "fun buildsFourProbeSlotsWithOwnPortsAndRoutes(",
    "fun ensureLocalProxyPasswordUpdatesEveryProbeInbound(",
):
    assert expected in parser_test_code, f"SubscriptionParserTest: нет {expected}"
scanner_test_code = read_text(
    "app/src/test/java/com/example/googleautotunnel/GeminiScannerTest.kt"
)
for expected in (
    "fun availableProbeSlots_detectsAllFourSlots(",
    "fun availableProbeSlots_fallsBackToSingleSlotForOldConfig(",
    "fun availableProbeSlots_returnsEmptyWithoutProbeGroup(",
):
    assert expected in scanner_test_code, f"GeminiScannerTest: нет {expected}"

# --- Часть 15: ядро sing-box v1.11.15 и формат конфигов v1.11 ---
# v1.11 пометил устаревшими `inet4_address`/`inet6_address`, `inbound.sniff` и
# специальные outbound'ы `dns`/`block`: их заменили массив `tun.address` и действия
# правил `sniff` / `hijack-dns` / `reject`. Ядро собирается из тега v1.11.15.
workflow = read_text(".github/workflows/build-apk.yml")
assert "libbox-v1.11.15-arm64-clash-v1" in workflow, \
    "Кэш libbox.aar должен быть собран из sing-box v1.11.15"
assert "go-version: '1.24'" in workflow, \
    "sing-box v1.11.x собирается на Go ^1.24"
assert "gomobile@v0.1.4" in workflow and "gobind@v0.1.4" in workflow, \
    "gomobile/gobind обязаны быть v0.1.4 (Makefile lib_install sing-box v1.11.15)"
assert "--branch v1.11.15" in workflow, "Ядро должно клонироваться из тега v1.11.15"
for build_tag in ("with_gvisor", "with_quic", "with_wireguard", "with_ech",
                  "with_utls", "with_clash_api"):
    assert build_tag in workflow, f"Тег сборки {build_tag} потерян"

# Массив адресов TUN вместо Deprecated inet4_address/inet6_address.
assert 'put("address", JSONArray().put("172.19.0.1/30").put("fdfe:dcba:9876::1/126"))' in \
    parser_code, "tun-in в парсере обязан использовать массив address (v1.11)"
assert 'put("inet4_address"' not in parser_code and 'put("inet6_address"' not in parser_code, \
    "inet4_address/inet6_address должны быть удалены из парсера"
assert 'put("address", JSONArray().put(TUN_INET4_ADDRESS).put(TUN_INET6_ADDRESS))' in \
    smart_config_code, "tun-in Smart DNS обязан использовать массив address (v1.11)"
assert 'put("sniff", true)' not in parser_code, \
    "sniff у tun-in парсера удалён: протоколы распознаёт правило-действие"

# Правила-действия вместо outbound'ов dns/block.
assert 'put(JSONObject().put("action", "sniff"))' in parser_code, \
    "Первым правилом route.rules должен идти {\"action\":\"sniff\"}"
assert 'put(JSONObject().put("protocol", "dns").put("action", "hijack-dns"))' in parser_code, \
    "DNS-перехват в парсере обязан использовать действие hijack-dns"
assert 'put(JSONObject().put("type", "dns").put("tag", "dns-out"))' not in parser_code, \
    "Outbound dns-out удалён в v1.11"
assert 'put("type", "block")' not in smart_config_code and \
    'put("type", "dns")' not in smart_config_code, \
    "Специальные outbound'ы block/dns удалены в v1.11"
assert 'private const val ACTION_SNIFF = "sniff"' in smart_config_code and \
    'private const val ACTION_HIJACK_DNS = "hijack-dns"' in smart_config_code and \
    'private const val ACTION_REJECT = "reject"' in smart_config_code, \
    "Smart DNS обязан собирать правила на действиях v1.11"
# Порядок важен: без sniff правило `protocol: dns` в Smart DNS не сработает.
smart_rules_block = smart_config_code.split('"rules",', 1)[1]
assert smart_rules_block.index("ACTION_SNIFF") < smart_rules_block.index("ACTION_HIJACK_DNS"), \
    "В Smart DNS правило sniff обязано идти перед hijack-dns"

# Обновление default interface: v1.11 добавил isExpensive/isConstrained.
assert "fun defaultInterfaceArguments(" in platform_adapter_code, \
    "Нет хелпера аргументов updateDefaultInterface"
assert "metered ?: false, false" in platform_adapter_code, \
    "4-аргументная форма: isExpensive из лимитности, isConstrained = false"
assert "it.parameterTypes.size == 4 || it.parameterTypes.size == 2" in platform_adapter_code, \
    "updateDefaultInterface ищется под обе сигнатуры (v1.11 и v1.10)"
assert "NET_CAPABILITY_NOT_METERED" in platform_adapter_code, \
    "isExpensive вычисляется через NET_CAPABILITY_NOT_METERED"
assert 'String::class.java -> ""' in platform_adapter_code, \
    "Прокси не должен возвращать null там, где JNI ждёт строку"

# Нигде не должно остаться старого тега ядра.
old_kernel_tag = "v1." + "10.7"
assert old_kernel_tag not in workflow, "В workflow остался старый тег ядра"
stale_kernel_mentions = []
for walk_root, _walk_dirs, walk_files in os.walk("app/src"):
    for walk_name in walk_files:
        if not walk_name.endswith((".kt", ".xml", ".json")):
            continue
        walk_path = os.path.join(walk_root, walk_name)
        if old_kernel_tag in read_text(walk_path):
            stale_kernel_mentions.append(walk_path)
assert not stale_kernel_mentions, \
    f"Упоминания старого ядра остались: {stale_kernel_mentions}"

# Тесты формата v1.11 и обеих сигнатур libbox.
platform_adapter_test_code = read_text(
    "app/src/test/java/com/example/googleautotunnel/LibboxPlatformAdapterTest.kt"
)
for expected in (
    "fun defaultInterfaceArguments_supportsBothLibrarySignatures(",
    "fun defaultInterfaceArguments_treatsUnknownMeteredAsNotExpensive(",
):
    assert expected in platform_adapter_test_code, \
        f"LibboxPlatformAdapterTest: нет {expected}"
smart_config_test_code = read_text(
    "app/src/test/java/com/example/googleautotunnel/SmartDnsConfigBuilderTest.kt"
)
assert "fun configUsesOnlyRuleActionsAndUnifiedTunAddress(" in smart_config_test_code, \
    "SmartDnsConfigBuilderTest: нет проверки формата v1.11"
route_patcher_test_code = read_text(
    "app/src/test/java/com/example/googleautotunnel/ConfigRoutePatcherTest.kt"
)
assert "fun keepsActionRulesWhileAddingLocalDomainRule(" in route_patcher_test_code, \
    "ConfigRoutePatcherTest: нет проверки правил-действий v1.11"

# --- Часть 16: вкладка «Радар соединений» (живые потоки sing-box) ---
radar_path = f"{BASE}/RadarFragment.kt"
radar_model_path = f"{BASE}/ConnectionRadarModel.kt"
radar_adapter_path = f"{BASE}/ConnectionRadarAdapter.kt"
radar_view_path = f"{BASE}/TrafficSparklineView.kt"
for path in (radar_path, radar_model_path, radar_adapter_path, radar_view_path):
    assert os.path.exists(path), f"Нет {path}"

radar_code = read_text(radar_path)
radar_model_code = read_text(radar_model_path)
radar_adapter_code = read_text(radar_adapter_path)
radar_view_code = read_text(radar_view_path)
clash_code = read_text(f"{BASE}/ClashApiClient.kt")
radar_layout = read_text("app/src/main/res/layout/fragment_radar.xml")
radar_item_layout = read_text("app/src/main/res/layout/item_connection.xml")
radar_sheet_layout = read_text("app/src/main/res/layout/bottom_sheet_connection_actions.xml")
radar_strings = read_text("app/src/main/res/values/strings.xml")

# Четвёртая вкладка в нижнем меню — между «Серверами» и «Настройками».
assert "@+id/nav_radar" in menu_layout, "В меню вкладок нет nav_radar"
assert (menu_layout.index("@+id/nav_servers") < menu_layout.index("@+id/nav_radar")
        < menu_layout.index("@+id/nav_settings")), \
    "«Радар» обязан стоять между «Серверами» и «Настройками»"
assert "@drawable/ic_tab_radar" in menu_layout, "У вкладки «Радар» нет иконки ic_tab_radar"
assert "@string/radar_tab_title" in menu_layout, "Подпись вкладки берётся из strings.xml"
assert 'app:labelVisibilityMode="labeled"' in main_layout, \
    "С четырьмя вкладками подписи обязаны быть видны (labelVisibilityMode=labeled)"
assert 'R.id.nav_radar -> "tab_radar"' in main_code, "MainActivity не переключает вкладку радара"
assert "R.id.nav_radar -> RadarFragment()" in main_code, "MainActivity не создаёт RadarFragment"
assert "class RadarFragment : Fragment(), TabScrollable" in radar_code, \
    "RadarFragment обязан реализовывать TabScrollable"
assert "override fun scrollToTop()" in radar_code, "Радар не умеет прокручиваться к началу"

# Разбор `GET /connections`: модели и парсер — в companion object, без Android API.
for model in ("data class RawConnection(",
              "data class ConnectionsSnapshot(",
              "fun parseConnectionsSnapshot(json: String?)"):
    assert model in clash_code, f"ClashApiClient: нет {model}"
assert 'optJSONObject("metadata")' in clash_code, "metadata обязана читаться вложенным объектом"
assert 'optString("destinationIP", "")' in clash_code, "IP берётся из metadata.destinationIP"
assert 'optString("host", "")' in clash_code and 'optString("network", "")' in clash_code and \
    'optString("type", "")' in clash_code, "host/network/type читаются из metadata"
assert 'is Number -> port.toInt()' in clash_code and \
    'is String -> port.trim().toIntOrNull() ?: 0' in clash_code, \
    "destinationPort приходит и строкой, и числом"
assert "fun fetchConnectionsSnapshot(" in clash_code, "Нет fetchConnectionsSnapshot"
assert "fun closeConnection(id: String): Boolean" in clash_code, "Нет closeConnection"
assert "ClashApiPath.encodeSegment(id)" in clash_code, "id обязан кодироваться как сегмент пути"
assert 'fun parseTrafficTotals(json: String?): Pair<Long, Long>?' in clash_code and \
    'fun trafficTotals(): Pair<Long, Long>? = parseTrafficTotals(get("/connections"))' in clash_code, \
    "trafficTotals/parseTrafficTotals должны остаться прежними"

# Чистая модель радара: категории, страны, адреса, размеры, скорости и фильтры.
for api in ('enum class Category { PROXY, DIRECT, REJECT }',
            'enum class Filter { ALL, PROXY, DIRECT, REJECT }',
            "fun classifyCategory(chains: List<String>, rule: String = \"\"): Category",
            "fun extractCountryCode(chains: List<String>): String?",
            "fun formatEndpoint(",
            "fun formatBytes(bytes: Long): String",
            "fun buildRows(",
            "fun filterCounts(rows: List<ConnectionRow>): FilterCounts",
            "fun filterRows("):
    assert api in radar_model_code, f"ConnectionRadarModel: нет {api}"
assert "GeminiRegions.codeOfTag(tag)" in radar_model_code and 'code != "EU"' in radar_model_code, \
    "Страна берётся из любого звена цепочки, обобщённый EU пропускается"
assert 'it.startsWith("probe-")' in radar_model_code, \
    "probe-звенья обязаны считаться прокси-звеном, а не direct"
assert "rxBytesPerSec" in radar_model_code and "txBytesPerSec" in radar_model_code and \
    "elapsedMs > 0L" in radar_model_code, \
    "Скорость считается по дельте счётчиков и времени между снимками"

# Вёрстка: шапка с live-точкой, карточка сводки, поиск, чипы и список.
for view_id in ("radarLiveDot", "radarPauseButton", "radarCloseAllButton",
                "radarSummaryCard", "radarSummaryCount", "radarSummarySpeed",
                "radarSparkline", "radarSummaryFooter", "radarSearchLayout",
                "radarSearch", "radarFilterChips", "radarChipAll", "radarChipProxy",
                "radarChipDirect", "radarChipReject", "radarList",
                "radarEmpty", "radarEmptyTitle", "radarEmptyText", "radarEmptyStartVpn"):
    assert f"@+id/{view_id}" in radar_layout, f"В fragment_radar.xml нет {view_id}"
for attr in ('app:cardBackgroundColor="?attr/colorSurfaceContainer"',
             'app:strokeColor="?attr/colorOutlineVariant"',
             'app:cardCornerRadius="20dp"',
             'app:singleSelection="true"',
             'app:selectionRequired="true"',
             'android:background="?attr/selectableItemBackgroundBorderless"'):
    assert attr in radar_layout, f"fragment_radar.xml: нет {attr}"
assert "<com.example.googleautotunnel.TrafficSparklineView" in radar_layout, \
    "В карточке сводки нет мини-графика"
assert 'android:layout_height="84dp"' in radar_layout, "График должен быть высотой 84dp"
assert 'android:fontFeatureSettings="tnum"' in radar_layout, \
    "Скорость и счётчики сводки — табличные цифры"
assert "?attr/colorOnSurface" in radar_layout and "?attr/colorOnSurfaceVariant" in radar_layout, \
    "Тексты радара обязаны брать цвета из темы"
assert "@drawable/bg_circle_badge" in radar_layout, "Live-точка рисуется на bg_circle_badge"

# Карточка строки и шторка деталей: id и стиль на месте.
for view_id in ("connectionCard", "connectionEndpoint", "connectionSubtitle",
                "connectionCategory"):
    assert f"@+id/{view_id}" in radar_item_layout, f"В item_connection.xml нет {view_id}"
assert 'android:fontFeatureSettings="tnum"' in radar_item_layout, \
    "Подзаголовок строки — табличные цифры"
assert "@drawable/bg_pill" in radar_item_layout, "Плашка категории рисуется на bg_pill"
assert 'app:cardCornerRadius="16dp"' in radar_item_layout and \
    'app:cardElevation="0dp"' in radar_item_layout, \
    "Карточка соединения: скругление 16dp и нулевая тень (как в списке серверов)"
for view_id in ("sheetEndpoint", "sheetSubtitle", "sheetCategory", "sheetDetailIp",
                "sheetDetailNetwork", "sheetDetailChains", "sheetDetailRule",
                "sheetDetailTraffic", "sheetDetailStart", "sheetCopyEndpoint",
                "sheetCloseConnection"):
    assert f"@+id/{view_id}" in radar_sheet_layout, \
        f"В bottom_sheet_connection_actions.xml нет {view_id}"
assert "BottomSheetDragHandleView" in radar_sheet_layout, "У шторки нет drag handle"
assert 'android:background="?attr/selectableItemBackground"' in radar_sheet_layout, \
    "Строки шторки должны быть кликабельными (ripple)"
# Ни одного литерального hex-цвета: только атрибуты темы и ресурсы state_*.
for layout_name, layout_text in (("fragment_radar", radar_layout),
                                 ("item_connection", radar_item_layout),
                                 ("bottom_sheet_connection_actions", radar_sheet_layout)):
    assert not re.search(r"#[0-9A-Fa-f]{6}", layout_text), \
        f"{layout_name}.xml не должен содержать литеральных hex-цветов"

# Адаптер: ListAdapter/DiffUtil, плашки категорий и тактильный отклик.
assert "ListAdapter<ConnectionRadarModel.ConnectionRow" in radar_adapter_code, \
    "Список радара должен идти через ListAdapter"
assert "DiffUtil.ItemCallback" in radar_adapter_code, "Строки сравниваются через DiffUtil"
assert "oldItem.id == newItem.id" in radar_adapter_code, "areItemsTheSame — по id соединения"
assert "oldItem == newItem" in radar_adapter_code, "areContentsTheSame — по равенству строк"
assert "TunnelUi.hapticTap(it)" in radar_adapter_code, "Тап по карточке даёт тактильный отклик"
for color in ("R.color.state_running", "R.color.state_running_container",
              "R.color.state_direct", "R.color.state_direct_container",
              "R.color.state_blocked", "R.color.state_blocked_container"):
    assert color in radar_adapter_code, f"Плашка категории не использует {color}"

# Мини-график: своя View без внешних библиотек.
assert "class TrafficSparklineView" in radar_view_code, "Нет TrafficSparklineView"
assert "const val MAX_POINTS = 60" in radar_view_code, "Окно графика — 60 замеров"
assert "fun submitSamples(values: List<Long>)" in radar_view_code, "Нет submitSamples"
assert "fun clear()" in radar_view_code, "Нет clear"
assert "LinearGradient(" in radar_view_code and "override fun onSizeChanged(" in radar_view_code, \
    "Градиент пересобирается только при смене высоты, а не в onDraw"
assert "quadTo(" in radar_view_code, "Кривая графика должна быть плавной"
assert "DashPathEffect(" in radar_view_code, "Линия-ориентир должна быть пунктирной"
assert "R.color.state_running" in radar_view_code, "График рисуется цветом state_running"

# Управление опросом: только с видимой вкладки и только во встроенном движке.
for expected in ("private var pollJob: Job? = null",
                 "private fun syncPolling()",
                 "override fun onStart()",
                 "override fun onResume()",
                 "override fun onHiddenChanged(hidden: Boolean)",
                 "override fun onStop()",
                 "override fun onDestroyView()"):
    assert expected in radar_code, f"RadarFragment: нет {expected}"
assert "pollJob?.cancel()" in radar_code, "Опрос обязан отменяться при уходе с экрана"
assert "if (pollJob?.isActive == true) return" in radar_code, \
    "Второй цикл опроса не должен запускаться поверх первого"
assert "Prefs.MODE_V2RAYNG" in radar_code, "Радар обязан учитывать режим v2rayNG"
assert "TunnelVpnService.isRunning" in radar_code, \
    "Опрос разрешён только при работающем туннеле"
assert "withContext(Dispatchers.IO) { clashApi.fetchConnectionsSnapshot() }" in radar_code, \
    "Снимок Clash API читается в IO-потоке"
assert "delay(POLL_INTERVAL_MS)" in radar_code and \
    "const val POLL_INTERVAL_MS = 2_000L" in radar_code, "Период опроса — 2 секунды"
for reset in ("lastSampleElapsedMs = 0L", "previousById = emptyMap()", "previousTotals = null"):
    assert reset in radar_code, f"База скоростей не сбрасывается: {reset}"
assert "supportsChangeAnimations = false" in radar_code, \
    "Карточки не должны мигать при обновлении скоростей"
assert "clashApi.closeAllConnections()" in radar_code and \
    "clashApi.closeConnection(row.id)" in radar_code, \
    "Соединения закрываются через Clash API"
assert "MaterialAlertDialogBuilder" in radar_code and \
    "R.string.radar_confirm_close_all_title" in radar_code, \
    "Закрытие всех соединений требует подтверждения"
assert "detailsSheet?.dismiss()" in radar_code, "Шторка деталей закрывается в onDestroyView"
assert "binding.radarList.adapter = null" in radar_code, "Адаптер обнуляется в onDestroyView"
assert "ActivityResultContracts.StartActivityForResult()" in radar_code and \
    "VpnService.prepare(" in radar_code, "«Включить VPN» идёт через Activity Result API"
assert "ConnectionRadarModel.filterRows(" in radar_code, "Фильтры применяются моделью"
assert "ConnectionRadarModel.filterCounts(" in radar_code, "Счётчики чипов считает модель"
assert "TunnelState.formatSpeed(" in radar_code, "Скорости форматируются через TunnelState"

# Тексты радара живут в strings.xml, цвета — в colors.xml обеих тем.
for string_name in ("radar_tab_title", "radar_title", "radar_live_desc", "radar_pause",
                    "radar_resume", "radar_close_all", "radar_active_count", "radar_speed",
                    "radar_footer_live", "radar_footer_paused", "radar_sparkline_desc",
                    "radar_search_hint", "radar_chip_all", "radar_chip_proxy",
                    "radar_chip_direct", "radar_chip_reject", "radar_chip_count",
                    "radar_v2rayng_title", "radar_v2rayng_text", "radar_offline_title",
                    "radar_offline_text", "radar_start_vpn", "radar_empty_title",
                    "radar_empty_text", "radar_empty_search_title", "radar_empty_search_text",
                    "radar_confirm_close_all_title", "radar_closed_all",
                    "radar_connection_closed", "radar_connection_already_closed",
                    "radar_sheet_copy", "radar_sheet_close", "radar_detail_ip",
                    "radar_detail_network", "radar_detail_chains", "radar_detail_rule",
                    "radar_detail_traffic", "radar_detail_start"):
    assert f'name="{string_name}"' in radar_strings, f"В strings.xml нет {string_name}"
for phrase in ("Радар соединений", "Недоступно в режиме v2rayNG", "Туннель выключен",
               "Активных соединений нет", "Ничего не найдено", "Поиск домена",
               "Включить VPN", "Копировать домен", "Закрыть соединение"):
    assert phrase in radar_strings, f"В strings.xml нет текста «{phrase}»"

values_colors = read_text("app/src/main/res/values/colors.xml")
night_colors = read_text("app/src/main/res/values-night/colors.xml")
for color_name in ("state_direct", "state_direct_container"):
    assert f'name="{color_name}"' in values_colors, f"В colors.xml нет {color_name}"
    assert f'name="{color_name}"' in night_colors, f"В values-night/colors.xml нет {color_name}"

# Иконки новой вкладки: 24dp и нейтральный #FF000000 под tint.
for icon_name in ("ic_tab_radar", "ic_pause", "ic_play_arrow", "ic_delete", "ic_search"):
    icon_path = f"app/src/main/res/drawable/{icon_name}.xml"
    assert os.path.exists(icon_path), f"Нет иконки {icon_name}.xml"
    icon_code = read_text(icon_path)
    assert 'android:width="24dp"' in icon_code and 'android:height="24dp"' in icon_code, \
        f"{icon_name}.xml должен быть 24×24dp"
    assert 'android:fillColor="#FF000000"' in icon_code, \
        f"{icon_name}.xml: цвет задаётся tint'ом, внутри вектора — #FF000000"

# JVM-тесты: разбор Clash API и чистая модель радара.
clash_test_path = "app/src/test/java/com/example/googleautotunnel/ClashApiClientTest.kt"
clash_test_code = read_text(clash_test_path)
for expected in ("fun parseConnectionsSnapshot_readsNestedMetadataAndChains(",
                 "fun parseConnectionsSnapshot_acceptsNumericPortAndMissingMetadata(",
                 "fun parseConnectionsSnapshot_treatsMissingListAsEmptyAndBrokenJsonAsNull(",
                 "fun closeConnection_deletesEncodedIdAndRejectsBlankId("):
    assert expected in clash_test_code, f"ClashApiClientTest: нет {expected}"
radar_test_code = read_text(
    "app/src/test/java/com/example/googleautotunnel/ConnectionRadarModelTest.kt"
)
for expected in ("fun classifyCategory_prefersRejectAndIgnoresChainOrder(",
                 "fun classifyCategory_treatsProbeChainsAsProxyLinks(",
                 "fun extractCountryCode_findsTagAnywhereAndSkipsEu(",
                 "fun formatEndpoint_prefersHostAndBracketsIpv6(",
                 "fun formatBytes_formatsRussianUnitsAndClampsNegatives(",
                 "fun buildRows_computesSpeedsFromCountersAndIgnoresRegression(",
                 "fun buildRows_returnsZeroSpeedsWithoutElapsedTime(",
                 "fun buildRows_ordersByVolumeThenEndpointWhenSpeedsAreEqual(",
                 "fun buildRows_derivesLabelsCategoryAndCountry(",
                 "fun filterCountsAndRowsSplitByCategoryAndSearch("):
    assert expected in radar_test_code, f"ConnectionRadarModelTest: нет {expected}"

# --- Часть 17: стиль прозрачности «Стекло» (Выкл / Градиент / Обои) ---
glass_path = f"{BASE}/GlassMode.kt"
glass_bg_path = f"{BASE}/GlassBackgroundDrawable.kt"
glass_test_path = "app/src/test/java/com/example/googleautotunnel/GlassModeTest.kt"
for path in (glass_path, glass_bg_path, glass_test_path):
    assert os.path.exists(path), f"Нет {path}"

glass_code = read_text(glass_path)
glass_bg_code = read_text(glass_bg_path)
glass_test_code = read_text(glass_test_path)
glass_strings = read_text("app/src/main/res/values/strings.xml")
themes_xml = read_text("app/src/main/res/values/themes.xml")
values_colors_xml = read_text("app/src/main/res/values/colors.xml")
night_colors_xml = read_text("app/src/main/res/values-night/colors.xml")

for marker in ('const val OFF = "off"', 'const val GRADIENT = "gradient"',
               'const val WALLPAPER = "wallpaper"', "const val DEFAULT = OFF",
               "fun normalize(raw: String?): String",
               "fun isEnabled(raw: String?): Boolean = normalize(raw) != OFF",
               "fun isGradient(raw: String?): Boolean = normalize(raw) == GRADIENT",
               "fun isWallpaper(raw: String?): Boolean = normalize(raw) == WALLPAPER"):
    assert marker in glass_code, f"GlassMode: нет {marker}"

assert 'const val KEY_GLASS_MODE = "glass_mode"' in prefs_code, "В Prefs нет KEY_GLASS_MODE"
assert "fun getGlassMode(context: Context): String = GlassMode.normalize(" in prefs_code, \
    "Prefs не отдаёт стиль прозрачности через GlassMode.normalize"
assert "fun setGlassMode(context: Context, mode: String)" in prefs_code, \
    "Prefs не сохраняет стиль прозрачности"
assert "getString(KEY_GLASS_MODE, null) == normalized" in prefs_code, \
    "setGlassMode не должен перезаписывать prefs тем же значением"

# Цвета стекла симметричны в обеих палитрах — hex-литералов в layout нет.
for color_name in ("glass_surface_container", "glass_surface_container_high",
                   "glass_surface_container_low", "glass_outline", "glass_nav_surface",
                   "glass_scrim_blur", "glass_scrim_solid", "glass_bg_top",
                   "glass_bg_bottom", "glass_glow_running", "glass_glow_starting",
                   "glass_glow_stopped"):
    assert f'name="{color_name}"' in values_colors_xml, f"В colors.xml нет {color_name}"
    assert f'name="{color_name}"' in night_colors_xml, \
        f"В values-night/colors.xml нет {color_name}"

# Оверлей стекла подменяет плотные контейнеры на полупрозрачные.
assert 'name="ThemeOverlay.GoogleAutoTunnel.Glass"' in themes_xml, "Нет оверлея стекла"
for attr, color in (("colorSurfaceContainer", "glass_surface_container"),
                    ("colorSurfaceContainerHigh", "glass_surface_container_high"),
                    ("colorSurfaceContainerLow", "glass_surface_container_low"),
                    ("colorOutlineVariant", "glass_outline")):
    assert f'<item name="{attr}">@color/{color}</item>' in themes_xml, \
        f"Оверлей стекла не подменяет {attr} на @color/{color}"

# Окно «Обоев»: отдельный оверлей темы, по-прежнему без android:windowIsTranslucent
# (этот флаг ломает adjustResize в «Выкл»/«Градиент»).
assert 'name="ThemeOverlay.GoogleAutoTunnel.Wallpaper"' in themes_xml, \
    "Нет оверлея окна для режима «Обои»"
assert '<item name="android:windowShowWallpaper">true</item>' in themes_xml, \
    "Оверлей «Обоев» не просит показать системные обои"
assert '<item name="android:windowBackground">@android:color/transparent</item>' in themes_xml, \
    "Фон окна «Обоев» должен быть прозрачным"

# Живой фон «Градиента»: шейдеры только в onBoundsChange, свечение — 360 мс
# (второй слой контр-свечения и «дыхание» в фазе STARTING — из пакета glass_fx_v2).
for marker in ("class GlassBackgroundDrawable", "LinearGradient(", "RadialGradient(",
               "override fun onBoundsChange(",
               "fun setGlowColor(color: Int, animate: Boolean = true)",
               "fun setBreathing(enabled: Boolean)",
               "fun stopAnimation()", "GLOW_ANIMATION_MS = 360L",
               "BREATHING_CYCLE_MS = 2_400L", "ArgbEvaluator()", "secondaryGlowColor"):
    assert marker in glass_bg_code, f"GlassBackgroundDrawable: нет {marker}"
assert "b.left + w * 0.5f" in glass_bg_code and "b.top + h * 0.15f" in glass_bg_code and \
    "max(w, h) * PRIMARY_GLOW_RADIUS_FACTOR" in glass_bg_code, \
    "Свечение рисуется сверху по центру с радиусом от большей стороны экрана"
assert "GlassFxMath.scaleAlpha(currentGlowColor, breathingScale)" in glass_bg_code, \
    "«Дыхание» свечения считается через GlassFxMath"
assert "Color.TRANSPARENT" in glass_bg_code, "Свечение обязано растворяться в прозрачность"

# MainActivity: режимы применяются до/после setContentView ровно как задумано.
assert "val glassMode = Prefs.getGlassMode(this)" in main_code, \
    "MainActivity не читает стиль прозрачности"
assert "theme.applyStyle(R.style.ThemeOverlay_GoogleAutoTunnel_Glass, true)" in main_code, \
    "Оверлей стекла не применяется к теме"
assert main_code.index("DynamicColors.applyToActivityIfAvailable(this)") < \
    main_code.index("theme.applyStyle(R.style.ThemeOverlay_GoogleAutoTunnel_Glass, true)"), \
    "Оверлей стекла обязан применяться после Material You"
assert "applyGlassMode(glassMode)" in main_code, "Выбранный режим не применяется"
assert "private fun applyGradientGlass()" in main_code and \
    "private fun applyWallpaperGlass()" in main_code, "Нет веток «Градиент» и «Обои»"
assert "WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER" in main_code, \
    "Режим «Обои» обязан показывать обои через FLAG_SHOW_WALLPAPER"
assert "window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))" in main_code, \
    "Фон окна в режиме «Обои» должен быть прозрачным"
# `android:windowIsTranslucent` в XML запрещён (ломает adjustResize), но прозрачность
# Activity в режиме «Обои» включается кодом: setTranslucent(true) + PixelFormat.TRANSLUCENT.
assert "android:windowIsTranslucent" not in main_code, \
    "windowIsTranslucent ломает adjustResize — использовать FLAG_SHOW_WALLPAPER"
assert "android:windowIsTranslucent" not in main_layout, \
    "В activity_main.xml не должно быть windowIsTranslucent"
assert "Build.VERSION_CODES.S" in main_code and "isCrossWindowBlurEnabled" in main_code and \
    "FLAG_BLUR_BEHIND" in main_code, "Нет системного размытия обоев для Android 12+"
assert "R.color.glass_scrim_blur" in main_code and "R.color.glass_scrim_solid" in main_code, \
    "Scrim поверх обоев должен зависеть от доступности размытия"
assert "binding.fragmentContainer.setBackgroundColor(Color.TRANSPARENT)" in main_code, \
    "Контейнер вкладок в стеклянных режимах обязан быть прозрачным"
assert "GlassSurfaceDrawables.createBottomNavBackground(this)" in main_code and \
    "LayerDrawable" not in main_code, \
    "Нижняя навигация рисуется матовым GlassBottomNavDrawable, а не ручным LayerDrawable"
assert "secondaryGlowColor = ContextCompat.getColor(this, R.color.glass_fx_secondary_glow)" \
    in main_code, "У градиента нет вторичного контр-свечения"
assert "applyWallpaperScrim(" in main_code and "GlassWallpaperScrimDrawable(" in main_code, \
    "В «Обоях» scrim должен быть живым drawable, а не плоским цветом"
assert "glassBlurLiveSync.attach(this)" in main_code and \
    "glassBlurLiveSync.detach(this)" in main_code, \
    "Живая синхронизация системного блюра не подключена"
assert "disableWallpaperBlur()" in main_code, "Нет снятия системного блюра"
assert "wallpaperTintForPhase(" in main_code and \
    "R.color.glass_fx_wallpaper_tint_running" in main_code, \
    "Тонировка scrim по фазе туннеля не подключена"
assert "wallpaperScrimDrawable?.stopAnimation()" in main_code, \
    "Анимация scrim не останавливается в onDestroy"
assert "repeatOnLifecycle(Lifecycle.State.STARTED)" in main_code and \
    "background.setGlowColor(" in main_code and "background.setBreathing(connecting)" in main_code, \
    "Свечение и «дыхание» не следуют за фазой туннеля"
assert "glassBackground?.stopAnimation()" in main_code, \
    "Анимация фона не останавливается в onDestroy"

# «Призраки» предыдущих вкладок: Surface в «Обоях» обязан быть альфа-формата,
# а «Выкл»/«Градиент» — строго OPAQUE.
assert "theme.applyStyle(R.style.ThemeOverlay_GoogleAutoTunnel_Wallpaper, true)" in main_code, \
    "Оверлей окна «Обоев» не применяется к теме"
assert "window.setFormat(PixelFormat.TRANSLUCENT)" in main_code, \
    "Без PixelFormat.TRANSLUCENT HWUI не очищает буфер и оставляет «призраки» вкладок"
assert "window.setFormat(PixelFormat.OPAQUE)" in main_code, \
    "В режимах «Выкл»/«Градиент» окно обязано вернуться к OPAQUE"
assert main_code.index("prepareGlassWindow(glassMode)") < \
    main_code.index("setContentView(binding.root)"), \
    "Формат Surface и флаги окна обязаны выставляться до setContentView"
assert "clearFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER)" in main_code, \
    "При выходе из «Обоев» флаг показа обоев обязан сниматься"
assert "setTranslucent(true)" in main_code and "setTranslucent(false)" in main_code, \
    "Прозрачность Activity включается и снимается через setTranslucent"
prepare_body = main_code.split("private fun prepareGlassWindow(")[1].split(
    "private fun applyGlassMode("
)[0]
assert "setTranslucent(false)" in prepare_body, \
    "Выход из «Обоев» должен снимать прозрачность Activity (setTranslucent(false))"
fallback_body = main_code.split("private fun applyWallpaperGlass(")[1].split(
    "private fun enableWallpaperBlur("
)[0]
assert "val becameTranslucent = runCatching { setTranslucent(true) }.getOrDefault(false)" \
    in fallback_body, "Результат setTranslucent(true) обязан проверяться"
assert "becameTranslucent" in fallback_body and "applyGradientGlass()" in fallback_body and \
    "PixelFormat.OPAQUE" in fallback_body, \
    "При запрете прозрачности нужен откат на градиент с OPAQUE-окном"
assert "window.setBackgroundBlurRadius(blurPx)" in main_code, \
    "На части прошивок обои размывает именно backgroundBlurRadius"

# Настройки: чипы «Выкл/Градиент/Обои», подсказка и JSON-бэкап.
for view_id in ("glassModeGroup", "chipGlassOff", "chipGlassGradient", "chipGlassWallpaper",
                "glassModeHint"):
    assert f"@+id/{view_id}" in settings_layout, f"В fragment_settings.xml нет {view_id}"
assert "private fun setupGlassModeSelector()" in settings_code, "Нет setupGlassModeSelector"
assert "setupGlassModeSelector()" in settings_code, "setupGlassModeSelector не вызывается"
assert "private fun syncGlassModeChips()" in settings_code, "Нет syncGlassModeChips"
assert "private fun updateGlassModeHint(mode: String)" in settings_code, "Нет updateGlassModeHint"
assert "Prefs.setGlassMode(requireContext(), mode)" in settings_code, \
    "Чип не сохраняет режим прозрачности"
assert "activity?.recreate()" in settings_code, "Смена режима должна пересоздавать Activity"
assert 'put("glass_mode", Prefs.getGlassMode(requireContext()))' in settings_code, \
    "Экспорт JSON должен сохранять glass_mode"
assert 'obj.has("glass_mode")' in settings_code, "Импорт JSON должен читать glass_mode"
assert "val prevGlassMode = Prefs.getGlassMode(requireContext())" in settings_code, \
    "Импорт должен запоминать прежний режим для recreate()"
assert "Prefs.getGlassMode(requireContext()) != prevGlassMode" in settings_code, \
    "Смена glass_mode при импорте должна пересоздавать Activity"

for glass_string in ("glass_title", "glass_off", "glass_gradient", "glass_wallpaper",
                     "glass_hint_off", "glass_hint_gradient", "glass_hint_wallpaper"):
    assert f'name="{glass_string}"' in glass_strings, f"В strings.xml нет {glass_string}"
for glass_hint in ("Стандартный плотный фон Material 3",
                   "Стеклянные карточки поверх встроенного градиента с подсветкой статуса",
                   "Стеклянные карточки поверх обоев рабочего стола с размытием"):
    assert glass_hint in glass_strings, f"В strings.xml нет подсказки «{glass_hint}»"

# Hero-карточка и активные строки списков в стеклянных режимах полупрозрачны.
assert "const val HERO_GLASS_ALPHA = 196" in home_code, "Нет HERO_GLASS_ALPHA"
assert "ColorUtils.setAlphaComponent(bgColor, HERO_GLASS_ALPHA)" in home_code, \
    "Hero-карточка не становится полупрозрачной"
assert "HERO_GLASS_STROKE_ALPHA" in home_code and \
    "binding.vpnToggleCard.strokeWidth" in home_code, \
    "Hero-карточка не получает обводку тоном фазы"
assert "GlassMode.isEnabled(Prefs.getGlassMode(" in home_code, \
    "Hero-карточка не учитывает режим прозрачности"
for adapter_name, adapter_source in (("ServerAdapter.kt", adapter_code),
                                     ("SmartDnsAdapter.kt", smart_adapter_code),
                                     ("AppPickerAdapter.kt", app_adapter_code)):
    assert "GlassMode.ACTIVE_CARD_ALPHA" in adapter_source, \
        f"{adapter_name}: активная карточка не учитывает прозрачность"
    assert "GlassMode.isEnabled(Prefs.getGlassMode(context))" in adapter_source, \
        f"{adapter_name}: нет проверки режима прозрачности"

# JVM-тесты новой настройки.
for expected in ("fun defaultIsOff(", "fun recognizesAllThreeModesCaseInsensitively(",
                 "fun unknownValuesFallBackToOff(", "fun predicatesMatchNormalizedValue("):
    assert expected in glass_test_code, f"GlassModeTest: нет {expected}"

# --- Часть 18: пакет стеклянных эффектов (блики, блик-пробег, живой scrim, blur-sync) ---
fx_math_path = f"{BASE}/GlassFxMath.kt"
fx_surface_path = f"{BASE}/GlassSurfaceDrawables.kt"
fx_test_path = "app/src/test/java/com/example/googleautotunnel/GlassFxMathTest.kt"
for path in (fx_math_path, fx_surface_path, fx_test_path):
    assert os.path.exists(path), f"Нет {path}"

fx_math_code = read_text(fx_math_path)
fx_surface_code = read_text(fx_surface_path)
fx_test_code = read_text(fx_test_path)
fx_values = read_text("app/src/main/res/values/colors_glass_fx.xml")
fx_night = read_text("app/src/main/res/values-night/colors_glass_fx.xml")
fx_ids = read_text("app/src/main/res/values/ids_glass_fx.xml")

for marker in ("object GlassFxMath", "fun scaleAlpha(color: Int, factor: Float): Int",
               "fun breathingScale(", "fun glintTranslateX("):
    assert marker in fx_math_code, f"GlassFxMath: нет {marker}"

for marker in ("object GlassSurfaceDrawables", "fun attachGlassHighlight(",
               "fun detachGlassHighlight(", "fun playGlassGlint(", "fun cancelGlassGlint(",
               "fun createBottomNavBackground(", "class GlassWallpaperScrimDrawable",
               "class GlassBottomNavDrawable", "class GlassSpecularOverlayDrawable",
               "class GlassGlintOverlayDrawable", "class GlassBlurLiveSync",
               "fun setStatusTintColor(", "fun setScrimColor("):
    assert marker in fx_surface_code, f"GlassSurfaceDrawables: нет {marker}"
assert "view.overlay.add(drawable)" in fx_surface_code and \
    "view.overlay.remove(state.drawable)" in fx_surface_code, \
    "Блики обязаны жить в overlay и сниматься оттуда"
assert "R.id.tag_glass_highlight_state" in fx_surface_code, \
    "Идемпотентность блика держится на tag_glass_highlight_state"
assert "addCrossWindowBlurEnabledListener" in fx_surface_code and \
    "removeCrossWindowBlurEnabledListener" in fx_surface_code, \
    "Blur-sync должен подписываться и отписываться от системного блюра"

for color_name in ("glass_fx_sheen_top", "glass_fx_glint", "glass_fx_nav_top",
                   "glass_fx_nav_divider", "glass_fx_secondary_glow",
                   "glass_fx_wallpaper_tint_running", "glass_fx_wallpaper_tint_starting",
                   "glass_fx_wallpaper_tint_stopped"):
    assert f'name="{color_name}"' in fx_values, f"В colors_glass_fx.xml нет {color_name}"
    assert f'name="{color_name}"' in fx_night, \
        f"В values-night/colors_glass_fx.xml нет {color_name}"
assert 'name="tag_glass_highlight_state"' in fx_ids and \
    'name="tag_glass_glint_state"' in fx_ids, "Нет id-тегов состояния бликов"

for test_name in ("fun scaleAlpha_preservesRgbAndClampsAlpha(",
                  "fun breathingScale_peaksAtHalfCycleAndReturnsToMin(",
                  "fun glintTranslateX_sweepsFromOffLeftToOffRight("):
    assert test_name in fx_test_code, f"GlassFxMathTest: нет {test_name}"

# Подключение бликов на экранах — только в стеклянных режимах.
assert "GlassSurfaceDrawables.attachGlassHighlight(binding.vpnToggleCard)" in home_code, \
    "Hero-карточка не получает матовый блик"
assert "GlassSurfaceDrawables.attachGlassHighlight(binding.connectionCard)" in home_code, \
    "Карточка соединения не получает матовый блик"
assert "GlassSurfaceDrawables.playGlassGlint(binding.vpnToggleCard)" in home_code, \
    "Нет пробега блика при переходе в RUNNING"
assert "GlassSurfaceDrawables.cancelGlassGlint(binding.vpnToggleCard)" in home_code, \
    "Блик не снимается в onDestroyView"
assert "previousPhase != TunnelState.Phase.RUNNING" in home_code and \
    "phase == TunnelState.Phase.RUNNING" in home_code, \
    "Блик обязан играть только на реальном переходе фазы, не на открытии экрана"
assert "private fun isGlassUiEnabled()" in home_code and \
    "GlassMode.isEnabled(Prefs.getGlassMode(" in home_code, \
    "В режиме «Выкл» блики подключаться не должны"
assert "GlassSurfaceDrawables.attachGlassHighlight(binding.radarSummaryCard)" in radar_code, \
    "Карточка сводки радара не получает матовый блик"

# --- Часть 19: ползунок «Матовость обоев» + фикс зависшего статуса «Активен» ---
for marker in ("const val DEFAULT_WALLPAPER_FROST = 55",
               "fun clampWallpaperFrost(raw: Int): Int = raw.coerceIn(0, 100)",
               "fun wallpaperBlurRadiusDp(frostPercent: Int): Float",
               "fun wallpaperScrimAlpha(frostPercent: Int, blurActive: Boolean): Int",
               "fun withAlpha(color: Int, alpha: Int): Int"):
    assert marker in fx_math_code, f"GlassFxMath: нет {marker}"
assert "if (p <= 5) return 0f" in fx_math_code and \
    "2f + (38f - 2f) * t" in fx_math_code, \
    "Радиус блюра: 0 dp до 5 % и линейный рост до 38 dp"
assert "24f + (218f - 24f) * t" in fx_math_code and \
    "32f + (230f - 32f) * t" in fx_math_code, \
    "Альфа scrim: разные диапазоны с блюром и без"

assert 'const val KEY_WALLPAPER_FROST = "glass_wallpaper_frost"' in prefs_code, \
    "В Prefs нет KEY_WALLPAPER_FROST"
assert "fun getWallpaperFrost(context: Context): Int = GlassFxMath.clampWallpaperFrost(" \
    in prefs_code, "Prefs не отдаёт матовость через GlassFxMath.clampWallpaperFrost"
assert "fun setWallpaperFrost(context: Context, percent: Int)" in prefs_code, \
    "Prefs не сохраняет матовость обоев"

for view_id in ("wallpaperFrostContainer", "wallpaperFrostValue", "wallpaperFrostSlider"):
    assert f"@+id/{view_id}" in settings_layout, f"В fragment_settings.xml нет {view_id}"
assert "com.google.android.material.slider.Slider" in settings_layout, \
    "Матовость обоев настраивается Material Slider"
for slider_attr in ('android:valueFrom="0"', 'android:valueTo="100"',
                    'android:stepSize="1"', 'app:labelBehavior="gone"'):
    assert slider_attr in settings_layout, f"У ползунка матовости нет {slider_attr}"
for frost_string in ("glass_frost_title", "glass_frost_less", "glass_frost_more",
                     "glass_frost_value_percent", "glass_frost_value_clear",
                     "glass_frost_value_matte"):
    assert f'name="{frost_string}"' in glass_strings, f"В strings.xml нет {frost_string}"
assert "Матовость обоев" in glass_strings and "Прозрачнее" in glass_strings and \
    "Матовее" in glass_strings, "Нет подписей ползунка матовости"

assert "private fun setupWallpaperFrost()" in settings_code and \
    "setupWallpaperFrost()" in settings_code, "Ползунок матовости не подключён"
assert "private fun syncWallpaperFrost()" in settings_code and \
    "private fun updateWallpaperFrostValue(" in settings_code, \
    "Нет синхронизации и подписи значения ползунка"
assert "binding.wallpaperFrostContainer.isVisible = wallpaper" in settings_code, \
    "Секция матовости обязана быть видна только в режиме «Обои»"
assert "(activity as? MainActivity)?.updateWallpaperFrostLive(frost)" in settings_code, \
    "Живой предпросмотр при перетаскивании не подключён"
assert "Slider.OnSliderTouchListener" in settings_code and \
    "onStopTrackingTouch" in settings_code, "Нет сохранения значения при отпускании"
assert 'put("glass_wallpaper_frost", Prefs.getWallpaperFrost(requireContext()))' in settings_code, \
    "Экспорт JSON должен сохранять glass_wallpaper_frost"
assert 'obj.has("glass_wallpaper_frost")' in settings_code, \
    "Импорт JSON должен читать glass_wallpaper_frost"

assert "fun updateWallpaperFrostLive(frostPercent: Int)" in main_code, \
    "MainActivity не умеет обновлять матовость живьём"
assert "private fun resolveWallpaperScrimColor(frostPercent: Int, blurActive: Boolean): Int" \
    in main_code, "Нет расчёта цвета scrim по матовости"
assert "private fun enableWallpaperBlur(" in main_code and "radiusDp: Float" in main_code, \
    "enableWallpaperBlur должен принимать радиус в dp"
assert "if (radiusDp <= 0f) return disableWallpaperBlur()" in main_code, \
    "Нулевая матовость обязана снимать системный блюр"
assert "GlassFxMath.wallpaperScrimAlpha(frostPercent, blurActive)" in main_code, \
    "Scrim не учитывает матовость"
assert "GlassFxMath.withAlpha(" in main_code, "Альфа scrim должна подставляться через withAlpha"

# Остановка туннеля: флаги сервиса гасятся до публикации снимка.
stop_body = service.split("private fun stopTunnel(")[1]
assert "val wasActive" in stop_body, \
    "stopTunnel должен запоминать активность до сброса флагов"
assert stop_body.index("isRunning = false") < stop_body.index("TunnelState.stopped()"), \
    "isRunning обязан сбрасываться ДО TunnelState.stopped(), иначе UI замирает на «Активен»"
assert stop_body.index("isReady = false") < stop_body.index("TunnelState.stopped()"), \
    "isReady обязан сбрасываться ДО TunnelState.stopped()"
assert "val root = view ?: return" in home_code and \
    "render(TunnelState.snapshot())" in home_code, \
    "Главная должна перерисовываться сразу после нажатия «Стоп»"

for test_name in ("fun clampWallpaperFrost_limitsRangeAndKeepsDefault(",
                  "fun wallpaperBlurRadiusDp_isZeroUntilFiveAndGrowsTo38(",
                  "fun wallpaperScrimAlpha_isMonotonicForBothBlurStates(",
                  "fun withAlpha_replacesOnlyAlphaChannel("):
    assert test_name in fx_test_code, f"GlassFxMathTest: нет {test_name}"
tunnel_state_test = read_text(
    "app/src/test/java/com/example/googleautotunnel/TunnelStateTest.kt"
)
assert "fun stoppedSnapshotNeedsClearedServiceFlagsToWinOverRunningState(" in tunnel_state_test, \
    "Нет теста на порядок обновления при остановке туннеля"

# --- Часть 20: адаптивный стеклянный виджет 1×1 / 2×1 / 2×2 ---
# Провайдер виджета «тонкий»: раскладку, строки и прозрачность считают чистые
# TunnelWidgetModel / TunnelWidgetRenderer (их проверяет JVM-тест), а сам
# TunnelWidgetProvider только собирает снимок TunnelState + Prefs и обрабатывает тапы.
widget_model_code = read_text(f"{BASE}/TunnelWidgetModel.kt")
widget_renderer_code = read_text(f"{BASE}/TunnelWidgetRenderer.kt")
widget_provider_code = read_text(f"{BASE}/TunnelWidgetProvider.kt")
widget_model_test = read_text(
    "app/src/test/java/com/example/googleautotunnel/TunnelWidgetModelTest.kt"
)
widget_layouts = {
    "widget_tunnel_1x1": read_text("app/src/main/res/layout/widget_tunnel_1x1.xml"),
    "widget_tunnel_2x1": read_text("app/src/main/res/layout/widget_tunnel_2x1.xml"),
    "widget_tunnel_2x2": read_text("app/src/main/res/layout/widget_tunnel_2x2.xml"),
}
widget_info = read_text("app/src/main/res/xml/tunnel_widget_info.xml")
widget_strings = read_text("app/src/main/res/values/strings_widget.xml")
widget_colors_day = read_text("app/src/main/res/values/colors_widget_glass.xml")
widget_colors_night = read_text("app/src/main/res/values-night/colors_widget_glass.xml")
manifest_code = read_text("app/src/main/AndroidManifest.xml")

# Чистая модель: выбор раскладки по dp, прозрачность из ползунка матовости, флаг страны.
for widget_marker in ("enum class LayoutTier",
                      "COMPACT_1X1",
                      "WIDE_2X1",
                      "EXPANDED_2X2",
                      "enum class WidgetPhase",
                      "data class WidgetInput",
                      "data class WidgetUiState",
                      "fun selectLayoutTier(minWidthDp: Int, minHeightDp: Int): LayoutTier",
                      "fun widgetBackgroundAlpha(frostPercent: Int): Int",
                      "fun countryFlagEmoji(countryCode: String?): String",
                      "fun formatPing(pingMs: Long?): String",
                      "fun buildState(input: WidgetInput): WidgetUiState"):
    assert widget_marker in widget_model_code, f"TunnelWidgetModel: нет {widget_marker}"
for alpha_const in ("const val MIN_WIDGET_BG_ALPHA = 38",
                    "const val MAX_WIDGET_BG_ALPHA = 228"):
    assert alpha_const in widget_model_code, f"TunnelWidgetModel: нет {alpha_const}"
assert "coerceIn(0, 100)" in widget_model_code and "coerceIn(0, 255)" in widget_model_code, \
    "Матовость и альфа обязаны ограничиваться диапазонами 0..100 и 0..255"
assert 'code == "EU"' in widget_model_code, \
    "Для EU регионального индикатора нет — нужен глобус"
assert "showSwitchButton = input.phase == WidgetPhase.RUNNING && !input.isV2rayNg && " \
    "!input.isSmartDns" in widget_model_code, \
    "Кнопка «Сменить узел» бессмысленна у v2rayNG и Smart DNS"

# Рендерер: адаптивные RemoteViews, прозрачность через setImageAlpha, три макета.
for renderer_marker in ("fun buildAdaptive(",
                        "fun buildForTier(",
                        "Build.VERSION_CODES.S",
                        "RemoteViews(sizeMap)",
                        '"setImageAlpha"',
                        "R.layout.widget_tunnel_1x1",
                        "R.layout.widget_tunnel_2x1",
                        "R.layout.widget_tunnel_2x2",
                        "data class Actions("):
    assert renderer_marker in widget_renderer_code, \
        f"TunnelWidgetRenderer: нет {renderer_marker}"
assert "OPTION_APPWIDGET_MIN_WIDTH" in widget_renderer_code and \
    "OPTION_APPWIDGET_MIN_HEIGHT" in widget_renderer_code, \
    "На Android 11 и ниже раскладка выбирается по minWidth/minHeight из options"
assert "TunnelWidgetModel.selectLayoutTier(minW, minH)" in widget_renderer_code, \
    "Ниже API 31 раскладку обязан выбирать selectLayoutTier"
assert "TunnelWidgetModel.widgetBackgroundAlpha(frostPercent)" in widget_renderer_code, \
    "Прозрачность виджета обязана считаться из матовости обоев"

# Макеты: только view, поддерживаемые RemoteViews, и никаких raw hex-цветов.
# Цвета живут в colors_widget_glass.xml (values + values-night).
for layout_name, layout_code in widget_layouts.items():
    assert not re.search(r"#[0-9a-fA-F]{3,8}\b", layout_code), \
        f"{layout_name}: raw hex-цвет в layout запрещён — цвет берётся из ресурсов"
    for banned_view in ("MaterialCardView", "ConstraintLayout", "RecyclerView",
                        "MaterialButton", "TextInputLayout", "CardView", "ViewPager2"):
        assert banned_view not in layout_code, \
            f"{layout_name}: {banned_view} не поддерживается RemoteViews"
    for required_id in ("widgetGlassFill", "widgetGlassBorder"):
        assert f"@+id/{required_id}" in layout_code, f"{layout_name}: нет {required_id}"
assert "@+id/widgetPingValue" in widget_layouts["widget_tunnel_2x2"] and \
    "@+id/widgetSpeedValue" in widget_layouts["widget_tunnel_2x2"] and \
    "@+id/widgetGeminiBadge" in widget_layouts["widget_tunnel_2x2"], \
    "Раскладка 2×2 обязана показывать пинг, скорость и бейдж Gemini"
assert "@+id/widgetCompactLabel" in widget_layouts["widget_tunnel_1x1"], \
    "Раскладка 1×1 показывает компактную подпись VPN/DNS/Выкл"
assert "@+id/widgetSubtitle" in widget_layouts["widget_tunnel_2x1"], \
    "Раскладка 2×1 показывает подзаголовок со страной и пингом"

# Провайдер конфигурации: размеры, resize, период обновления 0 (перерисовываем сами).
for info_marker in ('android:minWidth="110dp"',
                    'android:minHeight="56dp"',
                    'android:minResizeWidth="40dp"',
                    'android:minResizeHeight="40dp"',
                    'android:resizeMode="horizontal|vertical"',
                    'android:updatePeriodMillis="0"',
                    'android:widgetCategory="home_screen"',
                    'android:initialLayout="@layout/widget_tunnel_2x1"',
                    'android:previewLayout="@layout/widget_tunnel_2x2"',
                    'android:targetCellWidth="2"',
                    'android:targetCellHeight="1"',
                    'android:description="@string/widget_description"'):
    assert info_marker in widget_info, f"tunnel_widget_info.xml: нет {info_marker}"
for widget_string in ("widget_name", "widget_description", "widget_status_running",
                      "widget_status_starting", "widget_status_stopped",
                      "widget_compact_vpn", "widget_compact_dns", "widget_compact_off",
                      "widget_subtitle_stopped", "widget_gemini_ok",
                      "widget_metric_ping", "widget_metric_speed",
                      "widget_action_switch", "widget_cd_toggle", "widget_cd_switch",
                      "widget_cd_status"):
    assert f'name="{widget_string}"' in widget_strings, \
        f"strings_widget.xml: нет {widget_string}"


# Регистрация провайдера: exported (тапы идут из лаунчера), оба экшена и meta-data.
assert 'android:name=".TunnelWidgetProvider"' in manifest_code, \
    "В манифесте нет receiver .TunnelWidgetProvider"
widget_receiver = manifest_code.split('android:name=".TunnelWidgetProvider"')[1].split("</receiver>")[0]
assert 'android:exported="true"' in widget_receiver, \
    "Виджет обязан быть exported: тапы приходят из процесса лаунчера"
assert 'android:label="@string/widget_name"' in widget_receiver, \
    "У виджета нет подписи в списке виджетов"
for widget_action in ("android.appwidget.action.APPWIDGET_UPDATE",
                      "com.example.googleautotunnel.action.WIDGET_TOGGLE",
                      "com.example.googleautotunnel.action.WIDGET_SWITCH"):
    assert f'android:name="{widget_action}"' in widget_receiver, \
        f"В intent-filter виджета нет {widget_action}"
assert 'android:resource="@xml/tunnel_widget_info"' in widget_receiver, \
    "У виджета нет meta-data с tunnel_widget_info"
assert "com.example.googleautotunnel.WIDGET_TOGGLE" not in manifest_code, \
    "Старый экшен без .action. больше не регистрируется"

# Провайдер: константы экшенов, троттлинг и дешёвый выход без виджетов на столе.
assert 'const val ACTION_WIDGET_TOGGLE = ' \
    '"com.example.googleautotunnel.action.WIDGET_TOGGLE"' in widget_provider_code, \
    "TunnelWidgetProvider: неверный ACTION_WIDGET_TOGGLE"
assert 'const val ACTION_WIDGET_SWITCH = ' \
    '"com.example.googleautotunnel.action.WIDGET_SWITCH"' in widget_provider_code, \
    "TunnelWidgetProvider: неверный ACTION_WIDGET_SWITCH"
assert "fun requestUpdate(context: Context, force: Boolean = false)" in widget_provider_code, \
    "Нет requestUpdate(context, force) с троттлингом"
assert "private const val UPDATE_THROTTLE_MS = 3_000L" in widget_provider_code, \
    "Троттлинг перерисовок должен быть 3 секунды"
assert "if (ids.isEmpty()) return" in widget_provider_code, \
    "Без виджетов на столе requestUpdate обязан выходить мгновенно (0 нагрузки)"
assert "SystemClock.elapsedRealtime()" in widget_provider_code, \
    "Троттлинг считается по elapsedRealtime, а не по стенным часам"
assert "override fun onAppWidgetOptionsChanged(" in widget_provider_code, \
    "Смена размера ячейки должна перерисовывать виджет"
assert "TunnelWidgetRenderer.buildAdaptive(" in widget_provider_code, \
    "Провайдер обязан собирать RemoteViews через TunnelWidgetRenderer"
assert "TunnelState.effectivePhase(" in widget_provider_code, \
    "Фаза виджета берётся из TunnelState.effectivePhase"
assert "Prefs.getWallpaperFrost(context)" in widget_provider_code, \
    "Прозрачность виджета привязана к ползунку матовости"
assert "PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE" \
    in widget_provider_code, "PendingIntent без FLAG_IMMUTABLE на Android 12+ даст краш"
assert "TunnelVpnService.ACTION_SWITCH_SERVER" in widget_provider_code and \
    "TunnelVpnService.EXTRA_MANUAL" in widget_provider_code, \
    "Кнопка «Сменить узел» должна слать ACTION_SWITCH_SERVER + EXTRA_MANUAL"
assert "VpnService.prepare(context)" in widget_provider_code, \
    "Старт из виджета обязан проверять VPN-разрешение"
assert "Prefs.MODE_V2RAYNG" in widget_provider_code and \
    "Prefs.MODE_SMART_DNS" in widget_provider_code, \
    "Виджет различает движки: v2rayNG и Smart DNS не имеют узлов"

# Триггеры обновления: сервис (фаза/узел/стоп) и настройки (матовость/движок).
assert "runCatching { TunnelWidgetProvider.requestUpdate(applicationContext) }" in service, \
    "Тик скорости обязан обновлять виджет дешёво и без влияния на сервис"
assert "runCatching { TunnelWidgetProvider.requestUpdate(applicationContext, force = true) }" \
    in service, "Смена фазы/узла/стопа обязана перерисовывать виджет с force = true"
assert service.count("requestWidgetForce()") >= 6, \
    "Сервис обязан звать requestWidgetForce() в точках старта, готовности, узла и стопа"
assert "private fun requestWidgetForce()" in service, "В сервисе нет requestWidgetForce()"
assert settings_code.count("TunnelWidgetProvider.requestUpdate(requireContext(), force = true)") \
    >= 3, "Настройки обязаны обновлять виджет из ползунка матовости и при смене движка"

# Симметрия палитры: ночной вариант обязан красить те же имена цветов.
widget_color_names = set(re.findall(r'<color name="([^"]+)"', widget_colors_day))
widget_night_color_names = set(re.findall(r'<color name="([^"]+)"', widget_colors_night))
assert widget_color_names, "colors_widget_glass.xml не описывает ни одного цвета"
assert widget_color_names == widget_night_color_names, \
    "values и values-night разошлись по именам цветов виджета: " \
    f"{sorted(widget_color_names ^ widget_night_color_names)}"
assert "widget_glass_text_primary" in widget_color_names and \
    "widget_glass_emerald_fill" in widget_color_names, \
    "Палитра виджета обязана содержать текст и акценты статусов"

# JVM-тесты модели: раскладки, прозрачность, флаги, строки состояний.
for widget_test in ("fun selectLayoutTier_maps1x1_2x1_2x2Boundaries(",
                    "fun widgetBackgroundAlpha_clampsAndScalesMonotonically(",
                    "fun countryFlagEmoji_convertsIsoCodesAndSkipsInvalidOrEu(",
                    "fun buildState_runningVpnWithGeminiAndMetrics(",
                    "fun buildState_smartDnsHidesSwitchButtonAndShowsDnsLabel(",
                    "fun buildState_stoppedHidesMetricsAndSwitchButton("):
    assert widget_test in widget_model_test, f"TunnelWidgetModelTest: нет {widget_test}"


# --- Часть 21: «толстая линза» виджета и AGSL-преломление внутри приложения ---
# Чистая математика преломления (GlassLensMath + JVM-тест), сам движок эффектов
# (GlassLensRefraction: фаски карточек и мениск кромки) и процедурное зерно виджета.
lens_math_path = f"{BASE}/GlassLensMath.kt"
lens_refraction_path = f"{BASE}/GlassLensRefraction.kt"
lens_math_test_path = "app/src/test/java/com/example/googleautotunnel/GlassLensMathTest.kt"
lens_ids = read_text("app/src/main/res/values/ids_glass_lens.xml")
lens_grain_path = "app/src/main/res/drawable-nodpi/tex_widget_lens_grain.png"
for path in (lens_math_path, lens_refraction_path, lens_math_test_path, lens_grain_path):
    assert os.path.exists(path), f"Нет {path}"

lens_math_code = read_text(lens_math_path)
lens_refraction_code = read_text(lens_refraction_path)
lens_math_test_code = read_text(lens_math_test_path)

for lens_marker in ("object GlassLensMath",
                    "fun normalizeTiltToLight(gx: Float, gy: Float)",
                    "fun smoothAxis(",
                    "fun shouldPublishLightUpdate(",
                    "fun scrollShiftFactor(",
                    "fun refractionStrength(glassMode: String, frostPercent: Int): Float",
                    "fun supportsAgsl(sdkInt: Int): Boolean"):
    assert lens_marker in lens_math_code, f"GlassLensMath: нет {lens_marker}"
assert "if (!GlassMode.isEnabled(glassMode)) return 0f" in lens_math_code, \
    "В режиме «Выкл» сила преломления обязана быть строго нулевой"
assert "sdkInt >= 33" in lens_math_code, "AGSL доступен только с Android 13 (API 33)"

for refraction_marker in ("object GlassLensRefraction",
                          "fun attachCardLens(",
                          "fun detachCardLens(",
                          "fun updateLightFromTilt(",
                          "fun updateScrollOffset(",
                          "fun updatePhaseTint(phase: TunnelState.Phase)",
                          "fun attachScrollMeniscus(container: View, strength: Float)",
                          "class GlassLensBevelDrawable",
                          "class GlassTiltTracker",
                          "RuntimeShader(MENISCUS_REFRACTION_AGSL)",
                          "RuntimeShader(GlassLensRefraction.CARD_BEVEL_REFRACTION_AGSL)",
                          "RenderEffect.createRuntimeShaderEffect(",
                          "MENISCUS_REFRACTION_AGSL",
                          "CARD_BEVEL_REFRACTION_AGSL"):
    assert refraction_marker in lens_refraction_code, \
        f"GlassLensRefraction: нет {refraction_marker}"
assert "view.overlay.add(drawable)" in lens_refraction_code and \
    "view.overlay.remove(state.drawable)" in lens_refraction_code, \
    "Оптическая фаска обязана жить в overlay и сниматься оттуда"
assert "R.id.tag_glass_lens_refraction" in lens_refraction_code and \
    'name="tag_glass_lens_refraction"' in lens_ids, \
    "Идемпотентность линзы держится на tag_glass_lens_refraction"
assert "Build.VERSION_CODES.TIRAMISU" in lens_refraction_code and \
    "fun stop()" in lens_refraction_code, \
    "RenderEffect/AGSL подключаются только на Android 13+, а сенсор обязан выключаться"

for lens_test in ("fun normalizeTiltToLight_returnsUnitVectorAndRespondsToTilt(",
                  "fun smoothAxis_interpolatesWithoutOvershoot(",
                  "fun shouldPublishLightUpdate_filtersTinySensorNoise(",
                  "fun scrollShiftFactor_staysWithinSmoothBounds(",
                  "fun refractionStrength_zeroWhenOffAndPositiveForGlassModes(",
                  "fun supportsAgsl_requiresApi33("):
    assert lens_test in lens_math_test_code, f"GlassLensMathTest: нет {lens_test}"


# MainActivity: датчик наклона, мениск кромки и акцент преломления по фазе туннеля.
assert "private var glassTiltTracker: GlassTiltTracker? = null" in main_code, \
    "MainActivity не держит GlassTiltTracker"
assert "private var detachScrollMeniscus: (() -> Unit)? = null" in main_code, \
    "MainActivity не держит снятие оптического мениска"
assert "GlassLensRefraction.attachScrollMeniscus(" in main_code and \
    "GlassLensMath.refractionStrength(" in main_code, \
    "Мениск обязан подключаться с силой преломления из GlassLensMath"
assert "GlassLensRefraction.updatePhaseTint(phase)" in main_code, \
    "Акцент преломления обязан следовать за фазой туннеля"
resume_body = main_code.split("override fun onResume()")[1].split("override fun onPause()")[0]
pause_body = main_code.split("override fun onPause()")[1].split("override fun onDestroy()")[0]
assert "glassTiltTracker?.start()" in resume_body, \
    "Датчик наклона обязан включаться в onResume"
assert "glassTiltTracker?.stop()" in pause_body, \
    "Датчик наклона обязан гаснуть в onPause: иначе сенсор жжёт батарею в фоне"
main_destroy_body = main_code.split("override fun onDestroy()")[1][:900]
for main_cleanup in ("glassTiltTracker?.stop()",
                     "glassTiltTracker = null",
                     "detachScrollMeniscus?.invoke()",
                     "detachScrollMeniscus = null"):
    assert main_cleanup in main_destroy_body, \
        f"onDestroy MainActivity не сбрасывает «{main_cleanup}»"

# Линзы карточек и реакция на скролл — на всех четырёх вкладках и только при стекле.
for screen_name, screen_code in (("HomeFragment", home_code),
                                 ("RadarFragment", radar_code),
                                 ("ServersFragment", servers_code),
                                 ("SettingsFragment", settings_code)):
    assert "GlassLensRefraction.updateScrollOffset(" in screen_code, \
        f"{screen_name}: прокрутка не двигает блик по граням карточек"
assert "GlassLensRefraction.attachCardLens(binding.vpnToggleCard)" in home_code and \
    "GlassLensRefraction.attachCardLens(binding.connectionCard)" in home_code, \
    "Главная: карточки не получают оптическую фаску"
assert "GlassLensRefraction.detachCardLens(binding.vpnToggleCard)" in home_code and \
    "GlassLensRefraction.detachCardLens(binding.connectionCard)" in home_code, \
    "Главная: линзы не снимаются в onDestroyView"
assert "GlassLensRefraction.attachCardLens(binding.radarSummaryCard)" in radar_code and \
    "GlassLensRefraction.detachCardLens(binding.radarSummaryCard)" in radar_code, \
    "Радар: линза карточки сводки не подключается или не снимается"
assert "RecyclerView.OnScrollListener" in radar_code and \
    "computeVerticalScrollOffset()" in radar_code, \
    "Радар: прокрутка списка потоков обязана двигать блик"
for settings_card in ("themeCard", "subscriptionCard", "optionsCard", "notificationCard"):
    assert f"GlassLensRefraction.attachCardLens(binding.{settings_card})" in settings_code, \
        f"Настройки: карточка {settings_card} не получает оптическую фаску"
    assert f"GlassLensRefraction.detachCardLens(binding.{settings_card})" in settings_code, \
        f"Настройки: линза {settings_card} не снимается в onDestroyView"
glass_lens_guard = "GlassMode.isEnabled(Prefs.getGlassMode(requireContext()))"
for screen_name, screen_code in (("RadarFragment", radar_code),
                                 ("ServersFragment", servers_code),
                                 ("SettingsFragment", settings_code)):
    assert glass_lens_guard in screen_code, \
        f"{screen_name}: эффекты обязаны подключаться только в стеклянных режимах"

# Виджет: процедурное зерно линзы и 5-слойная «толстая» фаска.
assert os.path.getsize(lens_grain_path) > 0, "Текстура микро-зерна виджета пуста"
for layout_name, layout_code in widget_layouts.items():
    assert "@+id/widgetLensGrain" in layout_code, f"{layout_name}: нет widgetLensGrain"
    assert "@drawable/tex_widget_lens_grain" in layout_code, \
        f"{layout_name}: зерно не подключено к текстуре линзы"
assert "const val MIN_WIDGET_GRAIN_ALPHA" in widget_model_code and \
    "const val MAX_WIDGET_GRAIN_ALPHA" in widget_model_code and \
    "fun widgetGrainAlpha(frostPercent: Int): Int" in widget_model_code, \
    "TunnelWidgetModel: нет widgetGrainAlpha(frostPercent)"
assert "TunnelWidgetModel.widgetGrainAlpha(frostPercent)" in widget_renderer_code and \
    "R.id.widgetLensGrain" in widget_renderer_code, \
    "Рендерер обязан прокидывать альфу зерна в widgetLensGrain"
for lens_color in ("widget_lens_rim_outer", "widget_lens_rim_inner",
                   "widget_lens_inner_shadow", "widget_lens_caustic_bottom",
                   "widget_lens_caustic_mid", "widget_lens_spec_corner"):
    assert f'name="{lens_color}"' in widget_colors_day, f"values: нет {lens_color}"
    assert f'name="{lens_color}"' in widget_colors_night, f"values-night: нет {lens_color}"
for border_drawable in ("bg_widget_glass_border", "bg_widget_glass_border_compact"):
    border_code = read_text(f"app/src/main/res/drawable/{border_drawable}.xml")
    assert not re.search(r"#[0-9a-fA-F]{3,8}\b", border_code), \
        f"{border_drawable}: raw hex-цвет запрещён — цвет берётся из ресурсов"
    assert "@color/widget_lens_rim_outer" in border_code and \
        "@color/widget_lens_caustic_bottom" in border_code, \
        f"{border_drawable}: нет внешней грани и оптического каустика"

# --- Часть 22: мгновенное снятие уведомления и системной иконки «VPN» ---
# Кнопка «Отключить» должна гасить шторку сразу, а не после снятия вотчеров,
# остановки монитора и закрытия libbox: пользователь ждёт реакции на нажатие.
stop_body = service.split("private fun stopTunnel(")[1].split(
    "private fun hideTunnelNotifications("
)[0]
assert "stopping = true" in stop_body, \
    "stopTunnel обязан поднимать флаг stopping до сброса флагов"
assert stop_body.index("isRunning = false") < stop_body.index("TunnelState.stopped()"), \
    "Прошлый фикс порядка сломан: isRunning обязан сбрасываться ДО TunnelState.stopped()"
assert stop_body.index("isReady = false") < stop_body.index("TunnelState.stopped()"), \
    "Прошлый фикс порядка сломан: isReady обязан сбрасываться ДО TunnelState.stopped()"
assert stop_body.index("TunnelState.stopped()") < stop_body.index("hideTunnelNotifications()"), \
    "Уведомление снимается только после публикации снимка STOPPED"
for after_hide in ("workers.cancelAll()",
                   "unregisterSystemWatchers()",
                   "stopProMonitor()",
                   "detachTunLocked()",
                   "submitCloseTask"):
    assert stop_body.index("hideTunnelNotifications()") < stop_body.index(after_hide), \
        f"«{after_hide}» выполняется раньше снятия уведомления — это и есть задержка"
assert stop_body.index("detachTunLocked()") < stop_body.index("unregisterSystemWatchers()"), \
    "Дескриптор TUN обязан забираться до снятия вотчеров: он держит иконку «VPN»"
assert stop_body.index("detachTunLocked()") < stop_body.index("submitCloseTask"), \
    "TUN и libbox забираются под замком до постановки задачи на закрытие"
assert "closeTunnelResources(serviceToClose, tunToClose, stopToken, restart)" in stop_body, \
    "Закрытие ресурсов должно идти через closeTunnelResources"
assert "join()" not in stop_body and "cancelAndJoin" not in stop_body, \
    "Остановка не имеет права ждать потоки/корутины с сетевыми таймаутами"
assert "mainHandler.postDelayed(stopSelfWatchdog, STOP_SELF_WATCHDOG_MS)" in stop_body, \
    "Нет страховочного stopSelf: залипший libbox оставил бы иконку «VPN» навсегда"
assert "hideTunnelNotifications()" in stop_body, \
    "stopTunnel обязан снимать уведомление через hideTunnelNotifications()"

hide_body = service.split("private fun hideTunnelNotifications(")[1].split(
    "private fun closeTunnelResources("
)[0]
assert "stopForeground(STOP_FOREGROUND_REMOVE)" in hide_body, \
    "Нет мгновенного снятия foreground-уведомления"
assert "stopForeground(true)" in hide_body, \
    "Нет фолбэка stopForeground(true) для API < 24"
assert "cancel(TunnelNotificationController.NOTIFICATION_ID)" in hide_body, \
    "Основное уведомление обязано гаситься и через NotificationManager.cancel"
assert "cancel(TunnelNotificationController.SERVERS_NOTIFICATION_ID)" in hide_body, \
    "Список серверов — отдельный ID: его тоже нужно гасить при остановке"

close_body = service.split("private fun closeTunnelResources(")[1].split(
    "private fun submitCloseTask("
)[0]
assert close_body.index("tunToClose?.close()") < close_body.index("serviceToClose?.close()"), \
    "Сначала освобождаем дескриптор TUN (иконка «VPN»), потом закрываем libbox"
assert "if (!lifecycle.isCurrent(stopToken))" in close_body and \
    "lifecycle.isCurrent(stopToken)) stopSelf()" in close_body, \
    "Закрытие ресурсов обязано учитывать поколение запуска и гасить сервис"

# Защита от «воскрешения» уведомления: запоздавший тик не вернёт его в шторку.
assert "private val isStopping: () -> Boolean = { false }" in notifications_code, \
    "Контроллер шторки обязан принимать признак «идёт остановка»"
assert "isStopping = { stopping }" in service, \
    "Сервис не передаёт флаг stopping в контроллер уведомлений"
assert "private fun silenced(): Boolean = isStopping() || !isRunning()" in notifications_code, \
    "Нет общей проверки «уведомление уже снято»"
assert notifications_code.count("if (silenced()) return") >= 2, \
    "startForeground и список серверов обязаны молчать во время остановки"
assert notifications_code.count("if (silenced()) return@post") >= 2, \
    "publishIfChanged и onStyleChanged обязаны молчать во время остановки"
assert "if (!isRunning()) return@post" not in notifications_code, \
    "Проверка isRunning заменена на silenced(): второй барьер не должен теряться"
start_body = service.split("private fun startTunnel(")[1][:1200]
assert "stopping = false" in start_body and \
    "mainHandler.removeCallbacks(stopSelfWatchdog)" in start_body, \
    "Новый запуск обязан снимать флаг stopping и страховочный таймер остановки"
assert "mainHandler.removeCallbacks(stopSelfWatchdog)" in service.split(
    "override fun onDestroy()"
)[1][:400], "onDestroy обязан снимать страховочный таймер остановки"

# ACTION_STOP — обычный startService: startForegroundService на «стоп» заставил бы
# Android требовать повторного startForeground() и подсвечивал бы сервис в шторке.
assert "val startsService = action == TunnelVpnService.ACTION_START ||" in helper_code and \
    "action == TunnelVpnService.ACTION_RESTART" in helper_code, \
    "startForegroundService допустим только для START/RESTART"
assert "context.startService(intent)" in helper_code, \
    "ACTION_STOP (и остальные команды) обязаны идти через startService"
tile_code = read_text(f"{BASE}/TunnelTileService.kt")
assert "startService(stopIntent)" in tile_code, \
    "Плитка обязана останавливать туннель через startService"
widget_stop_branch = widget_provider_code.split("TunnelVpnService.ACTION_STOP")[0][-240:]
assert "startService(" in widget_stop_branch and \
    "startForegroundService(" not in widget_stop_branch, \
    "Виджет обязан останавливать туннель через startService"
assert "applicationContext.startService(" in launcher_code or \
    "startService(Intent(this, TunnelVpnService::class.java)" in launcher_code, \
    "Ярлык Gemini обязан останавливать туннель через startService"

print("OK: вкладки (главная/серверы/радар/настройки), список серверов, режимы, шторка, "
      "Edge-to-Edge, ночная палитра, M3-диалоги, сегментированные настройки, хаптика, "
      "режим «Только Smart DNS», радар соединений, стиль прозрачности «Стекло», "
      "стеклянные эффекты (блики/пробег света/живой scrim), адаптивный виджет "
      "1×1/2×1/2×2 с толстой линзой и AGSL-преломление карточек и кромки согласованы")



