package com.ultron.app

import android.content.Context
import android.content.Intent
import android.provider.AlarmClock
import android.provider.CalendarContract
import java.util.Calendar

/**
 * 12. MeetingManager - alarm/reminder and calendar intent helper.
 */
class MeetingManager(private val context: Context) {

    fun setAlarm(hour: Int, minute: Int, message: String = "Ultron reminder"): String {
        val h = hour.coerceIn(0, 23)
        val m = minute.coerceIn(0, 59)
        return try {
            val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                putExtra(AlarmClock.EXTRA_HOUR, h)
                putExtra(AlarmClock.EXTRA_MINUTES, m)
                putExtra(AlarmClock.EXTRA_MESSAGE, message)
                putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            "Alarm set: %02d:%02d - %s".format(h, m, message)
        } catch (e: Exception) {
            "Alarm set nahi hua: ${e.message}"
        }
    }

    fun setTimer(seconds: Int, message: String = "Ultron timer"): String {
        val s = seconds.coerceAtLeast(1)
        return try {
            val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
                putExtra(AlarmClock.EXTRA_LENGTH, s)
                putExtra(AlarmClock.EXTRA_MESSAGE, message)
                putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            "Timer set: ${s}s - $message"
        } catch (e: Exception) {
            "Timer set nahi hua: ${e.message}"
        }
    }

    fun openCalendarInsert(
        title: String,
        description: String = "",
        location: String = "",
        beginTimeMillis: Long? = null,
        endTimeMillis: Long? = null
    ): String {
        return try {
            val begin = beginTimeMillis ?: (System.currentTimeMillis() + 60 * 60 * 1000)
            val end = endTimeMillis ?: (begin + 30 * 60 * 1000)
            val intent = Intent(Intent.ACTION_INSERT).apply {
                data = CalendarContract.Events.CONTENT_URI
                putExtra(CalendarContract.Events.TITLE, title)
                putExtra(CalendarContract.Events.DESCRIPTION, description)
                putExtra(CalendarContract.Events.EVENT_LOCATION, location)
                putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, begin)
                putExtra(CalendarContract.EXTRA_EVENT_END_TIME, end)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            "Calendar event screen opened: $title"
        } catch (e: Exception) {
            "Calendar open nahi hua: ${e.message}"
        }
    }

    /** Quick helper: parse "HH:mm" into today/future millis. */
    fun nextTimeMillis(hour: Int, minute: Int): Long {
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hour.coerceIn(0, 23))
            set(Calendar.MINUTE, minute.coerceIn(0, 59))
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (timeInMillis <= System.currentTimeMillis()) add(Calendar.DAY_OF_YEAR, 1)
        }
        return cal.timeInMillis
    }
}
