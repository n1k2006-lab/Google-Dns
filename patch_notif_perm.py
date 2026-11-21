# 1. Проверяем/добавляем POST_NOTIFICATIONS в AndroidManifest.xml
manifest_path = "app/src/main/AndroidManifest.xml"
with open(manifest_path, "r") as f:
    manifest = f.read()

if "android.permission.POST_NOTIFICATIONS" not in manifest:
    manifest = manifest.replace(
        "<application",
        '    <uses-permission android:name="android.permission.POST_NOTIFICATIONS" />\n\n    <application',
        1
    )
    with open(manifest_path, "w") as f:
        f.write(manifest)
    print("OK: POST_NOTIFICATIONS добавлен в AndroidManifest.xml")

# 2. Добавляем запрос разрешения в MainActivity.kt
main_path = "app/src/main/java/com/example/googleautotunnel/MainActivity.kt"
with open(main_path, "r") as f:
    code = f.read()

imports_to_add = [
    "import android.Manifest",
    "import android.content.pm.PackageManager",
    "import android.os.Build"
]

pkg_line_end = code.find("\n")
for imp in imports_to_add:
    if imp not in code:
        code = code[:pkg_line_end + 1] + imp + "\n" + code[pkg_line_end + 1:]

if "requestNotificationPermissionIfNeeded()" not in code:
    target = "super.onCreate(savedInstanceState)"
    assert target in code, "Не найден super.onCreate(savedInstanceState) в MainActivity.kt"
    code = code.replace(target, f"{target}\n        requestNotificationPermissionIfNeeded()", 1)

    helper = """
    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1002)
            }
        }
    }
}"""
    last_brace = code.rfind("}")
    assert last_brace != -1, "Не найдена закрывающая скобка класса в MainActivity.kt"
    code = code[:last_brace] + helper + code[last_brace + 1:]

    with open(main_path, "w") as f:
        f.write(code)
    print("OK: запрос уведомлений добавлен в MainActivity.kt")
else:
    
cd ~/google-dns

cat << 'EOF' > patch_notif_perm.py
# 1. Проверяем/добавляем POST_NOTIFICATIONS в AndroidManifest.xml
manifest_path = "app/src/main/AndroidManifest.xml"
with open(manifest_path, "r") as f:
    manifest = f.read()

if "android.permission.POST_NOTIFICATIONS" not in manifest:
    manifest = manifest.replace(
        "<application",
        '    <uses-permission android:name="android.permission.POST_NOTIFICATIONS" />\n\n    <application',
        1
    )
    with open(manifest_path, "w") as f:
        f.write(manifest)
    print("OK: POST_NOTIFICATIONS добавлен в AndroidManifest.xml")

# 2. Добавляем запрос разрешения в MainActivity.kt
main_path = "app/src/main/java/com/example/googleautotunnel/MainActivity.kt"
with open(main_path, "r") as f:
    code = f.read()

imports_to_add = [
    "import android.Manifest",
    "import android.content.pm.PackageManager",
    "import android.os.Build"
]

pkg_line_end = code.find("\n")
for imp in imports_to_add:
    if imp not in code:
        code = code[:pkg_line_end + 1] + imp + "\n" + code[pkg_line_end + 1:]

if "requestNotificationPermissionIfNeeded()" not in code:
    target = "super.onCreate(savedInstanceState)"
    assert target in code, "Не найден super.onCreate(savedInstanceState) в MainActivity.kt"
    code = code.replace(target, f"{target}\n        requestNotificationPermissionIfNeeded()", 1)

    helper = """
    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1002)
            }
        }
    }
}"""
    last_brace = code.rfind("}")
    assert last_brace != -1, "Не найдена закрывающая скобка класса в MainActivity.kt"
    code = code[:last_brace] + helper + code[last_brace + 1:]

    with open(main_path, "w") as f:
        f.write(code)
    print("OK: запрос уведомлений добавлен в MainActivity.kt")
else:
    print("Уже добавлено ранее")
