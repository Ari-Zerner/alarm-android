package com.arizerner.alarm

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.CombinedVibration
import android.os.Handler
import android.os.Looper
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.VibratorManager
import com.spotify.android.appremote.api.ConnectionParams
import com.spotify.android.appremote.api.Connector
import com.spotify.android.appremote.api.PlayerApi
import com.spotify.android.appremote.api.SpotifyAppRemote

object Spotify {
    const val REDIRECT = "https://auth.arizerner.com/callback"
    fun installed(c: Context) = runCatching { SpotifyAppRemote.isSpotifyInstalled(c) }.getOrDefault(false)
    fun connect(c: Context, ask: Boolean, done: (SpotifyAppRemote?, String?) -> Unit) {
        if (BuildConfig.SPOTIFY_CLIENT_ID.isEmpty()) return done(null, "not set up in this build")
        val p = ConnectionParams.Builder(BuildConfig.SPOTIFY_CLIENT_ID).setRedirectUri(REDIRECT).showAuthView(ask).build()
        runCatching {
            SpotifyAppRemote.connect(c, p, object : Connector.ConnectionListener {
                override fun onConnected(r: SpotifyAppRemote) = done(r, null)
                override fun onFailure(t: Throwable) = done(null, "${t.javaClass.simpleName}: ${t.message}")
            })
        }.onFailure { done(null, it.toString()) }
    }
}

/** Plays one stage. Spotify is only ever a first choice: unless it's heard playing, the built-in alarm takes over. */
class Sound(private val c: Context, private val store: Store) {
    private val h = Handler(Looper.getMainLooper())
    private val am = c.getSystemService(AudioManager::class.java)
    private val vib = c.getSystemService(VibratorManager::class.java)
    private var mp: MediaPlayer? = null
    private var remote: SpotifyAppRemote? = null
    private var run = 0                       // bumped on stop, so late callbacks from an old stage do nothing
    var playing = ""; private set             // for the log and the tests

    fun start(stage: Int) {
        stop(); val me = ++run
        if (store.savedVolume < 0) store.savedVolume = am.getStreamVolume(AudioManager.STREAM_ALARM)
        val top = store.volume / 100f * floatArrayOf(.55f, .8f, 1f)[stage]
        runCatching { am.setStreamVolume(AudioManager.STREAM_ALARM,
            (am.getStreamMaxVolume(AudioManager.STREAM_ALARM) * top).toInt().coerceAtLeast(am.getStreamMinVolume(AudioManager.STREAM_ALARM) + 1), 0) }
            .onFailure { store.log("volume: $it") }
        when (stage) {
            0 -> builtIn(R.raw.gentle, "gentle", 90_000, .04f)
            1 -> { builtIn(R.raw.clear, "clear", 30_000, .1f); vibrate(longArrayOf(0, 250, 2750), 120) }
            else -> {
                vibrate(longArrayOf(0, 600, 400, 600, 1400), 255)
                if (store.spotify && unlocked()) song(me) else loud("no Spotify")
            }
        }
    }

    private fun unlocked() = c.getSystemService(android.os.UserManager::class.java).isUserUnlocked

    private fun loud(why: String) { store.log("built-in alarm: $why"); builtIn(R.raw.loud, "loud", 10_000, .3f) }

    private fun song(me: Int) {
        playing = "connecting"
        h.postDelayed({ if (me == run && playing == "connecting") loud("Spotify took over 8 s") }, 8_000)
        Spotify.connect(c, false) { r, err ->
            if (me != run) { r?.let { SpotifyAppRemote.disconnect(it) }; return@connect }
            if (r == null) { store.log("Spotify: $err"); if (playing == "connecting") loud("Spotify failed"); return@connect }
            remote = r
            if (playing != "connecting") return@connect                 // too late, the built-in alarm is on
            val fail = { t: Throwable -> if (me == run && playing != "loud") { store.log("Spotify: $t"); loud("Spotify failed") } }
            r.playerApi.setShuffle(true).setResultCallback {
                if (me == run) r.playerApi.play(store.playlist, PlayerApi.StreamType.ALARM).setErrorCallback(fail)
            }.setErrorCallback(fail)
            r.playerApi.subscribeToPlayerState().setEventCallback { st ->
                if (me == run && playing == "connecting" && !st.isPaused && heard()) {
                    playing = "spotify"; store.log("playing a Spotify song"); watch(me, 0)
                }
            }
            poll(me)
        }
    }

    /** Is any other app's player actually running on the media or alarm channel? */
    private fun heard() = am.activePlaybackConfigurations.any {
        it.audioAttributes.usage in setOf(AudioAttributes.USAGE_ALARM, AudioAttributes.USAGE_MEDIA) }

    private fun poll(me: Int) {
        if (me != run || playing != "connecting") return
        remote?.playerApi?.playerState?.setResultCallback { st ->
            if (me == run && playing == "connecting" && !st.isPaused && heard()) { playing = "spotify"; store.log("playing a Spotify song"); watch(me, 0) }
        }
        h.postDelayed({ poll(me) }, 500)
    }

    private fun watch(me: Int, silent: Int) {
        if (me != run || playing != "spotify") return
        val n = if (heard()) 0 else silent + 1
        if (n >= 4) return loud("Spotify went quiet")
        h.postDelayed({ watch(me, n) }, 2_000)
    }

    private val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()

    private fun builtIn(res: Int, name: String, rampMs: Long, from: Float) {
        remote?.let { r -> runCatching { r.playerApi.pause() } }
        val me = run; playing = name
        val m = open { c.resources.openRawResourceFd(res).use { f -> setDataSource(f.fileDescriptor, f.startOffset, f.length) } }
            ?: open { setDataSource(c, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)) }
            ?: open { setDataSource(c, Uri.parse("content://settings/system/ringtone")) }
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

    private fun open(src: MediaPlayer.() -> Unit): MediaPlayer? {
        val m = MediaPlayer()
        return runCatching { m.setAudioAttributes(attrs); m.src(); m.isLooping = true; m.prepare(); m }
            .onFailure { store.log("sound: $it"); m.release() }.getOrNull()
    }

    private fun vibrate(pattern: LongArray, strength: Int) = runCatching {
        val amp = IntArray(pattern.size) { if (it % 2 == 1) strength else 0 }
        vib.vibrate(CombinedVibration.createParallel(VibrationEffect.createWaveform(pattern, amp, 0)),
            VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
    }.let { }

    fun stop() {
        run++; h.removeCallbacksAndMessages(null); playing = ""
        mp?.let { runCatching { it.stop() }; it.release() }; mp = null
        remote?.let { r ->
            runCatching { r.playerApi.pause() }
            Handler(Looper.getMainLooper()).postDelayed({ runCatching { SpotifyAppRemote.disconnect(r) } }, 1_000)
        }; remote = null
        runCatching { vib.cancel() }
    }

    fun restoreVolume() {
        if (store.savedVolume >= 0) runCatching { am.setStreamVolume(AudioManager.STREAM_ALARM, store.savedVolume, 0) }
        store.savedVolume = -1
    }
}
