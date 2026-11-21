import re

# 1. Добавляем блок выбора режима напрямую в activity_main.xml
layout_path = "app/src/main/res/layout/activity_main.xml"
with open(layout_path, "r") as f:
    xml = f.read()

if 'android:id="@+id/rgStopMode"' not in xml:
    block = '''
        <TextView
            android:layout_width="match_parent"
            android:layout_height="wrap_content"
            android:text="Автоотключение VPN:"
            android:textSize="15sp"
            android:paddingTop="16dp"
            android:paddingBottom="4dp" />

        <RadioGroup
            android:id="@+id/rgStopMode"
            android:layout_width="match_parent"
            android:layout_height="wrap_content"
            android:orientation="vertical">

            <RadioButton
                android:id="@+id/rbStopScreenOff"
                android:layout_width="match_parent"
                android:layout_height="wrap_content"
                android:text="При блокировке экрана (60 сек)" />

            <RadioButton
                android:id="@+id/rbStopIdle"
                android:layout_width="match_parent"
                android:layout_height="wrap_content"
                android:text="При простое трафика (3 мин)" />

            <RadioButton
                android:id="@+id/rbStopManual"
                android:layout_width="match_parent"
                android:layout_height="wrap_content"
                android:text="Только вручную (кнопка в шторке)" />
        </RadioGroup>
'''
    idx = xml.rfind("</LinearLayout>")
    assert idx != -1, "Не найден </LinearLayout> в activity_main.xml"
    xml = xml[:idx] + block + "\n" + xml[idx:]
    with open(layout_path, "w") as f:
        f.write(xml)
    print("OK: RadioGroup добавлен напрямую в activity_main.xml")

# 2. Привязываем R.id.rgStopMode в MainActivity.kt
main_path = "app/src/main/java/com/example/googleautotunnel/MainActivity.kt"
with open(main_path, "r") as f:
    code = f.read()

# Заменяем старый setupStopModeSelector и findFirstLinearLayout на чистую привязку по ID
pattern = re.compile(r'\n\s*private fun findFirstLinearLayout[\s\S]*?private fun setupStopModeSelector\(\) \{[\s\S]*?\n    \}', re.MULTILINE)
new_fn = '''
    private fun setupStopModeSelector() {
        val group = findViewById<RadioGroup>(R.id.rgStopMode) ?: return
        val prefs = getSharedPreferences(TunnelVpnService.PREFS_NAME, MODE_PRIVATE)
        val currentMode = prefs.getString(
            TunnelVpnService.KEY_STOP_MODE,
            TunnelVpnService.MODE_SCREEN_OFF
        ) ?: TunnelVpnService.MODE_SCREEN_OFF

        group.check(
            when (currentMode) {
                TunnelVpnService.MODE_IDLE -> R.id.rbStopIdle
                TunnelVpnService.MODE_MANUAL -> R.id.rbStopManual
                else -> R.id.rbStopScreenOff
            }
        )

        group.setOnCheckedChangeListener { _, checkedId ->
            val mode = when (checkedId) {
                R.id.rbStopIdle -> TunnelVpnService.MODE_IDLE
                R.id.rbStopManual -> TunnelVpnService.MODE_MANUAL
                else -> TunnelVpnService.MODE_SCREEN_OFF
            }
            prefs.edit().putString(TunnelVpnService.KEY_STOP_MODE, mode).apply()
            if (TunnelVpnService.isRunning) {
                val intent = Intent(this@MainActivity, TunnelVpnService::class.java).apply {
                    action = TunnelVpnService.ACTION_UPDATE_MODE
                }
                startService(intent)
            }
        }
    }'''

assert pattern.search(code), "Не найден блок setupStopModeSelector в MainActivity.kt"
code = pattern.sub(new_fn, code, count=1)

with open(main_path, "w") as f:
    f.write(code)
print("OK: MainActivity.kt обновлён (привязка к R.id.rgStopMode)")
