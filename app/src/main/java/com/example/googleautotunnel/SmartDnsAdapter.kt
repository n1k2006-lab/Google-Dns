package com.example.googleautotunnel

import android.content.Context
import android.content.res.ColorStateList
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.annotation.ColorRes
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.core.widget.ImageViewCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.googleautotunnel.databinding.ItemSmartDnsBinding
import com.google.android.material.color.MaterialColors
import kotlin.math.roundToInt

/**
 * Список Smart DNS на `ListAdapter` + `DiffUtil`.
 *
 * Обычный режим VPN остаётся на [ServerAdapter]/`item_server.xml` — строки Smart DNS
 * устроены иначе (протокол вместо флага страны, IP и причина проверки под адресом),
 * поэтому это отдельный адаптер, а не «режим» внутри существующего. Оба адаптера
 * живут на одном `RecyclerView`: [ServersFragment.syncDisplayMode] переключает
 * `binding.serversList.adapter` между ними.
 *
 * @param onSelect тап по карточке — подключиться к этому Smart DNS
 * @param onActions долгое нажатие и кнопка «⋮» — меню действий
 */
class SmartDnsAdapter(
    private val onSelect: (SmartDnsListModel.Row) -> Unit,
    private val onActions: (SmartDnsListModel.Row) -> Unit
) : ListAdapter<SmartDnsListModel.Row, SmartDnsAdapter.RowHolder>(DIFF) {

    /** Пара цветов компактной плашки статуса: фон и текст. */
    data class BadgeStyle(
        @ColorRes val containerColorRes: Int,
        @ColorRes val textColorRes: Int
    )

    companion object {
        /** Строка идентифицируется адресом: перестановки не пересоздают View. */
        private val DIFF = object : DiffUtil.ItemCallback<SmartDnsListModel.Row>() {
            override fun areItemsTheSame(
                oldItem: SmartDnsListModel.Row,
                newItem: SmartDnsListModel.Row
            ): Boolean = oldItem.address == newItem.address

            override fun areContentsTheSame(
                oldItem: SmartDnsListModel.Row,
                newItem: SmartDnsListModel.Row
            ): Boolean = oldItem == newItem
        }

        /**
         * Цвета плашки: рабочий Gemini — зелёный, заблокированный — красный,
         * всё остальное (в том числе «не проверен» и ошибка запроса) — нейтральное.
         */
        fun badgeStyle(status: GeminiRegions.Status): BadgeStyle = when (status) {
            GeminiRegions.Status.OK ->
                BadgeStyle(R.color.state_running_container, R.color.state_running)
            GeminiRegions.Status.UNSUPPORTED ->
                BadgeStyle(R.color.state_blocked_container, R.color.state_blocked)
            GeminiRegions.Status.UNKNOWN ->
                BadgeStyle(R.color.state_stopped_container, R.color.state_stopped)
        }

        /**
         * Цвет активной/выбранной карточки: в стеклянных режимах («Стекло») зелёный
         * контейнер становится мягко полупрозрачным, обводка `state_running` остаётся
         * чёткой. В режиме «Выкл» — прежний плотный цвет.
         */
        fun activeCardColor(context: Context): Int {
            val color = ContextCompat.getColor(context, R.color.state_running_container)
            return if (GlassMode.isEnabled(Prefs.getGlassMode(context))) {
                ColorUtils.setAlphaComponent(color, GlassMode.ACTIVE_CARD_ALPHA)
            } else {
                color
            }
        }
    }

    inner class RowHolder(val binding: ItemSmartDnsBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(row: SmartDnsListModel.Row) {
            val context = binding.root.context
            val card = binding.smartDnsCard
            // Активный (или сохранённый) сервер подсвечивает карточку целиком.
            if (row.isCurrent || row.isSelected) {
                card.setCardBackgroundColor(activeCardColor(context))
                card.strokeWidth = dp(1.5f)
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

            binding.smartDnsCurrent.isVisible = row.isCurrent
            ViewCompat.setBackgroundTintList(
                binding.smartDnsCurrent,
                ColorStateList.valueOf(ContextCompat.getColor(context, R.color.state_running))
            )

            // Плашка протокола — нейтральная поверхность: цветов состояния у неё нет.
            binding.smartDnsProtocol.text = row.protocolLabel
            binding.smartDnsProtocol.setTextColor(
                MaterialColors.getColor(
                    binding.smartDnsProtocol,
                    com.google.android.material.R.attr.colorOnSurfaceVariant
                )
            )
            ViewCompat.setBackgroundTintList(
                binding.smartDnsProtocol,
                ColorStateList.valueOf(
                    MaterialColors.getColor(
                        binding.smartDnsProtocol,
                        com.google.android.material.R.attr.colorSurfaceContainerHigh
                    )
                )
            )
            binding.smartDnsName.text = row.name
            binding.smartDnsAddress.text = row.address

            // IP и причина ошибки — одной аккуратной строкой; пусто — строки нет.
            val details = listOfNotNull(
                row.resolvedIp?.let { "IP: $it" },
                row.reason?.takeIf { it.isNotBlank() }
            ).joinToString(" · ")
            binding.smartDnsDetails.isVisible = details.isNotEmpty()
            binding.smartDnsDetails.text = details

            binding.smartDnsPing.text =
                if (row.latencyMs > 0) "${row.latencyMs} мс" else "—"
            binding.smartDnsPing.setTextColor(
                ContextCompat.getColor(context, TunnelUi.pingColor(row.latencyMs))
            )

            val style = badgeStyle(row.status)
            binding.smartDnsBadge.text = row.badgeText
            binding.smartDnsBadge.setTextColor(
                ContextCompat.getColor(context, style.textColorRes)
            )
            ViewCompat.setBackgroundTintList(
                binding.smartDnsBadge,
                ColorStateList.valueOf(ContextCompat.getColor(context, style.containerColorRes))
            )
            ImageViewCompat.setImageTintList(
                binding.smartDnsMore,
                ColorStateList.valueOf(
                    MaterialColors.getColor(
                        binding.smartDnsMore,
                        com.google.android.material.R.attr.colorOnSurfaceVariant
                    )
                )
            )

            binding.root.setOnClickListener {
                TunnelUi.hapticTap(it)
                onSelect(row)
            }
            binding.root.setOnLongClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                onActions(row)
                true
            }
            binding.smartDnsMore.setOnClickListener {
                TunnelUi.hapticTap(it)
                onActions(row)
            }
        }

        private fun dp(value: Float): Int =
            (value * binding.root.resources.displayMetrics.density).roundToInt()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RowHolder {
        val inflater = LayoutInflater.from(parent.context)
        return RowHolder(ItemSmartDnsBinding.inflate(inflater, parent, false))
    }

    override fun onBindViewHolder(holder: RowHolder, position: Int) {
        holder.bind(getItem(position))
    }
}