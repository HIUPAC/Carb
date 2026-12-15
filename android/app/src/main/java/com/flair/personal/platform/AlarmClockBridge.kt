package com.flair.personal.platform

import android.content.Intent
import android.provider.AlarmClock
import java.util.Calendar

object AlarmClockBridge {
    fun setIntent(title: String, hour: Int, minute: Int, days: List<Int> = emptyList()): Intent {
        require(hour in 0..23 && minute in 0..59) { "闹钟时间无效" }
        require(days.all { it in 1..7 }) { "重复日期需在周一至周日之间" }
        require(title.length <= 160) { "闹钟名称太长" }
        return Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_MESSAGE, title.trim())
            putExtra(AlarmClock.EXTRA_HOUR, hour)
            putExtra(AlarmClock.EXTRA_MINUTES, minute)
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            if (days.isNotEmpty()) {
                val calendarDays = days.distinct().map { day ->
                    if (day == 7) Calendar.SUNDAY else day + 1
                }
                putIntegerArrayListExtra(AlarmClock.EXTRA_DAYS, ArrayList(calendarDays))
            }
        }
    }
}
