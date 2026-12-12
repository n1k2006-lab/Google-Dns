package com.example.googleautotunnel

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.commit
import com.example.googleautotunnel.databinding.ActivityMainBinding

/**
 * Контейнер трёх вкладок: «Главная», «Серверы», «Настройки».
 *
 * Раньше весь интерфейс был одной длинной лентой в `ScrollView`, а список серверов
 * открывался AlertDialog'ом с ручной сборкой 80 View. Теперь Activity только держит
 * `FragmentContainerView` и `BottomNavigationView`, а экраны живут во фрагментах:
 * главная карточка туннеля, полноценный список серверов и настройки.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        requestNotificationPermissionIfNeeded()
        requestIgnoreBatteryOptimizationIfNeeded()

        binding.bottomNav.setOnItemSelectedListener { item ->
            showTab(item.itemId)
            true
        }
        // Повторное нажатие на активную вкладку не пересоздаёт фрагмент:
        // иначе сбрасывались бы поиск и прокрутка списка серверов.
        binding.bottomNav.setOnItemReselectedListener { }

        if (savedInstanceState == null) {
            showTab(R.id.nav_home)
        }
    }

    /**
     * Переключение вкладки из фрагментов: «Сменить сервер» на главной открывает список.
     */
    fun openTab(tabId: Int) {
        if (binding.bottomNav.selectedItemId != tabId) {
            binding.bottomNav.selectedItemId = tabId
        }
    }

    private fun showTab(tabId: Int) {
        val target = when (tabId) {
            R.id.nav_servers -> ServersFragment()
            R.id.nav_settings -> SettingsFragment()
            else -> HomeFragment()
        }
        val current = supportFragmentManager.findFragmentById(R.id.fragmentContainer)
        if (current != null && current::class.java == target::class.java) return
        supportFragmentManager.commit {
            setReorderingAllowed(true)
            replace(R.id.fragmentContainer, target)
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1002)
            }
        }
    }

    private fun requestIgnoreBatteryOptimizationIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val pm = getSystemService(POWER_SERVICE) as? PowerManager ?: return
            if (pm.isIgnoringBatteryOptimizations(packageName)) return
            // Спрашиваем один раз: иначе диалог вылезает при каждом запуске приложения.
            if (Prefs.wasBatteryPromptShown(this)) return
            try {
                val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:$packageName")
                }
                startActivity(intent)
                Prefs.markBatteryPromptShown(this)
            } catch (_: Exception) {
                try {
                    startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                    Prefs.markBatteryPromptShown(this)
                } catch (_: Exception) {
                }
            }
        }
    }
}
