package io.github.jakharamit44.glidedrop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.net.BindException
import java.net.SocketException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLException

class UsbTransportBridgeTest {

    @Test
    fun deterministicPortConstantsMatchContract() {
        assertEquals(52389, UsbTransportBridge.USB_LOOPBACK_MTLS_PORT)
        assertEquals(52390, UsbTransportBridge.USB_REVERSE_MTLS_PORT)
    }

    @Test
    fun adbSerialValidationAcceptsValidAndRejectsInjection() {
        val valid = listOf(
            "R58M12345AB",
            "emulator-5554",
            "192.168.1.42:5555",
            "usb:1-1.2",
            "0000_1234.ab",
            "A".repeat(128)
        )
        for (serial in valid) {
            assertTrue("Expected valid serial: $serial", UsbTransportBridge.isValidAdbSerial(serial))
        }

        val invalid = listOf(
            "",
            "A".repeat(129),
            "abc;rm -rf /",
            "abc && whoami",
            "abc | cat",
            "abc\nid",
            "abc def",
            "\$(whoami)",
            "`id`",
            "abc\u0000def",
            "../dev/null"
        )
        for (serial in invalid) {
            assertFalse("Expected invalid serial: $serial", UsbTransportBridge.isValidAdbSerial(serial))
        }
    }

    @Test
    fun findAdbBinaryResolvesAcrossSdkEnvPathAndOsDefaults() {
        val macSdk = "/Users/dev/Library/Android/sdk/platform-tools/adb"
        assertEquals(
            macSdk,
            UsbTransportBridge.findAdbBinary(
                env = mapOf("ANDROID_HOME" to "/Users/dev/Library/Android/sdk"),
                osName = "Mac OS X",
                userHome = "/Users/dev",
                fileExists = { it.path == macSdk }
            )
        )

        val sdkRootAdb = "/opt/android/platform-tools/adb"
        assertEquals(
            sdkRootAdb,
            UsbTransportBridge.findAdbBinary(
                env = mapOf("ANDROID_SDK_ROOT" to "/opt/android"),
                osName = "Linux",
                userHome = "/home/dev",
                fileExists = { it.path == sdkRootAdb }
            )
        )

        val brewAdb = "/opt/homebrew/bin/adb"
        assertEquals(
            brewAdb,
            UsbTransportBridge.findAdbBinary(
                env = emptyMap(),
                osName = "Mac OS X",
                userHome = "/Users/dev",
                fileExists = { it.path == brewAdb }
            )
        )

        val winAdb = "C:\\Users\\dev\\AppData\\Local\\Android\\Sdk\\platform-tools\\adb.exe"
        assertEquals(
            winAdb,
            UsbTransportBridge.findAdbBinary(
                env = mapOf("LOCALAPPDATA" to "C:\\Users\\dev\\AppData\\Local"),
                osName = "Windows 11",
                userHome = "C:\\Users\\dev",
                fileExists = { it.path.replace('/', '\\').equals(winAdb, ignoreCase = true) }
            )
        )

        assertNull(
            UsbTransportBridge.findAdbBinary(
                env = emptyMap(),
                osName = "Mac OS X",
                userHome = "/Users/dev",
                fileExists = { false }
            )
        )
    }

