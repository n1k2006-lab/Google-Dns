package com.example.googleautotunnel

import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.googleautotunnel.databinding.ItemServerBinding

/**
 * Список серверов на `ListAdapter` + `DiffUtil`.
 *
 * Раньше `showServerPickerDialog()` держал `LinearLayout` с 80 TextView и каждые
 * 2 секунды вызывал `removeAllViews()`: список дёргался, прокрутка сбрасывалась,
 * а мусор копился быстрее. Теперь строки переиспользуются, а обновляется только
 * то, что реально изменилось ([ServerPickerModel.Row] — data class).
 *
 * @param onSelect тап по строке — переключить узел
 * @param onFavorite ⭐/☆ — избранное
 * @param onTrust ✅ — «Gemini здесь работает»
 * @param onLongPress долгое нажатие — чёрный список (🙈)
 */
class ServerAdapter(
    private val onSelect: (ServerPickerModel.Row) -> Unit,
    private val onFavorite: (ServerPickerModel.Row) -> Unit,
    private val onTrust: (ServerPickerModel.Row) -> Unit,
    private val onLongPress: (ServerPickerModel.Row) -> Unit
) : ListAdapter<ServerPickerModel.Row, ServerAdapter.RowHolder>(DIFF) {

    companion object {
        /** Узел идентифицируется стабильным тегом, поэтому строки не «переезжают». */
        private val DIFF = object : DiffUtil.ItemCallback<ServerPickerModel.Row>() {
            override fun areItemsTheSame(
                oldItem: ServerPickerModel.Row,
                newItem: ServerPickerModel.Row
            ): Boolean = oldItem.name == newItem.name

            override fun areContentsTheSame(
                oldItem: ServerPickerModel.Row,
                newItem: ServerPickerModel.Row
            ): Boolean = oldItem == newItem
        }
    }

    inner class RowHolder(val binding: ItemServerBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(row: ServerPickerModel.Row) {
            val context = binding.root.context
            binding.rowCurrent.visibility =
                if (row.isCurrent) View.VISIBLE else View.INVISIBLE
            binding.rowFlag.text = TunnelUi.flagOfTag(row.name)
            binding.rowName.text =
                TunnelUi.countryNameOfTag(row.name).ifEmpty { row.name }
            binding.rowBadge.text = "${row.badge} · ${row.name}"
            binding.rowPing.text = if (row.delayMs > 0) "${row.delayMs} мс" else "—"
            binding.rowPing.setTextColor(
                ContextCompat.getColor(context, TunnelUi.pingColor(row.delayMs))
            )
            binding.rowFavorite.text = if (row.isFavorite) "⭐" else "☆"
            // Скрытый узел доступен вручную, но в автопереключении не участвует —
            // приглушаем «доверять», чтобы не путать с рабочим выбором.
            binding.rowTrust.alpha = if (row.isBlacklisted) 0.4f else 1f

            binding.root.setOnClickListener {
                TunnelUi.hapticTap(it)
                onSelect(row)
            }
            binding.root.setOnLongClickListener {
                // Долгое нажатие прячет узел в чёрный список — отклик как у системного long-press.
                it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                onLongPress(row)
                true
            }
            binding.rowFavorite.setOnClickListener {
                TunnelUi.hapticTap(it)
                onFavorite(row)
            }
            binding.rowTrust.setOnClickListener {
                TunnelUi.hapticTap(it)
                onTrust(row)
            }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RowHolder {
        val inflater = LayoutInflater.from(parent.context)
        return RowHolder(ItemServerBinding.inflate(inflater, parent, false))
    }

    override fun onBindViewHolder(holder: RowHolder, position: Int) {
        holder.bind(getItem(position))
    }
}
