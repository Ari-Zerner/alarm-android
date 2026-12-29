package com.arizerner.alarm

import org.junit.Assert.*
import org.junit.Test

class WatchesTest {
    private val now = 1_800_000_000_000L
    private val h = 3_600_000L

    @Test fun aWatchNeedsAFutureUntil() {
        assertTrue(Watches.parse("w", "x", null, now).isFailure)
        assertTrue(Watches.parse("w", "x", now, now).isFailure)
        assertTrue(Watches.parse("w", "x", now - h, now).isFailure)
        assertEquals(now + h, Watches.parse("w", "x", now + h, now).getOrThrow().until)
    }

    @Test fun atMostEightDaysAhead() {
        assertTrue(Watches.parse("w", "x", now + 8 * 24 * h, now).isSuccess)
        assertTrue(Watches.parse("w", "x", now + 9 * 24 * h, now).isFailure)
    }

    @Test fun labelsAreTrimmedCappedAndNeverBlank() {
        assertEquals("When Fresh is delivered", Watches.parse("w", "  When Fresh is delivered ", now + h, now).getOrThrow().label)
        assertEquals(60, Watches.parse("w", "x".repeat(200), now + h, now).getOrThrow().label.length)
        assertEquals("Conditional alarm", Watches.parse("w", " ", now + h, now).getOrThrow().label)
        assertEquals("Conditional alarm", Watches.parse("w", null, now + h, now).getOrThrow().label)
    }

    @Test fun putReplacesBySameIdAndPrunesEnded() {
        val l = listOf(Watch("a", "A", now + 2 * h), Watch("old", "Old", now - 1))
        val r = Watches.put(l, Watch("a", "A2", now + 3 * h), now)
        assertEquals(listOf(Watch("a", "A2", now + 3 * h)), r)
    }

    @Test fun liveIsSoonestFirstAndDropsEnded() {
        val l = listOf(Watch("b", "", now + 5 * h), Watch("gone", "", now), Watch("a", "", now + h))
        assertEquals(listOf("a", "b"), Watches.live(l, now).map { it.id })
    }

    @Test fun dropIsFineWhenAbsent() {
        val l = listOf(Watch("a", "", now + h))
        assertEquals(l, Watches.drop(l, "zz"))
        assertEquals(emptyList<Watch>(), Watches.drop(l, "a"))
    }
}
