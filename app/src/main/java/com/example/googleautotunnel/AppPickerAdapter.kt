package com.example.googleautotunnel

import android.graphics.drawable.Drawable
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.googleautotunnel.databinding.ItemAppBinding

/** Строка списка приложений: пакет, название и признак выбора. */
data class AppEntry(
    val packageName: String,
    val label: String,
    val selected: Boolean
)

/**
 * Список приложений на `ListAdapter` + `DiffUtil`.
 *
 * Раньше выбор приложений собирался из `CheckBox` в `LinearLayout` и пересоздавался
 * целиком на каждый символ поиска: на телефоне с сотней приложений список дёргался,
 * а иконки не показывались вовсе. Теперь строки переиспользуются, иконки приходят
 * из `PackageManager` (загружены один раз в фоне), а обновляется только изменившееся.
 *
 * @param icons иконки по packageName (читаются один раз в [AppPickerDialogFragment])
 * @param onToggle тап по строке — отметить/снять приложение
 */
class AppPickerAdapter(
    private val icons: Map<String, Drawable>,
    private val onToggle: (AppEntry) -> Unit
) : ListAdapter<AppEntry, AppPickerAdapter.RowHolder>(DIFF) {

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<AppEntry>() {
            override fun areItemsTheSame(oldItem: AppEntry, newItem: AppEntry): Boolean =
                oldItem.packageName == newItem.packageName

            override fun areContentsTheSame(oldItem: AppEntry, newItem: AppEntry): Boolean =
                oldItem.label == newItem.label && oldItem.selected == newItem.selected
        }
    }

    inner class RowHolder(val binding: ItemAppBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(entry: AppEntry) {
            binding.appIcon.setImageDrawable(icons[entry.packageName])
            binding.appName.text = entry.label
            binding.appPackage.text = entry.packageName
            // Чекбокс не кликабелен: тап по всей строке переключает выбор,
            // и промахнуться по маленькой галочке невозможно.
            binding.appCheck.isChecked = entry.selected
            binding.root.setOnClickListener {
                // Выбор приложения — точечное действие: лёгкий тик вместо вибрации.
                TunnelUi.hapticTap(it)
                onToggle(entry)
            }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RowHolder {
        val inflater = LayoutInflater.from(parent.context)
        return RowHolder(ItemAppBinding.inflate(inflater, parent, false))
    }

    override fun onBindViewHolder(holder: RowHolder, position: Int) {
        holder.bind(getItem(position))
    }
}
