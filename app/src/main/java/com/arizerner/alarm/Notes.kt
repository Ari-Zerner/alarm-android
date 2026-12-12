package com.arizerner.alarm

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.text.format.DateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Date
import java.util.Locale

object Notes {
    const val RING = 1
    fun time(c: Context, t: Long): String = DateFormat.getTimeFormat(c).format(Date(t))

    fun day(c: Context, t: Long): String {
        val d = Instant.ofEpochMilli(t).atZone(ZoneId.systemDefault()).toLocalDate()
        return when (d.toEpochDay() - LocalDate.now().toEpochDay()) {
            0L -> "Today"
            1L -> "Tomorrow"
            in 2L..6L -> d.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.getDefault())
            else -> DateFormat.getMediumDateFormat(c).format(Date(t))
        }
    }

    private fun nm(c: Context) = c.getSystemService(NotificationManager::class.java).also {
        it.createNotificationChannel(NotificationChannel("ring", "Ringing alarms", NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(null, null); enableVibration(false); setBypassDnd(true); lockscreenVisibility = Notification.VISIBILITY_PUBLIC })
        it.createNotificationChannel(NotificationChannel("shown", "Alarm already on screen", NotificationManager.IMPORTANCE_LOW))
        it.createNotificationChannel(NotificationChannel("soon", "Coming up", NotificationManager.IMPORTANCE_LOW))
        it.createNotificationChannel(NotificationChannel("info", "Missed and changed alarms", NotificationManager.IMPORTANCE_DEFAULT))
    }

    fun ringing(c: Context, a: Alarm?, s: Session): Notification {
        nm(c)
        val full = PendingIntent.getActivity(c, 2, Intent(c, RingActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
        fun act(name: String) = PendingIntent.getService(c, name.hashCode(), Intent(c, RingService::class.java).setAction(name), PendingIntent.FLAG_IMMUTABLE)
        // With the alarm screen already up, a pop-up would only cover it.
        val shown = RingActivity.showing && c.getSystemService(PowerManager::class.java).isInteractive
        return Notification.Builder(c, if (shown) "shown" else "ring").setSmallIcon(R.drawable.ic_note).setCategory(Notification.CATEGORY_ALARM)
            .setContentTitle(a?.label?.ifBlank { null } ?: "Up by ${time(c, s.upBy)}")
            .setContentText(snoozeText(c, a, s)).setOngoing(true).setVisibility(Notification.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .setFullScreenIntent(if (shown) null else full, true).setContentIntent(full)
            .addAction(Notification.Action.Builder(null, "Snooze", act("snooze")).build())
            .addAction(Notification.Action.Builder(null, "I'm up", act("up")).build()).build()
    }

    fun snoozeText(c: Context, a: Alarm?, s: Session): String {
        val next = if (s.stage < Logic.LAST && a != null) s.upBy - (Logic.LAST - s.stage - 1) * a.gapSec * 1000L else 0
        return if (next > System.currentTimeMillis()) "Snooze until ${time(c, next)}" else "Snooze ${a?.snoozeMin ?: 5} min"
    }

    /** Shows exactly these as coming up, and clears the rest. Skipping needs the phone unlocked: a pocket can't turn an alarm off. */
    fun upcoming(c: Context, l: List<Pair<Alarm, Long>>) {
        val n = nm(c)
        n.activeNotifications.filter { it.tag == "soon" && l.none { x -> x.first.id.hashCode() == it.id } }.forEach { n.cancel("soon", it.id) }
        for ((a, t) in l) {
            val skip = PendingIntent.getBroadcast(c, a.id.hashCode(), Intent(c, HeadsUpReceiver::class.java).setAction("skip").putExtra("id", a.id).putExtra("upBy", t),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            n.notify("soon", a.id.hashCode(), Notification.Builder(c, "soon").setSmallIcon(R.drawable.ic_note).setOnlyAlertOnce(true)
                .setContentTitle("Alarm at ${time(c, t)}").setContentText(a.label.ifBlank { null })
                .setContentIntent(PendingIntent.getActivity(c, 1, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
                .addAction(Notification.Action.Builder(null, if (a.days.isEmpty()) "Turn off" else "Skip this one", skip).setAuthenticationRequired(true).build()).build())
        }
    }

    fun added(c: Context, a: Alarm, t: Long) = nm(c).notify(a.id.hashCode(), Notification.Builder(c, "info").setSmallIcon(R.drawable.ic_note)
        .setContentTitle("Alarm set for ${day(c, t).replaceFirstChar(Char::lowercase)}, ${time(c, t)}").setContentText("Asked for by another app or your assistant.").setAutoCancel(true)
        .setContentIntent(PendingIntent.getActivity(c, 1, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)).build())

    /** Ari's own alarms never change silently, whatever asked for it. */
    fun keelChanged(c: Context, a: Alarm, what: String) = nm(c).notify("keel".hashCode() xor a.id.hashCode(), Notification.Builder(c, "info")
        .setSmallIcon(R.drawable.ic_note).setContentTitle("Keel $what your %02d:%02d alarm".format(a.hour, a.minute))
        .setContentText(a.label.ifBlank { "Tap to see your alarms." }).setAutoCancel(true)
        .setContentIntent(PendingIntent.getActivity(c, 1, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)).build())

    fun missed(c: Context, a: Alarm, t: Long) = nm(c).notify(a.id.hashCode(), Notification.Builder(c, "info").setSmallIcon(R.drawable.ic_note)
        .setContentTitle("Missed alarm, ${time(c, t)}").setContentText(a.label.ifBlank { "It wasn't answered." }).setAutoCancel(true)
        .setContentIntent(PendingIntent.getActivity(c, 1, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)).build())
}
