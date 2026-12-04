package com.kai.moon

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.RemoteViews
import kotlin.math.roundToInt

class MoonWidgetProvider : AppWidgetProvider() {

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == Intent.ACTION_TIME_CHANGED || intent.action == Intent.ACTION_TIMEZONE_CHANGED) {
            inBackground { updateAll(context) }
        }
    }

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = inBackground {
        val phase = MoonPhase.at()
        for (id in ids) updateWidget(context, manager, id, phase)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context, manager: AppWidgetManager, id: Int, newOptions: Bundle,
    ) = inBackground {
        updateWidget(context, manager, id, MoonPhase.at())
    }

    /** Decoding images is disk work; keep it off the main thread but alive until done. */
    private fun inBackground(work: () -> Unit) {
        val pending = goAsync()
        Thread {
            try { work() } finally { pending.finish() }
        }.start()
    }

    companion object {

        /** Blocking: call from a background thread. */
        fun updateAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, MoonWidgetProvider::class.java))
            val phase = MoonPhase.at()
            for (id in ids) updateWidget(context, manager, id, phase)
        }

        private fun updateWidget(context: Context, manager: AppWidgetManager, id: Int, phase: MoonPhase) {
            val bitmap = MoonFrames.load(context, phase, sizeFor(context, manager, id))

            val views = RemoteViews(context.packageName, R.layout.widget_moon)
            views.setImageViewBitmap(R.id.moon_image, bitmap)
            views.setContentDescription(
                R.id.moon_image,
                "${phase.name}, ${(phase.illumination * 100).roundToInt()}% illuminated",
            )

            val open = PendingIntent.getActivity(
                context, 0,
                // Bring back an already-open app (onNewIntent) rather than stacking a second copy.
                Intent(context, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra(MainActivity.EXTRA_TODAY, true),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            views.setOnClickPendingIntent(R.id.widget_root, open)

            manager.updateAppWidget(id, views)
        }

        /** The widget's size in pixels, so small widgets get a downsampled bitmap. */
        private fun sizeFor(context: Context, manager: AppWidgetManager, id: Int): Int {
            val opts = manager.getAppWidgetOptions(id)
            val wDp = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 110)
            val hDp = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 110)
            val density = context.resources.displayMetrics.density
            val px = (minOf(wDp, hDp).coerceAtLeast(40) * density).roundToInt()
            return px
        }
    }
}
