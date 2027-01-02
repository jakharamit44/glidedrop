package io.github.jakharamit44.glidedrop

import java.io.ByteArrayOutputStream
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.nio.charset.StandardCharsets
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.attribute.AclEntry
import java.nio.file.attribute.AclEntryPermission
import java.nio.file.attribute.AclEntryType
import java.nio.file.attribute.AclFileAttributeView
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Manages automatic Direct 5 GHz Wi-Fi P2P / Mobile Hotspot upgrades on Windows
 * when the primary LAN Wi-Fi link is operating on slow 2.4 GHz / sub-250 Mbps PHY rates.
 * All external process invocations use strict argv arrays, XML escaping, and static scripts.
 */
object WindowsWifiDirectManager {

    private const val NETSH_CACHE_TTL_MS = 10_000L
    private const val PROCESS_TIMEOUT_MS = 8_000L
    private val random = SecureRandom()

    @Volatile
    private var cachedWifiInfo: WifiInterfaceInfo? = null

    @Volatile
    private var cachedWifiInfoAtMs: Long = 0L

    data class WifiInterfaceInfo(
        val name: String,
        val connected: Boolean,
        val ssid: String,
        val profile: String,
        val band: String,
        val txRateMbps: Int,
        val rxRateMbps: Int
    )

    data class JoinedWifiSession(
        val ifaceName: String,
        val savedProfile: String,
        val joinedSsid: String,
        val localIp: String
    )

    data class SoftApSession(
        val ssid: String,
        val passphrase: String,
        val hostIp: String,
        val band: String,
        val wasAlreadyOn: Boolean
    )

    fun isWindows(): Boolean =
        System.getProperty("os.name").orEmpty().lowercase(Locale.US).contains("win")

    /**
     * Parses `netsh wlan show interfaces` output (single or primary Wi-Fi interface).
     */
    internal fun parseNetshInterfacesOutput(output: String): WifiInterfaceInfo? {
        var name = ""
        var connected = false
        var ssid = ""
        var profile = ""
        var band = ""
        var txRate = 0
        var rxRate = 0

        for (rawLine in output.lineSequence()) {
            val line = rawLine.trim()
            val colonIdx = line.indexOf(':')
            if (colonIdx <= 0) continue
            val key = line.substring(0, colonIdx).trim().lowercase(Locale.US)
            val valStr = line.substring(colonIdx + 1).trim()
            when {
                key == "name" && name.isEmpty() -> name = valStr
                key == "state" -> connected = valStr.equals("connected", ignoreCase = true)
                key == "ssid" && ssid.isEmpty() -> ssid = valStr
                key == "profile" && profile.isEmpty() -> profile = valStr
                key == "band" -> band = valStr
                key.startsWith("transmit rate") -> txRate = valStr.substringBefore(' ').toIntOrNull() ?: 0
                key.startsWith("receive rate") -> rxRate = valStr.substringBefore(' ').toIntOrNull() ?: 0
            }
        }
        if (name.isEmpty()) return null
        return WifiInterfaceInfo(
            name = name,
            connected = connected,
            ssid = ssid,
            profile = profile,
            band = band,
            txRateMbps = txRate,
            rxRateMbps = rxRate
        )
    }

    /**
     * Returns true when the active Wi-Fi link is on 2.4 GHz or low PHY rate (< 250 Mbps),
     * meaning relayed LAN transfers would benefit from a direct 5 GHz Wi-Fi Direct / SoftAP link.
     */
    internal fun isSlowWifiLink(info: WifiInterfaceInfo?): Boolean {
        if (info == null || !info.connected) return false
        if (info.band.contains("2.4")) return true
        return info.txRateMbps in 1..249
    }

    internal fun parseRfc1918Ipv4(ip: String): ByteArray? {
        val parts = ip.trim().substringBefore('%').split('.')
        if (parts.size != 4) return null
        val bytes = ByteArray(4)
        for (i in 0 until 4) {
            val tok = parts[i]
            if (tok.isEmpty() || (tok.length > 1 && tok.startsWith('0'))) return null
            val n = tok.toIntOrNull() ?: return null
            if (n !in 0..255) return null
            bytes[i] = n.toByte()
        }
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        val isRfc1918 = (b0 == 10) ||
            (b0 == 172 && b1 in 16..31) ||
            (b0 == 192 && b1 == 168)
        return if (isRfc1918) bytes else null
    }

