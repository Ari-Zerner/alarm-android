package com.arizerner.alarm

import org.junit.Assert.*
import org.junit.Test

class ClocksTest {
    private val s = 1000L
    private val min = 60 * s
    private fun keys(vararg k: String) = k.fold("") { d, x -> TimerLogic.key(d, x) }

    @Test fun keypadShiftsInFromTheRight() {
        assertEquals(90 * s, TimerLogic.keyed(keys("1", "3", "0")))              // 1 m 30 s
        assertEquals(listOf("00", "01", "30"), TimerLogic.keypadParts(keys("1", "3", "0")))
        assertEquals(5 * min, TimerLogic.keyed(keys("5", "00")))
        assertEquals((3600 + 2 * 60 + 3) * s, TimerLogic.keyed(keys("1", "0", "2", "0", "3")))
        assertEquals(99 * s, TimerLogic.keyed(keys("9", "9")))                   // like the Clock: 99 s is fine
        assertEquals((99 * 3600 + 99 * 60 + 99) * s, TimerLogic.keyed(keys("9", "9", "9", "9", "9", "9")))
    }

    @Test fun keypadIgnoresLeadingZerosStopsAtSixAndDeletes() {
        assertEquals("", keys("0", "00", "0"))
        assertEquals("123456", keys("1", "2", "3", "4", "5", "6", "7"))
        assertEquals("12345", keys("1", "2", "3", "4", "5", "00"))               // "00" would make seven: ignored
        assertEquals("12", keys("1", "2", "3", "back"))
        assertEquals("", keys("back"))
        assertEquals(0L, TimerLogic.keyed(""))
    }

    @Test fun countdownTextRoundsUpAndOvertimeCountsUp() {
        assertEquals("1:30", TimerLogic.text(90 * s))
        assertEquals("0:01", TimerLogic.text(1))                                 // still going: never shows 0:00 early
        assertEquals("0:00", TimerLogic.text(0))
        assertEquals("-0:00", TimerLogic.text(-400))
        assertEquals("-0:12", TimerLogic.text(-12_300))
        assertEquals("1:02:03", TimerLogic.text((3723) * s))
    }

    @Test fun pauseAndResumeKeepTheTimeLeft() {
        val t = TimerLogic.start("a", 5 * min, "", "alarm", false, 0)
        val p = TimerLogic.act(t, "pause", 2 * min)!!
        assertEquals(TimerLogic.PAUSE, p.state); assertEquals(3 * min, TimerLogic.left(p, 10 * min))     // paused: time stands still
        val r = TimerLogic.act(p, "resume", 10 * min)!!
        assertEquals(13 * min, r.endAt); assertEquals(3 * min, TimerLogic.left(r, 10 * min))
        assertEquals(r, TimerLogic.act(r, "resume", 11 * min))                   // resuming a running timer changes nothing
        assertEquals(.4f, TimerLogic.progress(r, 10 * min), .001f)
    }

    @Test fun plusOneMinute() {
        val t = TimerLogic.start("a", 5 * min, "", "alarm", false, 0)
        val run = TimerLogic.act(t, "add", min)!!
        assertEquals(6 * min, run.endAt); assertEquals(6 * min, run.total); assertEquals(5 * min, run.length)
        val paused = TimerLogic.act(TimerLogic.act(t, "pause", min)!!, "add", 2 * min)!!
        assertEquals(5 * min, paused.left)
        val up = TimerLogic.fire(t)
        val again = TimerLogic.act(up, "add", 7 * min)!!                         // after it's up: one more minute from now
        assertEquals(TimerLogic.RUN, again.state); assertEquals(8 * min, again.endAt); assertEquals(min, again.total)
    }

    @Test fun upRingsTenMinutesThenCountsOnQuietly() {
        val t = TimerLogic.start("a", min, "", "alarm", false, 0)
        assertFalse(TimerLogic.due(t, 30 * s)); assertTrue(TimerLogic.due(t, min))
        val up = TimerLogic.fire(t)
        assertEquals(TimerLogic.RING, up.state); assertEquals(min, up.endAt)    // overtime counts from when it was due
        assertEquals(-30 * s, TimerLogic.left(up, min + 30 * s))
        assertTrue(TimerLogic.loud(up, min + 9 * min)); assertFalse(TimerLogic.loud(up, min + 10 * min))
        assertEquals(1f, TimerLogic.progress(up, 2 * min))
        assertTrue(TimerLogic.loud(TimerLogic.fire(t), 2 * min))                // phone off at the time, back soon: it still rings
    }

    @Test fun stopResetsOursAndRemovesOtherAppsOnes() {
        val mine = TimerLogic.fire(TimerLogic.start("a", 5 * min, "Eggs", "alarm", false, 0))
        val reset = TimerLogic.act(mine, "stop", 6 * min)!!
        assertEquals(TimerLogic.PAUSE, reset.state); assertEquals(5 * min, reset.left); assertTrue(TimerLogic.atStart(reset))
        assertNull(TimerLogic.act(mine.copy(once = true), "stop", 6 * min))
        assertNull(TimerLogic.act(mine, "cancel", 6 * min))
        val added = TimerLogic.act(TimerLogic.start("b", 5 * min, "", "alarm", false, 0), "add", 0)!!
        assertEquals(5 * min, TimerLogic.act(added, "reset", min)!!.total)       // reset goes back to what it was set to
        assertThrows(IllegalArgumentException::class.java) { TimerLogic.act(mine, "explode", 0) }
    }

    @Test fun stopwatchPausesResumesAndLaps() {
        var w = Stopwatch().start(1000)
        assertEquals(500, w.elapsed(1500))
        w = w.lap(3000).pause(4000)
        assertEquals(3000, w.elapsed(99_000)); assertFalse(w.running)
        w = w.start(10_000).lap(12_500)
        assertEquals(listOf(2000L, 5500L), w.laps)
        assertEquals(listOf(2000L, 3500L), w.lapTimes())
        assertEquals(1500, w.currentLap(14_000))
        assertEquals(w, w.start(20_000))                                          // starting a running one changes nothing
        assertEquals(Stopwatch(), w.reset())
        assertEquals(Stopwatch().lap(5), Stopwatch())                             // no laps while stopped
        assertEquals(3000, Stopwatch(3000, 5000).elapsed(4000))                   // clock set back: never less than before
    }

    @Test fun stopwatchText() {
        assertEquals("0:00.00", Stopwatch.text(0))
        assertEquals("1:02.34", Stopwatch.text(62_345))
        assertEquals("1:00:00.99", Stopwatch.text(3_600_999))
    }
}
