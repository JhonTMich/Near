package com.example.findme.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.util.Log
import androidx.glance.ExperimentalGlanceApi
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.compose
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** The home-screen widgets share the cached data and the background work that refreshes it. */
object NearWidgets {
    private val renderMutex = Mutex()

    /** Recalculate the views for the current time using the last synchronized data. */
    internal suspend fun refreshClock(context: Context) {
        if (!anyPlaced(context)) return
        WidgetBoundaryAlarm.reschedule(context)
        updateAll(context)
    }

    suspend fun updateAll(context: Context): Unit = renderMutex.withLock {
        coroutineScope {
            launch { updateWidgets(context, ConnectionWidgetReceiver::class.java, ConnectionWidget()) }
            launch { updateWidgets(context, PeopleWidgetReceiver::class.java, PeopleWidget()) }
            launch { updateWidgets(context, DayWidgetReceiver::class.java, DayWidget()) }
        }
    }

    @OptIn(ExperimentalGlanceApi::class)
    private suspend fun updateWidgets(
        context: Context,
        receiver: Class<out NearWidgetReceiver>,
        widget: GlanceAppWidget,
    ): Unit = coroutineScope {
        val manager = AppWidgetManager.getInstance(context) ?: return@coroutineScope
        val glanceManager = GlanceAppWidgetManager(context)
        // R8 can merge the widget implementation classes. The receiver still identifies
        // the correct widget type, including after a release replaces the app.
        for (id in manager.getAppWidgetIds(ComponentName(context, receiver))) {
            val glanceId = runCatching { glanceManager.getGlanceIdBy(id) }.getOrNull() ?: continue
            launch {
                try {
                    // Glance's update() queues another worker when its composition isn't active.
                    // Publish before returning from the alarm or the refresh that already woke us.
                    val views = withTimeoutOrNull(5_000) {
                        widget.compose(context, glanceId, options = manager.getAppWidgetOptions(id))
                    }
                    if (views == null) widget.update(context, glanceId)
                    else manager.updateAppWidget(id, views)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Log.w("NearWidgets", "Could not render widget $id", error)
                }
            }
        }
    }

    /** True while at least one Near widget of either kind is on the home screen. */
    fun anyPlaced(context: Context): Boolean {
        val manager = AppWidgetManager.getInstance(context) ?: return false
        return listOf(ConnectionWidgetReceiver::class.java, PeopleWidgetReceiver::class.java, DayWidgetReceiver::class.java).any { receiver ->
            runCatching { manager.getAppWidgetIds(ComponentName(context, receiver)).isNotEmpty() }.getOrDefault(false)
        }
    }

    /** Stops the shared refresh work only when the last widget of both kinds is removed. */
    fun cancelWorkIfNoneLeft(context: Context) {
        if (anyPlaced(context)) return
        val work = androidx.work.WorkManager.getInstance(context)
        work.cancelUniqueWork("GlanceWidgetUpdateWorker")
        work.cancelUniqueWork("WidgetManualRefresh")
        WidgetBoundaryAlarm.cancel(context)
    }
}

/** The launcher can request a redraw even when the scheduled sync has been deferred. */
abstract class NearWidgetReceiver : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        if (appWidgetIds.isEmpty()) return
        GlanceWidgetWorker.ensurePeriodicUpdate(context)
        GlanceWidgetWorker.enqueueRefresh(context)
        redraw(context)
    }

    override fun onAppWidgetOptionsChanged(context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle) {
        redraw(context)
    }

    override fun onDisabled(context: Context) {
        NearWidgets.cancelWorkIfNoneLeft(context)
    }

    private fun redraw(context: Context) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                withTimeoutOrNull(8_000) { NearWidgets.refreshClock(context.applicationContext) }
            } finally {
                pending.finish()
            }
        }
    }
}
