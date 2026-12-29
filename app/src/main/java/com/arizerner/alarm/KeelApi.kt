package com.arizerner.alarm

import android.app.Activity
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.Callable
import java.util.concurrent.FutureTask

/** The only way Keel reaches this app: through the Keel app on this phone, recognised by its signing key. */
object KeelApi {
    private const val KEEL = "com.arizerner.keel"
    private const val CERT = "eced8cc0a9b5e2b36b500c6c27a0fe84ba86ccc5cfdc4749cc53986f9b469e58"
    private val ID = Regex("[a-z0-9-]{1,40}")

    class Bad(m: String) : Exception(m)

    fun isKeel(c: Context, pkg: String?) = pkg == KEEL && runCatching {
        val cert = CERT.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        c.packageManager.hasSigningCertificate(KEEL, cert, PackageManager.CERT_INPUT_SHA256)
    }.getOrDefault(false)

    const val RING_NOW_MS = 3_000L
    val OPS = setOf("set", "remove", "ring", "watch", "unwatch")

    @Suppress("DEPRECATION") private fun num(b: Bundle, k: String): Long? = (b.get(k) as? Number)?.toLong()      // Int or Long

    /** Builds the alarm a request describes, starting from the existing one with that id. Throws Bad with a readable reason. */
    fun parse(c: Context, b: Bundle): Alarm {
        val id = b.getString("id") ?: throw Bad("No alarm id")
        if (!ID.matches(id)) throw Bad("Bad alarm id")
        val old = Store(c).alarm(id)
        if (old == null && !b.containsKey("at") && !b.containsKey("time")) throw Bad("That alarm doesn't exist")
        var a = old ?: Alarm(id, source = "keel")
        b.getString("label")?.let { a = a.copy(label = it.take(60)) }
        b.getString("time")?.let {
            val m = Regex("(\\d\\d):(\\d\\d)").matchEntire(it) ?: throw Bad("Bad time")
            val hour = m.groupValues[1].toInt()
            val minute = m.groupValues[2].toInt()
            if (hour > 23 || minute > 59) throw Bad("Bad time")
            a = a.copy(hour = hour, minute = minute, at = 0, date = 0)
        }
        if (b.containsKey("at")) {
            val at = b.getLong("at")
            if (at <= System.currentTimeMillis()) throw Bad("That time has already passed")
            val z = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault())
            a = a.copy(at = at, date = 0, days = emptySet(), hour = z.hour, minute = z.minute)
        }
        b.getIntArray("days")?.let { d ->
            if (d.any { it !in 1..7 }) throw Bad("Bad days")
            a = a.copy(days = d.toSet(), date = if (d.isEmpty()) a.date else 0)
        }
        b.getLongArray("skip")?.let { a = a.copy(skip = it.toSet()) }
        if (b.containsKey("gap")) {
            val gap = b.getInt("gap")
            if (gap !in 1..60) throw Bad("Bad gap")
            a = a.copy(gapSec = gap * 60)
        }
        // stages 1 or 3; sound = the last (or only) one; "silent" with vibrate = vibrate only.
        if (b.containsKey("stages")) a = a.copy(one = when (b.getInt("stages")) { 1 -> true; 3 -> false; else -> throw Bad("Bad stages") })
        b.getString("sound")?.let { if (it !in Sounds.BUILT_IN && it != Sounds.SILENT) throw Bad("No such sound"); a = a.copy(sounds = a.sounds.dropLast(1) + it) }
        if (b.containsKey("vibrate")) a = a.copy(vibrate = b.getBoolean("vibrate"))
        if (b.containsKey("snooze")) a = a.copy(snoozeMin = b.getInt("snooze").also { if (it !in 1..30) throw Bad("Bad snooze") })
        return a.copy(enabled = b.getBoolean("enabled", true))
    }

    /** Applies a request and answers with what's now true on the phone, not with what was asked. Main thread. */
    fun apply(c: Context, op: String, b0: Bundle): Bundle = try {
        if (op == "watch" || op == "unwatch") watch(c, op, b0) else alarm(c, op, b0)
    } catch (e: Bad) {
        result(false, 0, e.message!!)
    } catch (e: Exception) {
        Store(c).log("Keel request failed: $e")
        result(false, 0, "The alarm app hit an error")
    }

    /** A conditional alarm's row in the list (Watches): shows or hides it, never rings or schedules anything. */
    private fun watch(c: Context, op: String, b: Bundle): Bundle {
        val id = b.getString("id") ?: throw Bad("No alarm id")
        if (!ID.matches(id)) throw Bad("Bad alarm id")
        val s = Store(c); val now = System.currentTimeMillis()
        if (op == "unwatch") {
            val had = s.watches.any { it.id == id }
            if (had) { s.watches = Watches.drop(s.watches, id); s.log("Keel stopped showing $id") }
            return result(true, 0, if (had) "Removed" else "Not shown")
        }
        val w = Watches.parse(id, b.getString("label"), num(b, "until"), now).getOrThrow()
        s.watches = Watches.put(s.watches, w, now)
        s.log("Keel showing $id until ${w.until}")
        return result(true, 0, "Showing")
    }

    private fun alarm(c: Context, op: String, b0: Bundle): Bundle {
        // "ring" = ring now (Ari, #alarm 8549, 2026-12-21: "can you just trigger an alarm rather than set a timed one?"):
        // a one-time alarm a few seconds out through the same scheduler, so it rings with the screen off, dozing, etc.
        val b = if (op != "ring") b0 else Bundle(b0).apply {
            putLong("at", System.currentTimeMillis() + RING_NOW_MS)
            if (!containsKey("stages")) putInt("stages", 1)
            if (getString("label") == null) putString("label", "Wake up")
        }
        val id = b.getString("id") ?: throw Bad("No alarm id")
        val old = Store(c).alarm(id)
        if (op == "remove") {
            if (old == null) throw Bad("That alarm doesn't exist")
            Scheduler.delete(c, id, "Keel removed $id")
            if (old.source == "ari" && old.enabled) Notes.keelChanged(c, old, "removed")
            return result(true, 0, "Removed")
        } else {
            Scheduler.save(c, parse(c, b), "Keel set $id")
            val saved = Store(c).alarm(id) ?: throw Bad("Couldn't save it")
            val up = if (saved.enabled) Logic.next(saved, System.currentTimeMillis(), ZoneId.systemDefault()).upBy else null
            if (saved.enabled && (up == null || Store(c).armed.none { it.startsWith("$id/") })) throw Bad("Android didn't accept it")
            if (old?.source == "ari" && old.enabled) Notes.keelChanged(c, old, if (up == null) "turned off" else "changed")
            // The condition was met: its row has done its job.
            val s = Store(c)
            if (op == "ring" && s.watches.any { it.id == id }) s.watches = Watches.drop(s.watches, id)
            return result(true, up ?: 0, if (up == null) "Turned off" else if (op == "ring") "Ringing now" else "Up by ${Notes.time(c, up)}")
        }
    }

    private fun result(ok: Boolean, next: Long, m: String) = Bundle().apply {
        putBoolean("ok", ok); putLong("next", next); putString("message", m)
    }
}

