package io.github.jakharamit44.glidedrop

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

actual fun currentTimeMillis(): Long = System.currentTimeMillis()

actual fun platformHourOfDay(): Int = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)

private val transferTimestampFormat = ThreadLocal.withInitial {
    SimpleDateFormat("MMM d, HH:mm", Locale.US)
}

actual fun formatTransferTimestamp(timestampMs: Long): String =
    transferTimestampFormat.get()?.format(Date(timestampMs)).orEmpty()

actual fun startOfLocalDayMillis(nowMs: Long): Long {
    val cal = Calendar.getInstance().apply {
        timeInMillis = nowMs
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }
    return cal.timeInMillis
}
