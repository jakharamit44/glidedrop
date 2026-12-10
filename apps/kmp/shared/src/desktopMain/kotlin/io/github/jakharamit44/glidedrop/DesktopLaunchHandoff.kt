package io.github.jakharamit44.glidedrop

import java.io.BufferedReader
import java.io.Closeable
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

internal object DesktopLaunchHandoff {
    private const val PORT_FILE = "desktop_ipc_port"
    private const val TOKEN_FILE = "desktop_ipc_token"
    private const val END_MARKER = "END"
    private const val MAX_PATHS = 512

    private val IGNORED_FLAGS = setOf(
        "--install", "/install", "--launch", "/launch",
        "--uninstall", "/uninstall",
        "--silent", "/silent", "-s", "/s",
        "--quiet", "/quiet", "--"
    )

    fun defaultIpcDir(): File = File(System.getProperty("user.home"), ".glidedrop")

    fun resolveLaunchStageFiles(args: Array<String>): List<File> {
        if (args.isEmpty()) return emptyList()
        val seen = LinkedHashSet<String>()
        val out = ArrayList<File>(args.size)
        for (raw in args) {
            val trimmed = raw.trim().trim('"')
            if (trimmed.isEmpty()) continue
            if (trimmed.lowercase(Locale.US) in IGNORED_FLAGS) continue
            val candidate = File(trimmed)
            val resolved = runCatching { candidate.canonicalFile }.getOrNull() ?: continue
            if (!resolved.exists()) continue
            if (runCatching { Files.isSymbolicLink(resolved.toPath()) }.getOrDefault(false)) continue
            if (!resolved.isFile && !resolved.isDirectory) continue
            if (!resolved.canRead()) continue
            if (seen.add(resolved.path)) {
                out.add(resolved)
            }
            if (out.size >= MAX_PATHS) break
        }
        return out
    }

    fun tryForwardToRunningInstance(
        files: List<File>,
        ipcDir: File = defaultIpcDir()
    ): Boolean {
        val portFile = File(ipcDir, PORT_FILE)
        val tokenFile = File(ipcDir, TOKEN_FILE)
        if (!portFile.isFile || !tokenFile.isFile) return false
        val port = runCatching { portFile.readText(StandardCharsets.UTF_8).trim().toInt() }.getOrNull() ?: return false
        if (port !in 1..65535) return false
        val token = runCatching { tokenFile.readText(StandardCharsets.UTF_8).trim() }.getOrNull()
        if (token.isNullOrBlank()) return false

        return runCatching {
            Socket().use { sock ->
                sock.connect(InetSocketAddress(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), port), 450)
                sock.soTimeout = 1500
                val writer = OutputStreamWriter(sock.getOutputStream(), StandardCharsets.UTF_8)
                writer.write(token)
                writer.write("\n")
                val encoder = Base64.getEncoder()
                for (file in files.take(MAX_PATHS)) {
                    val b64 = encoder.encodeToString(file.canonicalPath.toByteArray(StandardCharsets.UTF_8))
                    writer.write(b64)
                    writer.write("\n")
                }
                writer.write(END_MARKER)
                writer.write("\n")
                writer.flush()

                val reader = BufferedReader(InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8))
                reader.readLine()?.trim() == "OK"
            }
        }.getOrDefault(false)
    }

    fun startServer(
        ipcDir: File = defaultIpcDir(),
        onHandoff: (List<File>) -> Unit
    ): Closeable? {
        ipcDir.mkdirs()
        val server = runCatching {
            ServerSocket(0, 16, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
        }.getOrNull() ?: return null

        val port = server.localPort
        val tokenBytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val token = tokenBytes.joinToString("") { "%02x".format(it) }

        val portFile = File(ipcDir, PORT_FILE)
        val tokenFile = File(ipcDir, TOKEN_FILE)
        writePrivateTextFile(tokenFile, token)
        writePrivateTextFile(portFile, port.toString())

        val closed = AtomicBoolean(false)
        val thread = Thread({
            val expectedTokenBytes = token.toByteArray(StandardCharsets.UTF_8)
            val decoder = Base64.getDecoder()
            while (!closed.get() && !server.isClosed) {
                val client = runCatching { server.accept() }.getOrNull() ?: break
                try {
                    client.soTimeout = 1500
                    val reader = BufferedReader(InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8))
                    val suppliedToken = reader.readLine()?.trim().orEmpty().toByteArray(StandardCharsets.UTF_8)
                    if (!MessageDigest.isEqual(expectedTokenBytes, suppliedToken)) {
                        continue
                    }
                    val rawArgs = ArrayList<String>()
                    while (rawArgs.size < MAX_PATHS) {
                        val line = reader.readLine() ?: break
                        if (line == END_MARKER) break
                        val decoded = runCatching {
                            String(decoder.decode(line.trim()), StandardCharsets.UTF_8)
                        }.getOrNull()
                        if (!decoded.isNullOrBlank()) {
                            rawArgs.add(decoded)
                        }
                    }
                    val validFiles = resolveLaunchStageFiles(rawArgs.toTypedArray())
                    val writer = OutputStreamWriter(client.getOutputStream(), StandardCharsets.UTF_8)
                    writer.write("OK\n")
                    writer.flush()
                    onHandoff(validFiles)
                } catch (_: Throwable) {
                } finally {
                    runCatching { client.close() }
                }
            }
        }, "glidedrop-desktop-ipc").apply {
            isDaemon = true
            start()
        }

        return Closeable {
            if (closed.compareAndSet(false, true)) {
                runCatching { server.close() }
                runCatching {
                    if (portFile.isFile && portFile.readText(StandardCharsets.UTF_8).trim() == port.toString()) {
                        portFile.delete()
                    }
                }
                runCatching {
                    if (tokenFile.isFile && tokenFile.readText(StandardCharsets.UTF_8).trim() == token) {
                        tokenFile.delete()
                    }
                }
                runCatching { thread.join(300) }
            }
        }
    }

    private fun writePrivateTextFile(target: File, text: String) {
        runCatching {
            target.writeText(text, StandardCharsets.UTF_8)
            runCatching {
                Files.setPosixFilePermissions(target.toPath(), PosixFilePermissions.fromString("rw-------"))
            }
        }
    }
}
