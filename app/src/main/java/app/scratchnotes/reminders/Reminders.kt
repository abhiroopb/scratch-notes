package app.scratchnotes.reminders

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import app.scratchnotes.MainActivity
import app.scratchnotes.R
import app.scratchnotes.ScratchApp
import app.scratchnotes.data.Note
import app.scratchnotes.data.NotesRepository
import app.scratchnotes.dates.DateDetector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

/**
 * Schedules a local notification for every scheduled note:
 * 15 minutes before timed events, 9:00 AM local for all-day events.
 *
 * The scheduled/fired sets are persisted in SharedPreferences so stale alarms
 * are still cancelled after process death, and a reminder that already fired
 * is never re-posted by a later sync. Alarms are additionally validated
 * against the DB at fire time, so trashed notes and changed/cleared schedules
 * never notify.
 */
object Reminders {
    const val CHANNEL_ID = "reminders"
    const val EXTRA_NOTE_ID = "app.scratchnotes.NOTE_ID"
    private const val LEAD_MS = 15L * 60 * 1000
    private const val PREFS = "reminders"
    private const val KEY_SCHEDULED = "scheduled_ids"
    private const val KEY_FIRED = "fired_keys"

    data class EventKey(val id: Long, val atUtc: Long, val allDay: Boolean, val zone: String? = null)

    fun ensureChannel(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Reminders", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Scheduled note reminders"
            }
        )
    }

    /** When the reminder should fire: 9 AM local for all-day, T-15m for timed. */
    fun reminderAt(atUtc: Long, allDay: Boolean, zone: ZoneId = ZoneId.systemDefault()): Long =
        if (allDay) {
            Instant.ofEpochMilli(atUtc).atZone(zone).toLocalDate()
                .atTime(LocalTime.of(9, 0)).atZone(zone).toInstant().toEpochMilli()
        } else {
            atUtc - LEAD_MS
        }

    /** Reconciles alarms with the current set of scheduled notes. */
    @Synchronized
    fun sync(context: Context, events: List<EventKey>) {
        val now = System.currentTimeMillis()
        val p = prefs(context)
        val previously = p.getStringSet(KEY_SCHEDULED, emptySet())!!
            .mapNotNull { it.toLongOrNull() }.toSet()
        val fired = p.getStringSet(KEY_FIRED, emptySet())!!
        val keep = mutableSetOf<Long>()
        val liveFired = mutableSetOf<String>()
        for (e in events) {
            val key = firedKey(e.id, e.atUtc, e.allDay)
            if (key in fired) {
                // Already notified for this exact schedule; don't re-alert.
                liveFired += key
                continue
            }
            if (NotesRepository.eventExpired(e.atUtc, e.allDay, e.zone, now)) continue
            val at = reminderAt(e.atUtc, e.allDay, zoneOf(e.zone))
            val fireAt = when {
                at > now -> at
                // Timed event within its 15-minute window: remind right away.
                !e.allDay && e.atUtc > now -> now
                // All-day event whose 9 AM slot already passed: stay quiet.
                else -> continue
            }
            keep += e.id
            setAlarm(context, e.id, fireAt)
        }
        for (id in previously - keep) cancel(context, id)
        p.edit()
            .putStringSet(KEY_SCHEDULED, keep.map(Long::toString).toSet())
            .putStringSet(KEY_FIRED, liveFired)
            .apply()
    }

    fun cancel(context: Context, noteId: Long) {
        context.getSystemService(AlarmManager::class.java).cancel(pending(context, noteId))
    }

    /** Marks a reminder as fired so later syncs never re-post it. */
    fun markFired(context: Context, note: Note) {
        val at = note.eventAtUtc ?: return
        val p = prefs(context)
        val fired = p.getStringSet(KEY_FIRED, emptySet())!!.toMutableSet()
        fired += firedKey(note.id, at, note.eventAllDay)
        p.edit().putStringSet(KEY_FIRED, fired).apply()
    }

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun firedKey(id: Long, atUtc: Long, allDay: Boolean) = "$id:$atUtc:$allDay"

    private fun zoneOf(zone: String?): ZoneId = try {
        zone?.let { ZoneId.of(it) } ?: ZoneId.systemDefault()
    } catch (_: Exception) {
        ZoneId.systemDefault()
    }

    private fun setAlarm(context: Context, noteId: Long, at: Long) {
        val am = context.getSystemService(AlarmManager::class.java)
        val pi = pending(context, noteId)
        if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        } else {
            am.set(AlarmManager.RTC_WAKEUP, at, pi)
        }
    }

    private fun pending(context: Context, noteId: Long): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            (noteId % Int.MAX_VALUE).toInt(),
            Intent(context, ReminderReceiver::class.java).putExtra(EXTRA_NOTE_ID, noteId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    fun post(context: Context, note: Note) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) return
        ensureChannel(context)
        val open = PendingIntent.getActivity(
            context,
            (note.id % Int.MAX_VALUE).toInt(),
            Intent(context, MainActivity::class.java)
                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(EXTRA_NOTE_ID, note.id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val text = note.eventAtUtc?.let { DateDetector.format(it, note.eventAllDay) } ?: ""
        val n = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(note.title.ifBlank { "Reminder" })
            .setContentText(text)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        context.getSystemService(NotificationManager::class.java)
            .notify((note.id % Int.MAX_VALUE).toInt(), n)
    }
}

/** Fires at reminder time; validates against the DB before notifying. */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val noteId = intent.getLongExtra(Reminders.EXTRA_NOTE_ID, -1)
        if (noteId < 0) return
        val result = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val note = ScratchApp.from(context).repo.getNote(noteId)
                if (note != null && note.trashedAt == null && note.eventAtUtc != null) {
                    Reminders.post(context, note)
                    Reminders.markFired(context, note)
                }
            } finally {
                result.finish()
            }
        }
    }
}

/** Re-schedules all reminders after a reboot (alarms don't survive reboots). */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val result = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val notes = ScratchApp.from(context).repo.activeWithEvents()
                Reminders.sync(
                    context,
                    notes.mapNotNull { n ->
                        n.eventAtUtc?.let { Reminders.EventKey(n.id, it, n.eventAllDay, n.eventZone) }
                    },
                )
            } finally {
                result.finish()
            }
        }
    }
}