    @Test
    fun parseAdbDevicesOutputFiltersUnauthorizedOfflineAndMaliciousSerials() {
        val sample = """
            * daemon not running; starting now at tcp:5037
            * daemon started successfully
            List of devices attached
            R58M12345AB            device usb:1-1.2 product:husky model:Pixel_8_Pro device:husky transport_id:3
            9999AABB               unauthorized usb:1-1.3 transport_id:4
            emulator-5554          offline transport_id:5
            bad;serial             device usb:1-1.4 model:Evil
        """.trimIndent()

        val parsed = UsbTransportBridge.parseAdbDevicesOutput(sample)
        assertEquals(3, parsed.size)

        val ready = parsed[0]
        assertEquals("R58M12345AB", ready.serial)
        assertEquals(UsbTransportBridge.AdbDeviceState.DEVICE, ready.state)
        assertEquals("Pixel_8_Pro", ready.model)
        assertEquals("husky", ready.product)
        assertEquals("husky", ready.device)
        assertEquals("3", ready.transportId)
        assertTrue(ready.isReady)
        assertNull(ready.userActionHint)

        assertEquals(UsbTransportBridge.AdbDeviceState.UNAUTHORIZED, parsed[1].state)
        assertEquals(UsbTransportBridge.ADB_UNLOCK_HINT, parsed[1].userActionHint)

        assertEquals(UsbTransportBridge.AdbDeviceState.OFFLINE, parsed[2].state)
        assertEquals(UsbTransportBridge.ADB_UNLOCK_HINT, parsed[2].userActionHint)

        val report = UsbTransportBridge.summarizeAdbDevices(parsed)
        assertEquals(1, report.readyDevices.size)
        assertEquals(2, report.blockedDevices.size)
        assertNull(report.statusHint)

        val blockedOnlyReport = UsbTransportBridge.summarizeAdbDevices(parsed.drop(1))
        assertTrue(blockedOnlyReport.readyDevices.isEmpty())
        assertEquals(UsbTransportBridge.ADB_UNLOCK_HINT, blockedOnlyReport.statusHint)
    }

    @Test
    fun setupAdbForwardAndReverseExecuteDirectArgsAndCleanUpOnceOnClose() {
        val recordedCalls = mutableListOf<List<String>>()
        val runner = UsbTransportBridge.AdbCommandRunner { args, _ ->
            recordedCalls.add(args)
            when {
                args.contains("forward") && args.contains("tcp:0") ->
                    UsbTransportBridge.CommandOutput(0, "54321\n")
                else ->
                    UsbTransportBridge.CommandOutput(0, "")
            }
        }

        val forwardGuard = UsbTransportBridge.setupAdbForward(
            serial = "R58M12345AB",
            adbPath = "/opt/homebrew/bin/adb",
            runner = runner
        )
        assertEquals(54321, forwardGuard.localPort)
        assertEquals(UsbTransportBridge.USB_LOOPBACK_MTLS_PORT, forwardGuard.remotePort)
        forwardGuard.close()
        forwardGuard.close()

        val reverseGuard = UsbTransportBridge.setupAdbReverse(
            serial = "R58M12345AB",
            localHttpsPort = 48123,
            adbPath = "/opt/homebrew/bin/adb",
            runner = runner
        )
        assertEquals(UsbTransportBridge.USB_REVERSE_MTLS_PORT, reverseGuard.remotePort)
        reverseGuard.close()
        reverseGuard.close()

        assertEquals(4, recordedCalls.size)
        assertEquals(
            listOf("/opt/homebrew/bin/adb", "-s", "R58M12345AB", "forward", "tcp:0", "tcp:52389"),
            recordedCalls[0]
        )
        assertEquals(
            listOf("/opt/homebrew/bin/adb", "-s", "R58M12345AB", "forward", "--remove", "tcp:54321"),
            recordedCalls[1]
        )
        assertEquals(
            listOf("/opt/homebrew/bin/adb", "-s", "R58M12345AB", "reverse", "tcp:52390", "tcp:48123"),
            recordedCalls[2]
        )
        assertEquals(
            listOf("/opt/homebrew/bin/adb", "-s", "R58M12345AB", "reverse", "--remove", "tcp:52390"),
            recordedCalls[3]
        )
    }

    @Test
    fun setupAdbRejectsInvalidSerialBeforeRunningCommand() {
        var invoked = false
        val runner = UsbTransportBridge.AdbCommandRunner { _, _ ->
            invoked = true
            UsbTransportBridge.CommandOutput(0, "")
        }
        try {
            UsbTransportBridge.setupAdbForward(
                serial = "bad serial;id",
                adbPath = "/opt/homebrew/bin/adb",
                runner = runner
            )
            fail("Expected IllegalArgumentException for invalid serial")
        } catch (_: IllegalArgumentException) {
            assertFalse(invoked)
        }
    }

