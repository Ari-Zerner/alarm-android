package com.arizerner.alarm

import android.content.Context
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.CombinedVibration
import android.os.Handler
import android.os.Looper
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.VibratorManager

/** Plays one stage: its sound, fading in, and its vibration. */
class Sound(private val c: Context, private val store: Store) {
    private val h = Handler(Looper.getMainLooper())
    private val am = c.getSystemService(AudioManager::class.java)
    private val vib = c.getSystemService(VibratorManager::class.java)
    private var mp: MediaPlayer? = null
    private var run = 0                       // bumped on stop, so late callbacks from an old stage do nothing
    var playing = ""; private set             // for the log and the tests

    fun start(stage: Int, a: Alarm) {
        stop()
        val key = a.sound(stage); val silent = key == Sounds.SILENT
        if (a.vibrate) when {
            stage == Logic.LAST -> vibrate(longArrayOf(0, 600, 400, 600, 1400), 255)
            stage == 1 -> vibrate(longArrayOf(0, 250, 2750), if (silent) 200 else 120)
            silent -> vibrate(longArrayOf(0, 200, 4800), 120)           // a gentle stage only vibrates when that's all it has
        }
        if (silent) { playing = if (a.vibrate) "vibrate" else "silent"; return }
        if (store.savedVolume < 0) store.savedVolume = am.getStreamVolume(AudioManager.STREAM_ALARM)
        val top = store.volume / 100f * floatArrayOf(.55f, .8f, 1f)[stage]
        runCatching { am.setStreamVolume(AudioManager.STREAM_ALARM,
            (am.getStreamMaxVolume(AudioManager.STREAM_ALARM) * top).toInt().coerceAtLeast(am.getStreamMinVolume(AudioManager.STREAM_ALARM) + 1), 0) }
            .onFailure { store.log("volume: $it") }
        val ramp = if (key == "loud") 10_000L else longArrayOf(90_000, 30_000, 30_000)[stage]
        val from = if (key == "loud") .3f else floatArrayOf(.04f, .1f, .1f)[stage]
        play(key, ramp, from)
    }

    private fun play(key: String, rampMs: Long, from: Float) {
        val me = run; playing = key.substringBefore(':')
        val bad = { t: Throwable -> store.log("sound $playing: $t") }
        val m = Sounds.open(c, key, bad = bad) ?: Sounds.open(c, Sounds.STAND_IN, bad = bad)?.also { playing = Sounds.STAND_IN }
            ?: Sounds.open(c, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM), bad)
        if (m == null) { playing = "vibration"; store.log("no sound could play"); return vibrate(longArrayOf(0, 900, 300), 255) }
        mp = m; m.setVolume(from, from); m.start()
        val t0 = System.currentTimeMillis()
        fun ramp() {
            if (me != run || mp !== m) return
            val f = ((System.currentTimeMillis() - t0).toFloat() / rampMs).coerceIn(0f, 1f)
            val v = from * Math.pow((1 / from).toDouble(), f.toDouble()).toFloat()     // even steps in loudness
            runCatching { m.setVolume(v, v) }
            if (f < 1) h.postDelayed(::ramp, 250)
        }
        ramp()
    }

    private fun vibrate(pattern: LongArray, strength: Int) = runCatching {
        val amp = IntArray(pattern.size) { if (it % 2 == 1) strength else 0 }
        vib.vibrate(CombinedVibration.createParallel(VibrationEffect.createWaveform(pattern, amp, 0)),
            VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
    }.let { }

    fun stop() {
        run++; h.removeCallbacksAndMessages(null); playing = ""
        mp?.let { runCatching { it.stop() }; it.release() }; mp = null
        runCatching { vib.cancel() }
    }

    fun restoreVolume() {
        if (store.savedVolume >= 0) runCatching { am.setStreamVolume(AudioManager.STREAM_ALARM, store.savedVolume, 0) }
        store.savedVolume = -1
    }
}
