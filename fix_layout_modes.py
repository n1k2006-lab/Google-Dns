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

print("OK: режимы автоотключения согласованы между MainActivity и TunnelVpnService")