    @Test
    fun detectUsbInterfacesFiltersWifiAndVirtualWhileMatchingNcmRndisAndBridge() {
        val descriptors = listOf(
            UsbTransportBridge.InterfaceDescriptor(
                name = "en0",
                displayName = "Wi-Fi",
                isUp = true,
                isLoopback = false,
                isVirtual = false,
                ipv4Addresses = listOf("192.168.1.25")
            ),
            UsbTransportBridge.InterfaceDescriptor(
                name = "en7",
                displayName = "CDC NCM",
                isUp = true,
                isLoopback = false,
                isVirtual = false,
                ipv4Addresses = listOf("169.254.12.2")
            ),
            UsbTransportBridge.InterfaceDescriptor(
                name = "Ethernet 3",
                displayName = "Remote NDIS based Internet Sharing Device",
                isUp = true,
                isLoopback = false,
                isVirtual = false,
                ipv4Addresses = listOf("192.168.42.10")
            ),
            UsbTransportBridge.InterfaceDescriptor(
                name = "bridge0",
                displayName = "Thunderbolt Bridge",
                isUp = true,
                isLoopback = false,
                isVirtual = false,
                ipv4Addresses = listOf("169.254.88.1")
            ),
            UsbTransportBridge.InterfaceDescriptor(
                name = "usb0",
                displayName = "usb0",
                isUp = true,
                isLoopback = false,
                isVirtual = false,
                ipv4Addresses = listOf("192.168.42.129")
            ),
            UsbTransportBridge.InterfaceDescriptor(
                name = "en5",
                displayName = "Apple Mobile Device Ethernet",
                isUp = false,
                isLoopback = false,
                isVirtual = false,
                ipv4Addresses = listOf("172.20.10.2")
            ),
            UsbTransportBridge.InterfaceDescriptor(
                name = "lo0",
                displayName = "Loopback",
                isUp = true,
                isLoopback = true,
                isVirtual = false,
                ipv4Addresses = listOf("127.0.0.1")
            )
        )

        val detected = UsbTransportBridge.detectUsbInterfacesFromDescriptors(descriptors)
        assertEquals(4, detected.size)
        assertEquals("en7", detected[0].name)
        assertEquals(UsbTransportBridge.UsbInterfaceKind.USB_NCM, detected[0].kind)
        assertEquals("Ethernet 3", detected[1].name)
        assertEquals(UsbTransportBridge.UsbInterfaceKind.USB_RNDIS, detected[1].kind)
        assertEquals("bridge0", detected[2].name)
        assertEquals(UsbTransportBridge.UsbInterfaceKind.THUNDERBOLT_BRIDGE, detected[2].kind)
        assertEquals("usb0", detected[3].name)
        assertEquals(UsbTransportBridge.UsbInterfaceKind.USB_ETHERNET, detected[3].kind)
    }

    @Test
    fun isUsbDisconnectErrorClassifiesMidTransferUnplugAccurately() {
        assertTrue(UsbTransportBridge.isUsbDisconnectError(EOFException("Stream ended")))
        assertTrue(UsbTransportBridge.isUsbDisconnectError(SocketException("Connection reset")))
        assertTrue(UsbTransportBridge.isUsbDisconnectError(IOException("Broken pipe")))
        assertTrue(UsbTransportBridge.isUsbDisconnectError(IOException("write failed: EPIPE (Broken pipe)")))
        assertTrue(UsbTransportBridge.isUsbDisconnectError(SSLException("TLS failed", SocketException("ECONNRESET"))))
        assertTrue(UsbTransportBridge.isUsbDisconnectError(SocketException()))

        assertFalse(UsbTransportBridge.isUsbDisconnectError(SocketTimeoutException("Read timed out")))
        assertFalse(UsbTransportBridge.isUsbDisconnectError(BindException("Address already in use")))
        assertFalse(UsbTransportBridge.isUsbDisconnectError(IllegalStateException("Invalid manifest JSON")))
        assertNotNull(UsbTransportBridge.defaultCommandRunner)
    }
}
