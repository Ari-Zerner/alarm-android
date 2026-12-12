package com.arizerner.alarm

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

class LogicTest {
    private val tokyo = ZoneId.of("Asia/Tokyo")
    private val la = ZoneId.of("America/Los_Angeles")
    private val min = 60_000L
    private val daily = (1..7).toSet()
    private fun t(s: String, z: ZoneId = tokyo) = LocalDateTime.parse(s).atZone(z).toInstant().toEpochMilli()

    @Test fun savedJustAfterItsTimeMeansTomorrow() {
        val now = t("2026-12-14T07:05:00")
        assertEquals(t("2026-12-15T07:00:00"), Logic.next(Alarm("a", handled = now), now, tokyo).upBy)
    }

    @Test fun stagesLeadUpToTheTime() {
        val up = t("2026-12-14T07:00:00"); val a = Alarm("a")
        assertEquals(listOf(up - 30 * min, up - 15 * min, up), Logic.rings(a, up, up - 60 * min).map { it.time })
        assertEquals(listOf(1, 2), Logic.rings(a, up, up - 20 * min).map { it.stage })      // set late: only what's left
    }

    @Test fun phoneOffAtTheTimeRingsIfBackSoon() {
        val up = t("2026-12-14T07:00:00"); val a = Alarm("a", handled = up - 600 * min)
        val n = Logic.next(a, up + 10 * min, tokyo)
        assertEquals(up, n.upBy); assertNull(n.missed)
        assertEquals(listOf(Logic.LAST), Logic.rings(a, up, up + 10 * min).map { it.stage })
    }

    @Test fun phoneOffTooLongIsMissed() {
        val up = t("2026-12-14T07:00:00")
        val once = Logic.next(Alarm("a", handled = up - 600 * min), up + 45 * min, tokyo)
        assertNull(once.upBy); assertEquals(up, once.missed)
        val rep = Logic.next(Alarm("a", days = daily, handled = up - 600 * min), up + 45 * min, tokyo)
        assertEquals(t("2026-12-15T07:00:00"), rep.upBy); assertEquals(up, rep.missed)
    }

    @Test fun weeksOffStillArmsTheNextOne() {
        val now = t("2027-02-01T12:00:00")
        assertEquals(t("2027-02-02T07:00:00"), Logic.next(Alarm("a", days = daily, handled = t("2026-12-01T00:00:00")), now, tokyo).upBy)
    }

    @Test fun routineFollowsTheZoneCommitmentDoesNot() {
        val now = t("2026-12-20T12:00:00"); val at = t("2026-12-21T08:00:00")
        assertEquals(t("2026-12-20T07:00:00", la), Logic.next(Alarm("a", handled = now), now, la).upBy)
        assertEquals(at, Logic.next(Alarm("b", at = at, handled = now), now, la).upBy)
    }

    @Test fun answeredEarlyDoesNotRingAgainToday() {
        val up = t("2026-12-14T07:00:00")
        assertEquals(t("2026-12-15T07:00:00"), Logic.next(Alarm("a", days = daily, handled = up), up - 25 * min, tokyo).upBy)
    }

    @Test fun clockSetBackDoesNotSilenceAlarms() {
        val a = Alarm("a", days = daily, handled = t("2027-12-14T07:00:00"))
        assertEquals(t("2026-12-14T07:00:00"), Logic.next(a, t("2026-12-14T06:00:00"), tokyo).upBy)
    }

    @Test fun daysAndSkips() {
        val sun = t("2026-12-13T12:00:00"); val a = Alarm("a", days = setOf(5), handled = sun)
        assertEquals(t("2026-12-18T07:00:00"), Logic.next(a, sun, tokyo).upBy)
        val skipped = a.copy(skip = setOf(LocalDate.parse("2026-12-18").toEpochDay()))
        assertEquals(t("2026-12-25T07:00:00"), Logic.next(skipped, sun, tokyo).upBy)
    }

    @Test fun springForwardGapStillRings() {          // 2:30 doesn't exist on 2027-03-14 in California
        val now = t("2027-03-14T00:00:00", la)
        assertEquals(t("2027-03-14T03:30:00", la), Logic.next(Alarm("a", hour = 2, minute = 30, handled = now), now, la).upBy)
    }

