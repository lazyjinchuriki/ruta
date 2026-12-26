package dev.codesurgen.ruta

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import java.util.TimeZone

/*
 * Home-screen widget "Scooter status": the charge (big), the range, a state word (Riding / Parked /
 * Charging / Not connected) and "updated HH:mm". Tapping it opens Ruta. Resizable from 2×1 to 4×2
 * cells with two layouts (res/layout/widget_scooter.xml and the compact widget_scooter_small.xml);
 * Material You colours (the widget_ colours in the four res colors.xml files), light and dark.
 *
 * It shows only what Ruta read from the scooter, with the time it was read ([WidgetModel],
 * host-tested): RideService feeds [Widget.update] from the live state, redrawn at most once a minute
 * plus on every change of state; the last snapshot is kept in preferences, so the widget can be drawn
 * after a reboot or with the app gone (then always "Not connected", with the last values and their
 * time). Demo mode and the QA simulator never reach it. Phone only: nothing here talks to the scooter.
 */

/** The widget's receiver (AndroidManifest.xml; provider info res/xml/widget_scooter_info.xml). The class name is load-bearing: renaming it removes placed widgets. */
class ScooterWidget : AppWidgetProvider() {
    /** Added, after a reboot, and every half hour (updatePeriodMillis): draw what is known. */
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = Widget.redraw(context)

    /** Resized: Android 11 picks the layout from the new width (12+ gets both layouts at once). */
    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) = Widget.redraw(context)
}

/** Snapshot store and drawing for [ScooterWidget]. Main thread. */
object Widget {
    private const val PREFS = "widget"
    private const val KEY_SOC = "soc"
    private const val KEY_RANGE = "range"
    private const val KEY_ESTIMATED = "estimated"
    private const val KEY_STATE = "state"
    private const val KEY_AT = "at"
    /** From this width (dp) the roomy layout fits: about three cells on a phone. */
    private const val WIDE_FROM_DP = 220
    /** Request code of the "open Ruta" PendingIntent (apart from the notifications' 1, 2 and 71xx). */
    private const val OPEN_REQUEST = 7200

    /** The snapshot last stored and drawn; read from preferences once per process. */
    private var shown: WidgetSnapshot? = null
    private var loaded = false
    private var recheck: Runnable? = null

    /**
     * The live state changed (RideService, on every RideLive change). Stores and draws when
     * [WidgetModel.shouldPush] says so, and while the link is up looks again when the minute is over,
     * so the time on the widget follows a link that reports nothing new.
     */
    fun update(context: Context, state: RideState) {
        if (Demo.active || Sim.active) return // Simulated values are never shown as the scooter's.
        val app = context.applicationContext
        val now = System.currentTimeMillis()
        val previous = stored(app)
        val next = WidgetModel.next(
            previous, state.link == LinkPhase.READY, state.riding, state.charging != null,
            state.socPercent, state.range?.km, state.range?.estimated ?: true, now
        )
        if (WidgetModel.shouldPush(previous, next)) { store(app, next); draw(app, next) }
        val current = shown ?: next
        if (current.state == WidgetState.OFFLINE) cancelRecheck()
        else if (recheck == null) {
            recheck = Ui.postDelayed(WidgetModel.recheckInMs(current, now)) {
                recheck = null
                if (RideService.running) update(app, RideLive.state)
            }
        }
    }

    /** The link service ended: "Not connected", keeping the last values and their time. */
    fun linkEnded(context: Context) {
        cancelRecheck()
        val app = context.applicationContext
        val previous = stored(app) ?: return
        if (previous.state == WidgetState.OFFLINE) return
        val next = previous.copy(state = WidgetState.OFFLINE)
        store(app, next)
        draw(app, next)
    }

    /** Draws the stored snapshot ([ScooterWidget]); without a running link service it is not connected. */
    fun redraw(context: Context) {
        val app = context.applicationContext
        val stored = stored(app)
        val snapshot = WidgetModel.resting(stored, RideService.running)
        if (stored != null && snapshot != stored) store(app, snapshot)
        draw(app, snapshot)
    }

    // ------------------------------------------------------------------ store

    private fun prefs(app: Context) = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun stored(app: Context): WidgetSnapshot? {
        if (loaded) return shown
        loaded = true
        shown = runCatching {
            val prefs = prefs(app)
            val state = prefs.getString(KEY_STATE, null)?.let { name -> WidgetState.entries.firstOrNull { it.name == name } }
            if (state == null) null else WidgetSnapshot(
                prefs.getInt(KEY_SOC, -1).takeIf { it in 0..100 },
                prefs.getInt(KEY_RANGE, -1).takeIf { it >= 0 },
                prefs.getBoolean(KEY_ESTIMATED, true), state, prefs.getLong(KEY_AT, 0L)
            )
        }.getOrNull()
        return shown
    }

