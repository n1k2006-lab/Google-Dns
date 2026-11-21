import re

# --- A. TunnelVpnService.kt: бан проблемных узлов + обновление плитки ---
tvs_path = "app/src/main/java/com/example/googleautotunnel/TunnelVpnService.kt"
with open(tvs_path, "r") as f:
    tvs = f.read()

if "private val ignoredNodes" not in tvs:
    tvs = tvs.replace(
        "private var lastNetworkId: String? = null",
        "private var lastNetworkId: String? = null\n    private val ignoredNodes = mutableSetOf<String>()",
        1
    )

if "TunnelTileService.requestUpdate(this)" not in tvs:
    tvs = tvs.replace(
        'startForegroundNotification("Запуск туннеля...")',
        'startForegroundNotification("Запуск туннеля...")\n        TunnelTileService.requestUpdate(this)',
        1
    )
    tvs = tvs.replace(
        "stopForeground(STOP_FOREGROUND_REMOVE)",
        "stopForeground(STOP_FOREGROUND_REMOVE)\n        TunnelTileService.requestUpdate(this)",
        1
    )

if "ignoredNodes.add(current)" not in tvs:
    pat_switch = re.compile(
        r'val candidates\s*=\s*if\s*\(aliveNodes\.isNotEmpty\(\)\)\s*aliveNodes\s*else\s*allNodes[\s\S]*?val nextNode\s*=\s*candidates\[[^\]]+\]',
        re.MULTILINE
    )
    new_switch = '''var current = proxyGroup.optString("now", "")
                if (current == "auto") {
                    current = proxies.optJSONObject("auto")?.optString("now", "") ?: ""
                }
                if (current.isNotEmpty()) {
                    ignoredNodes.add(current)
                }

                val baseCandidates = if (aliveNodes.isNotEmpty()) aliveNodes else allNodes
                var candidates = baseCandidates.filter { it !in ignoredNodes }
                if (candidates.isEmpty()) {
                    ignoredNodes.clear()
                    candidates = baseCandidates
                }

                val nextNode = candidates.first()'''
    assert pat_switch.search(tvs), "Не найден блок candidates/nextNode в TunnelVpnService.kt"
    tvs = pat_switch.sub(new_switch, tvs, count=1)

with open(tvs_path, "w") as f:
    f.write(tvs)
print("OK: TunnelVpnService.kt обновлён")

# --- B. activity_main.xml: кнопки выбора приложений и обновления базы ---
layout_path = "app/src/main/res/layout/activity_main.xml"
with open(layout_path, "r") as f:
    xml = f.read()

if 'android:id="@+id/btnPickApps"' not in xml:
    extra_buttons = '''
        <Button
            android:id="@+id/btnPickApps"
            android:layout_width="match_parent"
            android:layout_height="wrap_content"
            android:text="ВЫБРАТЬ ПРИЛОЖЕНИЯ (ГАЛОЧКАМИ)" />

        <Button
            android:id="@+id/btnRefreshNodes"
            android:layout_width="match_parent"
            android:layout_height="wrap_content"
            android:text="ОБНОВИТЬ БАЗУ СЕРВЕРОВ СЕЙЧАС" />

        '''
    pat_anchor = re.compile(r'(<TextView\b[^>]*Автоотключение VPN:)', re.DOTALL)
    assert pat_anchor.search(xml), "Не найден блок Автоотключение VPN в activity_main.xml"
    xml = pat_anchor.sub(extra_buttons + r'\1', xml, count=1)
    with open(layout_path, "w") as f:
        f.write(xml)
    print("OK: activity_main.xml обновлён")

# --- C. MainActivity.kt: уборка экрана + диалог выбора приложений + сброс кэша ---
main_path = "app/src/main/java/com/example/googleautotunnel/MainActivity.kt"
with open(main_path, "r") as f:
    code = f.read()