/**
 * Timers through the provider, for Keel only (recognised by its signing key). Apps run their own timers (Ari, #alarm 8760,
 * 2026-12-21: "They should be independent. Timers should show up in notifications like system timers do, for both apps").
 */
object TimerApi {
    val METHODS = setOf("timer_start", "timers", "timer_act")

    /** "keel", or null for anyone else. Goes by the calling uid's packages, not only the name the caller gives. */
    fun who(c: Context, claimed: String?): String? {
        val pkgs = c.packageManager.getPackagesForUid(Binder.getCallingUid())?.toList().orEmpty().ifEmpty { listOfNotNull(claimed) }
        return when {
            pkgs.any { KeelApi.isKeel(c, it) } -> "keel"
            else -> null
        }
    }

    /**
     * The caller's optional "open" (an intent URI back to, say, the recipe step) is kept only if it names an activity in the
     * caller's own package, with no URI grants or selector, so a timer can't be used to open anything else with this app's rights.
     */
    fun openFor(from: String, u: String?): String {
        if (u.isNullOrBlank() || u.length > 2000) return ""
        val pkg = when (from) { "keel" -> "com.arizerner.keel"; else -> return "" }
        return runCatching {
            val i = Intent.parseUri(u, Intent.URI_INTENT_SCHEME)
            val target = i.component?.packageName ?: i.`package`
            if (i.selector != null || target != pkg || (i.`package` ?: pkg) != pkg) return ""
            i.setPackage(pkg)
            i.setFlags(0)
            i.toUri(Intent.URI_INTENT_SCHEME)
        }.getOrDefault("")
    }

