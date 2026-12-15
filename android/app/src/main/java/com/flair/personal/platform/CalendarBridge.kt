package com.flair.personal.platform

import android.Manifest
import android.content.ContentProviderOperation
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Reminders
import java.io.IOException
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class WritableCalendar(val id: Long, val name: String, val accountName: String)

data class CalendarEntry(
    val operationId: String,
    val calendarId: Long,
    val eventId: Long,
    val reminderId: Long,
    val title: String,
    val description: String,
    val startsAt: Instant,
    val endsAt: Instant,
    val zone: ZoneId,
    val minutesBefore: Int
)

class CalendarBridge(context: Context) {
    private val app = context.applicationContext
    private val resolver: ContentResolver = app.contentResolver
    private val writes = Mutex()

    fun canRead() = app.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED
    fun canWrite() = app.checkSelfPermission(Manifest.permission.WRITE_CALENDAR) == PackageManager.PERMISSION_GRANTED

    suspend fun writableCalendars(): List<WritableCalendar> = withContext(Dispatchers.IO) {
        check(canRead()) { "需要日历读取权限" }
        calendars().map { it.calendar }
    }

    suspend fun create(
        operationId: String,
        calendarId: Long,
        title: String,
        description: String,
        startsAt: Instant,
        endsAt: Instant,
        zone: ZoneId,
        minutesBefore: Int
    ): CalendarEntry = writes.withLock {
        withContext(Dispatchers.IO) {
            ensurePermissions()
            validateEvent(title, description, startsAt, endsAt, minutesBefore)
            val marker = operationMarker(operationId)
            // The provider and the Flair database cannot share a transaction.
            // The marker lets a retry recover a committed event after process death.
            val prior = findByMarker(marker)
            if (prior != null) {
                val reminder = reminders(prior.eventId).firstOrNull { it.minutes == minutesBefore }
                if (reminder != null) return@withContext prior.entry(operationId, reminder)
                val supported = calendarForWrite(prior.calendarId)
                val existingReminders = reminderCount(prior.eventId)
                check(existingReminders < supported.maxReminders) { "该日历的提醒数量已达上限" }
                val uri = resolver.insert(Reminders.CONTENT_URI, reminderValues(prior.eventId, minutesBefore))
                    ?: throw IOException("日历事件已保存，提醒写入失败")
                val id = ContentUris.parseId(uri)
                val inserted = reminders(prior.eventId).singleOrNull { it.id == id && it.minutes == minutesBefore }
                    ?: throw IOException("日历事件已保存，提醒回读失败")
                return@withContext prior.entry(operationId, inserted)
            }
            calendarForWrite(calendarId)
            val event = eventValues(title, description, startsAt, endsAt, zone, marker).apply {
                put(Events.CALENDAR_ID, calendarId)
            }
            val operations = arrayListOf(
                ContentProviderOperation.newInsert(Events.CONTENT_URI).withValues(event).build(),
                ContentProviderOperation.newInsert(Reminders.CONTENT_URI)
                    .withValues(reminderValues(null, minutesBefore))
                    .withValueBackReference(Reminders.EVENT_ID, 0)
                    .build()
            )
            val result = resolver.applyBatch(CalendarContract.AUTHORITY, operations)
            val eventId = ContentUris.parseId(result[0].uri ?: throw IOException("日历未返回事件 ID"))
            val reminderId = ContentUris.parseId(result[1].uri ?: throw IOException("日历未返回提醒 ID"))
            verifiedEntry(operationId, eventId, calendarId, marker, reminderId, minutesBefore)
        }
    }

    suspend fun update(
        entry: CalendarEntry,
        title: String,
        description: String,
        startsAt: Instant,
        endsAt: Instant,
        zone: ZoneId,
        minutesBefore: Int
    ): CalendarEntry = writes.withLock {
        withContext(Dispatchers.IO) {
            ensurePermissions()
            validateEvent(title, description, startsAt, endsAt, minutesBefore)
            val marker = operationMarker(entry.operationId)
            check(findOwned(entry, marker) != null) { "找不到这条 Carb 日历事件" }
            val writable = calendarForWrite(entry.calendarId)
            val existing = reminders(entry.eventId)
            val ownedReminder = existing.firstOrNull { it.id == entry.reminderId }
                ?: existing.singleOrNull { it.minutes == minutesBefore }
            val reminderOperation = if (ownedReminder == null) {
                check(reminderCount(entry.eventId) < writable.maxReminders) { "该日历的提醒数量已达上限" }
                ContentProviderOperation.newInsert(Reminders.CONTENT_URI)
                    .withValues(reminderValues(entry.eventId, minutesBefore))
            } else {
                ContentProviderOperation.newUpdate(ContentUris.withAppendedId(Reminders.CONTENT_URI, ownedReminder.id))
                    .withValues(reminderValues(null, minutesBefore))
                    .withExpectedCount(1)
            }
            val result = resolver.applyBatch(CalendarContract.AUTHORITY, arrayListOf(
                ContentProviderOperation.newUpdate(Events.CONTENT_URI)
                    .withSelection("${Events._ID} = ? AND ${ownedSelection()}", arrayOf(entry.eventId.toString()) + ownedArgs(entry.calendarId, marker))
                    .withValues(eventValues(title, description, startsAt, endsAt, zone, marker))
                    .withExpectedCount(1)
                    .build(),
                reminderOperation.build()
            ))
            val reminderId = if (ownedReminder != null) ownedReminder.id else {
                ContentUris.parseId(result[1].uri ?: throw IOException("日历未返回提醒 ID"))
            }
            verifiedEntry(entry.operationId, entry.eventId, entry.calendarId, marker, reminderId, minutesBefore)
        }
    }