for imp in [
    "import android.app.AlertDialog",
    "import android.text.Editable",
    "import android.text.TextWatcher",
    "import android.view.View",
    "import android.widget.Button",
    "import android.widget.CheckBox",
    "import android.widget.EditText",
    "import android.widget.ScrollView",
    "import android.widget.Toast",
    "import java.io.File"
]:
    if imp not in code:
        pkg_end = code.find("\n")
        code = code[:pkg_end + 1] + imp + "\n" + code[pkg_end + 1:]

if "setupExtraControls()" not in code:
    code = code.replace(
        "window.decorView.post { setupStopModeSelector() }",
        "window.decorView.post {\n            setupStopModeSelector()\n            setupExtraControls()\n        }",
        1
    )

    extra_code = '''
    private fun hideLegacyViews(view: View) {
        if (view is TextView) {
            val t = view.text?.toString() ?: ""
            if (t.contains("v2rayNG", ignoreCase = true) ||
                t.contains("СПЕЦВОЗМОЖНОСТ", ignoreCase = true) ||
                t.contains("Режим работы:", ignoreCase = true) ||
                t.contains("Встроенный TunnelVpnService", ignoreCase = true)
            ) {
                view.visibility = View.GONE
            }
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                hideLegacyViews(view.getChildAt(i))
            }
        }
    }

    private fun findPackagesEditText(view: View): EditText? {
        if (view is EditText) {
            val t = view.text?.toString() ?: ""
            if (t.contains("com.google.") || (!t.startsWith("http") && !t.startsWith("vless"))) {
                return view
            }
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                val found = findPackagesEditText(view.getChildAt(i))
                if (found != null) return found
            }
        }
        return null
    }

    private fun findSaveButton(view: View): Button? {
        if (view is Button && view.text?.toString()?.contains("СОХРАНИТЬ", ignoreCase = true) == true) {
            return view
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                val found = findSaveButton(view.getChildAt(i))
                if (found != null) return found
            }
        }
        return null
    }

    private fun setupExtraControls() {
        val root = findViewById<ViewGroup>(android.R.id.content) ?: return
        hideLegacyViews(root)

        findViewById<Button>(R.id.btnPickApps)?.setOnClickListener {
            showAppPickerDialog(root)
        }

        findViewById<Button>(R.id.btnRefreshNodes)?.setOnClickListener {
            File(filesDir, "singbox_config_v11.json").delete()
            getSharedPreferences(TunnelVpnService.PREFS_NAME, MODE_PRIVATE)
                .edit()
                .remove("last_node")
                .apply()
            Toast.makeText(this, "Кэш серверов очищен. Перезапустите VPN.", Toast.LENGTH_SHORT).show()
            if (TunnelVpnService.isRunning) {
                startService(Intent(this, TunnelVpnService::class.java).apply {
                    action = TunnelVpnService.ACTION_STOP



cd ~/google-dns

cat << 'EOF' > patch_all_features_v2.py
import re

# --- A. TunnelVpnService.kt: бан проблемных узлов + обновление плитки ---
tvs_path = "app/src/main/java/com/example/googleautotunnel/TunnelVpnService.kt"
with open(tvs_path, "r") as f:
    tvs = f.read()

if "private val ignoredNodes" not in tvs:
    tvs = tvs.replace(
        "private var lastNetworkId: String? = null",
        "private var lastNetworkId: String? = null\n    private val ignoredNodes = mutableSetOf<String>()",
        1
    )

if "TunnelTileService.requestUpdate(this)" not in tvs:
    tvs = tvs.replace(
        'startForegroundNotification("Запуск туннеля...")',
        'startForegroundNotification("Запуск туннеля...")\n        TunnelTileService.requestUpdate(this)',
        1
    )
    tvs = tvs.replace(
        "stopForeground(STOP_FOREGROUND_REMOVE)",
        "stopForeground(STOP_FOREGROUND_REMOVE)\n        TunnelTileService.requestUpdate(this)",
        1
    )

if "ignoredNodes.add(current)" not in tvs:
    pat_switch = re.compile(
        r'val candidates\s*=\s*if\s*\(aliveNodes\.isNotEmpty\(\)\)\s*aliveNodes\s*else\s*allNodes[\s\S]*?val nextNode\s*=\s*candidates\[[^\]]+\]',
        re.MULTILINE
    )
    new_switch = '''var current = proxyGroup.optString("now", "")
                if (current == "auto") {
                    current = proxies.optJSONObject("auto")?.optString("now", "") ?: ""
                }
                if (current.isNotEmpty()) {
                    ignoredNodes.add(current)
                }

                val baseCandidates = if (aliveNodes.isNotEmpty()) aliveNodes else allNodes
                var candidates = baseCandidates.filter { it !in ignoredNodes }
                if (candidates.isEmpty()) {
                    ignoredNodes.clear()
                    candidates = baseCandidates
                }

                val nextNode = candidates.first()'''
    assert pat_switch.search(tvs), "Не найден блок candidates/nextNode в TunnelVpnService.kt"
    tvs = pat_switch.sub(new_switch, tvs, count=1)

with open(tvs_path, "w") as f:
    f.write(tvs)
print("OK: TunnelVpnService.kt обновлён")

# --- B. activity_main.xml: кнопки выбора приложений и обновления базы ---
layout_path = "app/src/main/res/layout/activity_main.xml"
with open(layout_path, "r") as f:
    xml = f.read()

if 'android:id="@+id/btnPickApps"' not in xml:
    extra_buttons = '''
        <Button
            android:id="@+id/btnPickApps"
            android:layout_width="match_parent"
            android:layout_height="wrap_content"
            android:text="ВЫБРАТЬ ПРИЛОЖЕНИЯ (ГАЛОЧКАМИ)" />

        <Button
            android:id="@+id/btnRefreshNodes"
            android:layout_width="match_parent"
            android:layout_height="wrap_content"
            android:text="ОБНОВИТЬ БАЗУ СЕРВЕРОВ СЕЙЧАС" />

        '''
    pat_anchor = re.compile(r'(<TextView\b[^>]*Автоотключение VPN:)', re.DOTALL)
    assert pat_anchor.search(xml), "Не найден блок Автоотключение VPN в activity_main.xml"
    xml = pat_anchor.sub(extra_buttons + r'\1', xml, count=1)
    with open(layout_path, "w") as f:
        f.write(xml)
    print("OK: activity_main.xml обновлён")

# --- C. MainActivity.kt: уборка экрана + диалог выбора приложений + сброс кэша ---
main_path = "app/src/main/java/com/example/googleautotunnel/MainActivity.kt"
with open(main_path, "r") as f:
    code = f.read()

for imp in [
    "import android.app.AlertDialog",
    "import android.text.Editable",
    "import android.text.TextWatcher",
    "import android.view.View",
    "import android.widget.Button",
    "import android.widget.CheckBox",
    "import android.widget.EditText",
    "import android.widget.ScrollView",
    "import android.widget.Toast",
    "import java.io.File"
]:
    if imp not in code:
        pkg_end = code.find("\n")
        code = code[:pkg_end + 1] + imp + "\n" + code[pkg_end + 1:]

if "setupExtraControls()" not in code:
    code = code.replace(
        "window.decorView.post { setupStopModeSelector() }",
        "window.decorView.post {\n            setupStopModeSelector()\n            setupExtraControls()\n        }",
        1
    )

    extra_code = '''
    private fun hideLegacyViews(view: View) {
        if (view is TextView) {
            val t = view.text?.toString() ?: ""
            if (t.contains("v2rayNG", ignoreCase = true) ||
                t.contains("СПЕЦВОЗМОЖНОСТ", ignoreCase = true) ||
                t.contains("Режим работы:", ignoreCase = true) ||
                t.contains("Встроенный TunnelVpnService", ignoreCase = true)
            ) {
                view.visibility = View.GONE
            }
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                hideLegacyViews(view.getChildAt(i))
            }
        }
    }

    private fun findPackagesEditText(view: View): EditText? {
        if (view is EditText) {
            val t = view.text?.toString() ?: ""
            if (t.contains("com.google.") || (!t.startsWith("http") && !t.startsWith("vless"))) {
                return view
            }
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                val found = findPackagesEditText(view.getChildAt(i))
                if (found != null) return found
            }
        }
        return null
    }

    private fun findSaveButton(view: View): Button? {
        if (view is Button && view.text?.toString()?.contains("СОХРАНИТЬ", ignoreCase = true) == true) {
            return view
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                val found = findSaveButton(view.getChildAt(i))
                if (found != null) return found
            }
        }
        return null
    }

    private fun setupExtraControls() {
        val root = findViewById<ViewGroup>(android.R.id.content) ?: return
        hideLegacyViews(root)

        findViewById<Button>(R.id.btnPickApps)?.setOnClickListener {
            showAppPickerDialog(root)
        }

        findViewById<Button>(R.id.btnRefreshNodes)?.setOnClickListener {
            File(filesDir, "singbox_config_v11.json").delete()
            getSharedPreferences(TunnelVpnService.PREFS_NAME, MODE_PRIVATE)
                .edit()
                .remove("last_node")
                .apply()
            Toast.makeText(this, "Кэш серверов очищен. Перезапустите VPN.", Toast.LENGTH_SHORT).show()
            if (TunnelVpnService.isRunning) {
                startService(Intent(this, TunnelVpnService::class.java).apply {
                    action = TunnelVpnService.ACTION_STOP
                })
            }
        }
    }

    private fun showAppPickerDialog(root: ViewGroup) {
        val pkgInput = findPackagesEditText(root)
        val selected = (pkgInput?.text?.toString() ?: "")
            .lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toMutableSet()

        val pm = packageManager
        val apps = pm.getInstalledApplications(0)
            .filter { pm.getLaunchIntentForPackage(it.packageName) != null || it.packageName in selected }
            .map { it.packageName to pm.getApplicationLabel(it).toString() }
            .distinctBy { it.first }
            .sortedWith(compareByDescending<Pair<String, String>> { it.first in selected }.thenBy { it.second.lowercase() })

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 16, 32, 16)
        }

        val searchBox = EditText(this).apply {
            hint = "Поиск приложения..."
        }
        container.addView(searchBox)

        val listLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val scroll = ScrollView(this).apply {
            addView(listLayout)
        }
        container.addView(scroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            900
        ))

        fun renderList(query: String) {
            listLayout.removeAllViews()
            val q = query.trim().lowercase()
            for ((pkg, label) in apps) {
                if (q.isNotEmpty() && !label.lowercase().contains(q) && !pkg.lowercase().contains(q)) continue
                val cb = CheckBox(this).apply {
                    text = "$label\\n$pkg"
                    isChecked = pkg in selected
                    setOnCheckedChangeListener { _, isChecked ->
                        if (isChecked) selected.add(pkg) else selected.remove(pkg)
                    }
                }
                listLayout.addView(cb)
            }
        }

        renderList("")
        searchBox.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                renderList(s?.toString() ?: "")
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        AlertDialog.Builder(this)
            .setTitle("Приложения для туннеля")
            .setView(container)
            .setPositiveButton("Сохранить") { _, _ ->
                pkgInput?.setText(selected.joinToString("\\n"))
                findSaveButton(root)?.performClick()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }
}'''

    last_brace = code.rfind("}")
    assert last_brace != -1, "Не найдена закрывающая скобка в MainActivity.kt"
    code = code[:last_brace] + extra_code + code[last_brace + 1:]

    with open(main_path, "w") as f:
        f.write(code)
    print("OK: MainActivity.kt обновлён")
