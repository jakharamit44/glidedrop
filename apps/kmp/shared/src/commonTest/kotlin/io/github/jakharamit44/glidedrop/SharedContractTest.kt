package io.github.jakharamit44.glidedrop

import ds.tokens.DsDarkColors
import ds.tokens.DsLightColors
import ds.tokens.DsMotion
import io.github.jakharamit44.glidedrop.theme.GlideThemeMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class SharedContractTest {

    @Test
    fun middleTruncatePreservesExtensionAndHandlesBoundaries() {
        assertEquals("short.txt", middleTruncateShared("short.txt", 34))
        assertEquals("", middleTruncateShared("", 34))
        val longWithExt = "VeryLongDocumentFileNameForGlideDropTransferTesting2026.pdf"
        val truncated = middleTruncateShared(longWithExt, 28)
        assertTrue(truncated.endsWith(".pdf"), "Expected extension preserved in $truncated")
        assertTrue(truncated.contains("\u2026"), "Expected ellipsis in $truncated")
        assertTrue(truncated.length <= 28, "Expected length <= 28, got ${truncated.length}")
    }

    @Test
    fun timeOfDayGreetingCoversAllHours() {
        assertEquals("Good Morning", timeOfDayGreetingShared(5))
        assertEquals("Good Morning", timeOfDayGreetingShared(11))
        assertEquals("Good Afternoon", timeOfDayGreetingShared(12))
        assertEquals("Good Afternoon", timeOfDayGreetingShared(16))
        assertEquals("Good Evening", timeOfDayGreetingShared(17))
        assertEquals("Good Evening", timeOfDayGreetingShared(21))
        assertEquals("Ready to Share", timeOfDayGreetingShared(23))
        assertEquals("Ready to Share", timeOfDayGreetingShared(2))
    }

    @Test
    fun classifyFileCategoryMatchesAllSupportedTypes() {
        assertEquals("Link", classifyFileCategoryShared("https://example.com", isUrl = true))
        assertEquals("Image", classifyFileCategoryShared("photo.HEIC"))
        assertEquals("Image", classifyFileCategoryShared("screen.png"))
        assertEquals("Video", classifyFileCategoryShared("clip.MKV"))
        assertEquals("Video", classifyFileCategoryShared("movie.mp4"))
        assertEquals("Audio", classifyFileCategoryShared("track.flac"))
        assertEquals("Doc", classifyFileCategoryShared("report.pdf"))
        assertEquals("Doc", classifyFileCategoryShared("data.json"))
        assertEquals("File", classifyFileCategoryShared("archive.zip"))
        assertEquals("File", classifyFileCategoryShared("no_extension"))
    }

    @Test
    fun formatBytesSpeedAndDurationMatchWireUiConventions() {
        assertEquals("0 B", formatBytesShared(0L))
        assertEquals("0 B", formatBytesShared(-50L))
        assertEquals("512 B", formatBytesShared(512L))
        assertEquals("1.5 KB", formatBytesShared(1536L))
        assertEquals("2.0 MB", formatBytesShared(2L * 1024L * 1024L))
        assertEquals("1.50 GB", formatBytesShared((1.5 * 1024.0 * 1024.0 * 1024.0).toLong()))

        assertEquals("0 Mbps", formatSpeedShared(0L))
        assertEquals("800 bps", formatSpeedShared(100L))
        assertEquals("512.0 Kbps", formatSpeedShared(64_000L))
        assertEquals("80.0 Mbps", formatSpeedShared(10_000_000L))
        assertEquals("83.9 Mbps", formatSpeedShared(10L * 1024L * 1024L))
        assertEquals("1.00 Gbps", formatSpeedShared(125_000_000L))

        assertEquals("", formatDurationShared(0L))
        assertEquals("45s", formatDurationShared(45L))
        assertEquals("2m", formatDurationShared(120L))
        assertEquals("2m 15s", formatDurationShared(135L))
        assertEquals("1h 5m", formatDurationShared(3900L))
    }

    @Test
    fun designTokensProvideDistinctDayAndDarkPalettes() {
        assertNotEquals(DsLightColors.surfaceBase, DsDarkColors.surfaceBase)
        assertNotEquals(DsLightColors.surfaceRaised, DsDarkColors.surfaceRaised)
        assertNotEquals(DsLightColors.surfaceContainer, DsDarkColors.surfaceContainer)
        assertNotEquals(DsLightColors.textPrimary, DsDarkColors.textPrimary)
        assertNotEquals(DsLightColors.bgActionPrimary, DsDarkColors.bgActionPrimary)
        assertEquals(0.97f, DsMotion.scalePress)
        assertEquals(0.96f, DsMotion.enterScale)
    }

    @Test
    fun resolveWindowClassMapsCompactMediumAndExpandedBreakpoints() {
        assertEquals(GlideWindowClass.COMPACT, resolveWindowClass(360f))
        assertEquals(GlideWindowClass.COMPACT, resolveWindowClass(599f))
        assertEquals(GlideWindowClass.MEDIUM, resolveWindowClass(600f))
        assertEquals(GlideWindowClass.MEDIUM, resolveWindowClass(839f))
        assertEquals(GlideWindowClass.EXPANDED, resolveWindowClass(840f))
        assertEquals(GlideWindowClass.EXPANDED, resolveWindowClass(1440f))
    }

    @Test
    fun historyDateBucketGroupsTodayYesterdayAndEarlier() {
        val todayStart = 1_700_000_000_000L
        assertEquals("Today", historyDateBucketShared(todayStart, todayStart))
        assertEquals("Today", historyDateBucketShared(todayStart + 3_600_000L, todayStart))
        assertEquals("Yesterday", historyDateBucketShared(todayStart - 1L, todayStart))
        assertEquals("Yesterday", historyDateBucketShared(todayStart - 86_400_000L, todayStart))
        assertEquals("Earlier", historyDateBucketShared(todayStart - 86_400_001L, todayStart))
    }

    @Test
    fun themeModeParsesLegacyAndStandardKeys() {
        assertEquals(GlideThemeMode.LIGHT, GlideThemeMode.fromKey("light"))
        assertEquals(GlideThemeMode.LIGHT, GlideThemeMode.fromKey("DAY"))
        assertEquals(GlideThemeMode.DARK, GlideThemeMode.fromKey("dark"))
        assertEquals(GlideThemeMode.DARK, GlideThemeMode.fromKey("night"))
        assertEquals(GlideThemeMode.SYSTEM, GlideThemeMode.fromKey("system"))
        assertEquals(GlideThemeMode.SYSTEM, GlideThemeMode.fromKey("unknown"))
    }
}
