package dev.codesurgen.ruta

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock

/*
 * Live charging status (More › Alerts › "Live charging status", on by default): while the scooter is
 * connected and charging, one ongoing notification with the charge on a bar toward the charge target
 * and the time it will get there ([ChargeLiveModel], host-tested, decides what and when).
 *  - Android 16+: a Live Update. Notification.ProgressStyle, short critical text ("82%") for the
 *    status-bar chip, and a request for promotion; Android decides whether it is promoted (the user
 *    can turn Live Updates off per app, phone makers add their own rules). Not promoted, it is still
 *    the same ongoing notification.
 *  - Android 11–15: an ongoing notification with a plain progress bar.
 * Its own id and its own quiet channel "Charging status" (no sound, no pop-up), apart from "Ride
 * alerts": "Charged to 80 %" still arrives from [Alerts] when this one goes. It goes when charging
 * stops, the target is reached, a ride starts, the link drops or the switch is turned off; it never
 * shows in demo mode. Swiped away, it stays away for that charging session. Phone only: nothing here
 * writes to the scooter. Main thread.
 */
object ChargeLive {
    /** Notification channel id of "Charging status". */
    const val CHANNEL = "charge_live"
    private const val ID = 7104
    private const val ACTION_DISMISSED = "dev.codesurgen.ruta.CHARGE_LIVE_DISMISSED"
    private const val EXTRA_SESSION = "session"
    /**
     * Android removes the notification by itself this long after its last update, so one orphaned by
     * a killed process does not claim "Charging" for hours. A live session re-posts well within it:
     * every rise changes the words, and a session without a rise ends after ChargeDetector.STALL_MS.
     */
    private const val TIMEOUT_MS = 2 * ChargeDetector.STALL_MS + 5 * 60_000L

    private var shown: ChargeLiveView? = null
    private var shownAt = 0L
    /** Start of the session whose notification the rider swiped away (0 = none). */
    private var dismissedSession = 0L
    private var receiverRegistered = false
    /** Session start for which "cannot be shown" was logged, so the log says it once per session. */
    private var blockedLogged = 0L

    /**
     * Shows, updates or removes the notification for [state]. Called on every RideLive change by
     * RideService (the process that holds the scooter link) and when its switch or the charge target
     * changes in More.
     */
    fun update(context: Context, state: RideState = RideLive.state) {
        if (state.charging == null && shown == null) return // The usual case, every second of a ride: nothing to do.
        val app = context.applicationContext
        val view = ChargeLiveModel.view(
            state.charging, state.socPercent, state.link == LinkPhase.READY, state.riding,
            Alerts.chargeTarget(app), Alerts.enabled(app, AlertKind.CHARGE_LIVE), Demo.active
        )
        if (view == null) { clear(app); return }
        if (view.sessionStart == dismissedSession) return
        val now = SystemClock.elapsedRealtime()
        if (!ChargeLiveModel.shouldPost(shown, view, now - shownAt)) return
        val manager = manager(app) ?: return
        if (!canPost(app, manager)) {
            if (blockedLogged != view.sessionStart) {
                blockedLogged = view.sessionStart
                DiagLog.append("Live charging status not shown: notifications are off for Ruta or for \"Charging status\"")
            }
            return
        }
        runCatching {
            channel(manager)
            listenForDismissal(app)
            val first = shown?.sessionStart != view.sessionStart
            val notification = build(app, view)
            manager.notify(ID, notification)
            shown = view
            shownAt = now
            if (first) DiagLog.append("Live charging status shown: ${view.percent} % toward ${view.goal} %" + promotion(manager, notification))
        }.onFailure { DiagLog.append("Live charging status not posted: ${it.javaClass.simpleName}") }
    }

    /** Removes the notification (charging over, link gone, service stopped). No-op when none is up. */
    fun clear(context: Context) {
        if (shown == null) return
        shown = null
        runCatching { manager(context)?.cancel(ID) }
        DiagLog.append("Live charging status removed")
    }

    /**
     * Removes a notification left by an earlier process (Ruta was killed while charging), which this
     * one knows nothing about. Called when the link service starts, before any session exists.
     */
    fun reset(context: Context) {
        shown = null
        runCatching { manager(context)?.cancel(ID) }
    }

    // ------------------------------------------------------------------ internals

