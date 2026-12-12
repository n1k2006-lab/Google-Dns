package com.example.googleautotunnel

import android.content.Context
import android.content.DialogInterface
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.setFragmentResult
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.googleautotunnel.databinding.DialogAppPickerBinding
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Выбор приложений в туннеле: RecyclerView с иконками, поиск и чипы-пресеты.
 *
 * Раньше `showAppPickerDialog()` собирал `CheckBox` в `LinearLayout` прямо в
 * `AlertDialog`: иконок не было, список пересоздавался на каждый символ поиска,
 * а выбор сохранялся только по кнопке «Сохранить» (её больше нет).
 *
 * Теперь:
 *  - выбор приложений — нативная нижняя шторка (`BottomSheetDialogFragment`)
 *    с drag handle, шапкой «Готово» и растяжением на 90% высоты экрана;
 *  - список приложений и `Drawable`-иконки грузятся в фоновом потоке
 *    (`Dispatchers.IO`), пока идёт загрузка — виден `ProgressBar`;
 *  - каждое изменение сразу пишется в [Prefs] (никакой отдельной кнопки сохранения);
 *  - чипы «Google + Gemini», «AI-приложения», «Браузеры» отмечают только реально
 *    установленные пакеты, повторный тап снимает их, «Сбросить» очищает список.
 *
 * Результат (`RESULT_CHANGED`) отдаётся в `SettingsFragment` через Fragment Result,
 * чтобы тот обновил счётчик и предложил «Применить» перезапуск туннеля.
 */
class AppPickerDialogFragment : BottomSheetDialogFragment() {

    companion object {
        const val TAG = "AppPickerDialogFragment"
        const val REQUEST_KEY = "app_picker_result"
        const val RESULT_CHANGED = "changed"
    }

    private var _binding: DialogAppPickerBinding? = null
    private val binding get() = _binding!!

    private lateinit var adapter: AppPickerAdapter

    /** Текущий выбор; тот же набор передаётся в [Prefs] при каждом изменении. */
    private val selected = mutableSetOf<String>()

    /** Все установленные пакеты (не только с ярлыком) — по ним фильтруются пресеты. */
    private val installed = mutableSetOf<String>()
    private val icons = mutableMapOf<String, Drawable>()

    private var allEntries: List<AppEntry> = emptyList()
    private var changed = false
    private var loadJob: Job? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = DialogAppPickerBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        selected.clear()
        selected.addAll(Prefs.getTargetPackages(requireContext()))

        adapter = AppPickerAdapter(icons) { entry -> toggle(entry) }
        binding.appsList.layoutManager = LinearLayoutManager(requireContext())
        binding.appsList.adapter = adapter

        binding.chipPresetGoogle.setOnClickListener {
            applyPreset(AppPresets.TITLE_GOOGLE, AppPresets.GOOGLE_GEMINI)
        }
        binding.chipPresetAi.setOnClickListener {
            applyPreset(AppPresets.TITLE_AI, AppPresets.AI_APPS)
        }
        binding.chipPresetBrowsers.setOnClickListener {
            applyPreset(AppPresets.TITLE_BROWSERS, AppPresets.BROWSERS)
        }
        binding.chipPresetReset.setOnClickListener { resetSelection() }
        binding.appsDone.setOnClickListener { dismiss() }
        binding.appSearch.doAfterTextChanged { text ->
            render(text?.toString().orEmpty())
        }

