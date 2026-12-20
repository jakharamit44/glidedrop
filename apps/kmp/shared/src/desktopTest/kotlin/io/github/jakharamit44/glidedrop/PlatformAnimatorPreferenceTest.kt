package io.github.jakharamit44.glidedrop

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlatformAnimatorPreferenceTest {
    @Test
    fun desktopDetectsReducedMotionAcrossPlatforms() {
        assertFalse(detectDesktopAnimatorsEnabled(osName = "Mac OS X", envProvider = { null }, commandRunner = { "1\n" }))
        assertTrue(detectDesktopAnimatorsEnabled(osName = "Mac OS X", envProvider = { null }, commandRunner = { "0\n" }))
        assertFalse(detectDesktopAnimatorsEnabled(osName = "Windows 11", envProvider = { null }, commandRunner = { "ClientAreaAnimation    REG_DWORD    0x0" }))
        assertTrue(detectDesktopAnimatorsEnabled(osName = "Windows 11", envProvider = { null }, commandRunner = { "ClientAreaAnimation    REG_DWORD    0x1" }))
        assertFalse(detectDesktopAnimatorsEnabled(osName = "Linux", envProvider = { null }, commandRunner = { "false\n" }))
        assertTrue(detectDesktopAnimatorsEnabled(osName = "Linux", envProvider = { null }, commandRunner = { "true\n" }))
        assertTrue(detectDesktopAnimatorsEnabled(osName = "Linux", envProvider = { null }, commandRunner = { null }))
    }

    @Test
    fun middleTruncateDoesNotSplitUtf16SurrogatePairs() {
        val input = "\uD83D\uDD25".repeat(20) + ".pdf"
        val truncated = middleTruncateShared(input, maxChars = 16)
        for (i in truncated.indices) {
            val ch = truncated[i]
            if (ch.isHighSurrogate()) {
                assertTrue(i + 1 < truncated.length && truncated[i + 1].isLowSurrogate(), "unpaired high surrogate at $i")
            } else if (ch.isLowSurrogate()) {
                assertTrue(i > 0 && truncated[i - 1].isHighSurrogate(), "unpaired low surrogate at $i")
            }
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun desktopComposableResolvesPlatformPreference() = runComposeUiTest {
        var animatorsEnabled: Boolean? = null
        setContent {
            animatorsEnabled = rememberPlatformAnimatorsEnabled()
        }

        assertEquals(detectDesktopAnimatorsEnabled(), animatorsEnabled)
    }
}
