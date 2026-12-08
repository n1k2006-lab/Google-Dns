package com.example.googleautotunnel

import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import android.widget.RemoteViewsService

/** Одна строка списка серверов в уведомлении. */
data class ServerEntry(
    val name: String,
    val label: String,
    val delay: Int,
    val current: Boolean,
    val favorite: Boolean
)

/**
 * RemoteViewsService для прокручиваемого списка серверов внутри уведомления.
 * Наследуемся от RemoteViewsService: он сам реализует onBind() и оборачивает
 * фабрику в нужный Binder — нам достаточно вернуть фабрику из onGetViewFactory().
 * Данные берутся из [ServerPickerFactory.update] (вызывается из TunnelVpnService).
 */
class ServerPickerService : RemoteViewsService() {

    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory =
        ServerPickerFactory(applicationContext)
}

/**
 * Общий для процесса снимок списка серверов, который готовит TunnelVpnService
 * и читает RemoteViewsService при построении элементов списка.
 */
class ServerPickerFactory(private val context: Context) : RemoteViewsService.RemoteViewsFactory {

    private var entries: List<ServerEntry> = emptyList()

    override fun onCreate() {}

    override fun onDataSetChanged() {
        entries = snapshot
    }

    override fun onDestroy() {
        entries = emptyList()
    }

    override fun getCount(): Int = entries.size

    override fun getViewAt(position: Int): RemoteViews? {
        val entry = entries.getOrNull(position) ?: return null
        val views = RemoteViews(context.packageName, R.layout.notification_server_item)
        val marker = when {
            entry.current && entry.favorite -> "▶⭐"
            entry.current -> "▶"
            entry.favorite -> "⭐"
            else -> ""
        }
        views.setTextViewText(R.id.serverItemMarker, marker)
        views.setTextViewText(R.id.serverItemName, entry.label)
        views.setTextViewText(
            R.id.serverItemDelay,
            if (entry.delay > 0) "${entry.delay} мс" else "—"
        )

        // fill-in интент для PendingIntent-шаблона списка (см. setPendingIntentTemplate)
        views.setOnClickFillInIntent(
            R.id.serverItemRoot,
            Intent().putExtra(TunnelVpnService.EXTRA_SERVER_NAME, entry.name)
        )
        return views
    }

    override fun getLoadingView(): RemoteViews? = null

    override fun getViewTypeCount(): Int = 1

    override fun getItemId(position: Int): Long = position.toLong()

    override fun hasStableIds(): Boolean = true

    companion object {
        @Volatile
        private var snapshot: List<ServerEntry> = emptyList()

        fun update(entries: List<ServerEntry>) {
            snapshot = entries
        }
    }
}
