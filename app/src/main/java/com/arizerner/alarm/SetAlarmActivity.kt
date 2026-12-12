package com.arizerner.alarm

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.AlarmClock
import java.time.ZoneId

/** Android's standard "set an alarm" request, from an assistant or another app. It can add an alarm, never change one. */
class SetAlarmActivity : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        runCatching { take(intent) }.onFailure { Store(this).log("set-alarm request: $it") }
        finish()
    }

    private fun take(i: Intent) {
        val s = Store(this); val t = s.template
        val h = i.getIntExtra(AlarmClock.EXTRA_HOUR, -1); val m = i.getIntExtra(AlarmClock.EXTRA_MINUTES, 0)
        val days = i.getIntegerArrayListExtra(AlarmClock.EXTRA_DAYS).orEmpty().filter { it in 1..7 }.map { (it + 5) % 7 + 1 }.toSet()   // theirs: 1 = Sunday
        val known = h in 0..23 && m in 0..59
        val a = Alarm(newId(), i.getStringExtra(AlarmClock.EXTRA_MESSAGE).orEmpty().take(60), if (known) h else t.hour, if (known) m else t.minute, days,
            gapSec = t.gapSec, source = "app", one = t.one, sounds = t.sounds, snoozeMin = t.snoozeMin,
            vibrate = i.getBooleanExtra(AlarmClock.EXTRA_VIBRATE, t.vibrate))
        if (!known || !i.getBooleanExtra(AlarmClock.EXTRA_SKIP_UI, false))
            return startActivity(Intent(this, MainActivity::class.java).putExtra("draft", Store.json(a).toString()))
        Scheduler.save(this, a, "set by another app")
        Logic.next(s.alarm(a.id)!!, System.currentTimeMillis(), ZoneId.systemDefault()).upBy?.let { Notes.added(this, a, it) }
    }
}
