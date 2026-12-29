package com.arizerner.alarm

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDateTime

/** Something Ari typed for Keel. ok: null until Keel says what happened. */
data class Jot(val id: String, val text: String, val sentAt: Long, val ok: Boolean? = null, val message: String = "")

/** Alarms, the current session and settings, in device-protected storage so they're readable before the first unlock. */
class Store(ctx: Context) {
    private val c = ctx.applicationContext.createDeviceProtectedStorageContext()
    private val p = c.getSharedPreferences("alarms", Context.MODE_PRIVATE)

    var alarms: List<Alarm>
        get() = JSONArray(p.getString("alarms", "[]")).let { a -> (0 until a.length()).map { read(a.getJSONObject(it)) } }
        set(v) { p.edit().putString("alarms", JSONArray(v.map(::json)).toString()).commit() }

    var session: Session?
        get() = p.getString("session", null)?.let {
            JSONObject(it).run { Session(getString("id"), getLong("upBy"), getInt("stage"), getLong("ringUntil"), getLong("snooze")) }
        }
        set(v) {
            p.edit().putString("session", v?.run {
                JSONObject().put("id", alarmId).put("upBy", upBy).put("stage", stage).put("ringUntil", ringUntil).put("snooze", snoozeUntil).toString()
            }).commit()
        }

    /** The last alarm Ari saved by hand: a new one starts with its sounds and stages. */
    var template: Alarm
        get() = p.getString("template", null)?.let { runCatching { read(JSONObject(it)) }.getOrNull() } ?: Alarm("")
        set(v) { p.edit().putString("template", json(v).toString()).commit() }

    /** Request keys of the alarms handed to Android, so a change can cancel the old ones. */
    var armed: Set<String>
        get() = p.getStringSet("armed", emptySet())!!.toSet()
        set(v) { p.edit().putStringSet("armed", v).commit() }

    /** The alarm volume before a ring raised it; -1 = not changed. Kept here so a crash can't leave it changed. */
    var savedVolume: Int get() = p.getInt("vol", -1); set(v) { p.edit().putInt("vol", v).commit() }
    var volume: Int get() = p.getInt("volume", 100); set(v) { p.edit().putInt("volume", v).commit() }

    var jots: List<Jot>
        get() = JSONArray(p.getString("jots", "[]")).let { a -> (0 until a.length()).map { i -> a.getJSONObject(i).run {
            Jot(getString("id"), getString("text"), getLong("at"), if (has("ok")) getBoolean("ok") else null, optString("msg")) } } }
        set(v) { p.edit().putString("jots", JSONArray(v.takeLast(20).map {
            JSONObject().put("id", it.id).put("text", it.text).put("at", it.sentAt).put("ok", it.ok).put("msg", it.message) }).toString()).commit() }

    /** Conditional alarms Keel is waiting on (Watches): rows only, never rung or scheduled. Ended ones drop out when read. */
    var watches: List<Watch>
        get() = Watches.live(Watches.read(p.getString("watches", null)), System.currentTimeMillis())
        set(v) { p.edit().putString("watches", Watches.json(v)).commit() }

    fun alarm(id: String) = alarms.find { it.id == id }
    fun put(a: Alarm) { val l = alarms; alarms = if (l.any { it.id == a.id }) l.map { if (it.id == a.id) a else it } else l + a }
    fun remove(id: String) { alarms = alarms.filter { it.id != id } }

    private val logFile = File(c.filesDir, "log.txt")
    fun log(s: String) = synchronized(lock) {
        Log.i("KeelAlarm", s)
        runCatching {
            if (logFile.length() > 200_000) logFile.writeText(logFile.readLines().takeLast(800).joinToString("\n", postfix = "\n"))
            logFile.appendText("${LocalDateTime.now().withNano(0)} $s\n")
        }
        Unit
    }
    /** What happened when alarms rang, for Keel (and @journal: roughly when Ari got up). One JSON object a line, last 90 days. */
    private val eventFile = File(c.filesDir, "events.jsonl")
    fun event(kind: String, s: Session) = synchronized(lock) {
        runCatching {
            val o = JSONObject().put("t", System.currentTimeMillis()).put("id", s.alarmId).put("label", alarm(s.alarmId)?.label ?: "")
                .put("stage", s.stage + 1).put("kind", kind).put("upBy", s.upBy)
            val cut = System.currentTimeMillis() - 90 * 86_400_000L
            if (eventFile.length() > 100_000) eventFile.writeText(events().filter { it.getLong("t") > cut }.takeLast(500).joinToString("") { "$it\n" })
            eventFile.appendText("$o\n")
        }
        Unit
    }
    /** A row for Keel that isn't a ring (stage 0, upBy 0): "diag" (a short readout, no personal data) or "watch_cancel". */
    fun note(kind: String, id: String, label: String) = synchronized(lock) {
        runCatching { eventFile.appendText(JSONObject().put("t", System.currentTimeMillis()).put("id", id).put("label", label.take(100))
            .put("stage", 0).put("kind", kind).put("upBy", 0L).toString() + "\n") }
        Unit
    }
    fun diag(id: String, label: String) = note("diag", id, label)
    fun events(): List<JSONObject> = runCatching { eventFile.readLines().mapNotNull { l -> runCatching { JSONObject(l) }.getOrNull() } }.getOrDefault(emptyList())
    fun history(): List<String> = runCatching { logFile.readLines().takeLast(300).reversed() }.getOrDefault(emptyList())

    companion object {
        private val lock = Any()
        fun json(a: Alarm): JSONObject = JSONObject().put("id", a.id).put("label", a.label).put("h", a.hour).put("m", a.minute)
            .put("days", JSONArray(a.days.sorted())).put("at", a.at).put("on", a.enabled).put("gap", a.gapSec).put("src", a.source).put("handled", a.handled)
            .put("skip", JSONArray(a.skip.sorted())).put("one", a.one).put("sounds", JSONArray(a.sounds)).put("vib", a.vibrate).put("snooze", a.snoozeMin)
            .put("date", a.date).put("pause", a.pause)
        fun read(o: JSONObject) = Alarm(o.getString("id"), o.optString("label"), o.getInt("h"), o.getInt("m"),
            o.getJSONArray("days").let { d -> (0 until d.length()).map(d::getInt).toSet() }, o.optLong("at"), o.getBoolean("on"),
            o.optInt("gap", 900), o.optString("src", "ari"), o.optLong("handled"),
            o.optJSONArray("skip")?.let { d -> (0 until d.length()).map(d::getLong).toSet() } ?: emptySet(),
            o.optBoolean("one"), o.optJSONArray("sounds")?.let { d -> (0 until d.length()).map(d::getString) } ?: Sounds.DEFAULT,
            o.optBoolean("vib", true), o.optInt("snooze", 5), o.optLong("date"), o.optLong("pause"))
    }
}
