package dev.codesurgen.ruta

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.Executors

/**
 * "Connect with Ruta closed" (More › Alerts, opt-in; Hero Vida, Android 12+). While no link is up and
 * Ruta is not on screen, Android itself watches for the saved scooter's Bluetooth address (a low-power
 * scan that reports through a PendingIntent, so Ruta need not run). When the scooter is seen the scan
 * ends and [RideService] starts with [HeadlessLink]. Pauses between links: [AutoLinkRules].
 *
 * [refresh] is the one entry point: it reads the current state and starts, postpones or ends the
 * watch. Everything runs on the main thread.
 */
object AutoLink {
    const val ACTION_SEEN = "dev.codesurgen.ruta.SCOOTER_SEEN"
    const val ACTION_REARM = "dev.codesurgen.ruta.AUTO_LINK_REARM"
    private const val KEY_UNTIL = "auto_link_until"
    private const val KEY_END = "auto_link_end"
    private const val KEY_REPEATS = "auto_link_repeats"
    private const val KEY_OFFERED = "auto_link_offered"
    private const val OFFER_GAP_MS = 6 * 60 * AutoLinkRules.MINUTE

    /** Ruta is on screen: it connects by itself, nothing is watched. */
    var appVisible = false
    /** Why the link in use will have ended; [linkOver] reads and clears it. Null = [LinkEnd.LOST]. */
    var end: LinkEnd? = null
    private var watching = false

    private fun prefs(context: Context): SharedPreferences = context.getSharedPreferences("companion", Context.MODE_PRIVATE)

