package com.arizerner.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri

/** Only in test builds: lets ci/e2e.sh drive the real app on an emulator. */
class DebugReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val s = Store(c)
        val id = i.getStringExtra("id") ?: "t"
        when (i.getStringExtra("op")) {
            "set" -> Scheduler.save(c, Alarm(id, "Test", at = System.currentTimeMillis() + i.getIntExtra("in", 60) * 1000L,
                gapSec = i.getIntExtra("gap", 20), one = i.getBooleanExtra("one", false), vibrate = i.getBooleanExtra("vibrate", true),
                sounds = Sounds.DEFAULT.dropLast(1) + when (val x = i.getStringExtra("sound") ?: "bright") {
                    "copy" -> Sounds.add(c, Uri.parse("android.resource://${c.packageName}/${R.raw.gentle}"))
                    "gone" -> "file:gone:Deleted"
                    else -> x
                }), "debug")
            "ring" -> KeelApi.apply(c, "ring", android.os.Bundle().apply { putString("id", id); putString("sound", "bright") })
            // Conditional alarm rows, as Keel sends them: until = `in` seconds from now.
            "watch" -> KeelApi.apply(c, "watch", android.os.Bundle().apply { putString("id", id); putString("label", i.getStringExtra("label") ?: "When it happens")
                putLong("until", System.currentTimeMillis() + i.getIntExtra("in", 3600) * 1000L) })
            "unwatch" -> KeelApi.apply(c, "unwatch", android.os.Bundle().apply { putString("id", id) })
            "daily" -> Scheduler.save(c, Alarm(id, "Daily", i.getIntExtra("h", 7), 0, (1..7).toSet()), "debug")
            "delete" -> Scheduler.delete(c, id, "debug")
            "wipe" -> { s.alarms.forEach { Scheduler.delete(c, it.id, "debug") }; s.watches = emptyList(); Timers.wipe(c) }
            // Timers: start one due in `in` seconds (once = started by another app), act on one, or work the stopwatch.
            "timer" -> Timers.start(c, i.getIntExtra("in", 60) * 1000L, i.getStringExtra("label") ?: "Test", i.getStringExtra("from") ?: "alarm",
                i.getBooleanExtra("once", false), id, open = i.getStringExtra("open") ?: "")
            "tact" -> Timers.act(c, id, i.getStringExtra("action") ?: "stop")
            "sw" -> Timers.sw(c, i.getStringExtra("action") ?: "start")
            "snooze" -> RingService.snooze(c)
            "up" -> RingService.imUp(c, "I'm up")
        }
        val x = s.session; val now = System.currentTimeMillis()
        resultData = "ringing=${RingService.ringing} playing=${RingService.playing()} stage=${x?.stage} id=${x?.alarmId} " +
            "snoozed=${(x?.snoozeUntil ?: 0) > 0} armed=${s.armed.sorted()} alarms=${s.alarms.map { it.id + ":" + it.enabled }} events=${s.events().takeLast(6).joinToString(",") { it.getString("kind") + it.getInt("stage") }} " +
            "timers=${Timers.all(c).map { t -> "${t.id}:${t.state}:${TimerLogic.left(t, now).let { if (it >= 0) (it + 999) / 1000 else -(-it / 1000) }}:${t.from}" }} " +
            "tsound=${TimerService.playing} sw=${Timers.stopwatch(c).let { w -> (if (w.running) "run" else "stop") + ":" + w.elapsed(now) / 1000 + ":laps" + w.laps.size }} " +
            "watches=${s.watches.map { it.id }}"
    }
}
