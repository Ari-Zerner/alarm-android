package com.arizerner.alarm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import java.time.ZoneId

object Scheduler {
    const val TEST = "test"
    private fun intent(c: Context, key: String) = Intent(c, StageReceiver::class.java).setData(Uri.parse("alarm:$key"))
    private fun pending(c: Context, i: Intent, extra: Int) =
        PendingIntent.getBroadcast(c, 0, i, PendingIntent.FLAG_IMMUTABLE or extra)

    /**
     * Hands Android every coming stage of every alarm, each as its own setAlarmClock, so a crash in one stage can't lose the
     * next. Safe to call any time; it's called after every change, boot, update, clock or zone change, and answer.
     */
    @Synchronized fun rearm(c: Context, why: String) {
        val s = Store(c); val now = System.currentTimeMillis(); val zone = ZoneId.systemDefault()
        val am = c.getSystemService(AlarmManager::class.java)
        val want = mutableMapOf<String, Ring>()
        s.session?.let { x ->
            val a = s.alarm(x.alarmId)
            if (a == null || (Logic.stale(x, now) && !RingService.ringing)) {
                s.session = null
                if (a != null) {
                    s.log("missed ${a.id}"); Notes.missed(c, a, x.upBy)
                    s.put(a.copy(handled = maxOf(x.upBy, a.handled), enabled = a.enabled && a.days.isNotEmpty()))
                }
            }
        }
        if (s.alarm(TEST)?.enabled == false) s.remove(TEST)
        val ses = s.session
        for (a in s.alarms.filter { it.enabled }) {
            val mine = ses?.takeIf { it.alarmId == a.id }
            if (mine != null) {
                if (mine.snoozeUntil > 0) want["${a.id}/snooze"] = Ring(a.id, Logic.LAST, maxOf(mine.snoozeUntil, now + 1000), mine.upBy)
                else if (mine.ringUntil > now && !RingService.ringing) want["${a.id}/resume"] = Ring(a.id, mine.stage, now + 1000, mine.upBy)
                if (mine.stage < Logic.LAST) Logic.rings(a, mine.upBy, now).filter { it.stage > mine.stage }.forEach { want["${a.id}/${it.stage}"] = it }
                continue
            }
            val n = Logic.next(a, now, zone)
            if (n.missed != null) {
                s.log("missed ${a.id}: phone was off")
                Notes.missed(c, a, n.missed)
                s.put(a.copy(handled = n.missed, enabled = n.upBy != null))
            }
            if (n.upBy != null) Logic.rings(a, n.upBy, now).forEach { want["${a.id}/${it.stage}"] = it }
        }
        (s.armed - want.keys).forEach { k -> pending(c, intent(c, k), PendingIntent.FLAG_UPDATE_CURRENT).let { am.cancel(it); it.cancel() } }
        s.armed = s.armed + want.keys      // recorded before arming: a crash between the two can't leave a stray alarm
        val show = PendingIntent.getActivity(c, 1, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        for ((k, r) in want) {
            val i = intent(c, k).putExtra("id", r.alarmId).putExtra("stage", r.stage).putExtra("upBy", r.upBy)
            am.setAlarmClock(AlarmManager.AlarmClockInfo(r.time, show), pending(c, i, PendingIntent.FLAG_UPDATE_CURRENT))
        }
        s.armed = want.keys
        runCatching { headsUp(c, s, now, zone) }.onFailure { s.log("heads-up: $it") }     // a nicety: it must never stop an alarm
        s.log("armed ${want.size} ($why)" + (want.values.minOfOrNull { it.time }?.let { ", next ${java.time.Instant.ofEpochMilli(it).atZone(zone).toLocalDateTime().withNano(0)}" } ?: ""))
    }

    /** A quiet notification from two hours before an alarm, so it can be skipped when Ari's already up. */
    private const val HEADS_UP = 2 * 3600_000L
    private fun headsUp(c: Context, s: Store, now: Long, zone: ZoneId) {
        val am = c.getSystemService(AlarmManager::class.java)
        val coming = s.alarms.filter { it.enabled && it.id != TEST && it.id != s.session?.alarmId }
            .mapNotNull { a -> Logic.next(a, now, zone).upBy?.let { Triple(a, it, Logic.rings(a, it, now).first().time) } }
        val (soon, later) = coming.partition { it.third - HEADS_UP <= now }
        Notes.upcoming(c, soon.map { it.first to it.second })
        val p = pending(c, Intent(c, HeadsUpReceiver::class.java).setAction("look"), PendingIntent.FLAG_UPDATE_CURRENT)
        val t = later.minOfOrNull { it.third }
        if (t == null) am.cancel(p) else am.setAndAllowWhileIdle(AlarmManager.RTC, t - HEADS_UP, p)
    }

    fun skipNext(c: Context, id: String) {
        val a = Store(c).alarm(id)?.takeIf { it.enabled } ?: return
        Logic.skipNext(a, System.currentTimeMillis(), ZoneId.systemDefault())?.let { save(c, it, "skipped $id once") }
    }

    /** When the first sound of any alarm comes, for the main screen and for Keel. */
    fun firstSound(a: Alarm, now: Long): Long? =
        if (!a.enabled) null else Logic.next(a, now, ZoneId.systemDefault()).upBy?.let { Logic.rings(a, it, now).first().time }

    /** Saving counts as dealing with everything up to now, so an alarm set at 7:05 for 7:00 means tomorrow. */
    fun save(c: Context, a: Alarm, why: String) {
        val s = Store(c)
        if (s.session?.alarmId == a.id) RingService.imUp(c, "changed")
        s.put(a.copy(handled = System.currentTimeMillis())); rearm(c, why)
    }
    fun delete(c: Context, id: String, why: String) {
        val s = Store(c)
        if (s.session?.alarmId == id) RingService.imUp(c, "removed")
        s.remove(id); rearm(c, why)
    }
}

class StageReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val r = Ring(i.getStringExtra("id") ?: return, i.getIntExtra("stage", Logic.LAST), 0, i.getLongExtra("upBy", 0))
        Store(c).log("due ${r.alarmId} stage ${r.stage + 1}")
        c.startForegroundService(Intent(c, RingService::class.java).setAction("ring")
            .putExtra("id", r.alarmId).putExtra("stage", r.stage).putExtra("upBy", r.upBy))
    }
}

class HeadsUpReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val id = i.getStringExtra("id")
        if (i.action != "skip" || id == null) return Scheduler.rearm(c, "heads-up")
        // Only the occurrence the notification was about: an old one must not skip tomorrow's.
        val a = Store(c).alarm(id)
        if (a != null && a.enabled && Logic.next(a, System.currentTimeMillis(), ZoneId.systemDefault()).upBy == i.getLongExtra("upBy", 0)) Scheduler.skipNext(c, id)
        else Scheduler.rearm(c, "old heads-up")
    }
}

class RearmReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action in setOf(Intent.ACTION_LOCKED_BOOT_COMPLETED, Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED,
                Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED)) {
            Scheduler.rearm(c, i.action!!.substringAfterLast('.'))
            runCatching { Timers.sync(c, i.action!!.substringAfterLast('.')) }.onFailure { Store(c).log("timers: $it") }     // after alarms: never in their way
        }
    }
}
