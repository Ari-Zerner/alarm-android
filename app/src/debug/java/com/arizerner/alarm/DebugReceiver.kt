package com.arizerner.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Only in test builds: lets ci/e2e.sh drive the real app on an emulator. */
class DebugReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val s = Store(c)
        val id = i.getStringExtra("id") ?: "t"
        when (i.getStringExtra("op")) {
            "set" -> Scheduler.save(c, Alarm(id, "Test", at = System.currentTimeMillis() + i.getIntExtra("in", 60) * 1000L,
                gapSec = i.getIntExtra("gap", 20)), "debug")
            "daily" -> Scheduler.save(c, Alarm(id, "Daily", i.getIntExtra("h", 7), 0, (1..7).toSet()), "debug")
            "delete" -> Scheduler.delete(c, id, "debug")
            "snooze" -> RingService.snooze(c)
            "up" -> RingService.imUp(c, "I'm up")
            "spotify" -> s.spotify = true
        }
        val x = s.session
        resultData = "ringing=${RingService.ringing} playing=${RingService.playing()} stage=${x?.stage} id=${x?.alarmId} " +
            "snoozed=${(x?.snoozeUntil ?: 0) > 0} armed=${s.armed.sorted()} alarms=${s.alarms.map { it.id + ":" + it.enabled }}"
    }
}
