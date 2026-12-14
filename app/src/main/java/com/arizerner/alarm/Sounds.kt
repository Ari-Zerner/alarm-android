package com.arizerner.alarm

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import java.io.File
import java.io.IOException

/**
 * What an alarm can play. A sound is a key: a built-in name, "silent", or "file:<copy>:<title>" for one of
 * the phone's sounds or Ari's files, copied where it's readable before the first unlock.
 */
object Sounds {
    const val SILENT = "silent"
    const val STAND_IN = "bright"               // what rings when the chosen sound can't
    val BUILT_IN = linkedMapOf("gentle" to R.raw.gentle, "clear" to R.raw.clear, "bright" to R.raw.bright, "loud" to R.raw.loud)
    val DEFAULT = listOf("gentle", "clear", "bright")
    private const val MAX = 40_000_000L

    fun name(key: String) = when (key) {
        SILENT -> "Silent"
        "loud" -> "Harsh"
        else -> if (key.startsWith("file:")) key.substringAfter(':').substringAfter(':') else key.replaceFirstChar(Char::uppercase)
    }

    /** A one-sound alarm in a few words. */
    fun describe(a: Alarm): String {
        val k = a.sound(Logic.LAST)
        return if (k != SILENT) name(k) else if (a.vibrate) "Vibrate only" else "Silent"
    }

    private fun dir(c: Context) = File(c.applicationContext.createDeviceProtectedStorageContext().filesDir, "sounds").apply { mkdirs() }

    /** Copies a sound in and checks that it plays. Throws if it doesn't. Not for the main thread. */
    fun add(c: Context, u: Uri): String {
        val title = runCatching {
            c.contentResolver.query(u, null, null, null, null)?.use { q ->
                val i = listOf("title", OpenableColumns.DISPLAY_NAME).map(q::getColumnIndex).firstOrNull { it >= 0 } ?: -1
                if (i >= 0 && q.moveToFirst()) q.getString(i) else null
            }
        }.getOrNull()?.substringBeforeLast('.')?.ifBlank { null } ?: "Your sound"
        val f = File(dir(c), newId())
        try {
            (c.contentResolver.openInputStream(u) ?: throw IOException("can't open it")).use { i -> f.outputStream().use { o ->
                val b = ByteArray(65_536); var n = 0L
                while (true) { val r = i.read(b); if (r < 0) break; n += r; if (n > MAX) throw IOException("over 40 MB"); o.write(b, 0, r) }
                o.fd.sync()
            } }
            val key = "file:${f.name}:${title.take(60)}"
            (open(c, key) { throw it } ?: throw IOException("can't play it")).release()
            return key
        } catch (e: Exception) { f.delete(); throw e }
    }

    /** Deletes copies no alarm uses any more. */
    fun tidy(c: Context, used: List<Alarm>) {
        val keep = used.flatMap { it.sounds }.filter { it.startsWith("file:") }.map { it.split(':')[1] }.toSet()
        dir(c).listFiles()?.filter { it.name !in keep }?.forEach(File::delete)
    }

    private val attrs by lazy { AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build() }
    /** Previews play as media, so they follow the phone's media volume (the volume buttons) rather than the alarm volume. */
    private val previewAttrs by lazy { AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build() }

    fun open(c: Context, key: String, preview: Boolean = false, bad: (Throwable) -> Unit) = prepare(bad, if (preview) previewAttrs else attrs) {
        if (key.startsWith("file:")) File(dir(c), key.split(':')[1]).inputStream().use { setDataSource(it.fd) }
        else c.resources.openRawResourceFd(BUILT_IN[key] ?: throw IOException("no sound called $key")).use { setDataSource(it.fileDescriptor, it.startOffset, it.length) }
    }
    fun open(c: Context, u: Uri?, bad: (Throwable) -> Unit) = prepare(bad, attrs) { setDataSource(c, u ?: throw IOException("no default sound")) }

    private fun prepare(bad: (Throwable) -> Unit, a: AudioAttributes, src: MediaPlayer.() -> Unit): MediaPlayer? {
        val m = MediaPlayer()
        try { m.setAudioAttributes(a); m.src(); m.isLooping = true; m.prepare(); return m }
        catch (e: Exception) { m.release(); bad(e); return null }
    }

    /** Plays a few seconds at the phone's current media volume; real alarms ring on the alarm stream at their own volume. */
    class Preview(private val c: Context) {
        private val h = Handler(Looper.getMainLooper())
        private var mp: MediaPlayer? = null
        fun play(key: String) {
            stop()
            if (key == SILENT || RingService.ringing) return
            mp = open(c, key, preview = true) { }?.also { it.start() }
            h.postDelayed(::stop, 10_000)
        }
        fun stop() { h.removeCallbacksAndMessages(null); mp?.release(); mp = null }
    }
}
