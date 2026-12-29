package com.arizerner.alarm

import org.json.JSONArray
import org.json.JSONObject

/**
 * A conditional alarm Keel is waiting on ("ring me when Fresh is delivered"), shown in the list so Ari can see and cancel it
 * (Ari, #alarm 9457, 2026-12-29: "Can we make conditional alarms show up in the alarm list?").
 * Only a row: the condition lives on the box, and the phone rings only when Keel sends "ring". A watch never rings by itself
 * and never touches scheduling or the next-alarm tile.
 */
data class Watch(val id: String, val label: String, val until: Long)

object Watches {
    const val MAX_AHEAD = 8 * 86_400_000L
    private const val SLACK = 5 * 60_000L         // a little clock drift between the box and the phone
    private const val MAX_LABEL = 60

    /** The watch a request describes, or a readable reason it can't be shown. */
    fun parse(id: String, label: String?, until: Long?, now: Long): Result<Watch> = when {
        until == null -> Result.failure(KeelApi.Bad("No until"))
        until <= now -> Result.failure(KeelApi.Bad("That time has already passed"))
        until > now + MAX_AHEAD + SLACK -> Result.failure(KeelApi.Bad("Until is more than 8 days away"))
        else -> Result.success(Watch(id, label?.trim()?.take(MAX_LABEL)?.ifBlank { null } ?: "Conditional alarm", until))
    }

    /** Still waiting, soonest end first. */
    fun live(l: List<Watch>, now: Long) = l.filter { it.until > now }.sortedBy { it.until }

    /** Adds or replaces by id, dropping any that have ended. */
    fun put(l: List<Watch>, w: Watch, now: Long) = live(l.filter { it.id != w.id } + w, now)

    fun drop(l: List<Watch>, id: String) = l.filter { it.id != id }

    fun json(l: List<Watch>): String = JSONArray(l.map { JSONObject().put("id", it.id).put("label", it.label).put("until", it.until) }).toString()
    fun read(s: String?): List<Watch> = runCatching {
        JSONArray(s ?: "[]").let { a -> (0 until a.length()).map { a.getJSONObject(it).run { Watch(getString("id"), optString("label"), getLong("until")) } } }
    }.getOrDefault(emptyList())
}
