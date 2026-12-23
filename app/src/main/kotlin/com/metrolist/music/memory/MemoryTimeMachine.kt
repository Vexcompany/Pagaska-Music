/**
 * Pagaska Music Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.memory

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.datastore.preferences.core.edit
import com.metrolist.music.App
import com.metrolist.music.MainActivity
import com.metrolist.music.R
import com.metrolist.music.constants.MemoryLastNotifiedDayKey
import com.metrolist.music.constants.MemoryNotificationKey
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.EventWithSong
import com.metrolist.music.profile.LocalProfile
import com.metrolist.music.utils.PagaskaNotificationSound
import com.metrolist.music.utils.dataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import timber.log.Timber
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Which past day a memory came from, so the copy can stay honest. */
enum class MemoryKind {
    LAST_YEAR,
    LAST_MONTH,
}

/**
 * One day of listening history worth remembering: the calendar day, how far
 * back it is, and its songs in the order they were played (one entry per
 * song, first play wins, so the queue feels like that day and not a loop).
 */
data class MemoryDay(
    val date: LocalDate,
    val kind: MemoryKind,
    val events: List<EventWithSong>,
) {
    /** The song that got the most listening time that day. */
    val topEvent: EventWithSong
        get() = events.maxByOrNull { it.event.playTime } ?: events.first()
}

/**
 * Mesin Waktu Suara: "on this day" listening memories, entirely local.
 *
 * Once a day in the morning a plain inexact [AlarmManager] alarm (the same
 * mechanism the music alarm already uses, no new dependency and no exact
 * alarm permission) checks the local `event` history for this calendar date
 * last year, falling back to last month when last year is empty. Only when
 * that day actually has songs does it post one notification, Google Photos
 * style, with the day's top song cover. Tapping opens the memory screen,
 * which plays that day back as a queue.
 *
 * Privacy: everything reads the on-device history database. Nothing leaves
 * the phone except the cover image request the app already makes for that
 * song's artwork, and only to draw the notification.
 */
object MemoryTimeMachine {
    const val ACTION_MEMORY_CHECK = "com.metrolist.music.action.MEMORY_CHECK"
    const val ACTION_OPEN_MEMORY = "com.metrolist.music.action.OPEN_MEMORY"
    const val EXTRA_MEMORY_EPOCH_DAY = "memory_epoch_day"

    private const val CHANNEL_ID = "pagaska_memory"
    private const val NOTIFICATION_ID = 4711
    private const val REQUEST_CODE = 4711
    private const val CHECK_HOUR = 9

    /** Catch-up checks only run before this hour (quiet evenings). */
    private const val CATCH_UP_UNTIL_HOUR = 21

    /** A play shorter than this is a skip, not a memory. */
    private const val MIN_PLAY_TIME_MS = 15_000L

    /**
     * Finds today's memory, if any: same date last year first, then same
     * date last month. Returns null when neither day has real listening.
     */
    suspend fun findMemory(
        database: MusicDatabase,
        today: LocalDate = LocalDate.now(),
    ): MemoryDay? {
        val candidates =
            listOf(
                today.minusYears(1) to MemoryKind.LAST_YEAR,
                today.minusMonths(1) to MemoryKind.LAST_MONTH,
            )
        for ((date, kind) in candidates) {
            val events =
                database
                    .eventsInRange(
                        fromTimeStamp = date.atStartOfDay().minusSeconds(1),
                        toTimeStamp = date.plusDays(1).atStartOfDay().minusSeconds(1),
                    ).first()
                    .filter { it.event.playTime >= MIN_PLAY_TIME_MS }
                    .distinctBy { it.song.id }
            if (events.isNotEmpty()) {
                return MemoryDay(date = date, kind = kind, events = events)
            }
        }
        return null
    }

