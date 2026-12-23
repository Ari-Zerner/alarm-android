package com.arizerner.alarm

import android.app.ActivityManager
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.CombinedVibration
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.VibratorManager
import org.json.JSONArray
import org.json.JSONObject

/**
 * Keeps timers and the stopwatch, hands each running timer to Android as an exact alarm clock (so it's up on time with the
 * app closed, the phone dozing or restarted), and shows them in notifications. Stored like alarms, readable before the first
 * unlock. Labels never go in the log.
 */
object Timers {
    private fun prefs(c: Context) = c.applicationContext.createDeviceProtectedStorageContext().getSharedPreferences("timers", Context.MODE_PRIVATE)
    private val lock = Any()

    fun all(c: Context): List<Timer> = synchronized(lock) {
        JSONArray(prefs(c).getString("list", "[]")).let { a -> (0 until a.length()).map { a.getJSONObject(it).run {
            Timer(getString("id"), optString("label"), getLong("length"), getLong("total"), getString("state"), optLong("endAt"),
                optLong("left"), optString("from", "alarm"), optBoolean("once"), optString("open"))
        } } }
    }
    private fun save(c: Context, l: List<Timer>) = synchronized(lock) {
        prefs(c).edit().putString("list", JSONArray(l.map {
            JSONObject().put("id", it.id).put("label", it.label).put("length", it.length).put("total", it.total).put("state", it.state)
                .put("endAt", it.endAt).put("left", it.left).put("from", it.from).put("once", it.once).put("open", it.open)
        }).toString()).commit()
    }
    fun stopwatch(c: Context): Stopwatch = synchronized(lock) { prefs(c).getString("sw", null) }?.let { s ->
        runCatching { JSONObject(s).run { Stopwatch(getLong("acc"), getLong("since"), getJSONArray("laps").let { a -> (0 until a.length()).map(a::getLong) }) } }.getOrNull()
    } ?: Stopwatch()
    private fun setStopwatch(c: Context, v: Stopwatch) = synchronized(lock) {
        prefs(c).edit().putString("sw", JSONObject().put("acc", v.acc).put("since", v.since).put("laps", JSONArray(v.laps)).toString()).commit()
    }

    fun get(c: Context, id: String) = all(c).find { it.id == id }

    /** Starts a timer. A given id is used if it's free (Keel's requests carry one). */
    fun start(c: Context, ms: Long, label: String, from: String, once: Boolean, id: String? = null, open: String = ""): Timer {
        val have = all(c)
        val tid = id?.takeIf { x -> have.none { it.id == x } } ?: generateSequence { "t" + java.lang.Long.toString(System.nanoTime() % 2_000_000_000L, 36) }
            .first { x -> have.none { it.id == x } }
        val t = TimerLogic.start(tid, ms.coerceIn(1000, TimerLogic.MAX), label.trim().take(140), from, once, System.currentTimeMillis(), open)
        save(c, have + t)
        Store(c).log("timer $tid started (${ms / 1000} s, from $from)")
        sync(c, "timer started")
        return t
    }

    /** Applies an action. Returns false if there's no such timer. */
    fun act(c: Context, id: String, action: String): Boolean {
        val l = all(c); val t = l.find { it.id == id } ?: return false
        val n = TimerLogic.act(t, action, System.currentTimeMillis())
        save(c, if (n == null) l.filter { it.id != id } else l.map { if (it.id == id) n else it })
        Store(c).log("timer $id $action")
        sync(c, "timer $action")
        return true
    }

    fun wipe(c: Context) { save(c, emptyList()); setStopwatch(c, Stopwatch()); sync(c, "wiped") }

    // ---- scheduling ----

