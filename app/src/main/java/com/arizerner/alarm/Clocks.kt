package com.arizerner.alarm

/**
 * Timers and the stopwatch, like the phone's Clock app (Ari, #alarm 8745, 2026-12-21: "Add timer and stopwatch functionality
 * to the app please, basically copying the Android system versions"). Pure logic only; Timers.kt keeps and rings them.
 *
 * A timer is RUN (endAt = when it's up), PAUSE (left = ms to go) or RING (endAt = when it went off; it counts on in overtime).
 * length is what it was set to, for Reset; total grows with +1 min, for the progress bar.
 * once: started by another app or an assistant, so Stop removes it instead of resetting it (as the Clock app does).
 * open: an intent URI back into the app that started it (a recipe step), opened by tapping its notification; "" = this app.
 */
data class Timer(
    val id: String, val label: String = "", val length: Long, val total: Long = length, val state: String = TimerLogic.RUN,
    val endAt: Long = 0, val left: Long = length, val from: String = "alarm", val once: Boolean = false,
    val open: String = "",
)

object TimerLogic {
    const val RUN = "run"
    const val PAUSE = "pause"
    const val RING = "ring"
    const val ADD = 60_000L
    const val LOUD = 10 * 60_000L          // a timer that's up rings this long, then goes quiet and keeps counting
    const val MAX = (99 * 3600 + 99 * 60 + 99) * 1000L
    val ACTIONS = listOf("pause", "resume", "add", "cancel", "stop", "reset")

    fun start(id: String, ms: Long, label: String, from: String, once: Boolean, now: Long, open: String = "") =
        Timer(id, label, ms, ms, RUN, now + ms, ms, from, once, open)

    /** ms to go; negative = how long it's been up. */
    fun left(t: Timer, now: Long) = when (t.state) { RUN -> t.endAt - now; PAUSE -> t.left; else -> t.endAt - now }

    fun due(t: Timer, now: Long) = t.state == RUN && t.endAt <= now + 250
    fun fire(t: Timer) = if (t.state == RUN) t.copy(state = RING) else t
    fun loud(t: Timer, now: Long) = t.state == RING && now < t.endAt + LOUD

    fun progress(t: Timer, now: Long) =
        if (t.state == RING || t.total <= 0) 1f else (1f - left(t, now).toFloat() / t.total).coerceIn(0f, 1f)

    /** The timer after [action], or null when it's gone. Throws IllegalArgumentException for an unknown action. */
    fun act(t: Timer, action: String, now: Long): Timer? = when (action) {
        "pause" -> if (t.state == RUN) t.copy(state = PAUSE, left = maxOf(1000L, t.endAt - now)) else t
        "resume" -> if (t.state == PAUSE) t.copy(state = RUN, endAt = now + t.left) else t
        "add" -> when (t.state) {
            RUN -> t.copy(endAt = t.endAt + ADD, total = t.total + ADD)
            PAUSE -> t.copy(left = t.left + ADD, total = t.total + ADD)
            else -> t.copy(state = RUN, endAt = now + ADD, total = ADD)
        }
        "reset" -> t.copy(state = PAUSE, left = t.length, total = t.length)
        "stop" -> if (t.once) null else act(t, "reset", now)
        "cancel" -> null
        else -> throw IllegalArgumentException("Unknown action")
    }

    fun atStart(t: Timer) = t.state == PAUSE && t.left == t.length && t.total == t.length

    /** The keypad: digits shift in from the right, as in the Clock app; leading zeros don't count; six at most. */
    fun key(digits: String, k: String): String = when (k) {
        "back" -> digits.dropLast(1)
        else -> (digits + k).trimStart('0').let { if (it.length > 6) digits else it }
    }
    fun keyed(digits: String): Long {
        val d = digits.padStart(6, '0')
        return (d.substring(0, 2).toLong() * 3600 + d.substring(2, 4).toLong() * 60 + d.substring(4, 6).toLong()) * 1000
    }
    fun keypadParts(digits: String) = digits.padStart(6, '0').chunked(2)

    /** 1:02:03 or 2:03. Counting down rounds up (it shows 0:01 until it's up); overtime counts up from -0:00. */
    fun text(ms: Long): String {
        val s = if (ms >= 0) (ms + 999) / 1000 else -ms / 1000
        val body = if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
        return if (ms < 0) "-$body" else body
    }
}

/** The stopwatch. since: wall-clock ms it was last started (0 = stopped); acc: time before that; laps: the total at each lap. */
data class Stopwatch(val acc: Long = 0, val since: Long = 0, val laps: List<Long> = emptyList()) {
    val running get() = since > 0
    fun elapsed(now: Long) = acc + if (running) maxOf(0L, now - since) else 0L
    fun start(now: Long) = if (running) this else copy(since = now)
    fun pause(now: Long) = if (running) copy(acc = elapsed(now), since = 0) else this
    fun lap(now: Long) = if (running) copy(laps = laps + elapsed(now)) else this
    fun reset() = Stopwatch()
    /** Each lap's own time, first lap first. */
    fun lapTimes() = laps.mapIndexed { i, t -> t - (laps.getOrNull(i - 1) ?: 0L) }
    fun currentLap(now: Long) = elapsed(now) - (laps.lastOrNull() ?: 0L)

    companion object {
        /** 1:02.34, or 1:02:03.45 past an hour. */
        fun text(ms: Long): String {
            val cs = ms / 10; val s = cs / 100
            return if (s >= 3600) "%d:%02d:%02d.%02d".format(s / 3600, s / 60 % 60, s % 60, cs % 100)
            else "%d:%02d.%02d".format(s / 60, s % 60, cs % 100)
        }
    }
}