    /** Loads the memory for one specific past day (notification tap). */
    suspend fun loadMemoryDay(
        database: MusicDatabase,
        date: LocalDate,
    ): MemoryDay? {
        val events =
            database
                .eventsInRange(
                    fromTimeStamp = date.atStartOfDay().minusSeconds(1),
                    toTimeStamp = date.plusDays(1).atStartOfDay().minusSeconds(1),
                ).first()
                .filter { it.event.playTime >= MIN_PLAY_TIME_MS }
                .distinctBy { it.song.id }
        if (events.isEmpty()) return null
        val today = LocalDate.now()
        val kind =
            if (date == today.minusMonths(1) && date != today.minusYears(1)) {
                MemoryKind.LAST_MONTH
            } else {
                MemoryKind.LAST_YEAR
            }
        return MemoryDay(date = date, kind = kind, events = events)
    }

    /**
     * (Re)schedules the daily morning check, or cancels it when the user
     * turned memories off. Safe to call on every app start and after boot:
     * the same PendingIntent is replaced, never stacked.
     */
    suspend fun scheduleFromPreferences(context: Context) {
        val enabled =
            runCatching {
                context.dataStore.data.first()[MemoryNotificationKey] ?: true
            }.getOrDefault(true)
        if (enabled) {
            // Catch-up: if the app is first opened (or the phone rebooted)
            // after this morning's check time and today has not been
            // checked yet, check now instead of silently skipping today.
            // runDailyCheck still posts at most once per day, and the
            // evening cutoff keeps a late first open from becoming a
            // night-time notification.
            val now = LocalDateTime.now()
            if (now.hour >= CHECK_HOUR && now.hour < CATCH_UP_UNTIL_HOUR) {
                runCatching { runDailyCheck(context) }
                    .onFailure { Timber.tag("Memory").w(it, "Memory catch-up failed") }
            }
            scheduleNextCheck(context)
        } else {
            cancel(context)
        }
    }