    private fun duePI(c: Context, id: String) = PendingIntent.getBroadcast(c, 0,
        Intent(c, TimerReceiver::class.java).setAction("due").setData(Uri.parse("timer:$id")), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    fun open(c: Context, code: Int, tab: Int = 1): PendingIntent = PendingIntent.getActivity(c, code,
        Intent(c, MainActivity::class.java).putExtra("tab", tab).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /**
     * Where tapping a timer's notification goes: back to the recipe step that started it (the caller's own intent, checked when
     * it was given: TimerApi.openFor), else this app's Timer tab. Suggested by @apps, 2026-12-22, so handing timers over doesn't
     * lose the way back to the recipe.
     */
    fun openTimer(c: Context, t: Timer): PendingIntent = openIntent(t)?.let { i ->
        runCatching { PendingIntent.getActivity(c, 100 + (t.id.hashCode() and 0xffff), i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT) }.getOrNull()
    } ?: open(c, 6)

    /** The way back into the app that started the timer ("Open recipe"), or null. */
    fun openIntent(t: Timer): Intent? = t.open.takeIf { it.isNotEmpty() }?.let { u ->
        runCatching { Intent.parseUri(u, Intent.URI_INTENT_SCHEME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }.getOrNull()
    }
    fun openLabel(t: Timer) = if (t.from == "recipes") "Open recipe" else "Open"

    /**
     * Makes everything match the stored timers: fires the ones that are up, hands Android the running ones, cancels the rest,
     * refreshes notifications and starts or stops the ringing. Safe any time; called after every change, boot, update and open.
     */
    @Synchronized fun sync(c: Context, why: String) {
        val now = System.currentTimeMillis()
        var l = all(c)
        if (l.any { TimerLogic.due(it, now) }) {
            l.filter { TimerLogic.due(it, now) }.forEach { Store(c).log("timer ${it.id} is up") }
            l = l.map { if (TimerLogic.due(it, now)) TimerLogic.fire(it) else it }
            save(c, l)
        }
        val am = c.getSystemService(AlarmManager::class.java)
        val run = l.filter { it.state == TimerLogic.RUN }
        val known = prefs(c).getStringSet("armed", emptySet())!!
        (known - run.map { it.id }.toSet()).forEach { duePI(c, it).let { p -> am.cancel(p); p.cancel() } }
        prefs(c).edit().putStringSet("armed", known + run.map { it.id }).commit()
        for (t in run) am.setAlarmClock(AlarmManager.AlarmClockInfo(t.endAt, open(c, 5)), duePI(c, t.id))
        prefs(c).edit().putStringSet("armed", run.map { it.id }.toSet()).commit()
        runCatching { notes(c, l, now) }.onFailure { Store(c).log("timer notes: $it") }
        TimerService.update(c, l.any { TimerLogic.loud(it, now) })
        if (why != "tick") Store(c).log("timers: ${run.size} running ($why)")
    }

    // ---- notifications ----

    const val UP_NOTE = 2
    private const val TAG = "timer"
    const val RUN_CH = "running"
    fun nm(c: Context): NotificationManager = c.getSystemService(NotificationManager::class.java).also {
        if (it.getNotificationChannel("timer-up") == null) it.createNotificationChannel(NotificationChannel("timer-up", "Timers going off", NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(null, null); enableVibration(false); setBypassDnd(true); lockscreenVisibility = Notification.VISIBILITY_PUBLIC })
        // Normal importance, silent: a low-importance ("silent") notification is hidden from the lock screen by default, and
        // running timers belong there, as the Clock app's do (Ari, #apps 2026-12-22: "Can we make timers for alarm and recipes
        // show up on lock screen?"). A channel's importance can't be raised, so this is a new channel replacing "timers".
        if (it.getNotificationChannel(RUN_CH) == null) {
            it.createNotificationChannel(NotificationChannel(RUN_CH, "Running timers and stopwatch", NotificationManager.IMPORTANCE_DEFAULT).apply {
                setSound(null, null); enableVibration(false); setShowBadge(false); lockscreenVisibility = Notification.VISIBILITY_PUBLIC })
            it.deleteNotificationChannel("timers")
        }
    }

    fun actPI(c: Context, id: String, action: String): PendingIntent = PendingIntent.getBroadcast(c, 0,
        Intent(c, TimerReceiver::class.java).setAction("act").setData(Uri.parse("timer:$id/$action")).putExtra("id", id).putExtra("action", action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    private fun swPI(c: Context, op: String): PendingIntent = PendingIntent.getBroadcast(c, 0,
        Intent(c, TimerReceiver::class.java).setAction("sw").setData(Uri.parse("sw:$op")).putExtra("op", op), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    /**
     * Asks Android 16+ to show it as a Live Update: a status-bar chip with the countdown and the top of the lock screen, like the
     * Clock app's (Ari tapped "Do the chip", #apps 2026-12-22). It must stay ongoing, titled, uncolorized and without custom views.
     */
    // setRequestPromotedOngoing() arrived in Android 16 QPR2 (API 36.1); the extra it sets works on any build, and older ones ignore it.
    private fun Notification.Builder.promoted() = apply { if (Build.VERSION.SDK_INT >= 36) extras.putBoolean("android.requestPromotedOngoing", true) }

    private fun action(name: String, p: PendingIntent) = Notification.Action.Builder(null, name, p).build()

    /** The recipes app's labels are "what · Recipe, step N": the action is the title, the recipe goes underneath. */
    fun title(t: Timer) = t.label.substringBefore(" · ").ifBlank { "Timer" }
    fun sub(t: Timer) = t.label.substringAfter(" · ", "").ifBlank { null }

    private fun notes(c: Context, l: List<Timer>, now: Long) {
        val n = nm(c)
        val shown = mutableSetOf<Int>()
        for (t in l) {
            if (TimerLogic.loud(t, now)) continue                  // the ringing notification covers it
            val b = Notification.Builder(c, RUN_CH).setSmallIcon(R.drawable.ic_timer).setContentTitle(title(t)).setSubText(sub(t))
                .setOnlyAlertOnce(true).setVisibility(Notification.VISIBILITY_PUBLIC).setContentIntent(openTimer(c, t))
                .setSortKey(t.id)
            when (t.state) {
                TimerLogic.RUN -> b.promoted().setOngoing(true).setUsesChronometer(true).setChronometerCountDown(true).setWhen(t.endAt).setShowWhen(true)
                    .setCategory(Notification.CATEGORY_STOPWATCH)
                    .addAction(action("Pause", actPI(c, t.id, "pause"))).addAction(action("+1 min", actPI(c, t.id, "add")))
                    .addAction(action("Cancel", actPI(c, t.id, "cancel")))
                TimerLogic.PAUSE -> {
                    if (TimerLogic.atStart(t)) continue               // a reset timer just waits in the app, like the Clock's
                    b.setOngoing(true).setShowWhen(false).setContentText("Paused · ${TimerLogic.text(t.left)} left")
                        .addAction(action("Resume", actPI(c, t.id, "resume"))).addAction(action("+1 min", actPI(c, t.id, "add")))
                        .addAction(action("Cancel", actPI(c, t.id, "cancel")))
                }
                else -> b.setUsesChronometer(true).setWhen(t.endAt).setShowWhen(true).setContentText("Time's up")
                    .addAction(action("Stop", actPI(c, t.id, "stop"))).addAction(action("+1 min", actPI(c, t.id, "add")))
            }
            runCatching { n.notify(TAG, t.id.hashCode(), b.build()) }
            shown += t.id.hashCode()
        }
        n.activeNotifications.filter { it.tag == TAG && it.id !in shown }.forEach { n.cancel(TAG, it.id) }
        stopwatchNote(c, now)
        diagSoon(c)
    }

    /**
     * Ari's phone showed no chip (#apps 2026-12-22: "There's a timer notification icon, but no countdown chip"), while the emulator
     * marks it promoted. So the phone reports why, through the alarm events Keel reads: once per 10 minutes, in the foreground
     * and out of it, a line on the Android build, the Live Updates permission, and the running notification's promotion.
     */
    fun diagSoon(c: Context) {
        val a = c.applicationContext
        Handler(Looper.getMainLooper()).postDelayed({ runCatching { diag(a) }.onFailure { Store(a).log("timer diag: $it") } }, 2_000)
    }

    private fun diag(c: Context) {
        val n = nm(c)
        val sbn = n.activeNotifications.firstOrNull { it.notification.extras.getBoolean("android.requestPromotedOngoing") } ?: return
        val info = ActivityManager.RunningAppProcessInfo().also { ActivityManager.getMyMemoryState(it) }
        val fg = info.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
        val p = prefs(c); val key = if (fg) "diag_fg" else "diag_bg"; val now = System.currentTimeMillis()
        if (now - p.getLong(key, 0) < 10 * 60_000L) return
        p.edit().putLong(key, now).apply()
        fun yes(o: Any, m: String) = runCatching { if (o.javaClass.getMethod(m).invoke(o) as Boolean) "1" else "0" }.getOrDefault("?")
        val full = runCatching { Build.VERSION::class.java.getField("SDK_INT_FULL").getInt(null) }.getOrNull()
        val sdk = if (full != null) "${full / 100_000}.${full % 100_000}" else "${Build.VERSION.SDK_INT}"
        val flag = if (sbn.notification.flags and 0x40000 != 0) "1" else "0"          // FLAG_PROMOTED_ONGOING
        val imp = n.getNotificationChannel(sbn.notification.channelId)?.importance ?: -1
        Store(c).diag("diag-${sbn.tag ?: "x"}", "sdk=$sdk rel=${Build.VERSION.RELEASE} patch=${Build.VERSION.SECURITY_PATCH} post=${yes(n, "canPostPromotedNotifications")} " +
            "prom=${yes(sbn.notification, "hasPromotableCharacteristics")} flag=$flag imp=$imp fg=${if (fg) 1 else 0} ${Build.MODEL}")
    }

    /** While the stopwatch runs or holds a time: a counting notification with Pause and Lap (or Resume and Reset). */
    fun stopwatchNote(c: Context, now: Long = System.currentTimeMillis()) {
        val n = nm(c); val s = stopwatch(c)
        if (s.elapsed(now) == 0L && !s.running) return n.cancel("sw", 1)
        val b = Notification.Builder(c, RUN_CH).setSmallIcon(R.drawable.ic_stopwatch).setContentTitle("Stopwatch").setOngoing(true)
            .setOnlyAlertOnce(true).setVisibility(Notification.VISIBILITY_PUBLIC).setContentIntent(open(c, 7, tab = 2)).setSortKey("~sw")
        if (s.running) b.promoted().setUsesChronometer(true).setWhen(now - s.elapsed(now)).setShowWhen(true).setCategory(Notification.CATEGORY_STOPWATCH)
            .setContentText(if (s.laps.isEmpty()) null else "Lap ${s.laps.size + 1}")
            .addAction(action("Pause", swPI(c, "pause"))).addAction(action("Lap", swPI(c, "lap")))
        else b.setShowWhen(false).setContentText("Paused · ${Stopwatch.text(s.elapsed(now))}")
            .addAction(action("Resume", swPI(c, "start"))).addAction(action("Reset", swPI(c, "reset")))
        runCatching { n.notify("sw", 1, b.build()) }
    }

    fun sw(c: Context, op: String): Stopwatch {
        val now = System.currentTimeMillis(); val s = stopwatch(c)
        val n = when (op) { "start" -> s.start(now); "pause" -> s.pause(now); "lap" -> s.lap(now); "reset" -> s.reset(); else -> s }
        setStopwatch(c, n); stopwatchNote(c, now); diagSoon(c)
        return n
    }

    /** The ringing notification for every timer that's up, full screen on a locked phone unless an alarm is ringing. */
    fun upNote(c: Context, up: List<Timer>, alarm: Boolean): Notification {
        nm(c)
        val one = up.singleOrNull()
        val full = PendingIntent.getActivity(c, 8, Intent(c, TimerUpActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
        val b = Notification.Builder(c, "timer-up").setSmallIcon(R.drawable.ic_timer).setCategory(Notification.CATEGORY_ALARM)
            .setContentTitle(if (one != null) title(one) else "${up.size} timers").setSubText(one?.let(::sub)).setContentText("Time's up")
            .setOngoing(true).setVisibility(Notification.VISIBILITY_PUBLIC).setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .setUsesChronometer(true).setWhen(up.minOfOrNull { it.endAt } ?: System.currentTimeMillis()).setShowWhen(true)
            .setContentIntent(full).setFullScreenIntent(if (alarm || TimerUpActivity.showing) null else full, true)
        if (one != null) b.addAction(action("Stop", actPI(c, one.id, "stop"))).addAction(action("+1 min", actPI(c, one.id, "add")))
        else b.addAction(action("Stop all", actPI(c, "all", "stop")))
        return b.build()
    }

    /** Stop or +1 min on everything that's up (the ringing notification with several timers). */
    fun actAll(c: Context, action: String) {
        val now = System.currentTimeMillis()
        all(c).filter { it.state == TimerLogic.RING && it.endAt <= now }.forEach { act(c, it.id, action) }
    }

    /** For Keel: every timer, including those started here. */
    fun json(c: Context): String {
        val now = System.currentTimeMillis()
        return JSONArray(all(c).map { t ->
            val left = TimerLogic.left(t, now)
            JSONObject().put("id", t.id).put("label", t.label).put("state", t.state).put("left", if (left > 0) (left + 999) / 1000 else 0)
                .put("total", (t.total + 999) / 1000).put("from", t.from).put("over", if (left < 0) -left / 1000 else 0)
        }).toString()
    }
}

class TimerReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        when (i.action) {
            "due" -> Timers.sync(c, "due")
            "act" -> {
                val id = i.getStringExtra("id") ?: return; val a = i.getStringExtra("action") ?: return
                if (id == "all") Timers.actAll(c, a) else Timers.act(c, id, a)
            }
            "sw" -> Timers.sw(c, i.getStringExtra("op") ?: return)
        }
    }
}

/**
 * Rings for timers that are up: the app's Bright sound at the phone's alarm volume (through silent mode), with vibration,
 * for up to ten minutes. An alarm always comes first: while one rings, timers stay quiet and pick up again after it.
 */
class TimerService : Service() {
    private val h = Handler(Looper.getMainLooper())
    private var mp: MediaPlayer? = null
    private var buzzing = false
    private var shownKey: String? = null
    private var wake: PowerManager.WakeLock? = null
    private val vib by lazy { getSystemService(VibratorManager::class.java) }

    override fun onBind(i: Intent?): IBinder? = null
    override fun onCreate() { super.onCreate(); live = this }

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        // Owed to Android whatever happens next, or it kills the app.
        startForeground(Timers.UP_NOTE, Timers.upNote(this, up(), RingService.ringing), ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED)
        shownKey = null
        refresh()
        return START_STICKY
    }

    private fun up() = System.currentTimeMillis().let { now -> Timers.all(this).filter { TimerLogic.loud(it, now) } }

    fun refresh() {
        h.removeCallbacksAndMessages(null)
        val l = up(); val alarm = RingService.ringing
        if (l.isEmpty()) {
            quiet(); stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
            wake?.let { if (it.isHeld) it.release() }; wake = null
            if (live === this) live = null
            Timers.sync(this, "quiet")
            onChange?.invoke()
            return
        }
        val key = l.joinToString { it.id } + alarm
        if (key != shownKey) {
            shownKey = key
            wake?.let { if (it.isHeld) it.release() }
            wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "alarm:timer").apply { acquire(TimerLogic.LOUD + 60_000) }
            startForeground(Timers.UP_NOTE, Timers.upNote(this, l, alarm), ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED)
        }
        if (alarm) hush() else if (mp == null && !buzzing) play()
        onChange?.invoke()
        h.postDelayed(::refresh, 1000)
    }

    private fun play() {
        val bad = { t: Throwable -> Store(this).log("timer sound: $t") }
        val m = Sounds.open(this, Sounds.STAND_IN, bad = bad) ?: Sounds.open(this, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM), bad)
        mp = m?.also { it.start() }; playing = if (m != null) Sounds.STAND_IN else "vibration"
        runCatching {
            val p = longArrayOf(0, 500, 500); val amp = intArrayOf(0, 255, 0)
            vib.vibrate(CombinedVibration.createParallel(VibrationEffect.createWaveform(p, amp, 0)), VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
        }
        buzzing = true
        Store(this).log("timer ringing")
    }

    /** Silences the timer while an alarm rings. The alarm owns the vibrator then, so leave it alone. */
    private fun hush() {
        if (mp == null && !buzzing) return
        mp?.let { runCatching { it.stop() }; it.release() }; mp = null; buzzing = false; playing = ""
        Store(this).log("timer quiet: an alarm is ringing")
    }

    private fun quiet() {
        mp?.let { runCatching { it.stop() }; it.release() }; mp = null
        if (buzzing && !RingService.ringing) runCatching { vib.cancel() }
        buzzing = false; playing = ""
    }

    override fun onDestroy() { h.removeCallbacksAndMessages(null); quiet(); if (live === this) live = null; super.onDestroy() }

    companion object {
        private var live: TimerService? = null
        @Volatile var playing = ""
        var onChange: (() -> Unit)? = null           // the time's-up screen, if it's showing
        /** Main thread. Starts the ringing if something's up and it isn't running; otherwise lets it catch up. */
        fun update(c: Context, loud: Boolean) {
            live?.let { return it.refresh() }
            if (loud) runCatching { c.startForegroundService(Intent(c, TimerService::class.java)) }.onFailure { Store(c).log("timer ring: $it") }
        }
        /** An alarm started ringing: hush at once rather than on the next tick. */
        fun alarmStarted() { live?.refresh() }
    }
}
