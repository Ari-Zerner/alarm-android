package com.arizerner.alarm

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * An alarm is "up by" a time. Either one sound at T, or three stages leading to it: T-2·gap, T-gap, T.
 * An alarm with one sound only ever has the last stage.
 * `at` (an instant, for a commitment) wins over hour/minute (the phone's wall clock, following the time zone).
 * `handled`: everything up to this instant has been dealt with (answered, missed and told, or before it was saved).
 */
data class Alarm(
    val id: String, val label: String = "", val hour: Int = 7, val minute: Int = 0,
    val days: Set<Int> = emptySet(),            // 1 = Monday … 7 = Sunday; empty = once
    val at: Long = 0, val enabled: Boolean = true, val gapSec: Int = 900,
    val source: String = "ari", val handled: Long = 0,
    val skip: Set<Long> = emptySet(),           // dates (epoch days) a repeating alarm sits out
    val one: Boolean = false,                   // one sound, no stages
    val sounds: List<String> = Sounds.DEFAULT,  // one per stage, see Sounds; with one sound, only the last counts
    val vibrate: Boolean = true, val snoozeMin: Int = 5,
    val date: Long = 0,                         // a one-time alarm's day (epoch day); 0 = the next time the clock shows its time
    val pause: Long = 0,                        // a repeating alarm stays quiet before this day (epoch day)
) {
    /** How long before T the first stage comes. */
    val lead get() = if (one) 0L else Logic.LAST * gapSec * 1000L
    fun sound(stage: Int) = sounds.getOrNull(stage) ?: Sounds.DEFAULT[stage]
}

/** What's going on with the alarm being answered right now. ringUntil 0 = quiet; snoozeUntil only in the last stage. */
data class Session(val alarmId: String, val upBy: Long, val stage: Int, val ringUntil: Long, val snoozeUntil: Long = 0)

data class Ring(val alarmId: String, val stage: Int, val time: Long, val upBy: Long)

object Logic {
    const val LAST = 2
    const val GRACE = 30 * 60_000L          // phone was off at T but is back within this: ring now rather than skip
    const val QUIET_RING = 5 * 60_000L      // stages 1 and 2 ring this long, then wait for the next stage
    const val LAST_RING = 60 * 60_000L      // the last stage gives up (and says so) after an hour

    private fun time(a: Alarm, d: LocalDate, zone: ZoneId) = d.atTime(LocalTime.of(a.hour, a.minute)).atZone(zone).toInstant().toEpochMilli()

    /** The alarm without its next occurrence: a repeating one sits that day out, a one-time one is off. Null if none is coming. */
    fun skipNext(a: Alarm, now: Long, zone: ZoneId): Alarm? {
        val d = Instant.ofEpochMilli(next(a, now, zone).upBy ?: return null).atZone(zone).toLocalDate().toEpochDay()
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().toEpochDay()
        return if (a.days.isEmpty()) a.copy(enabled = false) else a.copy(skip = a.skip.filter { it >= today }.toSet() + d)
    }

    /** First time strictly after [t]; null for a one-time instant that has passed. */
    fun after(a: Alarm, t: Long, zone: ZoneId): Long? {
        if (a.at > 0) return a.at.takeIf { it > t }
        if (a.days.isEmpty() && a.date > 0) return time(a, LocalDate.ofEpochDay(a.date), zone).takeIf { it > t }
        val today = Instant.ofEpochMilli(t).atZone(zone).toLocalDate()
        val from = if (a.days.isNotEmpty()) maxOf(today, LocalDate.ofEpochDay(a.pause)) else today
        for (i in 0..60L) {
            val d = from.plusDays(i)
            if (a.days.isNotEmpty() && (d.dayOfWeek.value !in a.days || d.toEpochDay() in a.skip)) continue
            val ms = time(a, d, zone)
            if (ms > t) return ms
        }
        return null
    }

    /** The occurrence to arm now, plus any that went by unanswered (phone off). Null upBy: nothing left. */
    data class Next(val upBy: Long?, val missed: Long?)

    fun next(a: Alarm, now: Long, zone: ZoneId): Next {
        // A clock set back must not leave "handled" far in the future and silence the alarm.
        val from = if (a.handled > now + 2 * 3600_000L) now else a.handled
        var t = after(a, from, zone) ?: return Next(null, null)
        var missed: Long? = null
        var i = 0
        while (t + GRACE <= now) {
            missed = t
            if (a.days.isEmpty()) return Next(null, missed)
            t = after(a, if (i++ > 14) now - GRACE else t, zone) ?: return Next(null, missed)
        }
        return Next(t, missed)
    }

    /** Stages still to come for an occurrence; if T itself has passed, the last one at once. */
    fun rings(a: Alarm, upBy: Long, now: Long): List<Ring> {
        val l = ((if (a.one) LAST else 0)..LAST).map { Ring(a.id, it, upBy - (LAST - it) * a.gapSec * 1000L, upBy) }.filter { it.time > now }
        return l.ifEmpty { listOf(Ring(a.id, LAST, now + 1000, upBy)) }
    }

    fun ringMs(stage: Int, gapSec: Int) = if (stage == LAST) LAST_RING else minOf(QUIET_RING, gapSec * 1000L * 4 / 5)

    /** A session nobody will finish: the last stage ran out, or the phone was off past the time. */
    fun stale(s: Session, now: Long) =
        if (s.stage == LAST && s.snoozeUntil == 0L) s.ringUntil <= now else maxOf(s.upBy, s.snoozeUntil) + GRACE <= now

    /** Should a newly due stage take over from what's going on? [mute]: it makes no sound, and what's going on does. */
    fun takesOver(cur: Session?, r: Ring, now: Long, mute: Boolean = false): Boolean = when {
        cur == null || cur.alarmId == r.alarmId -> true
        cur.stage == LAST && (cur.ringUntil > now || cur.snoozeUntil > 0) -> r.stage == LAST && !mute
        cur.ringUntil > now -> r.stage >= cur.stage
        else -> true
    }

    /** "I'm up" also answers every other alarm whose gentle stage has already begun. */
    fun startedBy(a: Alarm, now: Long, zone: ZoneId): Long? =
        if (!a.enabled) null else next(a, now, zone).upBy?.takeIf { it - a.lead <= now }

    fun dayNames(days: Set<Int>): String = when (days) {
        emptySet<Int>() -> ""
        (1..7).toSet() -> "Every day"
        (1..5).toSet() -> "Weekdays"
        setOf(6, 7) -> "Weekends"
        else -> days.sorted().joinToString(" ") { DayOfWeek.of(it).name.take(3).lowercase().replaceFirstChar(Char::uppercase) }
    }
}
