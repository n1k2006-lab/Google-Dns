# Скрипт-проверка UI: MainActivity строит интерфейс программно (без activity_main.xml),
# поэтому выбор режима автоотключения создаётся в коде (setupStopModeSelector).
# Скрипт ничего не изменяет, только проверяет согласованность констант и элементов UI.

main_path = "app/src/main/java/com/example/googleautotunnel/MainActivity.kt"
service_path = "app/src/main/java/com/example/googleautotunnel/TunnelVpnService.kt"

with open(main_path, "r") as f:
    code = f.read()

with open(service_path, "r") as f:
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

# Проверка выбора серверов прямо из шторки уведомления
assert "ACTION_PICK_SERVER" in service, "В TunnelVpnService нет ACTION_PICK_SERVER"
assert "private fun showServerPickerNotification()" in service, "Не найден showServerPickerNotification"
assert "showServerPickerNotification()" in service, "showServerPickerNotification не вызывается"
assert "Выбрать сервер" in service, "Кнопка «Выбрать сервер» не добавлена в уведомление"
assert "setRemoteAdapter" in service, "Список серверов не подключён через RemoteViews"
assert "setPendingIntentTemplate" in service, "Нет PendingIntent-шаблона для списка"

# Проверка RemoteViewsService и фабрики
picker_path = "app/src/main/java/com/example/googleautotunnel/ServerPickerService.kt"
picker = open(picker_path).read()
assert "class ServerPickerService" in picker, "Нет ServerPickerService"
assert "RemoteViewsService.RemoteViewsFactory" in picker, "Нет RemoteViewsFactory"
assert "setOnClickFillInIntent" in picker, "Нет fill-in интента для элемента списка"
assert "RemoteViewsService.RemoteViewsFactory.Stub" not in picker, "Stub приватный — не использовать"
assert "RemoteViewsService()" in picker, "ServerPickerService должен наследовать RemoteViewsService"
assert "override fun onGetViewFactory" in picker, "Нужен override onGetViewFactory"
assert "override fun onBind" not in picker, "Не переопределять onBind — это делает RemoteViewsService"

# Проверка регистрации сервиса и ресурсов в манифесте
manifest = open("app/src/main/AndroidManifest.xml").read()
assert ".ServerPickerService" in manifest, "ServerPickerService не объявлен в манифесте"
assert "BIND_REMOTEVIEWS" in manifest, "Нет разрешения BIND_REMOTEVIEWS"

for layout in ("notification_server_picker", "notification_server_item"):
    assert __import__("os").path.exists(f"app/src/main/res/layout/{layout}.xml"), f"Нет layout {layout}.xml"

print("OK: режимы автоотключения и выбор серверов (экран + прокручиваемый список в шторке) согласованы")
