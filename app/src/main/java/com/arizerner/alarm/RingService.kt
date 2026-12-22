package com.arizerner.alarm

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import java.time.ZoneId

/** Rings. Every decision is written to Store first, so if Android kills this, rearm() picks up where it was. */
class RingService : Service() {
    private lateinit var store: Store
    private lateinit var sound: Sound
    private val h = Handler(Looper.getMainLooper())
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(i: Intent?): IBinder? = null
    override fun onCreate() { super.onCreate(); store = Store(this); sound = Sound(this, store); live = this }

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        when (i?.action) {
            "ring" -> ring(i.getStringExtra("id")!!, i.getIntExtra("stage", Logic.LAST), i.getLongExtra("upBy", 0))
            "snooze" -> snooze()
            "up" -> up("I'm up")
            else -> {                                  // Android restarted us after killing the process
                val s = store.session
                if (s != null && s.ringUntil > System.currentTimeMillis()) ring(s.alarmId, s.stage, s.upBy) else quit()
            }
        }
        return START_STICKY
    }

    private fun foreground(s: Session) =
        startForeground(Notes.RING, Notes.ringing(this, store.alarm(s.alarmId), s), ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED)

    private fun ring(id: String, stage: Int, upBy: Long) {
        val now = System.currentTimeMillis(); val cur = store.session; val a = store.alarm(id)
        val s = Session(id, upBy, stage, now + Logic.ringMs(stage, a?.gapSec ?: 900))
        val mute = a?.sound(stage) == Sounds.SILENT && cur?.let { store.alarm(it.alarmId)?.sound(it.stage) } != Sounds.SILENT
        val mine = a != null && Logic.takesOver(cur, Ring(id, stage, now, upBy), now, mute)
        foreground(if (mine) s else cur ?: s)   // owed to Android either way
        if (a == null) { store.log("due alarm $id no longer exists"); if (cur == null) quit(); return }
        if (!mine) {
            store.log("$id stage ${stage + 1} skipped: ${cur!!.alarmId} is further along")
            if (cur.ringUntil <= now) quit()
            return
        }
        if (cur != null && cur.alarmId != id && cur.stage == Logic.LAST) handled(cur.alarmId, cur.upBy)
        store.session = s; ringing = true
        h.removeCallbacksAndMessages(null)
        wake?.let { if (it.isHeld) it.release() }
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "alarm:ring").apply { acquire(s.ringUntil - now + 60_000) }
        sound.start(stage, a)
        store.log("ringing $id stage ${stage + 1}"); store.event("rang", s)
        Scheduler.rearm(this, "ringing")
        runCatching { TimerService.alarmStarted() }                // an alarm comes before any timer
        h.postDelayed({ timedOut() }, s.ringUntil - now)
        onChange?.invoke()
    }

    /** Nobody answered: stages 1 and 2 go quiet until the next one; the last gives up after an hour and says so. */
    private fun timedOut() {
        val s = store.session ?: return quit()
        store.log("unanswered: ${s.alarmId} stage ${s.stage + 1}"); store.event("unanswered", s)
        if (s.stage == Logic.LAST) { store.alarm(s.alarmId)?.let { Notes.missed(this, it, s.upBy) }; return up("gave up after an hour") }
        store.session = s.copy(ringUntil = 0); ringing = false
        sound.stop(); Scheduler.rearm(this, "quiet")
        stopForeground(STOP_FOREGROUND_REMOVE); quit(keepScreen = true)
    }

    private fun snooze() {
        val s = store.session ?: return quit()
        val now = System.currentTimeMillis(); val a = store.alarm(s.alarmId)
        val next = if (a == null) null else Logic.rings(a, s.upBy, now).firstOrNull { it.stage > s.stage }
        store.session = s.copy(ringUntil = 0, snoozeUntil = if (next == null) now + (a?.snoozeMin ?: 5) * 60_000L else 0)
        store.log("snoozed ${s.alarmId} stage ${s.stage + 1}"); store.event("snoozed", s); ringing = false
        sound.stop(); Scheduler.rearm(this, "snoozed"); quit()
    }

    private fun handled(id: String, upBy: Long) {
        val a = store.alarm(id) ?: return
        store.put(a.copy(handled = maxOf(upBy, a.handled), enabled = a.enabled && a.days.isNotEmpty()))
    }

    private fun up(why: String) {
        val now = System.currentTimeMillis(); val s = store.session
        store.log("$why: ${s?.alarmId ?: "nothing ringing"}")
        if (s != null) store.event(if (why == "I'm up") "up" else "gave_up", s)
        sound.stop(); ringing = false
        if (s != null) {
            handled(s.alarmId, s.upBy)
            for (a in store.alarms) if (a.id != s.alarmId) Logic.startedBy(a, now, ZoneId.systemDefault())?.let { handled(a.id, it) }
        }
        store.session = null
        Scheduler.rearm(this, "answered"); quit()
    }

    private fun quit(keepScreen: Boolean = false) {
        ringing = false; h.removeCallbacksAndMessages(null); sound.stop(); sound.restoreVolume()
        wake?.let { if (it.isHeld) it.release() }; wake = null
        stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
        if (keepScreen) onChange?.invoke() else { onChange?.invoke(); onClose?.invoke() }
    }

    override fun onDestroy() { sound.stop(); ringing = false; if (live === this) live = null; super.onDestroy() }

    companion object {
        @Volatile var ringing = false
        private var live: RingService? = null
        var onChange: (() -> Unit)? = null      // the ringing screen, if it's showing
        var onClose: (() -> Unit)? = null
        fun playing() = live?.sound?.playing ?: ""
        /** Main thread only. Answers the current session whether or not it's sounding right now. */
        fun imUp(c: Context, why: String) {
            live?.let { return it.up(why) }
            val s = Store(c); val ses = s.session ?: return
            s.alarm(ses.alarmId)?.let { s.put(it.copy(handled = maxOf(ses.upBy, it.handled), enabled = it.enabled && it.days.isNotEmpty())) }
            s.session = null; s.log("$why: ${ses.alarmId}"); Scheduler.rearm(c, "answered"); onClose?.invoke()
        }
        fun snooze(c: Context) { live?.snooze() ?: onClose?.invoke() }
    }
}