        updateHint()
        updatePresetChips()
        loadApplications()
    }

    override fun onStart() {
        super.onStart()
        // Шторка на 90% высоты: в списке приложений иначе видно 3–4 строки.
        // Высоту задаём у design_bottom_sheet — window.setLayout для шторки не работает.
        val sheet = dialog?.findViewById<View>(
            com.google.android.material.R.id.design_bottom_sheet
        ) ?: return
        val targetHeight = (resources.displayMetrics.heightPixels * 0.9f).toInt()
        sheet.layoutParams = sheet.layoutParams.apply { height = targetHeight }
        BottomSheetBehavior.from(sheet).apply {
            state = BottomSheetBehavior.STATE_EXPANDED
            skipCollapsed = true
            isDraggable = true
        }
    }

    override fun onDismiss(dialog: DialogInterface) {
        super.onDismiss(dialog)
        if (changed && isAdded) {
            parentFragmentManager.setFragmentResult(
                REQUEST_KEY,
                bundleOf(RESULT_CHANGED to true)
            )
        }
    }

    override fun onDestroyView() {
        loadJob?.cancel()
        loadJob = null
        binding.appsList.adapter = null
        super.onDestroyView()
        _binding = null
    }

    // --- Загрузка списка приложений и иконок ---

    private fun loadApplications() {
        val appContext = requireContext().applicationContext
        val selectionSnapshot = selected.toSet()
        binding.appsProgress.isVisible = true
        binding.appsList.isVisible = false
        binding.appsEmpty.isVisible = false
        loadJob?.cancel()
        loadJob = viewLifecycleOwner.lifecycleScope.launch {
            // PackageManager.getInstalledApplications и getApplicationIcon — тяжёлые:
            // на сотне приложений главный поток заметно подвисал.
            val loaded = withContext(Dispatchers.IO) {
                readInstalledApps(appContext, selectionSnapshot)
            }
            if (_binding == null) return@launch
            allEntries = loaded.entries
            installed.clear()
            installed.addAll(loaded.installed)
            icons.clear()
            icons.putAll(loaded.icons)
            binding.appsProgress.isVisible = false
            binding.appsList.isVisible = true
            updatePresetChips()
            render(binding.appSearch.text?.toString().orEmpty())
        }
    }

    private data class LoadedApps(
        val entries: List<AppEntry>,
        val installed: Set<String>,
        val icons: Map<String, Drawable>
    )

    /**
     * Читает установленные приложения в фоне. В список попадают приложения с
     * ярлыком (то, что пользователь узнаёт) и уже выбранные пакеты — даже если
     * у них нет ярлыка (например, отдельный пакет Gemini).
     */
    private fun readInstalledApps(context: Context, selectedPackages: Set<String>): LoadedApps {
        val pm = context.packageManager
        val defaultIcon = try {
            pm.defaultActivityIcon
        } catch (_: Exception) {
            null
        }
        val infos = try {
            pm.getInstalledApplications(0)
        } catch (_: Exception) {
            emptyList()
        }
        val installed = infos.map { it.packageName }.toSet()
        val entries = ArrayList<AppEntry>(infos.size)
        val iconMap = HashMap<String, Drawable>()
        for (info in infos) {
            val packageName = info.packageName
            if (iconMap.containsKey(packageName)) continue
            val hasLauncher = try {
                pm.getLaunchIntentForPackage(packageName) != null
            } catch (_: Exception) {
                false
            }
            if (!hasLauncher && packageName !in selectedPackages) continue
            val label = try {
                pm.getApplicationLabel(info).toString()
            } catch (_: Exception) {
                packageName
            }
            val icon: Drawable? = try {
                pm.getApplicationIcon(packageName)
            } catch (_: Exception) {
                defaultIcon
            }
            if (icon != null) iconMap[packageName] = icon
            entries.add(AppEntry(packageName, label, packageName in selectedPackages))
        }
        val sorted = entries.distinctBy { it.packageName }
            .sortedWith(
                compareByDescending<AppEntry> { it.selected }
                    .thenBy { it.label.lowercase() }
            )
        return LoadedApps(sorted, installed, iconMap)
    }

    // --- Выбор, поиск, пресеты ---

    private fun toggle(entry: AppEntry) {
        if (!selected.add(entry.packageName)) {
            selected.remove(entry.packageName)
        }
        persistSelection()
        render(binding.appSearch.text?.toString().orEmpty())
    }

    private fun applyPreset(title: String, packages: List<String>) {
        if (installed.isEmpty()) {
            toast("Список приложений ещё загружается")
            return
        }
        val available = AppPresets.installedOnly(packages, installed)
        if (available.isEmpty()) {
            toast("Ни одно приложение из «$title» не установлено")
            return
        }
        val updated = AppPresets.toggle(selected, packages, installed)
        selected.clear()
        selected.addAll(updated)
        persistSelection()
        TunnelUi.hapticTap(binding.root)
        render(binding.appSearch.text?.toString().orEmpty())
        val nowSelected = available.all { it in selected }
        toast(
            if (nowSelected) "«$title»: отмечено ${available.size}"
            else "«$title»: снято ${available.size}"
        )
    }

    private fun resetSelection() {
        selected.clear()
        selected.addAll(AppPresets.reset())
        persistSelection()
        TunnelUi.hapticTap(binding.root)
        render(binding.appSearch.text?.toString().orEmpty())
        toast("Список приложений очищен")
    }

    /** Сразу пишет выбор в prefs: отдельной кнопки «Сохранить» больше нет. */
    private fun persistSelection() {
        Prefs.setTargetPackages(requireContext(), AppPresets.serialize(selected))
        changed = true
        updateHint()
        updatePresetChips()
    }

    private fun render(query: String) {
        if (_binding == null) return
        val q = query.trim().lowercase()
        val filtered = allEntries
            .filter {
                q.isEmpty() ||
                    it.label.lowercase().contains(q) ||
                    it.packageName.lowercase().contains(q)
            }
            .map { it.copy(selected = it.packageName in selected) }
        adapter.submitList(filtered)
        binding.appsEmpty.isVisible = filtered.isEmpty() && allEntries.isNotEmpty()
    }

    private fun updateHint() {
        val mode = Prefs.getSplitMode(requireContext())
        binding.pickerHint.text = if (SplitMode.isExclude(mode)) {
            "Исключено приложений: ${selected.size} · через VPN идёт весь телефон, кроме них"
        } else {
            "Выбрано приложений: ${selected.size} · через VPN идут только они"
        }
    }

    /** Пресеты без установленных пакетов не должны выглядеть рабочими. */
    private fun updatePresetChips() {
        binding.chipPresetGoogle.isEnabled =
            AppPresets.installedOnly(AppPresets.GOOGLE_GEMINI, installed).isNotEmpty()
        binding.chipPresetAi.isEnabled =
            AppPresets.installedOnly(AppPresets.AI_APPS, installed).isNotEmpty()
        binding.chipPresetBrowsers.isEnabled =
            AppPresets.installedOnly(AppPresets.BROWSERS, installed).isNotEmpty()
        binding.chipPresetReset.isEnabled = selected.isNotEmpty()
    }

    private fun toast(text: String) {
        Toast.makeText(requireContext(), text, Toast.LENGTH_SHORT).show()
    }
}