    fun scheduleNextCheck(context: Context) {
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return
        val triggerAt = nextCheckMillis()
        runCatching {
            // Inexact on purpose: a memory is not an alarm clock, and this
            // needs no SCHEDULE_EXACT_ALARM permission. Doze may batch it a
            // little later in the morning, which is fine.
            alarmManager.setAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                triggerAt,
                checkPendingIntent(context),
            )
        }.onFailure { Timber.tag("Memory").w(it, "Could not schedule memory check") }
    }

    fun cancel(context: Context) {
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return
        runCatching { alarmManager.cancel(checkPendingIntent(context)) }
    }

    private fun checkPendingIntent(context: Context): PendingIntent {
        val intent =
            Intent(context, MemoryReceiver::class.java).setAction(ACTION_MEMORY_CHECK)
        return PendingIntent.getBroadcast(
            context,
            REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun nextCheckMillis(now: LocalDateTime = LocalDateTime.now()): Long {
        var next = now.toLocalDate().atTime(CHECK_HOUR, 0)
        if (!next.isAfter(now)) {
            next = next.plusDays(1)
        }
        return next.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    }

    /**
     * The daily check itself. Posts at most one notification per calendar
     * day (guarded by [MemoryLastNotifiedDayKey], so a reschedule, reboot,
     * or clock change can never double-post), and only when a memory day
     * with songs exists. Without notification permission it stays silent
     * and the in-app memory screen keeps working.
     */
    suspend fun runDailyCheck(context: Context) {
        val preferences = runCatching { context.dataStore.data.first() }.getOrNull() ?: return
        if (preferences[MemoryNotificationKey] == false) return

        val today = LocalDate.now()
        if (preferences[MemoryLastNotifiedDayKey] == today.toEpochDay()) return

        // Permission first, before marking anything: if notifications are
        // not allowed yet this morning but the user grants them later
        // today, the catch-up check must still be able to post.
        if (!canPostNotifications(context)) return

        // MusicDatabase is a Hilt singleton held by App; there is no
        // newInstance factory. Reuse that instance instead of opening a
        // second Room database from the receiver.
        val database = (context.applicationContext as? App)?.database ?: return
        val lookup = runCatching { findMemory(database, today) }
        if (lookup.isFailure) return // transient failure: retry on catch-up
        val memory = lookup.getOrNull()
        if (memory == null) {
            // No memory today is a final answer for today (history for
            // past days does not change), so mark the day checked to
            // keep catch-up from rescanning on every app start.
            markChecked(context, today)
            return
        }

        // Mark only after the notification actually posted, so a failed
        // post can be retried by a later catch-up the same day. The
        // once-per-day guard above still prevents any double post.
        if (postNotification(context, memory)) {
            markChecked(context, today)
        }
    }

    private fun canPostNotifications(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
    }

    private suspend fun markChecked(context: Context, today: LocalDate) {
        runCatching {
            context.dataStore.edit { it[MemoryLastNotifiedDayKey] = today.toEpochDay() }
        }
    }

    /** Returns true only when the notification was handed to the system. */
    private fun postNotification(
        context: Context,
        memory: MemoryDay,
    ): Boolean {
        val notificationManager =
            context.getSystemService(NotificationManager::class.java) ?: return false
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel =
                NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.memory_channel_name),
                    NotificationManager.IMPORTANCE_DEFAULT,
                ).apply {
                    description = context.getString(R.string.memory_channel_desc)
                    PagaskaNotificationSound.applyTo(this, context)
                }
            notificationManager.createNotificationChannel(channel)
        }

        val topSong = memory.topEvent.song
        val artists = topSong.orderedArtists.joinToString(", ") { it.name }
        val dateLabel =
            memory.date.format(
                DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.getDefault()),
            )
        // Personal greeting when the owner set a local profile name;
        // the plain title otherwise. This notification is local;
        // the name only leaves the phone via the consented server
        // profile for Listen Together (see LocalProfile).
        val profileName = LocalProfile.nameOrNull(context)
        val title =
            if (profileName != null) {
                context.getString(
                    if (memory.kind == MemoryKind.LAST_YEAR) {
                        R.string.memory_notification_title_year_named
                    } else {
                        R.string.memory_notification_title_month_named
                    },
                    profileName,
                )
            } else {
                context.getString(
                    if (memory.kind == MemoryKind.LAST_YEAR) {
                        R.string.memory_notification_title_year
                    } else {
                        R.string.memory_notification_title_month
                    },
                )
            }
        val body =
            context.getString(
                R.string.memory_notification_body,
                topSong.title,
                artists,
                dateLabel,
            )

        val openIntent =
            Intent(context, MainActivity::class.java)
                .setAction(ACTION_OPEN_MEMORY)
                .putExtra(EXTRA_MEMORY_EPOCH_DAY, memory.date.toEpochDay())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val contentIntent =
            PendingIntent.getActivity(
                context,
                REQUEST_CODE,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

        val builder =
            NotificationCompat
                .Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.small_icon)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setContentIntent(contentIntent)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)

        val coverUrl = topSong.thumbnailUrl
        if (!coverUrl.isNullOrBlank()) {
            downloadBitmap(coverUrl)?.let { cover ->
                builder.setLargeIcon(cover)
                builder.setStyle(
                    NotificationCompat
                        .BigPictureStyle()
                        .bigPicture(cover)
                        .bigLargeIcon(null as Bitmap?)
                        .setSummaryText(body),
                )
            }
        }

        return runCatching {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, builder.build())
            true
        }.onFailure {
            Timber.tag("Memory").w(it, "Could not post memory notification")
        }.getOrDefault(false)
    }

    /** Best-effort cover download with short timeouts; null on any failure. */
    private fun downloadBitmap(url: String): Bitmap? =
        runCatching {
            val connection = URL(url).openConnection() as HttpURLConnection
            connection.connectTimeout = 5_000
            connection.readTimeout = 5_000
            connection.inputStream.use { BitmapFactory.decodeStream(it) }
        }.getOrNull()
}

/** Receives the daily memory check alarm and re-arms tomorrow's check. */
class MemoryReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent?,
    ) {
        if (intent?.action != MemoryTimeMachine.ACTION_MEMORY_CHECK) return
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                MemoryTimeMachine.runDailyCheck(context)
            } catch (e: Exception) {
                Timber.tag("Memory").w(e, "Memory check failed")
            } finally {
                // Always re-arm, even when today had no memory, so tomorrow
                // still gets its one check. scheduleFromPreferences also
                // respects the on/off setting.
                runCatching { MemoryTimeMachine.scheduleFromPreferences(context) }
                pendingResult.finish()
            }
        }
    }
}
