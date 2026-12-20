package io.github.jakharamit44.glidedrop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import platform.Foundation.NSCalendar
import platform.Foundation.NSCalendarUnitHour
import platform.Foundation.NSDate
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSLocale
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.Foundation.timeIntervalSince1970
import platform.UIKit.UIAccessibilityIsReduceMotionEnabled
import platform.UIKit.UIAccessibilityReduceMotionStatusDidChangeNotification

actual fun currentTimeMillis(): Long = (NSDate().timeIntervalSince1970 * 1000.0).toLong()

actual fun platformHourOfDay(): Int =
    NSCalendar.currentCalendar.component(NSCalendarUnitHour, fromDate = NSDate()).toInt()

private val iosDateFormatter: NSDateFormatter by lazy {
    NSDateFormatter().apply {
        locale = NSLocale(localeIdentifier = "en_US_POSIX")
        dateFormat = "MMM d, HH:mm"
    }
}

actual fun formatTransferTimestamp(timestampMs: Long): String {
    val date = NSDate.dateWithTimeIntervalSince1970(timestampMs.toDouble() / 1000.0)
    return iosDateFormatter.stringFromDate(date)
}

actual fun startOfLocalDayMillis(nowMs: Long): Long {
    val date = NSDate.dateWithTimeIntervalSince1970(nowMs.toDouble() / 1000.0)
    val startOfDay = NSCalendar.currentCalendar.startOfDayForDate(date)
    return (startOfDay.timeIntervalSince1970 * 1000.0).toLong()
}

@Composable
actual fun rememberPlatformAnimatorsEnabled(): Boolean {
    var enabled by remember { mutableStateOf(!UIAccessibilityIsReduceMotionEnabled()) }
    DisposableEffect(Unit) {
        val observer = NSNotificationCenter.defaultCenter.addObserverForName(
            name = UIAccessibilityReduceMotionStatusDidChangeNotification,
            `object` = null,
            queue = NSOperationQueue.mainQueue
        ) { _ ->
            enabled = !UIAccessibilityIsReduceMotionEnabled()
        }
        onDispose {
            NSNotificationCenter.defaultCenter.removeObserver(observer)
        }
    }
    return enabled
}
