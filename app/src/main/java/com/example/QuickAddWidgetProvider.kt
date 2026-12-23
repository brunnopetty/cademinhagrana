package com.example

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.net.Uri
import android.view.View
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.widget.RemoteViews

/**
 * Mandatory Android Home Screen PIX/Débito Quick-Add Widget 2.0.
 * Supports both compact 1x1 squircle button and horizontally resized 2x1/3x1 pill layout.
 */
class QuickAddWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        for (appWidgetId in appWidgetIds) {
            val options = appWidgetManager.getAppWidgetOptions(appWidgetId)
            updateAppWidget(context, appWidgetManager, appWidgetId, options)
        }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle
    ) {
        updateAppWidget(context, appWidgetManager, appWidgetId, newOptions)
    }

    companion object {
        fun refreshAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            manager.getAppWidgetIds(ComponentName(context, QuickAddWidgetProvider::class.java)).forEach { id ->
                updateAppWidget(context, manager, id, manager.getAppWidgetOptions(id))
            }
        }

        private fun open(context: Context, widgetId: Int, favorite: QuickAddFavorite? = null): PendingIntent {
            val intent = Intent(context, QuickAddActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                data = Uri.Builder().scheme("cmg-widget").authority("quick-add")
                    .appendPath(widgetId.toString()).appendPath(favorite?.id ?: "new").build()
                putExtra(QuickAddFavorites.EXTRA_ID, favorite?.id)
            }
            return PendingIntent.getActivity(context, widgetId, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }

        fun updateAppWidget(
            context: Context,
            appWidgetManager: AppWidgetManager,
            appWidgetId: Int,
            options: Bundle? = null
        ) {
            try {
                val minWidthDp = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0) ?: 0
                val favorites = QuickAddFavorites.list(context)
                val hasShortcuts = minWidthDp >= 130 && favorites.isNotEmpty()
                val layout = when {
                    hasShortcuts -> R.layout.quick_add_widget_favorites
                    minWidthDp >= 130 -> R.layout.quick_add_widget_expanded
                    else -> R.layout.quick_add_widget
                }
                val views = RemoteViews(context.packageName, layout)
                views.setOnClickPendingIntent(R.id.widget_root, open(context, appWidgetId))
                if (hasShortcuts) {
                    views.setOnClickPendingIntent(R.id.widget_new, open(context, appWidgetId))
                    val visible = favorites.take(if (minWidthDp >= 210) 2 else 1)
                    listOf(R.id.widget_favorite_one, R.id.widget_favorite_two).forEachIndexed { index, id ->
                        val item = visible.getOrNull(index)
                        views.setViewVisibility(id, if (item == null) View.GONE else View.VISIBLE)
                        if (item != null) {
                            views.setTextViewText(id, item.name)
                            views.setContentDescription(id, "Lançar ${item.name}")
                            views.setOnClickPendingIntent(id, open(context, appWidgetId, item))
                        }
                    }
                }
                appWidgetManager.updateAppWidget(appWidgetId, views)
            } catch (e: Exception) {
                Log.e("QuickAddWidgetProvider", "Failed updating home widget $appWidgetId", e)
            }
        }
    }
}
