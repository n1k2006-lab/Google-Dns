package com.example.googleautotunnel

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.annotation.RequiresApi

@RequiresApi(Build.VERSION_CODES.N)
class TunnelTileService : TileService() {

    companion object {
        fun requestUpdate(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                try {
                    requestListeningState(
                        context,
                        ComponentName(context, TunnelTileService::class.java)
                    )
                } catch (_: Exception) {}
            }
        }
    }

    override fun onStartListening() {
        super.onStartListening()
        renderTile()
    }

    override fun onClick() {
        super.onClick()
        if (TunnelVpnService.isRunning) {
            val stopIntent = Intent(this, TunnelVpnService::class.java).apply {
                action = TunnelVpnService.ACTION_STOP
            }
            startService(stopIntent)
            // Плитка отвечает сразу: ждать, пока сервис закроет TUN и опубликует STOPPED,
            // пользователю не нужно. Снимок догонит через requestUpdate из сервиса.
            renderTile(TunnelState.Phase.STOPPED)
        } else {
            val prep = VpnService.prepare(this)
            if (prep != null) {
                val mainIntent = Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    // Android 14+ (API 34): startActivityAndCollapse(Intent) объявлен
                    // deprecated — используем перегрузку с PendingIntent.
                    val pending = PendingIntent.getActivity(
                        this,
                        0,
                        mainIntent,
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                    )
                    startActivityAndCollapse(pending)
                } else {
                    @Suppress("DEPRECATION")
                    startActivityAndCollapse(mainIntent)
                }
            } else {
                val startIntent = Intent(this, TunnelVpnService::class.java).apply {
                    action = TunnelVpnService.ACTION_START
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(startIntent)
                } else {
                    startService(startIntent)
                }
                // Туннель поднимается не мгновенно: без этой строки плитка успевала
                // показать «Выкл» поверх уже начавшегося запуска.
                renderTile(TunnelState.Phase.STARTING)
            }
        }
    }

    /**
     * Перерисовывает плитку по снимку [TunnelState].
     *
     * [override] — фаза для мгновенного отклика на нажатие; null — берём актуальную фазу
     * с поправкой на флаги сервиса (снимок может быть старше, если сервис поднялся раньше).
     */
    private fun renderTile(override: TunnelState.Phase? = null) {
        val tile = qsTile ?: return
        val snapshot = TunnelState.snapshot()
        val phase = override ?: TunnelState.effectivePhase(
            snapshot,
            TunnelVpnService.isRunning,
            TunnelVpnService.isReady
        )
        tile.label = "Auto-Tunnel"
        // STARTING тоже «активна»: нажатие на поднимающийся туннель должен его выключать.
        tile.state = if (phase == TunnelState.Phase.STOPPED) Tile.STATE_INACTIVE else Tile.STATE_ACTIVE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // Android 10+: подзаголовок «🇩🇪 64 мс» вместо безликого ON/OFF.
            tile.subtitle = TunnelState.tileSubtitle(snapshot, phase)
        }
        tile.updateTile()
    }
}
