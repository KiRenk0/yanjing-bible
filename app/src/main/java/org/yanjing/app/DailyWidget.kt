package org.yanjing.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.yanjing.app.data.BibleRepository
import org.yanjing.app.data.ReadingRepository
import org.yanjing.app.i18n.I18n
import java.time.LocalDate
import java.time.ZoneId

/** Shows the same passage as the home screen, entirely from bundled texts. */
class DailyWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val pending: PendingResult? = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try { render(I18n.wrap(context), manager, ids) } catch (_: Exception) { } finally { pending?.finish() }
        }
        scheduleMidnight(context)
    }

    override fun onDisabled(context: Context) {
        context.getSystemService(AlarmManager::class.java).cancel(refreshIntent(context))
    }

    companion object {
        internal suspend fun render(context: Context, manager: AppWidgetManager, ids: IntArray) {
            val (version, verse) = ReadingRepository(context).daily(BibleRepository(context)) ?: return
            val open = Intent(context, StartupActivity::class.java).setAction(StartupActivity.ACTION_OPEN)
                .putExtra(StartupActivity.EXTRA_VERSION, version.id).putExtra(StartupActivity.EXTRA_KEY, verse.key.encoded)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val views = RemoteViews(context.packageName, R.layout.widget_daily).apply {
                setTextViewText(R.id.widget_text, verse.text)
                setTextViewText(R.id.widget_reference, "${verse.key.reference} · ${version.title}")
                setOnClickPendingIntent(R.id.widget_root, PendingIntent.getActivity(context, 1, open,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            }
            manager.updateAppWidget(ids, views)
        }

        /** Redraw existing widgets after the preferred text or language changes. */
        fun refresh(context: Context) {
            val manager = AppWidgetManager.getInstance(context) ?: return
            if (manager.getAppWidgetIds(ComponentName(context, DailyWidget::class.java)).isNotEmpty()) context.sendBroadcast(update(context))
        }

        private fun update(context: Context) = Intent(context, DailyWidget::class.java).setAction(AppWidgetManager.ACTION_APPWIDGET_UPDATE)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, AppWidgetManager.getInstance(context)
                ?.getAppWidgetIds(ComponentName(context, DailyWidget::class.java)) ?: IntArray(0))
        private fun refreshIntent(context: Context) = PendingIntent.getBroadcast(context, 2, update(context),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        private fun scheduleMidnight(context: Context) {
            val midnight = LocalDate.now().plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
            // Inexact on purpose: a few minutes' delay is fine and needs no exact-alarm permission.
            context.getSystemService(AlarmManager::class.java).set(AlarmManager.RTC, midnight + 60_000, refreshIntent(context))
        }
    }
}
