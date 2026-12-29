package com.example.googleautotunnel

import android.content.Context
import android.graphics.drawable.Drawable
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.googleautotunnel.databinding.ItemAppBinding
import com.google.android.material.color.MaterialColors
import kotlin.math.roundToInt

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

        /**
         * Цвет выбранной карточки: в стеклянных режимах («Стекло») зелёный контейнер
         * становится мягко полупрозрачным, обводка `state_running` остаётся чёткой.
         * В режиме «Выкл» — прежний плотный цвет.
         */
        fun selectedCardColor(context: Context): Int {
            val color = ContextCompat.getColor(context, R.color.state_running_container)
            return if (GlassMode.isEnabled(Prefs.getGlassMode(context))) {
                ColorUtils.setAlphaComponent(color, GlassMode.ACTIVE_CARD_ALPHA)
            } else {
                color
            }
        }
    }

    inner class RowHolder(val binding: ItemAppBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(entry: AppEntry) {
            val context = binding.root.context
            val card = binding.appCard
            // Выбранная карточка подсвечивается мягким контейнером state_running,
            // невыбранная — поверхностью и обводкой темы (как строка в ServerAdapter).
            if (entry.selected) {
                card.setCardBackgroundColor(selectedCardColor(context))
                card.strokeWidth = dp(1f)
                card.strokeColor = ContextCompat.getColor(context, R.color.state_running)
            } else {
                card.setCardBackgroundColor(
                    MaterialColors.getColor(
                        card,
                        com.google.android.material.R.attr.colorSurfaceContainer
                    )
                )
                card.strokeWidth = dp(1f)
                card.strokeColor = MaterialColors.getColor(
                    card,
                    com.google.android.material.R.attr.colorOutlineVariant
                )
            }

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

        private fun dp(value: Float): Int =
            (value * binding.root.resources.displayMetrics.density).roundToInt()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RowHolder {
        val inflater = LayoutInflater.from(parent.context)
        return RowHolder(ItemAppBinding.inflate(inflater, parent, false))
    }

    override fun onBindViewHolder(holder: RowHolder, position: Int) {
        holder.bind(getItem(position))
    }
}
