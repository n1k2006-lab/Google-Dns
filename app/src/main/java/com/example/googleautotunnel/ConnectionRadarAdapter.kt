package com.example.googleautotunnel

import android.content.Context
import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.annotation.ColorRes
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.googleautotunnel.databinding.ItemConnectionBinding

/**
 * Список активных соединений на `ListAdapter` + `DiffUtil`.
 *
 * Радар обновляется каждые 2 секунды, поэтому строки переиспользуются, а
 * перерисовываются только реально изменившиеся ([ConnectionRadarModel.ConnectionRow] —
 * data class: скорости, объём, цепочка). Мигание карточек при обновлении скоростей
 * отключено во фрагменте (`supportsChangeAnimations = false`).
 *
 * Плашка категории — компактный pill: proxy зелёный (state_running), direct
 * сланцево-синий (state_direct), reject красный (state_blocked) — те же пары, что в
 * списке серверов, поэтому экраны читаются одинаково в светлой и тёмной теме.
 *
 * @param onOpen тап по карточке — шторка деталей соединения
 */
class ConnectionRadarAdapter(
    private val onOpen: (ConnectionRadarModel.ConnectionRow) -> Unit
) : ListAdapter<ConnectionRadarModel.ConnectionRow, ConnectionRadarAdapter.RowHolder>(DIFF) {

    /** Пара цветов pill-плашки: контейнер и текст. */
    data class CategoryStyle(
        @ColorRes val containerColorRes: Int,
        @ColorRes val textColorRes: Int
    )

    companion object {
        /** Соединение живёт по своему uuid: строки не «переезжают» между тиками. */
        private val DIFF = object : DiffUtil.ItemCallback<ConnectionRadarModel.ConnectionRow>() {
            override fun areItemsTheSame(
                oldItem: ConnectionRadarModel.ConnectionRow,
                newItem: ConnectionRadarModel.ConnectionRow
            ): Boolean = oldItem.id == newItem.id

            override fun areContentsTheSame(
                oldItem: ConnectionRadarModel.ConnectionRow,
                newItem: ConnectionRadarModel.ConnectionRow
            ): Boolean = oldItem == newItem
        }

        /** Цвета категории: proxy — running, direct — state_direct, reject — blocked. */
        fun categoryStyle(category: ConnectionRadarModel.Category): CategoryStyle =
            when (category) {
                ConnectionRadarModel.Category.PROXY ->
                    CategoryStyle(R.color.state_running_container, R.color.state_running)
                ConnectionRadarModel.Category.DIRECT ->
                    CategoryStyle(R.color.state_direct_container, R.color.state_direct)
                ConnectionRadarModel.Category.REJECT ->
                    CategoryStyle(R.color.state_blocked_container, R.color.state_blocked)
            }

        /** Подпись плашки: «proxy» / «direct» / «reject» из строковых ресурсов. */
        fun categoryLabelRes(category: ConnectionRadarModel.Category): Int = when (category) {
            ConnectionRadarModel.Category.PROXY -> R.string.radar_chip_proxy
            ConnectionRadarModel.Category.DIRECT -> R.string.radar_chip_direct
            ConnectionRadarModel.Category.REJECT -> R.string.radar_chip_reject
        }

        /**
         * Подзаголовок строки в одну линию: сеть, страна (только для proxy), объём и
         * скорость. Нет скорости — честная причина: «Прямое» или «Заблокирован».
         */
        fun subtitle(context: Context, row: ConnectionRadarModel.ConnectionRow): String {
            val parts = ArrayList<String>(4)
            parts.add(row.networkLabel)
            if (row.category == ConnectionRadarModel.Category.PROXY && row.countryCode != null) {
                parts.add(row.countryCode)
            }
            parts.add(ConnectionRadarModel.formatBytes(row.totalBytes))
            when {
                row.rxBytesPerSec > 0 ->
                    parts.add("↓ ${TunnelState.formatSpeed(row.rxBytesPerSec)}")
                row.txBytesPerSec > 0 ->
                    parts.add("↑ ${TunnelState.formatSpeed(row.txBytesPerSec)}")
                row.category == ConnectionRadarModel.Category.DIRECT ->
                    parts.add(context.getString(R.string.radar_subtitle_direct))
                row.category == ConnectionRadarModel.Category.REJECT ->
                    parts.add(context.getString(R.string.radar_subtitle_rejected))
            }
            return parts.joinToString(" · ")
        }
    }

    inner class RowHolder(val binding: ItemConnectionBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(row: ConnectionRadarModel.ConnectionRow) {
            val context = binding.root.context
            binding.connectionEndpoint.text = row.endpoint
            binding.connectionSubtitle.text = subtitle(context, row)

            val style = categoryStyle(row.category)
            binding.connectionCategory.text =
                context.getString(categoryLabelRes(row.category))
            binding.connectionCategory.setTextColor(
                ContextCompat.getColor(context, style.textColorRes)
            )
            ViewCompat.setBackgroundTintList(
                binding.connectionCategory,
                ColorStateList.valueOf(
                    ContextCompat.getColor(context, style.containerColorRes)
                )
            )

            binding.root.setOnClickListener {
                TunnelUi.hapticTap(it)
                onOpen(row)
            }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RowHolder {
        val inflater = LayoutInflater.from(parent.context)
        return RowHolder(ItemConnectionBinding.inflate(inflater, parent, false))
    }

    override fun onBindViewHolder(holder: RowHolder, position: Int) {
        holder.bind(getItem(position))
    }
}