    suspend fun cancel(entry: CalendarEntry): Boolean = writes.withLock {
        withContext(Dispatchers.IO) {
            ensurePermissions()
            val marker = operationMarker(entry.operationId)
            if (findOwned(entry, marker) != null) {
                resolver.delete(
                    Events.CONTENT_URI,
                    "${Events._ID} = ? AND ${ownedSelection()}",
                    arrayOf(entry.eventId.toString()) + ownedArgs(entry.calendarId, marker)
                )
            }
            // A missing row is a successful retry. An active row with the
            // marker removed or the operation on a different row is ambiguous.
            !eventStillActive(entry.eventId) && findByMarker(marker) == null
        }
    }

    suspend fun find(entry: CalendarEntry): CalendarEntry? = withContext(Dispatchers.IO) {
        check(canRead()) { "需要日历读取权限" }
        val event = findOwned(entry, operationMarker(entry.operationId)) ?: return@withContext null
        val reminder = reminders(event.eventId).firstOrNull { it.id == entry.reminderId } ?: return@withContext null
        event.entry(entry.operationId, reminder)
    }

    fun insertIntent(title: String, description: String, startsAt: Instant, endsAt: Instant): Intent {
        validateEvent(title, description, startsAt, endsAt, 0)
        return Intent(Intent.ACTION_INSERT, Events.CONTENT_URI).apply {
            putExtra(Events.TITLE, title)
            putExtra(Events.DESCRIPTION, description)
            putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startsAt.toEpochMilli())
            putExtra(CalendarContract.EXTRA_EVENT_END_TIME, endsAt.toEpochMilli())
        }
    }

    private fun ensurePermissions() {
        check(canRead() && canWrite()) { "需要日历读取和写入权限" }
    }

    private fun validateEvent(title: String, description: String, startsAt: Instant, endsAt: Instant, minutes: Int) {
        require(title.isNotBlank() && title.length <= 160) { "日历标题应为 1 至 160 字" }
        require(description.length <= 8_000) { "日历说明过长" }
        require(endsAt > startsAt) { "结束时间必须晚于开始时间" }
        require(minutes in 0..10_080) { "提醒提前时间需在 0 分钟至 7 天之间" }
    }

    private data class CalendarOptions(val calendar: WritableCalendar, val maxReminders: Int)

    private fun calendars(): List<CalendarOptions> {
        val columns = arrayOf(
            Calendars._ID, Calendars.CALENDAR_DISPLAY_NAME, Calendars.ACCOUNT_NAME,
            Calendars.ALLOWED_REMINDERS, Calendars.MAX_REMINDERS
        )
        return resolver.query(
            Calendars.CONTENT_URI, columns,
            "${Calendars.VISIBLE} = 1 AND ${Calendars.CALENDAR_ACCESS_LEVEL} >= ?",
            arrayOf(Calendars.CAL_ACCESS_CONTRIBUTOR.toString()), Calendars.CALENDAR_DISPLAY_NAME
        )?.use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val methods = cursor.getString(3)
                    val max = if (cursor.isNull(4) || cursor.getInt(4) < 0) Int.MAX_VALUE else cursor.getInt(4)
                    val supportsAlert = methods.isNullOrBlank() ||
                        methods.split(',').any { it.trim().toIntOrNull() == Reminders.METHOD_ALERT }
                    if (supportsAlert && max > 0) {
                        val account = cursor.getString(2).orEmpty()
                        val name = cursor.getString(1).orEmpty().ifBlank { account.ifBlank { "日历" } }
                        add(CalendarOptions(WritableCalendar(cursor.getLong(0), name, account), max))
                    }
                }
            }
        } ?: throw IOException("无法读取系统日历")
    }

    private fun calendarForWrite(id: Long): CalendarOptions = calendars().firstOrNull { it.calendar.id == id }
        ?: throw IllegalArgumentException("所选日历不可写入提醒，请重新选择")

    private data class Event(
        val calendarId: Long,
        val eventId: Long,
        val title: String,
        val description: String,
        val startsAt: Instant,
        val endsAt: Instant,
        val zone: ZoneId
    ) {
        fun entry(operationId: String, reminder: Reminder) = CalendarEntry(
            operationId, calendarId, eventId, reminder.id, title, description, startsAt, endsAt, zone, reminder.minutes
        )
    }

    private data class Reminder(val id: Long, val minutes: Int)

    private fun findByMarker(marker: String): Event? = queryEvent(
        null, "${Events.DELETED} = 0 AND ${Events.DESCRIPTION} LIKE ?",
        arrayOf("%$marker"), marker
    )

    private fun findOwned(entry: CalendarEntry, marker: String): Event? =
        queryEvent(entry.eventId, ownedSelection(), ownedArgs(entry.calendarId, marker), marker)

    private fun eventStillActive(id: Long): Boolean {
        val uri = ContentUris.withAppendedId(Events.CONTENT_URI, id)
        val active = resolver.query(uri, arrayOf(Events.DELETED), null, null, null)
            ?: throw IOException("无法核对系统日历事件")
        return active.use { cursor -> cursor.moveToFirst() && cursor.getInt(0) == 0 }
    }

    private fun queryEvent(id: Long?, selection: String, args: Array<String>, marker: String): Event? {
        val uri = if (id == null) Events.CONTENT_URI else ContentUris.withAppendedId(Events.CONTENT_URI, id)
        val columns = arrayOf(
            Events.CALENDAR_ID, Events._ID, Events.TITLE, Events.DESCRIPTION,
            Events.DTSTART, Events.DTEND, Events.EVENT_TIMEZONE
        )
        val result = resolver.query(uri, columns, selection, args, null)
            ?: throw IOException("无法读取日历事件")
        return result.use { cursor ->
            var event: Event? = null
            while (cursor.moveToNext()) {
                val tagged = cursor.getString(3).orEmpty()
                if (!tagged.endsWith(marker)) continue
                check(event == null) { "检测到重复日历记录，请先在日历中核对" }
                event = Event(
                    cursor.getLong(0), cursor.getLong(1), cursor.getString(2).orEmpty(),
                    tagged.removeSuffix(marker).trimEnd(), Instant.ofEpochMilli(cursor.getLong(4)),
                    Instant.ofEpochMilli(cursor.getLong(5)), ZoneId.of(cursor.getString(6) ?: "UTC")
                )
            }
            event
        }
    }

    private fun reminders(eventId: Long): List<Reminder> = resolver.query(
        Reminders.CONTENT_URI, arrayOf(Reminders._ID, Reminders.MINUTES),
        "${Reminders.EVENT_ID} = ? AND ${Reminders.METHOD} = ?",
        arrayOf(eventId.toString(), Reminders.METHOD_ALERT.toString()), null
    )?.use { cursor ->
        buildList { while (cursor.moveToNext()) add(Reminder(cursor.getLong(0), cursor.getInt(1))) }
    } ?: throw IOException("无法读取日历提醒")

    private fun reminderCount(eventId: Long): Int = resolver.query(
        Reminders.CONTENT_URI, arrayOf(Reminders._ID), "${Reminders.EVENT_ID} = ?", arrayOf(eventId.toString()), null
    )?.use { it.count } ?: throw IOException("无法读取日历提醒")

    private fun verifiedEntry(
        operationId: String, eventId: Long, calendarId: Long, marker: String, reminderId: Long, minutes: Int
    ): CalendarEntry {
        val event = queryEvent(eventId, ownedSelection(), ownedArgs(calendarId, marker), marker)
            ?: throw IOException("日历事件回读失败")
        val reminder = reminders(eventId).firstOrNull { it.id == reminderId && it.minutes == minutes }
            ?: throw IOException("日历事件已保存，提醒回读失败")
        return event.entry(operationId, reminder)
    }

    private fun eventValues(
        title: String, description: String, start: Instant, end: Instant, zone: ZoneId, marker: String
    ) = ContentValues().apply {
        put(Events.TITLE, title.trim())
        put(Events.DESCRIPTION, listOf(description.trim(), marker).filter(String::isNotBlank).joinToString("\n\n"))
        put(Events.DTSTART, start.toEpochMilli())
        put(Events.DTEND, end.toEpochMilli())
        put(Events.EVENT_TIMEZONE, zone.id)
        put(Events.EVENT_END_TIMEZONE, zone.id)
        put(Events.ALL_DAY, 0)
    }

    private fun reminderValues(eventId: Long?, minutes: Int) = ContentValues().apply {
        if (eventId != null) put(Reminders.EVENT_ID, eventId)
        put(Reminders.MINUTES, minutes)
        put(Reminders.METHOD, Reminders.METHOD_ALERT)
    }

    private fun ownedSelection() = "${Events.DELETED} = 0 AND ${Events.CALENDAR_ID} = ? AND ${Events.DESCRIPTION} LIKE ?"
    private fun ownedArgs(calendarId: Long, marker: String) = arrayOf(calendarId.toString(), "%$marker")

    private fun operationMarker(id: String): String {
        require(id.isNotBlank() && id.length <= 256) { "操作 ID 无效" }
        val fingerprint = MessageDigest.getInstance("SHA-256").digest(id.toByteArray(Charsets.UTF_8))
            .take(16).joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
        return "[Flair:$fingerprint]"
    }
}
