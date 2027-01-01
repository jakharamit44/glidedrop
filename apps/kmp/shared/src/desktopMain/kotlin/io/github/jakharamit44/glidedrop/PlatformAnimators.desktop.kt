package io.github.jakharamit44.glidedrop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import java.util.Locale
import java.util.concurrent.TimeUnit

internal fun parseDesktopReducedMotionOutput(osName: String, output: String?): Boolean {
    val trimmed = output?.trim()?.lowercase(Locale.US) ?: return false
    if (trimmed.isEmpty()) return false
    val os = osName.lowercase(Locale.US)
    return when {
        os.contains("mac") -> trimmed == "1" || trimmed == "true" || trimmed == "yes"
        os.contains("win") -> {
            // Windows ClientAreaAnimation REG_DWORD: 0x0 means animations disabled.
            Regex("""0x0+\b""").containsMatchIn(trimmed) || trimmed.endsWith(" 0") || trimmed == "0"
        }
        else -> {
            // GNOME org.gnome.desktop.interface enable-animations: false means reduced motion.
            trimmed == "false" || trimmed == "0"
        }
    }
}

internal fun detectDesktopAnimatorsEnabled(
    osName: String = System.getProperty("os.name").orEmpty(),
    envProvider: (String) -> String? = System::getenv,
    commandRunner: (List<String>) -> String? = ::runDesktopPreferenceCommand
): Boolean {
    val gtkEnv = envProvider("GTK_ENABLE_ANIMATIONS")?.trim()?.lowercase(Locale.US)
    if (gtkEnv == "0" || gtkEnv == "false") return false
    if (gtkEnv == "1" || gtkEnv == "true") return true

    val os = osName.lowercase(Locale.US)
    val cmd = when {
        os.contains("mac") -> listOf("defaults", "read", "com.apple.universalaccess", "reduceMotion")
        os.contains("win") -> listOf("reg", "query", "HKCU\\Control Panel\\Desktop", "/v", "ClientAreaAnimation")
        else -> listOf("gsettings", "get", "org.gnome.desktop.interface", "enable-animations")
    }
    val output = runCatching { commandRunner(cmd) }.getOrNull()
    return !parseDesktopReducedMotionOutput(osName, output)
}

private fun runDesktopPreferenceCommand(command: List<String>): String? {
    val process = ProcessBuilder(command)
        .redirectErrorStream(true)
        .start()
    val finished = process.waitFor(250L, TimeUnit.MILLISECONDS)
    if (!finished) {
        process.destroyForcibly()
        return null
    }
    if (process.exitValue() != 0) return null
    return process.inputStream.bufferedReader().use { it.readText() }
}

private val cachedDesktopAnimatorsEnabled: Boolean by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
    detectDesktopAnimatorsEnabled()
}

@Composable
actual fun rememberPlatformAnimatorsEnabled(): Boolean = cachedDesktopAnimatorsEnabled