    @Suppress("DEPRECATION") private fun num(b: Bundle, k: String): Long? = (b.get(k) as? Number)?.toLong()      // Int or Long
    private fun answer(ok: Boolean, m: String) = Bundle().apply { putBoolean("ok", ok); putString("message", m) }

    /** Main thread. */
    fun call(c: Context, method: String, b: Bundle, from: String?): Bundle = try {
        if (from == null) answer(false, "Only Keel may use timers here")
        else when (method) {
            "timer_start" -> {
                val secs = num(b, "seconds") ?: throw KeelApi.Bad("No seconds")
                if (secs !in 1L..86_399L) throw KeelApi.Bad("Seconds must be 1 to 86399")
                val t = Timers.start(c, secs * 1000, b.getString("label").orEmpty().take(140), from, once = true,
                    id = b.getString("id")?.takeIf { Regex("[a-z0-9-]{1,40}").matches(it) }, open = openFor(from, b.getString("open")))
                answer(true, "Started").apply { putString("id", t.id) }
            }
            "timers" -> answer(true, "").apply { putString("json", Timers.json(c)) }
            else -> {
                val id = b.getString("id") ?: throw KeelApi.Bad("No timer id")
                val a = b.getString("action")?.takeIf { it in TimerLogic.ACTIONS } ?: throw KeelApi.Bad("Unknown action")
                if (!Timers.act(c, id, a)) throw KeelApi.Bad("No such timer")
                answer(true, "Done")
            }
        }
    } catch (e: KeelApi.Bad) {
        answer(false, e.message!!)
    } catch (e: Exception) {
        Store(c).log("timer request failed: $e")
        answer(false, "The alarm app hit an error")
    }
}

/** The "Ask Keel" box. It hands Ari's words to the Keel app and never claims an alarm is set until Keel reports back. */
object Jots {
    const val PATIENCE = 2 * 60_000L
    private val KEEL_JOTS = Uri.parse("content://com.arizerner.keel.jots")

    fun available(c: Context) = KeelApi.isKeel(c, c.packageManager.resolveContentProvider("com.arizerner.keel.jots", 0)?.packageName)

    fun send(c: Context, text: String, changed: () -> Unit) {
        val j = Jot(newId(), text.trim().take(300), System.currentTimeMillis())
        val s = Store(c.applicationContext)
        synchronized(this) { s.jots = s.jots + j }
        changed()
        Thread {
            val r = runCatching {
                c.contentResolver.call(KEEL_JOTS, "jot", null, Bundle().apply { putString("jot_id", j.id); putString("text", j.text); putLong("sent_at", j.sentAt) })
            }.onFailure { s.log("Keel app: $it") }.getOrNull()
            if (r?.getBoolean("ok") != true) finish(s, j.id, false, r?.getString("message") ?: "Couldn't reach the Keel app")
            Handler(Looper.getMainLooper()).post(changed)
        }.start()
    }

    fun result(c: Context, b: Bundle) = finish(Store(c), b.getString("jot_id") ?: "", b.getBoolean("ok"), b.getString("message") ?: "")

    @Synchronized private fun finish(s: Store, id: String, ok: Boolean, message: String): Boolean {
        if (s.jots.none { it.id == id }) return false
        s.jots = s.jots.map { if (it.id == id) it.copy(ok = ok, message = message.take(200)) else it }
        return true
    }
    @Synchronized fun dismiss(c: Context, id: String) { val s = Store(c); s.jots = s.jots.filter { it.id != id } }
}

