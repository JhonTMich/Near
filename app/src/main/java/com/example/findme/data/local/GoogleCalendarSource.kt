package com.example.findme.data.local

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Instances
import androidx.core.content.ContextCompat
import com.example.findme.domain.model.ScheduleWindow
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset.UTC
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext

internal data class GoogleCalendar(val id: Long, val name: String, val account: String)

internal data class GoogleCalendarEvent(
    val title: String,
    val location: String?,
    val start: Instant,
    val end: Instant,
    val allDay: Boolean,
    val busy: Boolean,
) {
    fun window(zone: ZoneId): ScheduleWindow {
        // Android stores all-day dates at midnight UTC regardless of the user's time zone.
        if (allDay) return ScheduleWindow(
            start.atOffset(UTC).toLocalDate().atStartOfDay(zone),
            end.atOffset(UTC).toLocalDate().atStartOfDay(zone),
        )
        return ScheduleWindow(start.atZone(zone), end.atZone(zone))
    }

    fun occursOn(date: LocalDate, zone: ZoneId): Boolean {
        val window = window(zone)
        val dayStart = date.atStartOfDay(zone)
        val dayEnd = date.plusDays(1).atStartOfDay(zone)
        return window.start < dayEnd && (window.end > dayStart || window.start >= dayStart)
    }
}

/** Reads the copy maintained by Android's Google calendar sync adapter. */
internal class GoogleCalendarSource(private val context: Context) {
    private val resolver = context.contentResolver

    fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    fun changes() = callbackFlow {
        val observer = object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean) {
                trySend(Unit)
            }
        }
        resolver.registerContentObserver(CalendarContract.CONTENT_URI, true, observer)
        trySend(Unit)
        awaitClose { resolver.unregisterContentObserver(observer) }
    }.conflate()

    suspend fun calendars(): List<GoogleCalendar> = withContext(Dispatchers.IO) {
        val projection = arrayOf(Calendars._ID, Calendars.CALENDAR_DISPLAY_NAME, Calendars.ACCOUNT_NAME)
        checkNotNull(resolver.query(
            Calendars.CONTENT_URI,
            projection,
            "${Calendars.ACCOUNT_TYPE} = ? AND ${Calendars.VISIBLE} = 1 AND ${Calendars.SYNC_EVENTS} = 1",
            arrayOf("com.google"),
            "${Calendars.CALENDAR_DISPLAY_NAME} COLLATE NOCASE",
        )).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(GoogleCalendar(cursor.getLong(0), cursor.getString(1).orEmpty(), cursor.getString(2).orEmpty()))
                }
            }
        }
    }

    suspend fun events(
        calendarIds: Set<Long>,
        firstDay: LocalDate,
        until: LocalDate,
        zone: ZoneId,
    ): List<GoogleCalendarEvent> = withContext(Dispatchers.IO) {
        if (calendarIds.isEmpty()) return@withContext emptyList()
        // Include the local time window and UTC dates so all-day events are also returned.
        val from = minOf(firstDay.atStartOfDay(zone).toInstant(), firstDay.atStartOfDay(UTC).toInstant())
        val to = maxOf(until.atStartOfDay(zone).toInstant(), until.atStartOfDay(UTC).toInstant())
        val uri = Instances.CONTENT_URI.buildUpon().apply {
            ContentUris.appendId(this, from.toEpochMilli())
            ContentUris.appendId(this, to.toEpochMilli())
        }.build()
        val projection = arrayOf(
            Instances.TITLE, Instances.EVENT_LOCATION, Instances.BEGIN, Instances.END,
            Instances.ALL_DAY, Instances.STATUS, Instances.AVAILABILITY,
        )
        val placeholders = calendarIds.joinToString { "?" }
        checkNotNull(resolver.query(
            uri,
            projection,
            "${Instances.CALENDAR_ID} IN ($placeholders) AND ${Calendars.ACCOUNT_TYPE} = ?",
            calendarIds.map(Long::toString).plus("com.google").toTypedArray(),
            null,
        )).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    if (cursor.getInt(5) == Instances.STATUS_CANCELED) continue
                    val start = Instant.ofEpochMilli(cursor.getLong(2))
                    val end = Instant.ofEpochMilli(cursor.getLong(3))
                    add(GoogleCalendarEvent(
                        title = cursor.getString(0).orEmpty().ifBlank { "Evento sin título" },
                        location = cursor.getString(1)?.takeIf(String::isNotBlank),
                        start = start,
                        end = maxOf(start, end),
                        allDay = cursor.getInt(4) != 0,
                        busy = cursor.getInt(6) != Instances.AVAILABILITY_FREE,
                    ))
                }
            }
        }
    }
}