    private fun build(app: Context, view: ChargeLiveView): Notification {
        val open = PendingIntent.getActivity(
            app, ID, Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val dismissed = PendingIntent.getBroadcast(
            app, ID, Intent(ACTION_DISMISSED).setPackage(app.packageName).putExtra(EXTRA_SESSION, view.sessionStart),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val builder = Notification.Builder(app, CHANNEL)
            .setSmallIcon(drawable(app, "ic_battery_charging_full_fill").takeIf { it != 0 } ?: android.R.drawable.stat_sys_warning)
            .setContentTitle(view.title)
            .setContentText(view.text)
            .setContentIntent(open)
            .setDeleteIntent(dismissed)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setTimeoutAfter(TIMEOUT_MS)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setVisibility(Notification.VISIBILITY_PUBLIC) // Charge and minutes only: fine on the lock screen.
        if (Build.VERSION.SDK_INT >= 31) runCatching { builder.setColor(app.getColor(android.R.color.system_accent1_300)) }
        if (Build.VERSION.SDK_INT >= 36) LiveUpdate.style(builder, view) else builder.setProgress(view.goal, view.percent, false)
        return builder.build()
    }

    /** " (Live Update: allowed)" and the like for the log on Android 16+; empty below. */
    private fun promotion(manager: NotificationManager, notification: Notification): String =
        if (Build.VERSION.SDK_INT >= 36) runCatching { LiveUpdate.describe(manager, notification) }.getOrDefault("") else ""

    /** Whether a notification on [CHANNEL] reaches the shade: permission (13+), app switch, channel switch. */
    private fun canPost(app: Context, manager: NotificationManager): Boolean {
        if (Build.VERSION.SDK_INT >= 33 && app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false
        if (!manager.areNotificationsEnabled()) return false
        val channel = runCatching { manager.getNotificationChannel(CHANNEL) }.getOrNull()
        return channel == null || channel.importance != NotificationManager.IMPORTANCE_NONE
    }

    /** Registers "Charging status" so it is listed in Android settings before the first charge (RideService start). */
    fun ensureChannel(context: Context) { runCatching { manager(context)?.let(::channel) } }

    /**
     * Creates "Charging status" once (Android keeps the user's changes to an existing channel). Low
     * importance: silent, in the shade and the status bar. Not minimum importance: Android never
     * promotes a notification from such a channel.
     */
    private fun channel(manager: NotificationManager) {
        if (manager.getNotificationChannel(CHANNEL) != null) return
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Charging status", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Charge and time left while the scooter is connected and charging"
            setShowBadge(false)
        })
    }

    /**
     * Android asks apps not to bring back a Live Update the user dismissed: the delete intent lands
     * here (a receiver of this process only; the link, and so this process, lives as long as the
     * session) and that session posts no more.
     */
    private fun listenForDismissal(app: Context) {
        if (receiverRegistered) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val session = intent.getLongExtra(EXTRA_SESSION, 0L)
                if (session == 0L || shown?.sessionStart != session) return
                dismissedSession = session
                shown = null
                DiagLog.append("Live charging status dismissed: hidden until the next charge")
            }
        }
        val filter = IntentFilter(ACTION_DISMISSED)
        // Android 11/12 have no "not exported" flag; the intent names this package and only hides a notification.
        if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else registerUnflagged(app, receiver, filter)
        receiverRegistered = true
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    private fun registerUnflagged(app: Context, receiver: BroadcastReceiver, filter: IntentFilter) {
        app.registerReceiver(receiver, filter)
    }

    private fun manager(context: Context): NotificationManager? =
        context.applicationContext.getSystemService(NotificationManager::class.java)

    /** A res/drawable by name (no R class); 0 when absent. */
    @SuppressLint("DiscouragedApi")
    private fun drawable(app: Context, name: String): Int = app.resources.getIdentifier(name, "drawable", app.packageName)
}

/**
 * The Android 16 (API 36) calls, in their own class so older phones never load them. Checked
 * against the android-36 platform jar: Notification.ProgressStyle (setProgressSegments,
 * setProgress), Notification.Builder.setShortCriticalText, Notification.hasPromotableCharacteristics,
 * NotificationManager.canPostPromotedNotifications. The promotion request has no constant in that
 * jar: it is the extra Android documents as Notification.EXTRA_REQUEST_PROMOTED_ONGOING, written
 * here by its key. The manifest declares android.permission.POST_PROMOTED_NOTIFICATIONS (a normal
 * permission, no dialog).
 */
internal object LiveUpdate {
    private const val EXTRA_REQUEST_PROMOTED_ONGOING = "android.requestPromotedOngoing"

    fun style(builder: Notification.Builder, view: ChargeLiveView) {
        val style = Notification.ProgressStyle()
            .setProgressSegments(view.segments.map { Notification.ProgressStyle.Segment(it) })
            .setProgress(view.percent)
        promote(builder.setStyle(style), view.chip)
    }

    /** Asks for the status-bar chip with [chip] as its text. */
    fun promote(builder: Notification.Builder, chip: String) {
        builder.setShortCriticalText(chip).addExtras(Bundle().apply { putBoolean(EXTRA_REQUEST_PROMOTED_ONGOING, true) })
    }

    fun describe(manager: NotificationManager, notification: Notification): String {
        val allowed = manager.canPostPromotedNotifications()
        val fits = notification.hasPromotableCharacteristics()
        return " (Live Update: ${if (allowed) "allowed" else "turned off for Ruta in Android settings"}, " +
            "${if (fits) "can be promoted" else "does not meet Android's rules for promotion"})"
    }
}