class KeelActivity : Activity() {
    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        val b = intent.extras ?: Bundle()
        if (KeelApi.isKeel(this, callingPackage)) {
            val op = when (intent.action) { "com.arizerner.alarm.REMOVE" -> "remove"; "com.arizerner.alarm.RING" -> "ring"; else -> "set" }
            val r = KeelApi.apply(this, op, b)
            setResult(if (r.getBoolean("ok")) RESULT_OK else RESULT_CANCELED, Intent().putExtras(r))
        } else {
            setResult(RESULT_CANCELED, Intent().putExtra("message", "Not from Keel; opened for you to save"))
            if (intent.action == "com.arizerner.alarm.SET") runCatching {
                val a = KeelApi.parse(this, b).copy(id = newId(), source = "ari")
                startActivity(Intent(this, MainActivity::class.java).putExtra("draft", Store.json(a).toString()))
            }
        }
        finish()
    }
}

class AlarmProvider : ContentProvider() {
    override fun onCreate() = true

    private fun check() {
        if (!KeelApi.isKeel(context!!, callingPackage)) throw SecurityException("Only Keel may use this")
    }

    override fun query(u: Uri, p: Array<String>?, s: String?, sa: Array<String>?, o: String?): Cursor {
        check()
        if (u.path == "/events") return MatrixCursor(arrayOf("t", "id", "label", "stage", "kind", "up_by")).apply {
            for (e in Store(context!!).events()) addRow(arrayOf<Any>(e.getLong("t"), e.getString("id"), e.optString("label"), e.getInt("stage"), e.getString("kind"), e.getLong("upBy")))
        }
        val now = System.currentTimeMillis()
        val z = ZoneId.systemDefault()
        val out = MatrixCursor(arrayOf("id", "label", "hour", "minute", "days", "at", "enabled", "next", "source", "gap", "skip",
            "stages", "sound", "vibrate", "snooze"))
        for (a in Store(context!!).alarms) out.addRow(arrayOf<Any>(
            a.id, a.label, a.hour, a.minute, a.days.sorted().joinToString(","), a.at, if (a.enabled) 1 else 0,
            if (a.enabled) Logic.next(a, now, z).upBy ?: 0L else 0L, a.source, a.gapSec / 60, a.skip.joinToString(","),
            if (a.one) 1 else 3, a.sound(Logic.LAST).substringBefore(':'), if (a.vibrate) 1 else 0, a.snoozeMin))
        return out
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method in TimerApi.METHODS) {
            val from = TimerApi.who(context!!, callingPackage)
            return main { TimerApi.call(context!!, method, extras ?: Bundle(), from) }
        }
        check()
        if (method == "jot_result") return Bundle().apply { putBoolean("ok", Jots.result(context!!, extras ?: Bundle())) }
        // Keel passes every alarm request through (Ari, #alarm 8590, 2026-12-21: "Just pass-through"); this app decides.
        if (method !in KeelApi.OPS) return Bundle().apply { putBoolean("ok", false); putLong("next", 0); putString("message", "This alarm app doesn't know \"$method\"; update it") }
        return main { KeelApi.apply(context!!, method, extras ?: Bundle()) }
    }

    /** Runs a request on the main thread, where the app's other changes happen. */
    private fun main(f: () -> Bundle): Bundle {
        val t = FutureTask(Callable(f))
        val id = Binder.clearCallingIdentity()
        try {
            if (Looper.myLooper() == Looper.getMainLooper()) t.run() else Handler(Looper.getMainLooper()).post(t)
            return t.get()
        } finally { Binder.restoreCallingIdentity(id) }
    }

    override fun getType(u: Uri): String? = null
    override fun insert(u: Uri, v: ContentValues?): Uri? = null
    override fun delete(u: Uri, s: String?, a: Array<String>?) = 0
    override fun update(u: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0
}

fun newId() = "a" + System.currentTimeMillis().toString(36)
