package com.example.googleautotunnel

import android.content.Context
import android.content.res.ColorStateList
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.annotation.ColorRes
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.widget.ImageViewCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.googleautotunnel.databinding.ItemServerBinding
import com.google.android.material.color.MaterialColors
import kotlin.math.roundToInt

/**
 * Список серверов на `ListAdapter` + `DiffUtil`.
 *
 * Раньше `showServerPickerDialog()` держал `LinearLayout` с 80 TextView и каждые
 * 2 секунды вызывал `removeAllViews()`: список дёргался, прокрутка сбрасывалась,
 * а мусор копился быстрее. Теперь строки переиспользуются, а обновляется только
 * то, что реально изменилось ([ServerPickerModel.Row] — data class).
 *
 * Строка — карточка с компактной цветной плашкой статуса: активный узел красит
 * карточку целиком, скрытый — приглушается, а действия живут в векторных кнопках.
 *
 * @param onSelect тап по строке — переключить узел
 * @param onFavorite ⭐/☆ — избранное
 * @param onLongPress долгое нажатие и кнопка «⋮» — шторка действий с сервером
 *
 * «Доверять» (Gemini здесь работает) живёт только в шторке: в строке действие
 * дублировало цветную плашку статуса и перегружало правый край карточки.
 */
class ServerAdapter(
    private val onSelect: (ServerPickerModel.Row) -> Unit,
    private val onFavorite: (ServerPickerModel.Row) -> Unit,
    private val onLongPress: (ServerPickerModel.Row) -> Unit
) : ListAdapter<ServerPickerModel.Row, ServerAdapter.RowHolder>(DIFF) {

    /** Подпись и цвета компактной плашки статуса: текст + пара контейнер/текст. */
    data class BadgeStyle(
        val text: String,
        @ColorRes val containerColorRes: Int,
        @ColorRes val textColorRes: Int
    )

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

        /** Ведущие эмодзи статуса: в компактной плашке их роль играет цвет. */
        private val BADGE_EMOJIS = listOf("✅", "🚫", "⛔", "🙈", "❔")

        /**
         * Чистая модель плашки для unit-тестов: аккуратный текст без эмодзи и
         * пара цветов. Скрытый узел важнее «мёртвого», «мёртвый» и «🚫» — важнее
         * «✅», всё остальное — нейтральный stopped.
         */
        fun badgeStyle(row: ServerPickerModel.Row): BadgeStyle {
            val (container, text) = when {
                row.isBlacklisted -> R.color.state_stopped_container to R.color.state_stopped
                row.dead || row.badge.startsWith("🚫") ->
                    R.color.state_blocked_container to R.color.state_blocked
                row.badge.startsWith("✅") ->
                    R.color.state_running_container to R.color.state_running
                else -> R.color.state_stopped_container to R.color.state_stopped
            }
            return BadgeStyle(cleanBadge(row.badge), container, text)
        }

        /**
         * Цвет активной карточки: в стеклянных режимах («Стекло») зелёный контейнер
         * остаётся, но становится мягко полупрозрачным — обводка `state_running`
         * по-прежнему чётко выделяет выбранный узел. В режиме «Выкл» — как раньше.
         */
        fun activeCardColor(context: Context): Int {
            val color = ContextCompat.getColor(context, R.color.state_running_container)
            return if (GlassMode.isEnabled(Prefs.getGlassMode(context))) {
                ColorUtils.setAlphaComponent(color, GlassMode.ACTIVE_CARD_ALPHA)
            } else {
                color
            }
        }

        /** «✅ по гео-IP» → «По гео-IP», «🚫 Gemini нет» → «Нет Gemini». */
        private fun cleanBadge(raw: String): String {
            var text = raw.trim()
            for (emoji in BADGE_EMOJIS) {
                if (text.startsWith(emoji)) {
                    text = text.removePrefix(emoji).trim()
                    break
                }
            }
            if (text.equals("Gemini нет", ignoreCase = true)) return "Нет Gemini"
            if (text.isEmpty()) return "—"
            return text.replaceFirstChar { it.uppercase() }
        }
    }

    inner class RowHolder(val binding: ItemServerBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(row: ServerPickerModel.Row) {
            val context = binding.root.context
            val card = binding.serverCard
            // Активный узел подсвечивает карточку целиком; остальные — мягкая поверхность.
            if (row.isCurrent) {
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

            // Скрытый узел доступен вручную, но в автовыборе не участвует — приглушаем.
            val muted = if (row.isBlacklisted) 0.55f else 1f
            binding.rowFlag.alpha = muted
            binding.rowName.alpha = muted
            binding.rowPing.alpha = muted

            binding.rowCurrent.visibility =
                if (row.isCurrent) View.VISIBLE else View.INVISIBLE
            ViewCompat.setBackgroundTintList(
                binding.rowCurrent,
                ColorStateList.valueOf(ContextCompat.getColor(context, R.color.state_running))
            )

            // Реальная страна из кэша проверок важнее тега: узел `EU-…` мог выходить
            // из Германии, и подпись «Европа» вводила в заблуждение.
            val countryCode = row.countryCode?.takeIf { it.isNotEmpty() && it != "EU" }
                ?: GeminiRegions.codeOfTag(row.name).takeIf { it.isNotEmpty() && it != "EU" }
            if (countryCode != null) {
                binding.rowFlag.text = GeminiRegions.flagOf(countryCode)
                // Флаг уже стоит отдельным TextView: из названия его убираем.
                binding.rowName.text = GeminiRegions.label(countryCode)
                    .substringAfter(' ')
                    .trim()
                    .ifEmpty { row.name }
            } else {
                // Тег `EU-…` ничего не обещает: честная подпись вместо «Европы».
                binding.rowFlag.text = "🌐"
                binding.rowName.text = "Страна не определена"
            }
            binding.rowTag.text = row.name
            binding.rowPing.text = if (row.delayMs > 0) "${row.delayMs} мс" else "—"
            binding.rowPing.setTextColor(
                ContextCompat.getColor(context, TunnelUi.pingColor(row.delayMs))
            )

            val style = badgeStyle(row)
            binding.rowBadge.text = style.text
            binding.rowBadge.setTextColor(ContextCompat.getColor(context, style.textColorRes))
            ViewCompat.setBackgroundTintList(
                binding.rowBadge,
                ColorStateList.valueOf(ContextCompat.getColor(context, style.containerColorRes))
            )
            binding.rowFavorite.setImageResource(
                if (row.isFavorite) R.drawable.ic_star else R.drawable.ic_star_border
            )
            val favoriteTint = if (row.isFavorite) {
                ContextCompat.getColor(context, R.color.favorite_active)
            } else {
                MaterialColors.getColor(
                    binding.rowFavorite,
                    com.google.android.material.R.attr.colorOnSurfaceVariant
                )
            }
            ImageViewCompat.setImageTintList(
                binding.rowFavorite,
                ColorStateList.valueOf(favoriteTint)
            )

            ImageViewCompat.setImageTintList(
                binding.rowMore,
                ColorStateList.valueOf(
                    MaterialColors.getColor(
                        binding.rowMore,
                        com.google.android.material.R.attr.colorOnSurfaceVariant
                    )
                )
            )

            binding.root.setOnClickListener {
                TunnelUi.hapticTap(it)
                onSelect(row)
            }
            binding.root.setOnLongClickListener {
                // Долгое нажатие открывает шторку действий — отклик как у системного long-press.
                it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                onLongPress(row)
                true
            }
            binding.rowFavorite.setOnClickListener {
                TunnelUi.hapticTap(it)
                onFavorite(row)
            }
            // «⋮» открывает ту же шторку, что и долгое нажатие по карточке.
            binding.rowMore.setOnClickListener {
                TunnelUi.hapticTap(it)
                onLongPress(row)
            }
        }

        private fun dp(value: Float): Int =
            (value * binding.root.resources.displayMetrics.density).roundToInt()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RowHolder {
        val inflater = LayoutInflater.from(parent.context)
        return RowHolder(ItemServerBinding.inflate(inflater, parent, false))
    }

    override fun onBindViewHolder(holder: RowHolder, position: Int) {
        holder.bind(getItem(position))
    }
}