    private fun store(app: Context, snapshot: WidgetSnapshot) {
        shown = snapshot
        loaded = true
        runCatching {
            prefs(app).edit()
                .putInt(KEY_SOC, snapshot.socPercent ?: -1)
                .putInt(KEY_RANGE, snapshot.rangeKm ?: -1)
                .putBoolean(KEY_ESTIMATED, snapshot.rangeEstimated)
                .putString(KEY_STATE, snapshot.state.name)
                .putLong(KEY_AT, snapshot.updatedAt)
                .apply()
        }
    }

    private fun cancelRecheck() {
        recheck?.let(Ui::cancel)
        recheck = null
    }

    // ------------------------------------------------------------------ drawing

    /** Sends [snapshot] to every placed widget. A launcher or resource problem is logged, never thrown. */
    private fun draw(app: Context, snapshot: WidgetSnapshot) {
        runCatching {
            val manager = AppWidgetManager.getInstance(app) ?: return
            val ids = manager.getAppWidgetIds(ComponentName(app, ScooterWidget::class.java))
            if (ids.isEmpty()) return
            val texts = WidgetModel.texts(snapshot, System.currentTimeMillis(), TimeZone.getDefault())
            for (id in ids) views(app, texts, manager, id)?.let { manager.updateAppWidget(id, it) }
        }.onFailure { DiagLog.append("Widget not drawn: ${it.javaClass.simpleName}") }
    }

    /**
     * Android 12+: both layouts by size, the launcher shows the largest that fits (portrait and
     * landscape alike). Android 11: the one for the widget's current width.
     */
    private fun views(app: Context, texts: WidgetTexts, manager: AppWidgetManager, id: Int): RemoteViews? {
        val small = small(app, texts) ?: return null
        val wide = wide(app, texts) ?: return null
        if (Build.VERSION.SDK_INT >= 31) return RemoteViews(mapOf(SizeF(40f, 40f) to small, SizeF(WIDE_FROM_DP.toFloat(), 40f) to wide))
        val width = manager.getAppWidgetOptions(id)?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0) ?: 0
        return if (width in 1 until WIDE_FROM_DP) small else wide
    }

    /** Charge | state, range, "updated 21:05". */
    private fun wide(app: Context, texts: WidgetTexts): RemoteViews? {
        val views = layout(app, "widget_scooter") ?: return null
        text(app, views, "widget_percent", texts.percent)
        text(app, views, "widget_state", texts.state)
        text(app, views, "widget_range", texts.range, hideEmpty = true)
        text(app, views, "widget_updated", texts.updated)
        return finish(app, views, texts)
    }

    /** Charge and range on one row, "Parked · 21:05" below. */
    private fun small(app: Context, texts: WidgetTexts): RemoteViews? {
        val views = layout(app, "widget_scooter_small") ?: return null
        text(app, views, "widget_percent", texts.percent)
        text(app, views, "widget_range", texts.range, hideEmpty = true)
        text(app, views, "widget_line", texts.line)
        return finish(app, views, texts)
    }

    private fun layout(app: Context, name: String): RemoteViews? {
        val layout = identifier(app, name, "layout")
        if (layout == 0) { DiagLog.append("Widget layout $name is missing"); return null }
        return RemoteViews(app.packageName, layout)
    }

    private fun text(app: Context, views: RemoteViews, name: String, value: String, hideEmpty: Boolean = false) {
        val id = identifier(app, name, "id")
        if (id == 0) return
        views.setTextViewText(id, value)
        if (hideEmpty) views.setViewVisibility(id, if (value.isEmpty()) View.GONE else View.VISIBLE)
    }

    /** The whole widget opens Ruta and reads as one sentence to a screen reader. */
    private fun finish(app: Context, views: RemoteViews, texts: WidgetTexts): RemoteViews {
        val open = PendingIntent.getActivity(
            app, OPEN_REQUEST, Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        views.setOnClickPendingIntent(android.R.id.background, open)
        views.setContentDescription(android.R.id.background, texts.description)
        return views
    }

    /** A resource id by name (no R class); 0 when absent. */
    @SuppressLint("DiscouragedApi")
    private fun identifier(app: Context, name: String, type: String): Int = app.resources.getIdentifier(name, type, app.packageName)
}
