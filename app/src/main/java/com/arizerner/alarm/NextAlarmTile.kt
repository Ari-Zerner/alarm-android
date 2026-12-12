package com.arizerner.alarm

import android.app.PendingIntent
import android.content.Intent
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import java.time.Instant
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale

/** The swipe-down button: shows the next alarm and opens the app. */
class NextAlarmTile : TileService() {
    override fun onStartListening() {
        val now = System.currentTimeMillis()
        val t = Store(this).alarms.filter { it.enabled }.mapNotNull { Logic.next(it, now, ZoneId.systemDefault()).upBy }.minOrNull()
        val text = when {                        // the button fits about twelve characters
            t == null -> "No alarm"
            t - now > 6 * 24 * 3600_000L -> Notes.day(this, t)
            else -> "${Instant.ofEpochMilli(t).atZone(ZoneId.systemDefault()).dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault())} ${Notes.time(this, t)}"
        }
        qsTile?.apply {
            label = "Next alarm"; subtitle = text; contentDescription = "Next alarm: $text"
            state = if (t == null) Tile.STATE_INACTIVE else Tile.STATE_ACTIVE
            updateTile()
        }
    }

    override fun onClick() = unlockAndRun {
        startActivityAndCollapse(PendingIntent.getActivity(this, 3,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE))
    }
}