    /**
     * Checks that [localIp] is a distinct RFC1918 IPv4 in the same /24 subnet as [gatewayIp].
     */
    internal fun isPrivateIpv4InSubnet24(localIp: String, gatewayIp: String): Boolean {
        val local = parseRfc1918Ipv4(localIp) ?: return false
        val gw = parseRfc1918Ipv4(gatewayIp) ?: return false
        return local[0] == gw[0] && local[1] == gw[1] && local[2] == gw[2] && local[3] != gw[3]
    }

    private fun xmlEscape(raw: String): String = buildString(raw.length + 8) {
        for (ch in raw) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                else -> append(ch)
            }
        }
    }

    internal fun isSafePrintableCredential(raw: String, minLen: Int, maxLen: Int): Boolean {
        if (raw.length !in minLen..maxLen) return false
        return raw.none { it.code < 0x20 || it.code == 0x7F }
    }

    /**
     * Builds a Windows WLAN profile XML for manual WPA2-PSK AES connection.
     */
    internal fun buildWpa2ProfileXml(ssid: String, passphrase: String): String {
        val escSsid = xmlEscape(ssid)
        val escPass = xmlEscape(passphrase)
        return """<?xml version="1.0"?>
<WLANProfile xmlns="http://www.microsoft.com/networking/WLAN/profile/v1">
    <name>$escSsid</name>
    <SSIDConfig>
        <SSID>
            <name>$escSsid</name>
        </SSID>
    </SSIDConfig>
    <connectionType>ESS</connectionType>
    <connectionMode>manual</connectionMode>
    <MSM>
        <security>
            <authEncryption>
                <authentication>WPA2PSK</authentication>
                <encryption>AES</encryption>
                <useOneX>false</useOneX>
            </authEncryption>
            <sharedKey>
                <keyType>passPhrase</keyType>
                <protected>false</protected>
                <keyMaterial>$escPass</keyMaterial>
            </sharedKey>
        </security>
    </MSM>
</WLANProfile>
"""
    }

    private const val MAX_COMMAND_OUTPUT_BYTES = 2 * 1024 * 1024

    internal fun runCommandCapture(argv: List<String>, timeoutMs: Long = PROCESS_TIMEOUT_MS): Pair<Int, String> {
        return try {
            val proc = ProcessBuilder(argv).redirectErrorStream(true).start()
            val outBytes = ByteArrayOutputStream()
            val readerThread = Thread({
                try {
                    val buf = ByteArray(8_192)
                    proc.inputStream.use { inp ->
                        while (true) {
                            val n = inp.read(buf)
                            if (n < 0) break
                            val remaining = MAX_COMMAND_OUTPUT_BYTES - outBytes.size()
                            if (remaining > 0) {
                                outBytes.write(buf, 0, minOf(n, remaining))
                            }
                        }
                    }
                } catch (_: Throwable) {
                }
            }, "glidedrop-cmd-drain").apply {
                isDaemon = true
                start()
            }
            val finished = proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            if (!finished) {
                proc.destroyForcibly()
                readerThread.join(500L)
                return -1 to ""
            }
            readerThread.join(1_000L)
            proc.exitValue() to outBytes.toString(StandardCharsets.UTF_8.name())
        } catch (_: Throwable) {
            -1 to ""
        }
    }

    internal fun writeOwnerOnlyTempFile(target: File, contentBytes: ByteArray): Boolean {
        val parent = target.parentFile ?: return false
        if (!parent.exists()) parent.mkdirs()
        val path = target.toPath()
        val supportsPosix = runCatching {
            FileSystems.getDefault().supportedFileAttributeViews().contains("posix")
        }.getOrDefault(false)
        return try {
            if (supportsPosix) {
                Files.createFile(
                    path,
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))
                )
            } else {
                Files.createFile(path)
                val aclView = Files.getFileAttributeView(path, AclFileAttributeView::class.java)
                    ?: run {
                        Files.deleteIfExists(path)
                        return false
                    }
                val owner = aclView.owner ?: run {
                    Files.deleteIfExists(path)
                    return false
                }
                val entry = AclEntry.newBuilder()
                    .setType(AclEntryType.ALLOW)
                    .setPrincipal(owner)
                    .setPermissions(*AclEntryPermission.values())
                    .build()
                aclView.acl = listOf(entry)
            }
            Files.write(path, contentBytes)
            true
        } catch (_: Throwable) {
            runCatching { Files.deleteIfExists(path) }
            false
        }
    }

    internal fun zeroAndDeleteFile(file: File) {
        runCatching {
            if (file.isFile && !Files.isSymbolicLink(file.toPath())) {
                val len = file.length().coerceAtMost(64L * 1024L).toInt()
                if (len > 0) {
                    java.io.RandomAccessFile(file, "rw").use { raf ->
                        raf.seek(0L)
                        raf.write(ByteArray(len))
                        raf.fd.sync()
                    }
                }
            }
        }
        runCatching { file.delete() }
    }

    fun getActiveWifiInterface(forceRefresh: Boolean = false): WifiInterfaceInfo? {
        if (!isWindows()) return null
        val now = System.currentTimeMillis()
        if (!forceRefresh && (now - cachedWifiInfoAtMs) < NETSH_CACHE_TTL_MS) {
            return cachedWifiInfo
        }
        val (rc, out) = runCommandCapture(listOf("netsh", "wlan", "show", "interfaces"), timeoutMs = 3_000L)
        if (rc != 0) return null
        val parsed = parseNetshInterfacesOutput(out)
        cachedWifiInfo = parsed
        cachedWifiInfoAtMs = now
        return parsed
    }

    fun shouldOfferWifiDirectUpgrade(): Boolean {
        if (!isWindows()) return false
        return isSlowWifiLink(getActiveWifiInterface())
    }

    private fun findLocalIpInSubnet24(gatewayIp: String): String? {
        return runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return null
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address) {
                        val ip = addr.hostAddress.orEmpty().substringBefore('%')
                        if (isPrivateIpv4InSubnet24(ip, gatewayIp)) {
                            return ip
                        }
                    }
                }
            }
            null
        }.getOrNull()
    }

    /**
     * Temporarily joins an ephemeral Direct 5 GHz SoftAP (such as Android Wi-Fi Direct GO)
     * on the active Windows Wi-Fi interface and waits for a matching subnet IPv4 lease.
     */
    fun joinDirectAp(
        stateDir: File,
        ssid: String,
        passphrase: String,
        gatewayIp: String,
        timeoutMs: Long = 12_000L
    ): JoinedWifiSession? {
        if (!isWindows()) return null
        if (!isSafePrintableCredential(ssid, 1, 64) ||
            !isSafePrintableCredential(passphrase, 8, 63) ||
            parseRfc1918Ipv4(gatewayIp) == null
        ) {
            return null
        }
        val info = getActiveWifiInterface(forceRefresh = true) ?: return null
        val ifaceName = info.name
        val savedProfile = info.profile
        stateDir.mkdirs()

        val rndBytes = ByteArray(4).also { random.nextBytes(it) }
        val suffix = rndBytes.joinToString("") { "%02x".format(Locale.US, it.toInt() and 0xFF) }
        val xmlFile = File(stateDir, "p2p_profile_$suffix.xml")
        val xmlBytes = buildWpa2ProfileXml(ssid, passphrase).toByteArray(StandardCharsets.UTF_8)
        var sessionToRestore: JoinedWifiSession? = null
        try {
            if (!writeOwnerOnlyTempFile(xmlFile, xmlBytes)) {
                return null
            }
            val (addRc, _) = runCommandCapture(
                listOf("netsh", "wlan", "add", "profile", "filename=${xmlFile.absolutePath}", "interface=$ifaceName", "user=current")
            )
            if (addRc != 0) {
                return null
            }
            sessionToRestore = JoinedWifiSession(
                ifaceName = ifaceName,
                savedProfile = savedProfile,
                joinedSsid = ssid,
                localIp = ""
            )
            val (connRc, _) = runCommandCapture(
                listOf("netsh", "wlan", "connect", "name=$ssid", "ssid=$ssid", "interface=$ifaceName")
            )
            if (connRc != 0) {
                restoreWifiAfterJoin(sessionToRestore)
                return null
            }

            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                val localIp = findLocalIpInSubnet24(gatewayIp)
                if (localIp != null) {
                    return sessionToRestore.copy(localIp = localIp)
                }
                Thread.sleep(200L)
            }
            restoreWifiAfterJoin(sessionToRestore)
            return null
        } catch (_: Throwable) {
            sessionToRestore?.let { runCatching { restoreWifiAfterJoin(it) } }
            return null
        } finally {
            xmlBytes.fill(0)
            zeroAndDeleteFile(xmlFile)
            cachedWifiInfoAtMs = 0L
        }
    }

    /**
     * Deletes the temporary direct Wi-Fi profile and reconnects to the user's previous Wi-Fi profile.
     */
    fun restoreWifiAfterJoin(session: JoinedWifiSession) {
        if (!isWindows()) return
        if (isSafePrintableCredential(session.joinedSsid, 1, 64)) {
            runCommandCapture(
                listOf("netsh", "wlan", "delete", "profile", "name=${session.joinedSsid}", "interface=${session.ifaceName}")
            )
        }
        if (session.savedProfile.isNotBlank() && isSafePrintableCredential(session.savedProfile, 1, 64)) {
            runCommandCapture(
                listOf("netsh", "wlan", "connect", "name=${session.savedProfile}", "interface=${session.ifaceName}")
            )
        }
        cachedWifiInfoAtMs = 0L
    }

    private fun encodePowerShellUtf16Base64(script: String): String =
        Base64.getEncoder().encodeToString(script.toByteArray(StandardCharsets.UTF_16LE))

    private fun runPowerShellEncoded(script: String, timeoutMs: Long = 10_000L): Pair<Int, String> =
        runCommandCapture(
            listOf(
                "powershell.exe",
                "-NoProfile",
                "-NonInteractive",
                "-ExecutionPolicy",
                "Bypass",
                "-EncodedCommand",
                encodePowerShellUtf16Base64(script)
            ),
            timeoutMs = timeoutMs
        )

    /**
     * Starts Windows Mobile Hotspot (SoftAP) via non-admin WinRT `NetworkOperatorTetheringManager`,
     * attempting 5 GHz band preference when permitted and falling back cleanly if restricted.
     */
    fun startSoftAp(timeoutMs: Long = 10_000L): SoftApSession? {
        if (!isWindows()) return null
        val script = """
            try {
              Add-Type -AssemblyName System.Runtime.WindowsRuntime
              ${'$'}null = [Windows.Networking.Connectivity.NetworkInformation,Windows.Networking.Connectivity,ContentType=WindowsRuntime]
              ${'$'}null = [Windows.Networking.NetworkOperators.NetworkOperatorTetheringManager,Windows.Networking.NetworkOperators,ContentType=WindowsRuntime]
              ${'$'}asTaskGeneric = ([System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object { ${'$'}_.Name -eq 'AsTask' -and ${'$'}_.GetParameters().Count -eq 1 -and ${'$'}_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1' })[0]
              ${'$'}asTaskAction = ([System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object { ${'$'}_.Name -eq 'AsTask' -and ${'$'}_.GetParameters().Count -eq 1 -and ${'$'}_.GetParameters()[0].ParameterType.Name -eq 'IAsyncAction' })[0]
              function AwaitOp(${'$'}op, ${'$'}resType) {
                ${'$'}t = ${'$'}asTaskGeneric.MakeGenericMethod(${'$'}resType).Invoke(${'$'}null, @(${'$'}op))
                ${'$'}t.Wait(-1) | Out-Null
                ${'$'}t.Result
              }
              ${'$'}cp = [Windows.Networking.Connectivity.NetworkInformation]::GetInternetConnectionProfile()
              if (${'$'}null -eq ${'$'}cp) { exit 2 }
              ${'$'}tm = [Windows.Networking.NetworkOperators.NetworkOperatorTetheringManager]::CreateFromConnectionProfile(${'$'}cp)
              if (${'$'}null -eq ${'$'}tm) { exit 3 }
              ${'$'}wasOn = (${'$'}tm.TetheringOperationalState -eq [Windows.Networking.NetworkOperators.TetheringOperationalState]::On)
              if (-not ${'$'}wasOn) {
                try {
                  ${'$'}null = [Windows.Networking.NetworkOperators.TetheringWiFiBand,Windows.Networking.NetworkOperators,ContentType=WindowsRuntime]
                  ${'$'}cfgTry = ${'$'}tm.GetCurrentAccessPointConfiguration()
                  if (${'$'}cfgTry.IsBandSupported([Windows.Networking.NetworkOperators.TetheringWiFiBand]::FiveGigahertz)) {
                    ${'$'}cfgTry.Band = [Windows.Networking.NetworkOperators.TetheringWiFiBand]::FiveGigahertz
                    ${'$'}tAct = ${'$'}asTaskAction.Invoke(${'$'}null, @(${'$'}tm.ConfigureAccessPointAsync(${'$'}cfgTry)))
                    ${'$'}tAct.Wait(-1) | Out-Null
                  }
                } catch {}
                ${'$'}res = AwaitOp (${'$'}tm.StartTetheringAsync()) ([Windows.Networking.NetworkOperators.NetworkOperatorTetheringOperationResult])
                if (${'$'}res.Status -ne [Windows.Networking.NetworkOperators.TetheringOperationStatus]::Success) { exit 4 }
              }
              ${'$'}cfg = ${'$'}tm.GetCurrentAccessPointConfiguration()
              ${'$'}sB64 = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes(${'$'}cfg.Ssid))
              ${'$'}pB64 = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes(${'$'}cfg.Passphrase))
              Write-Output "GLIDEDROP_SOFTAP`t${'$'}sB64`t${'$'}pB64`t${'$'}([string]${'$'}cfg.Band)`t${'$'}wasOn"
            } catch { exit 5 }
        """.trimIndent()
        val (rc, out) = runPowerShellEncoded(script, timeoutMs = timeoutMs)
        if (rc != 0) return null
        val marker = out.lineSequence().firstOrNull { it.startsWith("GLIDEDROP_SOFTAP\t") } ?: return null
        val parts = marker.split('\t')
        if (parts.size < 5) return null
        val ssid = runCatching {
            String(Base64.getDecoder().decode(parts[1].trim()), StandardCharsets.UTF_8)
        }.getOrNull()?.takeIf { isSafePrintableCredential(it, 1, 64) } ?: return null
        val pass = runCatching {
            String(Base64.getDecoder().decode(parts[2].trim()), StandardCharsets.UTF_8)
        }.getOrNull()?.takeIf { isSafePrintableCredential(it, 8, 63) } ?: return null
        val band = parts[3].trim().ifEmpty { "Auto" }
        val wasOn = parts[4].trim().equals("true", ignoreCase = true)

        var hostIp = "192.168.137.1"
        val deadline = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < deadline) {
            val found = findSoftApGatewayIp()
            if (found != null) {
                hostIp = found
                break
            }
            Thread.sleep(150L)
        }
        return SoftApSession(
            ssid = ssid,
            passphrase = pass,
            hostIp = hostIp,
            band = band,
            wasAlreadyOn = wasOn
        )
    }

    private fun findSoftApGatewayIp(): String? {
        return runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return null
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address) {
                        val ip = addr.hostAddress.orEmpty().substringBefore('%')
                        if (ip.startsWith("192.168.137.")) {
                            return ip
                        }
                    }
                }
            }
            null
        }.getOrNull()
    }

    fun stopSoftAp(session: SoftApSession) {
        if (!isWindows() || session.wasAlreadyOn) return
        val script = """
            try {
              Add-Type -AssemblyName System.Runtime.WindowsRuntime
              ${'$'}null = [Windows.Networking.Connectivity.NetworkInformation,Windows.Networking.Connectivity,ContentType=WindowsRuntime]
              ${'$'}null = [Windows.Networking.NetworkOperators.NetworkOperatorTetheringManager,Windows.Networking.NetworkOperators,ContentType=WindowsRuntime]
              ${'$'}asTaskGeneric = ([System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object { ${'$'}_.Name -eq 'AsTask' -and ${'$'}_.GetParameters().Count -eq 1 -and ${'$'}_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1' })[0]
              ${'$'}cp = [Windows.Networking.Connectivity.NetworkInformation]::GetInternetConnectionProfile()
              if (${'$'}null -eq ${'$'}cp) { exit 0 }
              ${'$'}tm = [Windows.Networking.NetworkOperators.NetworkOperatorTetheringManager]::CreateFromConnectionProfile(${'$'}cp)
              if (${'$'}null -ne ${'$'}tm -and ${'$'}tm.TetheringOperationalState -eq [Windows.Networking.NetworkOperators.TetheringOperationalState]::On) {
                ${'$'}t = ${'$'}asTaskGeneric.MakeGenericMethod([Windows.Networking.NetworkOperators.NetworkOperatorTetheringOperationResult]).Invoke(${'$'}null, @(${'$'}tm.StopTetheringAsync()))
                ${'$'}t.Wait(-1) | Out-Null
              }
            } catch {}
        """.trimIndent()
        runPowerShellEncoded(script, timeoutMs = 6_000L)
    }
}