    /** The scooter to watch for; null when the feature is off or cannot work (permission, no pairing, other brand). */
    private fun target(context: Context): SavedScooter? {
        if (Build.VERSION.SDK_INT < 31 || !Alerts.enabled(context, AlertKind.AUTO_LINK) || !prefs(context).getBoolean("auto_connect", true)) return null
        for (permission in arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)) {
            if (context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) return null
        }
        val scooter = runCatching { Scooters.active(context) }.getOrNull() ?: return null
        if (scooter.brand != Brand.HERO_VIDA || Sim.isSimAddress(scooter.mac)) return null
        // Only a paired scooter: pairing by itself, unseen, is not wanted (the rider may have unpaired it).
        return scooter.takeIf { bonded(context, it.mac) }
    }

    @SuppressLint("MissingPermission")
    private fun bonded(context: Context, mac: String): Boolean = runCatching {
        context.getSystemService(BluetoothManager::class.java).adapter.getRemoteDevice(mac.uppercase()).bondState == BluetoothDevice.BOND_BONDED
    }.getOrDefault(false)

    /** Starts, postpones or ends the watch to match the switch, the link and the pause. */
    fun refresh(context: Context) {
        val app = context.applicationContext
        if (!receivers(app)) return // Off, and was off before: nothing runs.
        val scooter = target(app)
        if (scooter == null) { stopWatching(app); return }
        if (appVisible || RideService.running || Demo.active) { stopWatching(app); alarm(app, AutoLinkRules.CHECK_MS); return }
        val wait = prefs(app).getLong(KEY_UNTIL, 0L) - System.currentTimeMillis()
        // A pause longer than the longest rule means the clock was changed: ignore it.
        if (wait in 1..AutoLinkRules.USER_PAUSE_MS) { stopWatching(app); alarm(app, wait); return }
        alarm(app, AutoLinkRules.CHECK_MS)
        watch(app, scooter)
    }

    /**
     * The two manifest receivers are enabled only while the switch is on, so with it off Android never
     * starts Ruta for them. False when the switch is off and they were off already.
     */
    private fun receivers(app: Context): Boolean {
        val on = Alerts.enabled(app, AlertKind.AUTO_LINK)
        val wanted = if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
        val manager = app.packageManager
        var changed = false
        for (type in listOf(AutoLinkReceiver::class.java, HeadsetReceiver::class.java)) runCatching {
            val name = ComponentName(app, type)
            if (manager.getComponentEnabledSetting(name) != wanted) {
                manager.setComponentEnabledSetting(name, wanted, PackageManager.DONT_KILL_APP); changed = true
            }
        }
        return on || changed
    }

    @SuppressLint("MissingPermission")
    private fun watch(app: Context, scooter: SavedScooter) {
        val scanner = runCatching { app.getSystemService(BluetoothManager::class.java)?.adapter?.takeIf { it.isEnabled }?.bluetoothLeScanner }.getOrNull()
        // Bluetooth off: the next check, earbud connection or Ruta start looks again.
        if (scanner == null) { watching = false; return }
        // By address, and by its own Bluetooth name in case the scooter does not use a public address.
        val filters = listOfNotNull(
            ScanFilter.Builder().setDeviceAddress(scooter.mac.uppercase()).build(),
            scooter.bleName.takeIf { BrandRegistry.bondedBrand(it, experimentalOn = false) != null }?.let { ScanFilter.Builder().setDeviceName(it).build() }
        )
        val result = runCatching {
            scanner.startScan(
                filters,
                ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_POWER).build(), seenIntent(app)
            )
        }
        if (!watching) DiagLog.append(if (result.getOrNull() == 0) "Watching for the scooter while Ruta is closed" else "Can't watch for the scooter (${result.exceptionOrNull()?.javaClass?.simpleName ?: result.getOrNull()})")
        watching = result.getOrNull() == 0
    }

    @SuppressLint("MissingPermission")
    private fun stopWatching(app: Context) {
        runCatching { app.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner?.stopScan(seenIntent(app)) }
        runCatching { app.getSystemService(AlarmManager::class.java)?.cancel(rearmIntent(app)) }
        watching = false
    }

    /** Mutable: the Bluetooth stack adds the scan results. Explicit, so only [AutoLinkReceiver] gets it. */
    private fun seenIntent(app: Context) = PendingIntent.getBroadcast(
        app, 7201, Intent(ACTION_SEEN).setClass(app, AutoLinkReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
    )

    private fun rearmIntent(app: Context) = PendingIntent.getBroadcast(
        app, 7202, Intent(ACTION_REARM).setClass(app, AutoLinkReceiver::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    /** Inexact on purpose: a few minutes either way do not matter. */
    private fun alarm(app: Context, delayMs: Long) {
        runCatching {
            app.getSystemService(AlarmManager::class.java)
                ?.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + delayMs, rearmIntent(app))
        }
    }

    /** The scan saw the scooter: link up from the background, or, if Android refuses that, offer it as a notification. */
    fun seen(context: Context) {
        val app = context.applicationContext
        stopWatching(app)
        if (target(app) == null || appVisible || RideService.running || Demo.active) return
        DiagLog.append("Scooter nearby: connecting with Ruta closed")
        runCatching { app.startForegroundService(Intent(app, RideService::class.java).setAction(RideService.ACTION_AUTO)) }.onFailure {
            DiagLog.append("Android refused the background start (${it.javaClass.simpleName})")
            pause(app, LinkEnd.FAILED, used = false)
            offer(app)
            refresh(app)
        }
    }

    /** The notification for a refused start, at most every [OFFER_GAP_MS]. */
    private fun offer(app: Context) {
        val now = System.currentTimeMillis()
        if (now - prefs(app).getLong(KEY_OFFERED, 0L) in 0 until OFFER_GAP_MS) return
        prefs(app).edit().putLong(KEY_OFFERED, now).apply()
        Alerts.scooterNearby(app)
    }

    /** Earbuds or another audio device connected: a pause after an unused link ends early. */
    fun audioConnected(context: Context) {
        val app = context.applicationContext
        val paused = prefs(app).getString(KEY_END, null)?.let { name -> LinkEnd.entries.firstOrNull { it.name == name } }
        if (AutoLinkRules.endsPause(paused)) clearPause(app)
        refresh(app)
    }

    /** Ruta came to the front: a pause ends, but looking at Ruta does not undo a Disconnect; connecting does ([clearPause]). */
    fun opened(context: Context) {
        val paused = prefs(context).getString(KEY_END, null)?.let { name -> LinkEnd.entries.firstOrNull { it.name == name } } ?: return
        if (AutoLinkRules.endsPause(paused)) clearPause(context)
    }

    fun clearPause(context: Context) { if (prefs(context).contains(KEY_END)) prefs(context).edit().remove(KEY_UNTIL).remove(KEY_END).remove(KEY_REPEATS).apply() }

    /** [RideService] stopped, so the link (Ruta's own or [HeadlessLink]'s) is over. */
    fun linkOver(context: Context, used: Boolean) {
        val reason = end ?: LinkEnd.LOST
        end = null
        if (Alerts.enabled(context, AlertKind.AUTO_LINK)) pause(context.applicationContext, reason, used)
        refresh(context)
    }

    private fun pause(app: Context, reason: LinkEnd, used: Boolean) {
        val before = prefs(app).getInt(KEY_REPEATS, 0)
        prefs(app).edit()
            .putLong(KEY_UNTIL, System.currentTimeMillis() + AutoLinkRules.pause(reason, before, used))
            .putString(KEY_END, reason.name)
            .putInt(KEY_REPEATS, AutoLinkRules.repeats(reason, before, used)).apply()
    }
}

/** The watch's own events (scan result, end of a pause) plus reboot and app update, after which Android has dropped the scan. */
class AutoLinkReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        DiagLog.init(context)
        if (intent.action == AutoLink.ACTION_SEEN) AutoLink.seen(context) else AutoLink.refresh(context)
    }
}