    @Test fun lastStageIsNotInterruptedByAnotherAlarmsGentleOne() {
        val now = 1_000_000L; val last = Session("a", now, Logic.LAST, now + min)
        assertFalse(Logic.takesOver(last, Ring("b", 0, now, now), now))
        assertFalse(Logic.takesOver(last.copy(ringUntil = 0, snoozeUntil = now + min), Ring("b", 1, now, now), now))
        assertTrue(Logic.takesOver(last, Ring("b", Logic.LAST, now, now), now))
        assertTrue(Logic.takesOver(Session("a", now, 0, 0), Ring("b", 0, now, now), now))
    }

    @Test fun oneSoundHasNoEarlyStages() {
        val up = t("2026-12-14T07:00:00"); val a = Alarm("a", one = true)
        assertEquals(listOf(Ring("a", Logic.LAST, up, up)), Logic.rings(a, up, up - 60 * min))
        assertNull(Logic.startedBy(a.copy(handled = up - 60 * min), up - min, tokyo))      // answering another alarm can't cancel it early
        assertEquals(up, Logic.startedBy(Alarm("b", handled = up - 60 * min), up - min, tokyo))
    }

    @Test fun silentAlarmNeverQuietsARingingOrSnoozedOne() {
        val now = 1_000_000L; val last = Session("a", now, Logic.LAST, now + min); val r = Ring("b", Logic.LAST, now, now)
        assertFalse(Logic.takesOver(last, r, now, mute = true))
        assertFalse(Logic.takesOver(last.copy(ringUntil = 0, snoozeUntil = now + min), r, now, mute = true))
        assertTrue(Logic.takesOver(null, r, now, mute = true))
    }

    @Test fun soundNames() {
        fun d(vararg s: String, vib: Boolean = true) = Sounds.describe(Alarm("a", one = true, vibrate = vib, sounds = s.toList()))
        assertEquals("Vibrate only", d("gentle", "clear", "silent"))
        assertEquals("Silent", d("gentle", "clear", "silent", vib = false))
        assertEquals("Song: live", d("gentle", "clear", "file:a1:Song: live"))
    }

    @Test fun pickedDate() {
        val now = t("2026-12-14T12:00:00"); val a = Alarm("a", date = LocalDate.parse("2026-12-20").toEpochDay(), handled = now)
        assertEquals(t("2026-12-20T07:00:00"), Logic.next(a, now, tokyo).upBy)
        assertEquals(t("2026-12-20T07:00:00", la), Logic.next(a, now, la).upBy)
        assertNull(Logic.next(a.copy(handled = t("2026-12-20T07:00:00")), t("2026-12-20T08:00:00"), tokyo).upBy)      // rings once
        assertNull(Logic.next(a.copy(date = LocalDate.parse("2026-12-14").toEpochDay()), now, tokyo).upBy)           // already passed
    }

    @Test fun pausedUntilADay() {
        val now = t("2026-12-14T12:00:00"); val d = LocalDate.parse("2027-03-20").toEpochDay()
        val a = Alarm("a", days = daily, pause = d, handled = now)
        assertEquals(t("2027-03-20T07:00:00"), Logic.next(a, now, tokyo).upBy)              // further off than the 60-day search
        val back = Logic.next(a, t("2027-03-20T06:00:00"), tokyo)
        assertEquals(t("2027-03-20T07:00:00"), back.upBy); assertNull(back.missed)
        assertEquals(t("2026-12-15T07:00:00"), Logic.next(a.copy(days = emptySet()), now, tokyo).upBy)
    }

    @Test fun skipOnce() {
        val now = t("2026-12-14T12:00:00"); val a = Alarm("a", days = daily, handled = now, skip = setOf(1L))
        val s = Logic.skipNext(a, now, tokyo)!!
        assertEquals(t("2026-12-16T07:00:00"), Logic.next(s, now, tokyo).upBy); assertEquals(1, s.skip.size)
        assertFalse(Logic.skipNext(a.copy(days = emptySet()), now, tokyo)!!.enabled)
    }

    @Test fun staleSessions() {
        val now = 100 * min
        assertTrue(Logic.stale(Session("a", now - 60 * min, Logic.LAST, now - 1), now))
        assertFalse(Logic.stale(Session("a", now - 60 * min, Logic.LAST, 0, now - min), now))
        assertFalse(Logic.stale(Session("a", now + 5 * min, 0, 0), now))
        assertTrue(Logic.stale(Session("a", now - 40 * min, 0, 0), now))
    }
}
