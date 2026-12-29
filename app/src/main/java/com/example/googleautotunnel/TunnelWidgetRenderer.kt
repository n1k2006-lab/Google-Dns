package com.example.googleautotunnel

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews

/**
 * Builds adaptive thick-lens frosted-glass [RemoteViews] for 1x1, 2x1, and 2x2 widget sizes.
 *
 * On Android 12+ (API 31+) returns a responsive `RemoteViews(Map<SizeF, RemoteViews>)`
 * so the launcher switches smoothly between 1x1, 2x1, and 2x2 as the user resizes the widget.
 * On older Android versions selects the tier from `AppWidgetManager.OPTION_APPWIDGET_MIN_*`.
 */
object TunnelWidgetRenderer {

    data class Actions(
        val openApp: PendingIntent,
        val toggleVpn: PendingIntent,
        val switchNode: PendingIntent
    )

    fun buildAdaptive(
        context: Context,
        options: Bundle?,
        state: TunnelWidgetModel.WidgetUiState,
        frostPercent: Int,
        actions: Actions
    ): RemoteViews {
        val bgAlpha = TunnelWidgetModel.widgetBackgroundAlpha(frostPercent)
        val grainAlpha = TunnelWidgetModel.widgetGrainAlpha(frostPercent)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val compact = buildForTier(
                context,
                TunnelWidgetModel.LayoutTier.COMPACT_1X1,
                state,
                bgAlpha,
                actions,
                grainAlpha
            )
            val wide = buildForTier(
                context,
                TunnelWidgetModel.LayoutTier.WIDE_2X1,
                state,
                bgAlpha,
                actions,
                grainAlpha
            )
            val expanded = buildForTier(
                context,
                TunnelWidgetModel.LayoutTier.EXPANDED_2X2,
                state,
                bgAlpha,
                actions,
                grainAlpha
            )
            val sizeMap = mapOf(
                SizeF(56f, 56f) to compact,
                SizeF(130f, 56f) to wide,
                SizeF(150f, 130f) to expanded
            )
            return RemoteViews(sizeMap)
        }

        val minW = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 140) ?: 140
        val minH = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 60) ?: 60
        val tier = TunnelWidgetModel.selectLayoutTier(minW, minH)
        return buildForTier(context, tier, state, bgAlpha, actions, grainAlpha)
    }

    fun buildForTier(
        context: Context,
        tier: TunnelWidgetModel.LayoutTier,
        state: TunnelWidgetModel.WidgetUiState,
        bgAlpha: Int,
        actions: Actions,
        grainAlpha: Int = TunnelWidgetModel.MIN_WIDGET_GRAIN_ALPHA
    ): RemoteViews {
        val layoutRes = when (tier) {
            TunnelWidgetModel.LayoutTier.COMPACT_1X1 -> R.layout.widget_tunnel_1x1
            TunnelWidgetModel.LayoutTier.WIDE_2X1 -> R.layout.widget_tunnel_2x1
            TunnelWidgetModel.LayoutTier.EXPANDED_2X2 -> R.layout.widget_tunnel_2x2
        }

        val views = RemoteViews(context.packageName, layoutRes)
        views.setInt(R.id.widgetGlassFill, "setImageAlpha", bgAlpha.coerceIn(0, 255))
        views.setInt(R.id.widgetLensGrain, "setImageAlpha", grainAlpha.coerceIn(0, 255))

        val powerBgRes = when (state.phase) {
            TunnelWidgetModel.WidgetPhase.RUNNING -> R.drawable.bg_widget_power_running
            TunnelWidgetModel.WidgetPhase.STARTING -> R.drawable.bg_widget_power_starting
            TunnelWidgetModel.WidgetPhase.STOPPED -> R.drawable.bg_widget_power_stopped
        }
        val dotRes = when (state.phase) {
            TunnelWidgetModel.WidgetPhase.RUNNING -> R.drawable.bg_widget_dot_running
            TunnelWidgetModel.WidgetPhase.STARTING -> R.drawable.bg_widget_dot_starting
            TunnelWidgetModel.WidgetPhase.STOPPED -> R.drawable.bg_widget_dot_stopped
        }

        when (tier) {
            TunnelWidgetModel.LayoutTier.COMPACT_1X1 -> {
                views.setInt(R.id.widgetPowerCircle, "setBackgroundResource", powerBgRes)
                views.setImageViewResource(R.id.widgetStatusDot, dotRes)
                views.setTextViewText(R.id.widgetCompactLabel, state.compactLabel)
                views.setOnClickPendingIntent(R.id.widgetToggleButton, actions.toggleVpn)
            }

            TunnelWidgetModel.LayoutTier.WIDE_2X1 -> {
                views.setInt(R.id.widgetToggleButton, "setBackgroundResource", powerBgRes)
                views.setTextViewText(R.id.widgetStatusTitle, state.statusTitle)
                views.setTextViewText(R.id.widgetSubtitle, state.wideSubtitle)
                views.setOnClickPendingIntent(R.id.widgetToggleButton, actions.toggleVpn)
                views.setOnClickPendingIntent(R.id.widgetOpenAppArea, actions.openApp)
                views.setViewVisibility(
                    R.id.widgetSwitchButton,
                    if (state.showSwitchButton) View.VISIBLE else View.GONE
                )
                views.setOnClickPendingIntent(R.id.widgetSwitchButton, actions.switchNode)
            }

            TunnelWidgetModel.LayoutTier.EXPANDED_2X2 -> {
                views.setInt(R.id.widgetToggleButton, "setBackgroundResource", powerBgRes)
                views.setImageViewResource(R.id.widgetStatusDot, dotRes)
                views.setTextViewText(R.id.widgetStatusTitle, state.statusTitle)
                views.setTextViewText(R.id.widgetFlagText, state.flagText)
                views.setViewVisibility(
                    R.id.widgetFlagText,
                    if (state.flagText.isNotEmpty()) View.VISIBLE else View.GONE
                )
                views.setTextViewText(R.id.widgetServerLabel, state.expandedServerLabel)
                views.setViewVisibility(
                    R.id.widgetGeminiBadge,
                    if (state.showGeminiBadge) View.VISIBLE else View.GONE
                )
                views.setTextViewText(R.id.widgetPingValue, state.pingText)
                views.setTextViewText(R.id.widgetSpeedValue, state.speedText)
                views.setViewVisibility(
                    R.id.widgetSwitchButton,
                    if (state.showSwitchButton) View.VISIBLE else View.GONE
                )
                views.setOnClickPendingIntent(R.id.widgetToggleButton, actions.toggleVpn)
                views.setOnClickPendingIntent(R.id.widgetOpenAppArea, actions.openApp)
                views.setOnClickPendingIntent(R.id.widgetServerRow, actions.openApp)
                views.setOnClickPendingIntent(R.id.widgetSwitchButton, actions.switchNode)
            }
        }

        return views
    }
}