/** An audio device connected. Exported because the Bluetooth stack sends it; the action is one only the system may send. */
class HeadsetReceiver : BroadcastReceiver() {
    @SuppressLint("MissingPermission")
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != BluetoothDevice.ACTION_ACL_CONNECTED || !Alerts.enabled(context, AlertKind.AUTO_LINK)) return
        @Suppress("DEPRECATION") val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
        val audio = runCatching { device?.bluetoothClass?.majorDeviceClass == BluetoothClass.Device.Major.AUDIO_VIDEO }.getOrDefault(false)
        if (!audio) return
        DiagLog.init(context)
        AutoLink.audioConnected(context)
    }
}

/**
 * The scooter link without Ruta's screen: the same [HeroVidaAdapter], fed into the same places
 * MainActivity feeds (ride tracking, history), owned by [RideService]. Ruta coming to the front takes
 * over ([release], then its own auto-connect); an unused link is let go ([IdleWatch]).
 */
object HeadlessLink {
    var active = false; private set
    private var adapter: HeroVidaAdapter? = null
    private var ready = false
    private var handover = false
    private var ticker: Job? = null
    private val idle = IdleWatch()
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var app: Context
    private val stop: () -> Unit = { stop(LinkEnd.USER) }

    /** Whether the last link of this object was used; [RideService] passes it to [AutoLink.linkOver]. */
    val used: Boolean get() = idle.used

    private val events = object : HeroVidaEvents {
        override fun status(text: String) = DiagLog.append(text)
        override fun log(line: String) = DiagLog.append(line)
        override fun telemetry(event: TelemetryEvent) {
            if (event !is TelemetryEvent.Battery) return
            RideInputs.reading(event.reading)
            io.execute { runCatching { TelemetryStore.shared(app).save(event.reading) } }
        }
        override fun heroVehicle(state: VehicleState) = RideInputs.vehicle(state)
        override fun connected() { ready = true; RideInputs.link(LinkPhase.READY); DiagLog.append("Connected with Ruta closed") }
        override fun ended(linkLost: Boolean) {
            RideInputs.link(LinkPhase.IDLE)
            if (!linkLost) finish(if (ready) LinkEnd.LOST else LinkEnd.FAILED)
        }
    }

    /** Called by [RideService] once it is in the foreground. False when there is nothing to connect to. */
    fun start(context: Context): Boolean {
        if (active) return true
        app = context.applicationContext
        val scooter = runCatching { Scooters.active(app) }.getOrNull() ?: return false
        NavBridge.log = DiagLog::append
        RideLive.log = DiagLog::append
        PhoneBridge.log = DiagLog::append
        val link = adapter ?: HeroVidaAdapter(app, events).also { adapter = it }
        link.connection.navigationEnabled = app.getSharedPreferences("companion", Context.MODE_PRIVATE).getBoolean("nav_forward", true)
        active = true; ready = false; handover = false; idle.reset()
        AutoLink.end = null
        RideRuntime.stopConnection = stop
        val store = TelemetryStore.shared(app)
        val session = UUID.randomUUID().toString()
        store.useScooter(scooter.ref)
        io.execute { runCatching { store.newSession(session) } }
        RideInputs.vehicle(null)
        link.connect(scooter.mac, pin = null)
        if (link.phase == LinkPhase.IDLE) { finish(LinkEnd.FAILED); return false }
        ticker = Ui.scope().launch { while (isActive) { tick(link); delay(1_000) } }
        return true
    }

    private fun tick(link: HeroVidaAdapter) {
        if (!active) return
        RideInputs.link(link.phase)
        if (link.phase != LinkPhase.READY) return
        RideInputs.range(link.connection.decodedRangeKm)
        val state = RideLive.state
        if (idle.update(SystemClock.elapsedRealtime(), RideInputs.ignitionOn, state.charging != null, state.riding, state.socPercent)) {
            DiagLog.append("Scooter not in use: letting go of the link")
            stop(LinkEnd.IDLE)
        }
    }

    fun stop(reason: LinkEnd) {
        if (!active) return
        AutoLink.end = reason
        adapter?.disconnect(showStatus = false)
        finish(reason) // No-op when disconnect() already reported the end.
    }

    /** Ruta is on screen and connects itself: closes this link but leaves [RideService], and a ride in progress, running. */
    fun release() {
        if (!active) return
        handover = true
        DiagLog.append("Ruta opened: taking over the link")
        adapter?.disconnect(showStatus = false)
        finish(LinkEnd.LOST)
    }

    private fun finish(reason: LinkEnd) {
        if (!active) return
        active = false
        ticker?.cancel(); ticker = null
        RideInputs.link(LinkPhase.IDLE)
        if (RideRuntime.stopConnection === stop) RideRuntime.stopConnection = null
        if (handover) return
        if (AutoLink.end == null) AutoLink.end = reason
        runCatching { app.startService(Intent(app, RideService::class.java).setAction(RideService.ACTION_STOP)) }
            .onFailure { app.stopService(Intent(app, RideService::class.java)) }
    }
}
