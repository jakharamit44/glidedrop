package io.github.jakharamit44.glidedrop

import androidx.compose.runtime.Composable
import platform.Foundation.NSCalendar
import platform.Foundation.NSCalendarUnitHour
import platform.Foundation.NSDate
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSLocale
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.Foundation.timeIntervalSince1970

actual fun currentTimeMillis(): Long = (NSDate().timeIntervalSince1970 * 1000.0).toLong()

actual fun platformHourOfDay(): Int =
    NSCalendar.currentCalendar.component(NSCalendarUnitHour, fromDate = NSDate()).toInt()

actual fun formatTransferTimestamp(timestampMs: Long): String {
    val formatter = NSDateFormatter().apply {
        locale = NSLocale(localeIdentifier = "en_US_POSIX")
        dateFormat = "MMM d, HH:mm"
    }
    val date = NSDate.dateWithTimeIntervalSince1970(timestampMs.toDouble() / 1000.0)
    return formatter.stringFromDate(date)
}

@Composable
actual fun rememberPlatformAnimatorsEnabled(): Boolean = true
