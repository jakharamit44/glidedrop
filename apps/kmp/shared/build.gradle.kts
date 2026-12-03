import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault
import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi
import java.awt.BasicStroke
import java.awt.Color as AwtColor
import java.awt.GradientPaint
import java.awt.RenderingHints
import java.awt.geom.Path2D
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.net.URI
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Arrays
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.imageio.ImageIO

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kmp.library)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.compose.compiler)
}

val appVersionName: String = run {
    val vf = rootProject.file("../../VERSION")
    if (vf.exists()) vf.readText().trim() else "1.0.0"
}

val hasIosSdk: Boolean = run {
    val prop = providers.gradleProperty("enableIosTargets").orNull?.toBooleanStrictOrNull()
    val isMacHost = System.getProperty("os.name").orEmpty().lowercase().let {
        it.contains("mac") || it.contains("darwin")
    }
    prop ?: isMacHost
}

val coreJvmDep: Any = run {
    val privateCoreProject = findProject(":core-jvm")
    if (privateCoreProject != null) {
        privateCoreProject
    } else {
        val prebuiltJar = rootProject.file("../../packages/glidedrop-core/jvm/glidedrop-core-jvm.jar")
        if (!prebuiltJar.isFile) {
            throw org.gradle.api.GradleException(
                "Prebuilt GlideDrop Core JVM JAR missing at ${prebuiltJar.absolutePath}. Run './scripts/fetch-core.sh' (public Open-Core) or 'make package-core' (private)."
            )
        }
        val manifestFile = rootProject.file("../../packages/glidedrop-core/manifest.json")
        if (manifestFile.isFile) {
            val manifestText = manifestFile.readText(Charsets.UTF_8)
            val match = Regex(""""jvm-core"\s*:\s*\{[^}]*"sha256"\s*:\s*"([0-9a-fA-F]{64})"""").find(manifestText)
            val expectedSha = match?.groupValues?.get(1)?.lowercase()
            if (!expectedSha.isNullOrEmpty()) {
                val actualSha = MessageDigest.getInstance("SHA-256")
                    .digest(prebuiltJar.readBytes())
                    .joinToString("") { "%02x".format(it) }
                if (actualSha != expectedSha) {
                    throw org.gradle.api.GradleException(
                        "Prebuilt GlideDrop Core JVM JAR SHA-256 mismatch ($actualSha != $expectedSha)."
                    )
                }
            }
        }
        files(prebuiltJar)
    }
}

@OptIn(ExperimentalKotlinGradlePluginApi::class)
kotlin {
    jvmToolchain(17)

    applyDefaultHierarchyTemplate {
        common {
            group("jvm") {
                withCompilations { it.target.platformType.name in setOf("jvm", "androidJvm") }
            }
        }
    }

    android {
        namespace = "io.github.jakharamit44.glidedrop.shared"
        compileSdk = 37
        minSdk = 31
        withHostTest {}
    }

    jvm("desktop")

    if (hasIosSdk) {
        iosArm64()
        iosSimulatorArm64()
    }

    sourceSets {
        named("commonMain") {
            dependencies {
                api(libs.compose.mp.runtime)
                api(libs.compose.mp.foundation)
                api(libs.compose.mp.material3)
                api(libs.compose.mp.ui)
                api(libs.backdrop)
                api(libs.kyant.shapes)
                api(libs.cupertino)
                api(libs.cupertino.icons.extended)
                api(libs.kotlinx.coroutines.core)
            }
        }
        named("commonTest") {
            dependencies {
                implementation(kotlin("test"))
                implementation(libs.kotlinx.coroutines.test)
            }
        }
        named("jvmMain") {
            dependencies {
                api(coreJvmDep)
            }
        }
        named("androidMain") {
            dependencies {
                implementation(libs.androidx.core.ktx)
                implementation(libs.androidx.lifecycle.runtime.compose)
            }
        }
        named("desktopMain") {
            dependencies {
                implementation(compose.desktop.currentOs)
                implementation(libs.kotlinx.coroutines.swing)
            }
        }
        named("desktopTest") {
            dependencies {
                implementation(kotlin("test"))
                implementation(libs.junit)
                implementation(libs.kotlinx.coroutines.test)
            }
        }
    }
}

compose.desktop {
    application {
        mainClass = "io.github.jakharamit44.glidedrop.MainKt"
        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Pkg, TargetFormat.Exe, TargetFormat.Msi)
            packageName = "GlideDrop"
            packageVersion = appVersionName
            description = "GlideDrop Cross-Platform P2P File & Link Transfer"
            vendor = "GlideDrop"
            macOS {
                bundleID = "io.github.jakharamit44.glidedrop.desktop"
            }
            windows {
                menuGroup = "GlideDrop"
                shortcut = true
                upgradeUuid = "52300001-a12d-4000-8000-523a12d00099"
            }
        }
    }
}

val windowsDesktopRuntime = configurations.create("windowsDesktopRuntime") {
    isCanBeConsumed = false
    isCanBeResolved = true
}

val launch4jWorkdir = configurations.create("launch4jWorkdir") {
    isCanBeConsumed = false
    isCanBeResolved = true
}

dependencies {
    windowsDesktopRuntime(coreJvmDep)
    windowsDesktopRuntime(libs.compose.mp.desktop.windows.x64)
    windowsDesktopRuntime(libs.compose.mp.runtime)
    windowsDesktopRuntime(libs.compose.mp.foundation)
    windowsDesktopRuntime(libs.compose.mp.material3)
    windowsDesktopRuntime(libs.compose.mp.ui)
    windowsDesktopRuntime(libs.backdrop)
    windowsDesktopRuntime(libs.kyant.shapes)
    windowsDesktopRuntime(libs.cupertino)
    windowsDesktopRuntime(libs.cupertino.icons.extended)
    windowsDesktopRuntime(libs.kotlinx.coroutines.core)
    windowsDesktopRuntime(libs.kotlinx.coroutines.swing)

    val hostOs = System.getProperty("os.name").orEmpty().lowercase()
    val workdirClassifier = when {
        hostOs.contains("mac") || hostOs.contains("darwin") -> "workdir-mac"
        hostOs.contains("win") -> "workdir-win32"
        else -> "workdir-linux64"
    }
    launch4jWorkdir("net.sf.launch4j:launch4j:${libs.versions.launch4j.get()}:$workdirClassifier")
}

@DisableCachingByDefault(because = "Produces platform release executable")
abstract class PackageWindowsExeTask : DefaultTask() {
    @get:InputFile
    abstract val desktopJarFile: RegularFileProperty

    @get:InputFiles
    abstract val windowsRuntimeJars: ConfigurableFileCollection

    @get:InputFiles
    abstract val launch4jWorkdirJars: ConfigurableFileCollection

    @get:Input
    abstract val appVersion: Property<String>

    @get:OutputDirectory
    abstract val jreCacheDir: DirectoryProperty

    @get:OutputDirectory
    abstract val workOutputDir: DirectoryProperty

    @get:OutputFile
    abstract val releaseExeOutputFile: RegularFileProperty

    @get:OutputFile
    abstract val releaseSetupExeOutputFile: RegularFileProperty

    companion object {
        private const val TEMURIN21_WIN_X64_JRE_URL =
            "https://github.com/adoptium/temurin21-binaries/releases/download/jdk-21.0.13.1%2B2/OpenJDK21U-jre_x64_windows_hotspot_21.0.13.1_2.zip"
        private const val TEMURIN21_WIN_X64_JRE_SHA256 =
            "e15ee1e54a5a3b38027a09cedfa87bc3348d7dd3ce50866dd3d9671d7fffc6c1"
        private const val EMBEDDED_JRE_MAJOR_VERSION = 21
        private const val EMBEDDED_JRE_MAX_CLASS_MAJOR = 65
        private const val LZ4_CHUNK_BYTES = 1_048_576

        private val JRE_SKIP_SUFFIXES = listOf(
            ".jsa", ".pdb", ".map", "jvm.lib", "jrt-fs.jar", "jdwp.dll", "dt_socket.dll", "dt_shmem.dll",
            "rmiregistry.exe", "keytool.exe", "jfr.exe", "jrunscript.exe", "jabswitch.exe",
            "jaccessinspector.exe", "jaccesswalker.exe", "kinit.exe", "klist.exe", "ktab.exe"
        )
    }

    private fun sha256Hex(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered(262_144).use { inp ->
            val buf = ByteArray(262_144)
            while (true) {
                val n = inp.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun sha256Prefix64(file: File): Long {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered(262_144).use { inp ->
            val buf = ByteArray(262_144)
            while (true) {
                val n = inp.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        val d = md.digest()
        return ByteBuffer.wrap(d, 0, 8).order(ByteOrder.LITTLE_ENDIAN).long
    }

    private fun ensureWindowsJreZip(cacheDir: File): File {
        cacheDir.mkdirs()
        val jreZip = File(cacheDir, "OpenJDK21U-jre_x64_windows_hotspot_21.0.13.1_2.zip")
        if (jreZip.isFile && sha256Hex(jreZip).equals(TEMURIN21_WIN_X64_JRE_SHA256, ignoreCase = true)) {
            return jreZip
        }
        println("[*] Downloading self-contained Windows x64 Temurin 21 JRE...")
        val tmpZip = File(cacheDir, "temurin21-win-x64-jre.tmp")
        URI(TEMURIN21_WIN_X64_JRE_URL).toURL().openStream().use { inp ->
            tmpZip.outputStream().buffered(262_144).use { out ->
                inp.copyTo(out, 262_144)
            }
        }
        val actualSha = sha256Hex(tmpZip)
        check(actualSha.equals(TEMURIN21_WIN_X64_JRE_SHA256, ignoreCase = true)) {
            "Temurin 21 Windows x64 JRE SHA-256 mismatch: expected $TEMURIN21_WIN_X64_JRE_SHA256, got $actualSha"
        }
        tmpZip.copyTo(jreZip, overwrite = true)
        tmpZip.delete()
        return jreZip
    }

    private fun lz4CompressBlock(src: ByteArray, srcOff: Int, srcLen: Int, dst: ByteArray, hashTable: IntArray): Int {
        if (srcLen <= 16) return -1
        Arrays.fill(hashTable, -1)
        var sp = srcOff
        val srcEnd = srcOff + srcLen
        val srcLimit = srcEnd - 12
        var anchor = srcOff
        var dp = 0
        val dstCap = srcLen - 1

        while (sp < srcLimit) {
            val v = (src[sp].toInt() and 0xFF) or
                ((src[sp + 1].toInt() and 0xFF) shl 8) or
                ((src[sp + 2].toInt() and 0xFF) shl 16) or
                ((src[sp + 3].toInt() and 0xFF) shl 24)
            val h = ((v * -1640531535) ushr 16) and 0xFFFF
            val ref = hashTable[h]
            hashTable[h] = sp
            val offset = sp - ref
            if (ref < srcOff || offset <= 0 || offset > 65535 ||
                src[ref] != src[sp] || src[ref + 1] != src[sp + 1] ||
                src[ref + 2] != src[sp + 2] || src[ref + 3] != src[sp + 3]
            ) {
                sp++
                continue
            }
            val litLen = sp - anchor
            var matchLen = 4
            val maxMatch = (srcEnd - 5) - sp
            while (matchLen < maxMatch && src[ref + matchLen] == src[sp + matchLen]) {
                matchLen++
            }
            val matchCode = matchLen - 4
            val needed = 1 + (litLen / 255) + 1 + litLen + 2 + (matchCode / 255) + 1
            if (dp + needed > dstCap) return -1

            val tokenPos = dp++
            val litNib = minOf(litLen, 15)
            val matchNib = minOf(matchCode, 15)
            dst[tokenPos] = ((litNib shl 4) or matchNib).toByte()
            if (litNib == 15) {
                var rem = litLen - 15
                while (rem >= 255) {
                    dst[dp++] = 255.toByte()
                    rem -= 255
                }
                dst[dp++] = rem.toByte()
            }
            System.arraycopy(src, anchor, dst, dp, litLen)
            dp += litLen
            dst[dp++] = (offset and 0xFF).toByte()
            dst[dp++] = ((offset ushr 8) and 0xFF).toByte()
            if (matchNib == 15) {
                var rem = matchCode - 15
                while (rem >= 255) {
                    dst[dp++] = 255.toByte()
                    rem -= 255
                }
                dst[dp++] = rem.toByte()
            }
            sp += matchLen
            anchor = sp
        }
        val lastLit = srcEnd - anchor
        val needed = 1 + (lastLit / 255) + 1 + lastLit
        if (dp + needed > dstCap) return -1
        val litNib = minOf(lastLit, 15)
        dst[dp++] = (litNib shl 4).toByte()
        if (litNib == 15) {
            var rem = lastLit - 15
            while (rem >= 255) {
                dst[dp++] = 255.toByte()
                rem -= 255
            }
            dst[dp++] = rem.toByte()
        }
        System.arraycopy(src, anchor, dst, dp, lastLit)
        dp += lastLit
        return dp
    }

    private fun buildCompressedJrePack(jreZipFile: File, outPackFile: File): Int {
        val hashTable = IntArray(65536)
        val compBuf = ByteArray(LZ4_CHUNK_BYTES)
        var fileCount = 0

        ZipFile(jreZipFile).use { zf ->
            val keptEntries = ArrayList<Pair<String, ZipEntry>>()
            var sawJava21Release = false
            var sawJavawExe = false
            val entries = zf.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                if (entry.isDirectory) continue
                val rawName = entry.name.replace('\\', '/')
                val rel = if (rawName.contains('/')) rawName.substringAfter('/') else rawName
                if (rel == "release") {
                    val releaseText = zf.getInputStream(entry).bufferedReader(Charsets.UTF_8).readText()
                    if (releaseText.contains("JAVA_VERSION=\"${EMBEDDED_JRE_MAJOR_VERSION}.")) {
                        sawJava21Release = true
                    }
                }
                if (rel.equals("bin/javaw.exe", ignoreCase = true)) {
                    sawJavawExe = true
                }
                if (rel.isEmpty() || rel.startsWith("legal/") || rel.startsWith("man/")) continue
                if (JRE_SKIP_SUFFIXES.any { rel.endsWith(it, ignoreCase = true) }) continue
                val winRel = "jre\\" + rel.replace('/', '\\')
                keptEntries.add(winRel to entry)
            }
            check(sawJava21Release) {
                "Embedded Windows JRE archive must contain a 'release' file with JAVA_VERSION=\"${EMBEDDED_JRE_MAJOR_VERSION}.x\""
            }
            check(sawJavawExe) {
                "Embedded Windows JRE archive is missing bin/javaw.exe"
            }
            keptEntries.sortBy { it.first }

            DataOutputStream(outPackFile.outputStream().buffered(262_144)).use { dos ->
                fun writeU16LE(v: Int) {
                    dos.write(v and 0xFF)
                    dos.write((v ushr 8) and 0xFF)
                }
                fun writeU32LE(v: Int) {
                    dos.write(v and 0xFF)
                    dos.write((v ushr 8) and 0xFF)
                    dos.write((v ushr 16) and 0xFF)
                    dos.write((v ushr 24) and 0xFF)
                }

                for ((winRel, entry) in keptEntries) {
                    val pathBytes = winRel.toByteArray(Charsets.UTF_8)
                    val fileBytes = zf.getInputStream(entry).use { it.readBytes() }
                    val chunkCount = if (fileBytes.isEmpty()) 0 else (fileBytes.size + LZ4_CHUNK_BYTES - 1) / LZ4_CHUNK_BYTES

                    writeU16LE(pathBytes.size)
                    dos.write(pathBytes)
                    writeU32LE(fileBytes.size)
                    writeU32LE(chunkCount)

                    var off = 0
                    while (off < fileBytes.size) {
                        val len = minOf(LZ4_CHUNK_BYTES, fileBytes.size - off)
                        val cLen = lz4CompressBlock(fileBytes, off, len, compBuf, hashTable)
                        if (cLen in 1 until len) {
                            writeU32LE(cLen)
                            writeU32LE(len)
                            dos.write(compBuf, 0, cLen)
                        } else {
                            writeU32LE(0x80000000.toInt() or len)
                            writeU32LE(len)
                            dos.write(fileBytes, off, len)
                        }
                        off += len
                    }
                    fileCount++
                }
            }
        }
        return fileCount
    }

    private fun writeWin32BootstrapSource(outFile: File, versionStr: String, isSetupInstaller: Boolean = false) {
        val setupDefaultFlag = if (isSetupInstaller) "1" else "0"
        val cCode = """
            #include <stdint.h>
            #include <stddef.h>

            typedef uint16_t wchar_t_win;
            typedef void* HANDLE;
            typedef void* HWND;
            typedef void* HINSTANCE;
            typedef uint32_t DWORD;
            typedef uint16_t WORD;
            typedef int32_t LONG;
            typedef int BOOL;
            typedef const wchar_t_win* LPCWSTR;
            typedef wchar_t_win* LPWSTR;

            #define INVALID_HANDLE_VALUE ((HANDLE)(intptr_t)-1)
            #define INVALID_FILE_ATTRIBUTES ((DWORD)0xFFFFFFFFUL)
            #define FILE_ATTRIBUTE_DIRECTORY 0x00000010UL
            #define GENERIC_READ 0x80000000UL
            #define GENERIC_WRITE 0x40000000UL
            #define FILE_SHARE_READ 0x00000001UL
            #define FILE_SHARE_WRITE 0x00000002UL
            #define CREATE_ALWAYS 2
            #define OPEN_EXISTING 3
            #define FILE_ATTRIBUTE_NORMAL 0x00000080UL
            #define FILE_BEGIN 0
            #define MEM_COMMIT 0x00001000UL
            #define MEM_RESERVE 0x00002000UL
            #define MEM_RELEASE 0x00008000UL
            #define PAGE_READWRITE 0x04UL
            #define WS_POPUP 0x80000000UL
            #define WS_VISIBLE 0x10000000UL
            #define WS_BORDER 0x00800000UL
            #define WS_EX_TOPMOST 0x00000008UL
            #define WS_EX_TOOLWINDOW 0x00000080UL
            #define MB_OK 0x00000000UL
            #define MB_YESNO 0x00000004UL
            #define MB_ICONERROR 0x00000010UL
            #define MB_ICONQUESTION 0x00000020UL
            #define MB_ICONINFORMATION 0x00000040UL
            #define IDYES 6
            #define IDNO 7
            #define CREATE_NO_WINDOW 0x08000000UL
            #define IS_SETUP_INSTALLER_DEFAULT $setupDefaultFlag

            typedef struct _STARTUPINFOW {
                DWORD cb;
                LPWSTR lpReserved;
                LPWSTR lpDesktop;
                LPWSTR lpTitle;
                DWORD dwX;
                DWORD dwY;
                DWORD dwXSize;
                DWORD dwYSize;
                DWORD dwXCountChars;
                DWORD dwYCountChars;
                DWORD dwFillAttribute;
                DWORD dwFlags;
                WORD wShowWindow;
                WORD cbReserved2;
                void* lpReserved2;
                HANDLE hStdInput;
                HANDLE hStdOutput;
                HANDLE hStdError;
            } STARTUPINFOW;

            typedef struct _PROCESS_INFORMATION {
                HANDLE hProcess;
                HANDLE hThread;
                DWORD dwProcessId;
                DWORD dwThreadId;
            } PROCESS_INFORMATION;

            typedef struct _MSG {
                HWND hwnd;
                uint32_t message;
                uintptr_t wParam;
                intptr_t lParam;
                DWORD time;
                LONG pt_x;
                LONG pt_y;
            } MSG;

            extern __attribute__((dllimport)) DWORD __attribute__((stdcall)) GetModuleFileNameW(HANDLE, LPWSTR, DWORD);
            extern __attribute__((dllimport)) DWORD __attribute__((stdcall)) GetSystemDirectoryW(LPWSTR, DWORD);
            extern __attribute__((dllimport)) DWORD __attribute__((stdcall)) GetLastError(void);
            extern __attribute__((dllimport)) DWORD __attribute__((stdcall)) GetEnvironmentVariableW(LPCWSTR, LPWSTR, DWORD);
            extern __attribute__((dllimport)) DWORD __attribute__((stdcall)) GetTempPathW(DWORD, LPWSTR);
            extern __attribute__((dllimport)) BOOL __attribute__((stdcall)) CreateDirectoryW(LPCWSTR, void*);
            extern __attribute__((dllimport)) DWORD __attribute__((stdcall)) GetFileAttributesW(LPCWSTR);
            extern __attribute__((dllimport)) HANDLE __attribute__((stdcall)) CreateFileW(
                LPCWSTR, DWORD, DWORD, void*, DWORD, DWORD, HANDLE
            );
            extern __attribute__((dllimport)) BOOL __attribute__((stdcall)) ReadFile(
                HANDLE, void*, DWORD, DWORD*, void*
            );
            extern __attribute__((dllimport)) BOOL __attribute__((stdcall)) WriteFile(
                HANDLE, const void*, DWORD, DWORD*, void*
            );
            extern __attribute__((dllimport)) DWORD __attribute__((stdcall)) SetFilePointer(
                HANDLE, LONG, LONG*, DWORD
            );
            extern __attribute__((dllimport)) void* __attribute__((stdcall)) VirtualAlloc(
                void*, size_t, DWORD, DWORD
            );
            extern __attribute__((dllimport)) BOOL __attribute__((stdcall)) VirtualFree(
                void*, size_t, DWORD
            );
            extern __attribute__((dllimport)) BOOL __attribute__((stdcall)) CreateProcessW(
                LPCWSTR, LPWSTR, void*, void*, BOOL, DWORD, void*, LPCWSTR, STARTUPINFOW*, PROCESS_INFORMATION*
            );
            extern __attribute__((dllimport)) HANDLE __attribute__((stdcall)) CreateMutexW(void*, BOOL, LPCWSTR);
            extern __attribute__((dllimport)) DWORD __attribute__((stdcall)) WaitForSingleObject(HANDLE, DWORD);
            extern __attribute__((dllimport)) BOOL __attribute__((stdcall)) ReleaseMutex(HANDLE);
            extern __attribute__((dllimport)) BOOL __attribute__((stdcall)) DeleteFileW(LPCWSTR);
            extern __attribute__((dllimport)) BOOL __attribute__((stdcall)) CloseHandle(HANDLE);
            extern __attribute__((dllimport)) HWND __attribute__((stdcall)) CreateWindowExW(
                DWORD, LPCWSTR, LPCWSTR, DWORD, int, int, int, int, HWND, HANDLE, HINSTANCE, void*
            );
            extern __attribute__((dllimport)) BOOL __attribute__((stdcall)) ShowWindow(HWND, int);
            extern __attribute__((dllimport)) BOOL __attribute__((stdcall)) UpdateWindow(HWND);
            extern __attribute__((dllimport)) BOOL __attribute__((stdcall)) DestroyWindow(HWND);
            extern __attribute__((dllimport)) BOOL __attribute__((stdcall)) PeekMessageW(MSG*, HWND, uint32_t, uint32_t, uint32_t);
            extern __attribute__((dllimport)) intptr_t __attribute__((stdcall)) DispatchMessageW(const MSG*);
            extern __attribute__((dllimport)) int __attribute__((stdcall)) MessageBoxW(HWND, LPCWSTR, LPCWSTR, uint32_t);

            static int w_len(LPCWSTR s) {
                int n = 0;
                while (s[n]) n++;
                return n;
            }

            static void w_copy_n(LPWSTR dst, int cap, LPCWSTR src) {
                if (cap <= 0) return;
                int i = 0;
                while (src[i] && i < cap - 1) { dst[i] = src[i]; i++; }
                dst[i] = 0;
            }

            static void w_cat_n(LPWSTR dst, int cap, LPCWSTR src) {
                if (cap <= 0) return;
                int d = w_len(dst);
                int i = 0;
                while (src[i] && d + i < cap - 1) { dst[d + i] = src[i]; i++; }
                dst[d + i] = 0;
            }

            static void w_cat_ascii_n(LPWSTR dst, int cap, const char* src, int len) {
                if (cap <= 0) return;
                int d = w_len(dst);
                int i = 0;
                for (; i < len && d + i < cap - 1; i++) {
                    dst[d + i] = (wchar_t_win)(uint8_t)src[i];
                }
                dst[d + i] = 0;
            }

            static void w_copy(LPWSTR dst, LPCWSTR src) {
                w_copy_n(dst, 4096, src);
            }

            static void w_cat(LPWSTR dst, LPCWSTR src) {
                w_cat_n(dst, 4096, src);
            }

            static void w_cat_ascii(LPWSTR dst, const char* src, int len) {
                w_cat_ascii_n(dst, 4096, src, len);
            }

            static int is_safe_path_str(LPCWSTR p) {
                if (!p || !p[0]) return 0;
                for (int i = 0; p[i]; i++) {
                    wchar_t_win c = p[i];
                    if (c < 0x20 || c == '"' || c == '&' || c == '|' || c == ';' ||
                        c == '`' || c == '$' || c == '%' || c == '<' || c == '>') {
                        return 0;
                    }
                }
                return 1;
            }

            static int is_safe_rel_entry(const char* rel, int len) {
                if (!rel || len <= 0 || len >= 500) return 0;
                if (rel[0] == '\\' || rel[0] == '/' || (len >= 2 && rel[1] == ':')) return 0;
                int segStart = 0;
                for (int i = 0; i <= len; i++) {
                    char ch = (i < len) ? rel[i] : '/';
                    if (ch < 0x20 && i < len) return 0;
                    if (ch == ':') return 0;
                    if (ch == '/' || ch == '\\') {
                        int segLen = i - segStart;
                        if (segLen == 2 && rel[segStart] == '.' && rel[segStart + 1] == '.') return 0;
                        segStart = i + 1;
                    }
                }
                return 1;
            }

            static char ascii_lower(char c) {
                if (c >= 'A' && c <= 'Z') return (char)(c + ('a' - 'A'));
                return c;
            }

            static wchar_t_win w_lower(wchar_t_win c) {
                if (c >= 'A' && c <= 'Z') return (wchar_t_win)(c + ('a' - 'A'));
                return c;
            }

            static int w_ends_with_ci(LPCWSTR str, LPCWSTR suffix) {
                int sl = w_len(str);
                int fl = w_len(suffix);
                if (fl > sl) return 0;
                for (int i = 0; i < fl; i++) {
                    wchar_t_win a = w_lower(str[sl - fl + i]);
                    wchar_t_win b = w_lower(suffix[i]);
                    if (a == '/') a = '\\';
                    if (b == '/') b = '\\';
                    if (a != b) return 0;
                }
                return 1;
            }

            static int has_switch_ci(const char* cmd, const char* sw) {
                if (!cmd || !sw) return 0;
                int swLen = 0;
                while (sw[swLen]) swLen++;
                if (swLen == 0) return 0;
                for (int i = 0; cmd[i]; i++) {
                    if (i > 0 && cmd[i - 1] != ' ' && cmd[i - 1] != '\t' && cmd[i - 1] != '"') {
                        continue;
                    }
                    int match = 1;
                    for (int j = 0; j < swLen; j++) {
                        if (!cmd[i + j] || ascii_lower(cmd[i + j]) != ascii_lower(sw[j])) {
                            match = 0;
                            break;
                        }
                    }
                    if (match) {
                        char next = cmd[i + swLen];
                        if (next == 0 || next == ' ' || next == '\t' || next == '\r' || next == '\n' || next == '"') {
                            return 1;
                        }
                    }
                }
                return 0;
            }

            static void pump_messages(void) {
                MSG msg;
                while (PeekMessageW(&msg, 0, 0, 0, 1)) {
                    DispatchMessageW(&msg);
                }
            }

            static int file_exists_w(LPCWSTR path) {
                DWORD attr = GetFileAttributesW(path);
                return (attr != INVALID_FILE_ATTRIBUTES && !(attr & FILE_ATTRIBUTE_DIRECTORY));
            }

            static int dir_exists_w(LPCWSTR path) {
                DWORD attr = GetFileAttributesW(path);
                return (attr != INVALID_FILE_ATTRIBUTES && (attr & FILE_ATTRIBUTE_DIRECTORY));
            }

            static void ensure_dir_for_file(LPCWSTR filePath) {
                wchar_t_win tmp[4096];
                w_copy(tmp, filePath);
                for (int i = 3; tmp[i]; i++) {
                    if (tmp[i] == '\\' || tmp[i] == '/') {
                        wchar_t_win saved = tmp[i];
                        tmp[i] = 0;
                        CreateDirectoryW(tmp, 0);
                        tmp[i] = saved;
                    }
                }
            }

            static void ensure_dir_tree(LPCWSTR dirPath) {
                wchar_t_win tmp[4096];
                w_copy(tmp, dirPath);
                for (int i = 3; tmp[i]; i++) {
                    if (tmp[i] == '\\' || tmp[i] == '/') {
                        wchar_t_win saved = tmp[i];
                        tmp[i] = 0;
                        CreateDirectoryW(tmp, 0);
                        tmp[i] = saved;
                    }
                }
                CreateDirectoryW(tmp, 0);
            }

            static int seek_file64(HANDLE h, uint64_t pos) {
                LONG hi = (LONG)(pos >> 32);
                DWORD lo = SetFilePointer(h, (LONG)(pos & 0xFFFFFFFFULL), &hi, FILE_BEGIN);
                if (lo == 0xFFFFFFFFUL && GetLastError() != 0) return 0;
                return 1;
            }

            static int read_exact(HANDLE h, void* buf, uint32_t len) {
                uint8_t* p = (uint8_t*)buf;
                uint32_t got = 0;
                while (got < len) {
                    DWORD r = 0;
                    if (!ReadFile(h, p + got, len - got, &r, 0) || r == 0) return 0;
                    got += r;
                }
                return 1;
            }

            static int write_exact(HANDLE h, const void* buf, uint32_t len) {
                const uint8_t* p = (const uint8_t*)buf;
                uint32_t put = 0;
                while (put < len) {
                    DWORD w = 0;
                    if (!WriteFile(h, p + put, len - put, &w, 0) || w == 0) return 0;
                    put += w;
                }
                return 1;
            }

            static int write_ascii_file(LPCWSTR path, const char* text) {
                ensure_dir_for_file(path);
                HANDLE h = CreateFileW(path, GENERIC_WRITE, FILE_SHARE_READ, 0, CREATE_ALWAYS, FILE_ATTRIBUTE_NORMAL, 0);
                if (h == INVALID_HANDLE_VALUE) return 0;
                uint32_t len = 0;
                while (text[len]) len++;
                int ok = write_exact(h, text, len);
                CloseHandle(h);
                return ok;
            }

            static int copy_file_prefix(HANDLE hSrc, uint64_t numBytes, LPCWSTR destPath) {
                if (!seek_file64(hSrc, 0)) return 0;
                ensure_dir_for_file(destPath);
                HANDLE hDst = CreateFileW(destPath, GENERIC_WRITE, FILE_SHARE_READ, 0, CREATE_ALWAYS, FILE_ATTRIBUTE_NORMAL, 0);
                if (hDst == INVALID_HANDLE_VALUE) return 0;
                uint8_t buf[16384];
                uint64_t rem = numBytes;
                int ok = 1;
                while (rem > 0) {
                    uint32_t chunk = (rem > 16384ULL) ? 16384U : (uint32_t)rem;
                    if (!read_exact(hSrc, buf, chunk) || !write_exact(hDst, buf, chunk)) {
                        ok = 0;
                        break;
                    }
                    rem -= chunk;
                }
                CloseHandle(hDst);
                return ok;
            }

            static void run_hidden_command(LPCWSTR appPath, LPCWSTR rawCmd, LPCWSTR workDir, DWORD waitMs) {
                static wchar_t_win mutableCmd[16384];
                w_copy_n(mutableCmd, 16384, rawCmd);
                STARTUPINFOW si;
                PROCESS_INFORMATION pi;
                for (int i = 0; i < (int)sizeof(si); i++) ((uint8_t*)&si)[i] = 0;
                for (int i = 0; i < (int)sizeof(pi); i++) ((uint8_t*)&pi)[i] = 0;
                si.cb = (DWORD)sizeof(si);
                if (CreateProcessW(appPath, mutableCmd, 0, 0, 0, CREATE_NO_WINDOW, 0, workDir, &si, &pi)) {
                    if (waitMs > 0) {
                        WaitForSingleObject(pi.hProcess, waitMs);
                    }
                    CloseHandle(pi.hThread);
                    CloseHandle(pi.hProcess);
                }
            }

            static int read_stamp64(LPCWSTR path, uint64_t* outVal) {
                HANDLE h = CreateFileW(path, GENERIC_READ, FILE_SHARE_READ | FILE_SHARE_WRITE, 0, OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL, 0);
                if (h == INVALID_HANDLE_VALUE) return 0;
                int ok = read_exact(h, outVal, 8);
                CloseHandle(h);
                return ok;
            }

            static int write_stamp64(LPCWSTR path, uint64_t val) {
                ensure_dir_for_file(path);
                HANDLE h = CreateFileW(path, GENERIC_WRITE, FILE_SHARE_READ, 0, CREATE_ALWAYS, FILE_ATTRIBUTE_NORMAL, 0);
                if (h == INVALID_HANDLE_VALUE) return 0;
                int ok = write_exact(h, &val, 8);
                CloseHandle(h);
                return ok;
            }

            static int lz4_decompress_block(const uint8_t* src, int src_len, uint8_t* dst, int dst_cap) {
                int sp = 0, dp = 0;
                while (sp < src_len) {
                    uint8_t token = src[sp++];
                    int lit_len = (token >> 4) & 0x0F;
                    if (lit_len == 15) {
                        uint8_t s;
                        do {
                            if (sp >= src_len) return -1;
                            s = src[sp++];
                            lit_len += s;
                        } while (s == 255);
                    }
                    if (sp + lit_len > src_len || dp + lit_len > dst_cap) return -2;
                    for (int i = 0; i < lit_len; i++) dst[dp++] = src[sp++];
                    if (sp >= src_len) break;
                    if (sp + 2 > src_len) return -3;
                    int offset = src[sp] | (src[sp + 1] << 8);
                    sp += 2;
                    if (offset <= 0 || offset > dp) return -4;
                    int match_len = (token & 0x0F) + 4;
                    if ((token & 0x0F) == 15) {
                        uint8_t s;
                        do {
                            if (sp >= src_len) return -5;
                            s = src[sp++];
                            match_len += s;
                        } while (s == 255);
                    }
                    if (dp + match_len > dst_cap) return -6;
                    int match_pos = dp - offset;
                    for (int i = 0; i < match_len; i++) dst[dp++] = dst[match_pos + i];
                }
                return dp;
            }

            int __attribute__((stdcall)) WinMain(HINSTANCE hInst, HINSTANCE hPrev, char* lpCmdLine, int nShowCmd) {
                static wchar_t_win exePath[4096];
                static wchar_t_win exeDir[4096];
                static wchar_t_win baseDir[4096];
                static wchar_t_win installDir[4096];
                static wchar_t_win runtimeDir[4096];
                static wchar_t_win jreStampPath[4096];
                static wchar_t_win jarStampPath[4096];
                static wchar_t_win javawPath[4096];
                static wchar_t_win jarPath[4096];
                static wchar_t_win destFilePath[4096];
                static wchar_t_win scriptPath[4096];
                static wchar_t_win sysDir[4096];
                static wchar_t_win sysPsExe[4096];
                static wchar_t_win sysCmdExe[4096];
                static wchar_t_win cmdLine[16384];

                DWORD exeLen = GetModuleFileNameW(0, exePath, 4095);
                if (exeLen == 0) return 1;
                exePath[exeLen] = 0;

                sysDir[0] = 0;
                DWORD sysLen = GetSystemDirectoryW(sysDir, 4000);
                if (sysLen > 0 && sysLen < 4000) {
                    sysDir[sysLen] = 0;
                    w_copy(sysPsExe, sysDir);
                    w_cat(sysPsExe, L"\\WindowsPowerShell\\v1.0\\powershell.exe");
                    w_copy(sysCmdExe, sysDir);
                    w_cat(sysCmdExe, L"\\cmd.exe");
                } else {
                    w_copy(sysPsExe, L"C:\\Windows\\System32\\WindowsPowerShell\\v1.0\\powershell.exe");
                    w_copy(sysCmdExe, L"C:\\Windows\\System32\\cmd.exe");
                }

                w_copy(exeDir, exePath);
                for (int i = (int)exeLen - 1; i >= 0; i--) {
                    if (exeDir[i] == '\\' || exeDir[i] == '/') {
                        exeDir[i] = 0;
                        break;
                    }
                }

                int isSilent = has_switch_ci(lpCmdLine, "/s") ||
                               has_switch_ci(lpCmdLine, "-s") ||
                               has_switch_ci(lpCmdLine, "/silent") ||
                               has_switch_ci(lpCmdLine, "--silent") ||
                               has_switch_ci(lpCmdLine, "/quiet") ||
                               has_switch_ci(lpCmdLine, "--quiet");

                int isUninstall = has_switch_ci(lpCmdLine, "--uninstall") ||
                                  has_switch_ci(lpCmdLine, "/uninstall") ||
                                  w_ends_with_ci(exePath, L"\\Uninstall.exe");

                int isSetupMode = !isUninstall && (
                    has_switch_ci(lpCmdLine, "--install") ||
                    has_switch_ci(lpCmdLine, "/install") ||
                    (IS_SETUP_INSTALLER_DEFAULT && !w_ends_with_ci(exePath, L"\\GlideDrop.exe") && !has_switch_ci(lpCmdLine, "--launch"))
                );

                DWORD envLen = GetEnvironmentVariableW(L"LOCALAPPDATA", baseDir, 3000);
                if (envLen == 0 || !dir_exists_w(baseDir)) {
                    envLen = GetTempPathW(3000, baseDir);
                }
                if (envLen > 0) {
                    int bl = w_len(baseDir);
                    if (bl > 0 && (baseDir[bl - 1] == '\\' || baseDir[bl - 1] == '/')) baseDir[bl - 1] = 0;
                    if (!is_safe_path_str(baseDir)) {
                        envLen = 0;
                        baseDir[0] = 0;
                    }
                }

                if (isUninstall) {
                    if (!isSilent) {
                        int ans = MessageBoxW(
                            0,
                            L"Are you sure you want to uninstall GlideDrop v$versionStr and remove its shortcuts and runtime files?",
                            L"GlideDrop v$versionStr Uninstaller",
                            MB_YESNO | MB_ICONQUESTION
                        );
                        if (ans != IDYES) return 0;
                    }
                    if (envLen > 0) {
                        w_copy(installDir, baseDir);
                        w_cat(installDir, L"\\Programs\\GlideDrop");
                    } else {
                        w_copy(installDir, exeDir);
                    }
                    DWORD tmpLen = GetTempPathW(3000, scriptPath);
                    if (tmpLen > 0) {
                        int tl = w_len(scriptPath);
                        if (tl > 0 && (scriptPath[tl - 1] == '\\' || scriptPath[tl - 1] == '/')) scriptPath[tl - 1] = 0;
                        w_cat(scriptPath, L"\\glidedrop_uninstall.ps1");
                        const char* uninstPs1 =
                            "param([string]${'$'}InstallDir = '', [switch]${'$'}Silent)\r\n"
                            "${'$'}ErrorActionPreference = 'SilentlyContinue'\r\n"
                            "${'$'}instRoot = if (${'$'}InstallDir) { ${'$'}InstallDir } else { Join-Path ${'$'}env:LOCALAPPDATA 'Programs\\GlideDrop' }\r\n"
                            "${'$'}procs = Get-Process -Name javaw -ErrorAction SilentlyContinue | Where-Object { ${'$'}_.Path -and ${'$'}_.Path.StartsWith(${'$'}instRoot, [System.StringComparison]::OrdinalIgnoreCase) }\r\n"
                            "if (${'$'}procs) { ${'$'}procs | Stop-Process -Force; Start-Sleep -Milliseconds 350 }\r\n"
                            "${'$'}desktopLnk = Join-Path ([Environment]::GetFolderPath('Desktop')) 'GlideDrop.lnk'\r\n"
                            "if (Test-Path ${'$'}desktopLnk) { Remove-Item -Path ${'$'}desktopLnk -Force }\r\n"
                            "${'$'}startLnk = Join-Path ([Environment]::GetFolderPath('Programs')) 'GlideDrop.lnk'\r\n"
                            "if (Test-Path ${'$'}startLnk) { Remove-Item -Path ${'$'}startLnk -Force }\r\n"
                            "${'$'}startDir = Join-Path ([Environment]::GetFolderPath('Programs')) 'GlideDrop'\r\n"
                            "if (Test-Path ${'$'}startDir) { Remove-Item -Path ${'$'}startDir -Recurse -Force }\r\n"
                            "Remove-Item -Path 'HKCU:\\Software\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\GlideDrop' -Recurse -Force\r\n"
                            "${'$'}netsh = Join-Path ${'$'}env:SystemRoot 'System32\\netsh.exe'\r\n"
                            "${'$'}psExe = Join-Path ${'$'}env:SystemRoot 'System32\\WindowsPowerShell\\v1.0\\powershell.exe'\r\n"
                            "${'$'}fwDelCmd = \"& '\" + ${'$'}netsh.Replace(\"'\", \"''\") + \"' advfirewall firewall delete rule name='GlideDrop P2P Discovery (UDP 52388)' | Out-Null; & '\" + ${'$'}netsh.Replace(\"'\", \"''\") + \"' advfirewall firewall delete rule name='GlideDrop P2P Runtime (mTLS)' | Out-Null\"\r\n"
                            "${'$'}isAdmin = ([Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)\r\n"
                            "if (${'$'}isAdmin) {\r\n"
                            "    & ${'$'}netsh advfirewall firewall delete rule name='GlideDrop P2P Discovery (UDP 52388)' | Out-Null\r\n"
                            "    & ${'$'}netsh advfirewall firewall delete rule name='GlideDrop P2P Runtime (mTLS)' | Out-Null\r\n"
                            "} elseif (-not ${'$'}Silent) {\r\n"
                            "    ${'$'}b64 = [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes(${'$'}fwDelCmd))\r\n"
                            "    Start-Process -FilePath ${'$'}psExe -Verb RunAs -WindowStyle Hidden -Wait -ArgumentList @('-NoProfile','-NonInteractive','-ExecutionPolicy','Bypass','-EncodedCommand',${'$'}b64)\r\n"
                            "}\r\n"
                            "${'$'}legacyDir = Join-Path ${'$'}env:LOCALAPPDATA 'GlideDrop'\r\n"
                            "if (Test-Path ${'$'}legacyDir) { Remove-Item -Path ${'$'}legacyDir -Recurse -Force }\r\n";
                        if (write_ascii_file(scriptPath, uninstPs1)) {
                            w_copy_n(cmdLine, 16384, L"\"");
                            w_cat_n(cmdLine, 16384, sysPsExe);
                            w_cat_n(cmdLine, 16384, L"\" -NoProfile -NonInteractive -ExecutionPolicy Bypass -WindowStyle Hidden -File \"");
                            w_cat_n(cmdLine, 16384, scriptPath);
                            w_cat_n(cmdLine, 16384, L"\" -InstallDir \"");
                            w_cat_n(cmdLine, 16384, installDir);
                            w_cat_n(cmdLine, 16384, isSilent ? L"\" -Silent" : L"\"");
                            run_hidden_command(sysPsExe, cmdLine, 0, 25000);
                            DeleteFileW(scriptPath);
                        }
                    }
                    if (!isSilent) {
                        MessageBoxW(
                            0,
                            L"GlideDrop v$versionStr has been uninstalled from your computer.",
                            L"GlideDrop v$versionStr Uninstaller",
                            MB_OK | MB_ICONINFORMATION
                        );
                    }
                    if (is_safe_path_str(installDir)) {
                        w_copy_n(cmdLine, 16384, L"\"");
                        w_cat_n(cmdLine, 16384, sysCmdExe);
                        w_cat_n(cmdLine, 16384, L"\" /c ping 127.0.0.1 -n 3 >nul & rmdir /s /q \"");
                        w_cat_n(cmdLine, 16384, installDir);
                        w_cat_n(cmdLine, 16384, L"\"");
                        run_hidden_command(sysCmdExe, cmdLine, envLen > 0 ? baseDir : exeDir, 0);
                    }
                    return 0;
                }

                // Fast-path for installed GlideDrop.exe where runtime-v$versionStr already sits next to GlideDrop.exe
                if (!isSetupMode) {
                    w_copy(runtimeDir, exeDir);
                    w_cat(runtimeDir, L"\\runtime-v$versionStr");
                    w_copy(jreStampPath, runtimeDir);
                    w_cat(jreStampPath, L"\\.jre_stamp");
                    w_copy(jarStampPath, runtimeDir);
                    w_cat(jarStampPath, L"\\.jar_stamp");
                    w_copy(javawPath, runtimeDir);
                    w_cat(javawPath, L"\\jre\\bin\\javaw.exe");
                    w_copy(jarPath, runtimeDir);
                    w_cat(jarPath, L"\\GlideDrop.jar");
                    uint64_t fastStampA = 0, fastStampB = 0;
                    if (file_exists_w(javawPath) && file_exists_w(jarPath) &&
                        read_stamp64(jreStampPath, &fastStampA) && read_stamp64(jarStampPath, &fastStampB) &&
                        fastStampA != 0 && fastStampB != 0) {
                        w_copy_n(cmdLine, 16384, L"\"");
                        w_cat_n(cmdLine, 16384, javawPath);
                        w_cat_n(cmdLine, 16384, L"\" -XX:+UseG1GC -Xmx1024m -Dsun.java2d.dpiaware=true -jar \"");
                        w_cat_n(cmdLine, 16384, jarPath);
                        w_cat_n(cmdLine, 16384, L"\"");

                        STARTUPINFOW siFast;
                        PROCESS_INFORMATION piFast;
                        for (int i = 0; i < (int)sizeof(siFast); i++) ((uint8_t*)&siFast)[i] = 0;
                        for (int i = 0; i < (int)sizeof(piFast); i++) ((uint8_t*)&piFast)[i] = 0;
                        siFast.cb = (DWORD)sizeof(siFast);
                        if (CreateProcessW(javawPath, cmdLine, 0, 0, 0, 0, 0, exeDir, &siFast, &piFast)) {
                            CloseHandle(piFast.hThread);
                            CloseHandle(piFast.hProcess);
                            return 0;
                        }
                    }
                }

                if (isSetupMode && !isSilent) {
                    int confirm = MessageBoxW(
                        0,
                        L"Welcome to GlideDrop v$versionStr Setup\r\n\r\n"
                        L"This installer will set up GlideDrop (64-bit Cross-Platform P2P File & Link Transfer with bundled Java 21 runtime) on your PC:\r\n\r\n"
                        L"  - Install folder: %LOCALAPPDATA%\\Programs\\GlideDrop\r\n"
                        L"  - Create Desktop & Start Menu shortcuts\r\n"
                        L"  - Configure Windows Firewall for local discovery (UDP 52388)\r\n"
                        L"  - Register uninstaller in Windows Installed Apps\r\n\r\n"
                        L"Click Yes to install GlideDrop v$versionStr now.",
                        L"GlideDrop v$versionStr Setup",
                        MB_YESNO | MB_ICONQUESTION
                    );
                    if (confirm != IDYES) {
                        return 0;
                    }
                }

                HANDLE hExe = CreateFileW(exePath, GENERIC_READ, FILE_SHARE_READ | FILE_SHARE_WRITE, 0, OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL, 0);
                if (hExe == INVALID_HANDLE_VALUE) {
                    MessageBoxW(0, L"Unable to open GlideDrop executable.", L"GlideDrop", MB_OK | MB_ICONERROR);
                    return 2;
                }

                const char expectedMagic[16] = {
                    'G','L','I','D','E','D','R','O','P','_','J','R','E','2','1',0
                };
                uint64_t packOff = 0;
                uint8_t magicBuf[16];
                for (uint64_t off = 4096; off <= 262144; off += 4096) {
                    if (!seek_file64(hExe, off)) break;
                    if (!read_exact(hExe, magicBuf, 16)) break;
                    int match = 1;
                    for (int k = 0; k < 16; k++) {
                        if (magicBuf[k] != (uint8_t)expectedMagic[k]) { match = 0; break; }
                    }
                    if (match) {
                        packOff = off;
                        break;
                    }
                }

                if (packOff == 0) {
                    CloseHandle(hExe);
                    MessageBoxW(0, L"GlideDrop embedded runtime header not found.", L"GlideDrop", MB_OK | MB_ICONERROR);
                    return 3;
                }

                uint64_t jreHash = 0, jarHash = 0, jarOffset = 0, jarSize = 0;
                uint32_t fileCount = 0;
                if (!read_exact(hExe, &jreHash, 8) ||
                    !read_exact(hExe, &jarHash, 8) ||
                    !read_exact(hExe, &jarOffset, 8) ||
                    !read_exact(hExe, &jarSize, 8) ||
                    !read_exact(hExe, &fileCount, 4)) {
                    CloseHandle(hExe);
                    return 4;
                }

                if (envLen > 0) {
                    w_copy(installDir, baseDir);
                    if (isSetupMode) {
                        w_cat(installDir, L"\\Programs\\GlideDrop");
                    } else {
                        w_cat(installDir, L"\\GlideDrop");
                    }
                    ensure_dir_tree(installDir);
                    w_copy(runtimeDir, installDir);
                    w_cat(runtimeDir, L"\\runtime-v$versionStr");
                    ensure_dir_tree(runtimeDir);
                }
                if (envLen == 0 || !dir_exists_w(runtimeDir)) {
                    w_copy(installDir, exeDir);
                    w_copy(runtimeDir, exeDir);
                    w_cat(runtimeDir, L"\\.glidedrop-runtime-v$versionStr");
                    ensure_dir_tree(runtimeDir);
                }

                w_copy(jreStampPath, runtimeDir);
                w_cat(jreStampPath, L"\\.jre_stamp");
                w_copy(jarStampPath, runtimeDir);
                w_cat(jarStampPath, L"\\.jar_stamp");
                w_copy(javawPath, runtimeDir);
                w_cat(javawPath, L"\\jre\\bin\\javaw.exe");
                w_copy(jarPath, runtimeDir);
                w_cat(jarPath, L"\\GlideDrop.jar");

                HANDLE hMutex = CreateMutexW(0, 0, L"Local\\GlideDropRuntimeExtractMutex_v$versionStr");
                if (hMutex) {
                    DWORD waitRes = WaitForSingleObject(hMutex, 120000);
                    if (waitRes != 0 && waitRes != 0x80UL) {
                        CloseHandle(hMutex);
                        CloseHandle(hExe);
                        MessageBoxW(0, L"Another GlideDrop installer is busy. Please try again in a moment.", L"GlideDrop", MB_OK | MB_ICONERROR);
                        return 19;
                    }
                }

                if (isSetupMode) {
                    w_copy(scriptPath, runtimeDir);
                    w_cat(scriptPath, L"\\stop_running.ps1");
                    const char* stopPs1 =
                        "param([string]${'$'}InstallDir = '')\r\n"
                        "${'$'}ErrorActionPreference = 'SilentlyContinue'\r\n"
                        "${'$'}instRoot = if (${'$'}InstallDir) { ${'$'}InstallDir } else { Join-Path ${'$'}env:LOCALAPPDATA 'Programs\\GlideDrop' }\r\n"
                        "${'$'}procs = Get-Process -Name javaw -ErrorAction SilentlyContinue | Where-Object { ${'$'}_.Path -and ${'$'}_.Path.StartsWith(${'$'}instRoot, [System.StringComparison]::OrdinalIgnoreCase) }\r\n"
                        "if (${'$'}procs) { ${'$'}procs | Stop-Process -Force; Start-Sleep -Milliseconds 350 }\r\n";
                    if (write_ascii_file(scriptPath, stopPs1)) {
                        w_copy_n(cmdLine, 16384, L"\"");
                        w_cat_n(cmdLine, 16384, sysPsExe);
                        w_cat_n(cmdLine, 16384, L"\" -NoProfile -NonInteractive -ExecutionPolicy Bypass -WindowStyle Hidden -File \"");
                        w_cat_n(cmdLine, 16384, scriptPath);
                        w_cat_n(cmdLine, 16384, L"\" -InstallDir \"");
                        w_cat_n(cmdLine, 16384, installDir);
                        w_cat_n(cmdLine, 16384, L"\"");
                        run_hidden_command(sysPsExe, cmdLine, installDir, 10000);
                        DeleteFileW(scriptPath);
                    }
                }

                uint64_t curJreStamp = 0;
                int needJre = !read_stamp64(jreStampPath, &curJreStamp) || curJreStamp != jreHash || !file_exists_w(javawPath);
                uint64_t curJarStamp = 0;
                int needJar = isSetupMode || (!read_stamp64(jarStampPath, &curJarStamp) || curJarStamp != jarHash || !file_exists_w(jarPath));

                HWND hSplash = 0;
                if ((needJre || needJar) && !isSilent) {
                    LPCWSTR splashText = isSetupMode
                        ? L"\r\n    GlideDrop v$versionStr Setup\r\n    Installing 64-bit runtime, shortcuts, and firewall rules..."
                        : L"\r\n    GlideDrop v$versionStr\r\n    Preparing self-contained 64-bit runtime...";
                    hSplash = CreateWindowExW(
                        WS_EX_TOPMOST | WS_EX_TOOLWINDOW,
                        L"STATIC",
                        splashText,
                        WS_POPUP | WS_BORDER | WS_VISIBLE,
                        260, 240, 460, 84,
                        0, 0, hInst, 0
                    );
                    if (hSplash) {
                        ShowWindow(hSplash, 5);
                        UpdateWindow(hSplash);
                        pump_messages();
                    }
                }

                int extractErr = 0;
                if (needJre) {
                    DeleteFileW(jreStampPath);
                    uint8_t* compBuf = (uint8_t*)VirtualAlloc(0, 2 * 1024 * 1024, MEM_COMMIT | MEM_RESERVE, PAGE_READWRITE);
                    uint8_t* uncompBuf = (uint8_t*)VirtualAlloc(0, 2 * 1024 * 1024, MEM_COMMIT | MEM_RESERVE, PAGE_READWRITE);
                    if (!compBuf || !uncompBuf) {
                        if (compBuf) VirtualFree(compBuf, 0, MEM_RELEASE);
                        if (uncompBuf) VirtualFree(uncompBuf, 0, MEM_RELEASE);
                        extractErr = 5;
                    } else {
                        char relPathAscii[512];
                        for (uint32_t i = 0; i < fileCount && !extractErr; i++) {
                            uint16_t pathLen = 0;
                            uint32_t uncompSize = 0, chunkCount = 0;
                            if (!read_exact(hExe, &pathLen, 2) || pathLen == 0 || pathLen >= 500) {
                                extractErr = 6;
                                break;
                            }
                            if (!read_exact(hExe, relPathAscii, pathLen) ||
                                !read_exact(hExe, &uncompSize, 4) ||
                                !read_exact(hExe, &chunkCount, 4)) {
                                extractErr = 7;
                                break;
                            }
                            relPathAscii[pathLen] = 0;
                            if (!is_safe_rel_entry(relPathAscii, (int)pathLen)) {
                                extractErr = 6;
                                break;
                            }
                            w_copy(destFilePath, runtimeDir);
                            w_cat(destFilePath, L"\\");
                            w_cat_ascii(destFilePath, relPathAscii, (int)pathLen);
                            ensure_dir_for_file(destFilePath);

                            HANDLE hOut = CreateFileW(destFilePath, GENERIC_WRITE, FILE_SHARE_READ, 0, CREATE_ALWAYS, FILE_ATTRIBUTE_NORMAL, 0);
                            if (hOut == INVALID_HANDLE_VALUE) {
                                extractErr = 8;
                                break;
                            }
                            for (uint32_t c = 0; c < chunkCount; c++) {
                                uint32_t flagAndCompLen = 0, chunkUncompLen = 0;
                                if (!read_exact(hExe, &flagAndCompLen, 4) ||
                                    !read_exact(hExe, &chunkUncompLen, 4)) {
                                    extractErr = 9;
                                    break;
                                }
                                uint32_t isStored = (flagAndCompLen >> 31) & 1U;
                                uint32_t compLen = flagAndCompLen & 0x7FFFFFFFU;
                                if (compLen > 2 * 1024 * 1024 || chunkUncompLen > 2 * 1024 * 1024) {
                                    extractErr = 10;
                                    break;
                                }
                                if (!read_exact(hExe, compBuf, compLen)) {
                                    extractErr = 11;
                                    break;
                                }
                                if (isStored) {
                                    if (!write_exact(hOut, compBuf, compLen)) {
                                        extractErr = 12;
                                        break;
                                    }
                                } else {
                                    int decLen = lz4_decompress_block(compBuf, (int)compLen, uncompBuf, (int)chunkUncompLen);
                                    if (decLen != (int)chunkUncompLen || !write_exact(hOut, uncompBuf, (uint32_t)decLen)) {
                                        extractErr = 13;
                                        break;
                                    }
                                }
                            }
                            CloseHandle(hOut);
                            if ((i & 7U) == 0U) pump_messages();
                        }
                        VirtualFree(compBuf, 0, MEM_RELEASE);
                        VirtualFree(uncompBuf, 0, MEM_RELEASE);
                        if (!extractErr) {
                            write_stamp64(jreStampPath, jreHash);
                        }
                    }
                }

                if (!extractErr && needJar) {
                    DeleteFileW(jarStampPath);
                    if (!seek_file64(hExe, jarOffset)) {
                        extractErr = 14;
                    } else {
                        ensure_dir_for_file(jarPath);
                        HANDLE hJar = CreateFileW(jarPath, GENERIC_WRITE, FILE_SHARE_READ, 0, CREATE_ALWAYS, FILE_ATTRIBUTE_NORMAL, 0);
                        if (hJar == INVALID_HANDLE_VALUE) {
                            extractErr = 15;
                        } else {
                            uint8_t* copyBuf = (uint8_t*)VirtualAlloc(0, 1024 * 1024, MEM_COMMIT | MEM_RESERVE, PAGE_READWRITE);
                            if (!copyBuf) {
                                extractErr = 16;
                            } else {
                                uint64_t rem = jarSize;
                                while (rem > 0) {
                                    uint32_t chunk = (rem > 1048576ULL) ? 1048576U : (uint32_t)rem;
                                    if (!read_exact(hExe, copyBuf, chunk) || !write_exact(hJar, copyBuf, chunk)) {
                                        extractErr = 17;
                                        break;
                                    }
                                    rem -= chunk;
                                    pump_messages();
                                }
                                VirtualFree(copyBuf, 0, MEM_RELEASE);
                            }
                            CloseHandle(hJar);
                            if (!extractErr) {
                                write_stamp64(jarStampPath, jarHash);
                            }
                        }
                    }
                }

                if (!extractErr && isSetupMode) {
                    w_copy(destFilePath, installDir);
                    w_cat(destFilePath, L"\\GlideDrop.exe");
                    if (!copy_file_prefix(hExe, packOff, destFilePath)) {
                        extractErr = 20;
                    }

                    if (!extractErr) {
                        w_copy(destFilePath, installDir);
                        w_cat(destFilePath, L"\\Uninstall.exe");
                        if (!copy_file_prefix(hExe, packOff, destFilePath)) {
                            extractErr = 21;
                        }
                    }

                    if (!extractErr) {
                        w_copy(scriptPath, runtimeDir);
                        w_cat(scriptPath, L"\\install_shortcuts.ps1");
                        const char* installPs1 =
                            "param([string]${'$'}InstallDir = '', [switch]${'$'}Silent)\r\n"
                            "${'$'}ErrorActionPreference = 'SilentlyContinue'\r\n"
                            "${'$'}installDir = if (${'$'}InstallDir) { ${'$'}InstallDir } else { Join-Path ${'$'}env:LOCALAPPDATA 'Programs\\GlideDrop' }\r\n"
                            "${'$'}exePath = Join-Path ${'$'}installDir 'GlideDrop.exe'\r\n"
                            "${'$'}uninstPath = Join-Path ${'$'}installDir 'Uninstall.exe'\r\n"
                            "${'$'}wsh = New-Object -ComObject WScript.Shell\r\n"
                            "${'$'}desktopDir = [Environment]::GetFolderPath('Desktop')\r\n"
                            "if (${'$'}desktopDir) {\r\n"
                            "    ${'$'}lnk = ${'$'}wsh.CreateShortcut((Join-Path ${'$'}desktopDir 'GlideDrop.lnk'))\r\n"
                            "    ${'$'}lnk.TargetPath = ${'$'}exePath\r\n"
                            "    ${'$'}lnk.WorkingDirectory = ${'$'}installDir\r\n"
                            "    ${'$'}lnk.IconLocation = \"${'$'}exePath,0\"\r\n"
                            "    ${'$'}lnk.Description = 'GlideDrop Cross-Platform P2P File & Link Transfer'\r\n"
                            "    ${'$'}lnk.Save()\r\n"
                            "}\r\n"
                            "${'$'}programsDir = [Environment]::GetFolderPath('Programs')\r\n"
                            "if (${'$'}programsDir) {\r\n"
                            "    ${'$'}lnk2 = ${'$'}wsh.CreateShortcut((Join-Path ${'$'}programsDir 'GlideDrop.lnk'))\r\n"
                            "    ${'$'}lnk2.TargetPath = ${'$'}exePath\r\n"
                            "    ${'$'}lnk2.WorkingDirectory = ${'$'}installDir\r\n"
                            "    ${'$'}lnk2.IconLocation = \"${'$'}exePath,0\"\r\n"
                            "    ${'$'}lnk2.Description = 'GlideDrop Cross-Platform P2P File & Link Transfer'\r\n"
                            "    ${'$'}lnk2.Save()\r\n"
                            "}\r\n"
                            "${'$'}regPath = 'HKCU:\\Software\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\GlideDrop'\r\n"
                            "New-Item -Path ${'$'}regPath -Force | Out-Null\r\n"
                            "New-ItemProperty -Path ${'$'}regPath -Name 'DisplayName' -Value 'GlideDrop' -PropertyType String -Force | Out-Null\r\n"
                            "New-ItemProperty -Path ${'$'}regPath -Name 'DisplayVersion' -Value '$versionStr' -PropertyType String -Force | Out-Null\r\n"
                            "New-ItemProperty -Path ${'$'}regPath -Name 'Publisher' -Value 'GlideDrop Open Source' -PropertyType String -Force | Out-Null\r\n"
                            "New-ItemProperty -Path ${'$'}regPath -Name 'InstallLocation' -Value ${'$'}installDir -PropertyType String -Force | Out-Null\r\n"
                            "New-ItemProperty -Path ${'$'}regPath -Name 'DisplayIcon' -Value \"${'$'}exePath,0\" -PropertyType String -Force | Out-Null\r\n"
                            "New-ItemProperty -Path ${'$'}regPath -Name 'UninstallString' -Value \"`\"${'$'}uninstPath`\" --uninstall\" -PropertyType String -Force | Out-Null\r\n"
                            "New-ItemProperty -Path ${'$'}regPath -Name 'QuietUninstallString' -Value \"`\"${'$'}uninstPath`\" --uninstall /S\" -PropertyType String -Force | Out-Null\r\n"
                            "New-ItemProperty -Path ${'$'}regPath -Name 'NoModify' -Value 1 -PropertyType DWord -Force | Out-Null\r\n"
                            "New-ItemProperty -Path ${'$'}regPath -Name 'NoRepair' -Value 1 -PropertyType DWord -Force | Out-Null\r\n"
                            "New-ItemProperty -Path ${'$'}regPath -Name 'EstimatedSize' -Value 163840 -PropertyType DWord -Force | Out-Null\r\n"
                            "${'$'}javawExe = Join-Path ${'$'}installDir 'runtime-v$versionStr\\jre\\bin\\javaw.exe'\r\n"
                            "${'$'}netsh = Join-Path ${'$'}env:SystemRoot 'System32\\netsh.exe'\r\n"
                            "${'$'}psExe = Join-Path ${'$'}env:SystemRoot 'System32\\WindowsPowerShell\\v1.0\\powershell.exe'\r\n"
                            "${'$'}javawQ = ${'$'}javawExe.Replace(\"'\", \"''\")\r\n"
                            "${'$'}netshQ = ${'$'}netsh.Replace(\"'\", \"''\")\r\n"
                            "${'$'}isAdmin = ([Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)\r\n"
                            "if (${'$'}isAdmin) {\r\n"
                            "    & ${'$'}netsh advfirewall firewall delete rule name='GlideDrop P2P Discovery (UDP 52388)' | Out-Null\r\n"
                            "    & ${'$'}netsh advfirewall firewall add rule name='GlideDrop P2P Discovery (UDP 52388)' dir=in action=allow profile=any protocol=UDP localport=52388 | Out-Null\r\n"
                            "    & ${'$'}netsh advfirewall firewall delete rule name='GlideDrop P2P Runtime (mTLS)' | Out-Null\r\n"
                            "    & ${'$'}netsh advfirewall firewall add rule name='GlideDrop P2P Runtime (mTLS)' dir=in action=allow profile=any program=\"${'$'}javawExe\" enable=yes | Out-Null\r\n"
                            "} elseif (-not ${'$'}Silent) {\r\n"
                            "    ${'$'}fwCmd = \"& '\" + ${'$'}netshQ + \"' advfirewall firewall delete rule name='GlideDrop P2P Discovery (UDP 52388)' | Out-Null; & '\" + ${'$'}netshQ + \"' advfirewall firewall add rule name='GlideDrop P2P Discovery (UDP 52388)' dir=in action=allow profile=any protocol=UDP localport=52388 | Out-Null; & '\" + ${'$'}netshQ + \"' advfirewall firewall delete rule name='GlideDrop P2P Runtime (mTLS)' | Out-Null; & '\" + ${'$'}netshQ + \"' advfirewall firewall add rule name='GlideDrop P2P Runtime (mTLS)' dir=in action=allow profile=any program='\" + ${'$'}javawQ + \"' enable=yes | Out-Null\"\r\n"
                            "    ${'$'}b64 = [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes(${'$'}fwCmd))\r\n"
                            "    Start-Process -FilePath ${'$'}psExe -Verb RunAs -WindowStyle Hidden -Wait -ArgumentList @('-NoProfile','-NonInteractive','-ExecutionPolicy','Bypass','-EncodedCommand',${'$'}b64)\r\n"
                            "}\r\n";
                        if (write_ascii_file(scriptPath, installPs1)) {
                            w_copy_n(cmdLine, 16384, L"\"");
                            w_cat_n(cmdLine, 16384, sysPsExe);
                            w_cat_n(cmdLine, 16384, L"\" -NoProfile -NonInteractive -ExecutionPolicy Bypass -WindowStyle Hidden -File \"");
                            w_cat_n(cmdLine, 16384, scriptPath);
                            w_cat_n(cmdLine, 16384, L"\" -InstallDir \"");
                            w_cat_n(cmdLine, 16384, installDir);
                            w_cat_n(cmdLine, 16384, isSilent ? L"\" -Silent" : L"\"");
                            run_hidden_command(sysPsExe, cmdLine, installDir, 25000);
                            DeleteFileW(scriptPath);
                        }
                    }
                }

                if (hSplash) DestroyWindow(hSplash);
                CloseHandle(hExe);
                if (hMutex) {
                    ReleaseMutex(hMutex);
                    CloseHandle(hMutex);
                }
                if (extractErr) {
                    MessageBoxW(0, L"Failed to prepare GlideDrop self-contained runtime. Please check available disk space and try again.", L"GlideDrop", MB_OK | MB_ICONERROR);
                    return extractErr;
                }

                if (isSetupMode && !isSilent) {
                    MessageBoxW(
                        0,
                        L"GlideDrop v$versionStr has been installed successfully!\r\n\r\n"
                        L"  - Desktop & Start Menu shortcuts created\r\n"
                        L"  - Installed to %LOCALAPPDATA%\\Programs\\GlideDrop\r\n\r\n"
                        L"Click OK to launch GlideDrop.",
                        L"GlideDrop v$versionStr Setup",
                        MB_OK | MB_ICONINFORMATION
                    );
                }
                if (isSetupMode && isSilent) {
                    return 0;
                }

                w_copy_n(cmdLine, 16384, L"\"");
                w_cat_n(cmdLine, 16384, javawPath);
                w_cat_n(cmdLine, 16384, L"\" -XX:+UseG1GC -Xmx1024m -Dsun.java2d.dpiaware=true -jar \"");
                w_cat_n(cmdLine, 16384, jarPath);
                w_cat_n(cmdLine, 16384, L"\"");

                STARTUPINFOW si;
                PROCESS_INFORMATION pi;
                for (int i = 0; i < (int)sizeof(si); i++) ((uint8_t*)&si)[i] = 0;
                for (int i = 0; i < (int)sizeof(pi); i++) ((uint8_t*)&pi)[i] = 0;
                si.cb = (DWORD)sizeof(si);

                LPCWSTR launchWorkDir = isSetupMode ? installDir : exeDir;
                if (!CreateProcessW(javawPath, cmdLine, 0, 0, 0, 0, 0, launchWorkDir, &si, &pi)) {
                    MessageBoxW(0, L"Failed to launch embedded GlideDrop Java 21 runtime.", L"GlideDrop", MB_OK | MB_ICONERROR);
                    return 18;
                }
                CloseHandle(pi.hThread);
                CloseHandle(pi.hProcess);
                return 0;
            }
        """.trimIndent() + "\n"
        outFile.writeText(cCode, Charsets.US_ASCII)
    }

    private fun writeWindowsIco(outFile: File) {
        outFile.parentFile.mkdirs()
        val size = 64
        val img = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
        val g = img.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.paint = GradientPaint(0f, 0f, AwtColor(0x53, 0x60, 0xF5), size.toFloat(), size.toFloat(), AwtColor(0x3E, 0x4A, 0xE0))
        g.fill(RoundRectangle2D.Float(2f, 2f, (size - 4).toFloat(), (size - 4).toFloat(), 16f, 16f))

        g.color = AwtColor.WHITE
        g.stroke = BasicStroke(5.0f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        val plane = Path2D.Float().apply {
            moveTo(size * 0.22f, size * 0.50f)
            lineTo(size * 0.78f, size * 0.24f)
            lineTo(size * 0.56f, size * 0.78f)
            lineTo(size * 0.45f, size * 0.56f)
            closePath()
        }
        g.draw(plane)
        g.dispose()

        val pngBytes = ByteArrayOutputStream().also { ImageIO.write(img, "png", it) }.toByteArray()
        val icoBuf = ByteBuffer.allocate(6 + 16 + pngBytes.size).order(ByteOrder.LITTLE_ENDIAN)
        icoBuf.putShort(0)
        icoBuf.putShort(1)
        icoBuf.putShort(1)
        icoBuf.put(size.toByte())
        icoBuf.put(size.toByte())
        icoBuf.put(0)
        icoBuf.put(0)
        icoBuf.putShort(1)
        icoBuf.putShort(32)
        icoBuf.putInt(pngBytes.size)
        icoBuf.putInt(22)
        icoBuf.put(pngBytes)
        outFile.writeBytes(icoBuf.array())
    }

    @TaskAction
    fun buildExe() {
        val versionStr = appVersion.get()
        val workDir = workOutputDir.get().asFile
        val releaseExeFile = releaseExeOutputFile.get().asFile
        val releaseSetupExeFile = releaseSetupExeOutputFile.get().asFile
        workDir.mkdirs()
        releaseExeFile.parentFile.mkdirs()
        releaseSetupExeFile.parentFile.mkdirs()

        // 1. Assemble Windows x64 Self-Contained Fat JAR
        val fatJarFile = File(workDir, "GlideDrop-v$versionStr-windows-x64.jar")
        val seenEntries = HashSet<String>()
        val mergedServices = LinkedHashMap<String, LinkedHashSet<String>>()
        ZipOutputStream(fatJarFile.outputStream().buffered()).use { zos ->
            seenEntries.add("META-INF/MANIFEST.MF")
            zos.putNextEntry(ZipEntry("META-INF/MANIFEST.MF"))
            val manifestText = "Manifest-Version: 1.0\r\nMain-Class: io.github.jakharamit44.glidedrop.MainKt\r\nImplementation-Version: $versionStr\r\nMulti-Release: true\r\n\r\n"
            zos.write(manifestText.toByteArray(Charsets.UTF_8))
            zos.closeEntry()

            val sourceJars = listOf(desktopJarFile.get().asFile) + windowsRuntimeJars.files
            for (jar in sourceJars) {
                if (!jar.isFile || !jar.name.endsWith(".jar")) continue
                if (jar.name.contains("macos") || jar.name.contains("darwin")) continue
                ZipFile(jar).use { zf ->
                    val entries = zf.entries()
                    while (entries.hasMoreElements()) {
                        val entry = entries.nextElement()
                        val name = entry.name
                        if (entry.isDirectory) continue
                        if (name.equals("META-INF/MANIFEST.MF", ignoreCase = true)) continue
                        if (name.startsWith("META-INF/services/") && name.length > "META-INF/services/".length) {
                            val lines = zf.getInputStream(entry).bufferedReader(Charsets.UTF_8).readLines()
                            val bucket = mergedServices.getOrPut(name) { LinkedHashSet() }
                            for (line in lines) {
                                val trimmed = line.trim()
                                if (trimmed.isNotEmpty() && !trimmed.startsWith("#")) {
                                    bucket.add(trimmed)
                                }
                            }
                            continue
                        }
                        if (name.startsWith("META-INF/") && (
                                name.endsWith(".SF") || name.endsWith(".DSA") || name.endsWith(".RSA")
                                )
                        ) {
                            continue
                        }
                        if (name.startsWith("META-INF/versions/")) {
                            val verNum = name.removePrefix("META-INF/versions/").substringBefore('/').toIntOrNull()
                            if (verNum == null || verNum > EMBEDDED_JRE_MAJOR_VERSION) continue
                        }
                        if (seenEntries.add(name)) {
                            zos.putNextEntry(ZipEntry(name))
                            zf.getInputStream(entry).use { it.copyTo(zos) }
                            zos.closeEntry()
                        }
                    }
                }
            }
            for ((serviceName, providers) in mergedServices) {
                if (providers.isNotEmpty() && seenEntries.add(serviceName)) {
                    zos.putNextEntry(ZipEntry(serviceName))
                    val payload = (providers.joinToString("\n") + "\n").toByteArray(Charsets.UTF_8)
                    zos.write(payload)
                    zos.closeEntry()
                }
            }
        }

        // Verify every bundled .class entry is compatible with the embedded JRE
        ZipFile(fatJarFile).use { zf ->
            val hdr = ByteArray(8)
            var checkedClasses = 0
            var maxSeenMajor = 0
            val entries = zf.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                val name = entry.name
                if (entry.isDirectory || !name.endsWith(".class") || name.startsWith("META-INF/versions/")) continue
                zf.getInputStream(entry).use { inp ->
                    var off = 0
                    while (off < 8) {
                        val n = inp.read(hdr, off, 8 - off)
                        if (n <= 0) break
                        off += n
                    }
                    check(off == 8 && hdr[0] == 0xCA.toByte() && hdr[1] == 0xFE.toByte() && hdr[2] == 0xBA.toByte() && hdr[3] == 0xBE.toByte()) {
                        "Invalid JVM class header in Windows fat JAR: $name"
                    }
                    val major = ((hdr[6].toInt() and 0xFF) shl 8) or (hdr[7].toInt() and 0xFF)
                    check(major <= EMBEDDED_JRE_MAX_CLASS_MAJOR) {
                        "Windows fat JAR class '$name' has bytecode major version $major (> $EMBEDDED_JRE_MAX_CLASS_MAJOR supported by embedded Java $EMBEDDED_JRE_MAJOR_VERSION)"
                    }
                    if (major > maxSeenMajor) maxSeenMajor = major
                    checkedClasses++
                }
            }
            println("[+] Verified $checkedClasses classes in Windows fat JAR (max class major=$maxSeenMajor <= $EMBEDDED_JRE_MAX_CLASS_MAJOR)")
        }

        // 2. Extract Launch4j Windows PE linker & resource compiler
        val l4jExtractDir = File(workDir, "launch4j-tools")
        l4jExtractDir.mkdirs()
        for (jar in launch4jWorkdirJars.files) {
            ZipFile(jar).use { zf ->
                val entries = zf.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    val dest = File(l4jExtractDir, entry.name)
                    if (entry.isDirectory) {
                        dest.mkdirs()
                    } else {
                        dest.parentFile.mkdirs()
                        zf.getInputStream(entry).use { inp ->
                            dest.outputStream().use { out -> inp.copyTo(out) }
                        }
                        if (dest.parentFile.name == "bin") {
                            dest.setExecutable(true)
                        }
                    }
                }
            }
        }

        val toolRoot = l4jExtractDir.listFiles()?.firstOrNull { it.isDirectory && File(it, "bin").isDirectory }
            ?: l4jExtractDir
        val binDir = File(toolRoot, "bin")
        val w32apiDir = File(toolRoot, "w32api")
        val windresBin = File(binDir, "windres").let { if (it.isFile) it else File(binDir, "windres.exe") }
        val ldBin = File(binDir, "ld").let { if (it.isFile) it else File(binDir, "ld.exe") }

        val icoFile = File(workDir, "GlideDrop.ico")
        writeWindowsIco(icoFile)

        // 3. Generate Win32 RC resource scripts & compile both Portable and Setup Installer PE32 stubs
        val vParts = versionStr.split('.').map { it.toIntOrNull() ?: 0 }
        val vMaj = vParts.getOrElse(0) { 3 }
        val vMin = vParts.getOrElse(1) { 0 }
        val vPat = vParts.getOrElse(2) { 9 }
        val clangBin = listOf("/usr/bin/clang", "clang").firstOrNull { cand ->
            cand == "clang" || File(cand).canExecute()
        } ?: "clang"

        fun compileWin32Stub(
            baseName: String,
            fileDesc: String,
            origFilename: String,
            isSetupInstaller: Boolean
        ): File {
            val rcFile = File(workDir, "$baseName.rc")
            val rcContent = """
                1 ICON "${icoFile.absolutePath.replace("\\", "\\\\")}"
                1 VERSIONINFO
                FILEVERSION $vMaj, $vMin, $vPat, 0
                PRODUCTVERSION $vMaj, $vMin, $vPat, 0
                FILEFLAGSMASK 0
                FILEOS 0x40000
                FILETYPE 1
                {
                    BLOCK "StringFileInfo"
                    {
                        BLOCK "040904E4"
                        {
                            VALUE "CompanyName", "GlideDrop"
                            VALUE "FileDescription", "$fileDesc"
                            VALUE "FileVersion", "$versionStr.0"
                            VALUE "InternalName", "GlideDrop"
                            VALUE "LegalCopyright", "Copyright (c) 2026 Amit Jakhar. All rights reserved."
                            VALUE "OriginalFilename", "$origFilename"
                            VALUE "ProductName", "GlideDrop"
                            VALUE "ProductVersion", "$versionStr.0"
                        }
                    }
                    BLOCK "VarFileInfo"
                    {
                        VALUE "Translation", 0x0409, 0x04E4
                    }
                }
                1 RCDATA BEGIN "jre;%JAVA_HOME%;%PATH%\0" END
                10 RCDATA BEGIN "GlideDrop\0" END
            """.trimIndent() + "\n"
            rcFile.writeText(rcContent, Charsets.US_ASCII)

            val resObjFile = File(workDir, "${baseName}_res.o")
            val cFile = File(workDir, "${baseName}.c")
            val objFile = File(workDir, "${baseName}.o")
            val stubOutFile = File(workDir, "${baseName}_stub.exe")

            writeWin32BootstrapSource(cFile, versionStr, isSetupInstaller = isSetupInstaller)

            val ccProc = ProcessBuilder(
                clangBin,
                "--target=i686-pc-windows-gnu",
                "-O2",
                "-fno-stack-protector",
                "-mno-sse",
                "-c",
                cFile.absolutePath,
                "-o",
                objFile.absolutePath
            ).redirectErrorStream(true).start()
            val ccOut = ccProc.inputStream.bufferedReader().readText()
            check(ccProc.waitFor() == 0) { "clang Win32 compile ($baseName) failed: $ccOut" }

            val rcProc = ProcessBuilder(
                windresBin.absolutePath,
                "--preprocessor=cat",
                "-J", "rc",
                "-O", "coff",
                "-F", "pe-i386",
                rcFile.absolutePath,
                resObjFile.absolutePath
            ).redirectErrorStream(true).start()
            val rcOut = rcProc.inputStream.bufferedReader().readText()
            check(rcProc.waitFor() == 0) { "windres ($baseName) failed: $rcOut" }

            val ldProc = ProcessBuilder(
                ldBin.absolutePath,
                "-mi386pe",
                "--oformat", "pei-i386",
                "--nxcompat",
                "--subsystem", "windows",
                "-s",
                "${w32apiDir.absolutePath}/crt2.o",
                objFile.absolutePath,
                resObjFile.absolutePath,
                "${w32apiDir.absolutePath}/libmingw32.a",
                "${w32apiDir.absolutePath}/libgcc.a",
                "${w32apiDir.absolutePath}/libmoldname.a",
                "${w32apiDir.absolutePath}/libmingwex.a",
                "${w32apiDir.absolutePath}/libmsvcrt.a",
                "${w32apiDir.absolutePath}/libkernel32.a",
                "${w32apiDir.absolutePath}/libuser32.a",
                "${w32apiDir.absolutePath}/libadvapi32.a",
                "${w32apiDir.absolutePath}/libshell32.a",
                "${w32apiDir.absolutePath}/libmingw32.a",
                "${w32apiDir.absolutePath}/libgcc.a",
                "${w32apiDir.absolutePath}/libmoldname.a",
                "${w32apiDir.absolutePath}/libmingwex.a",
                "${w32apiDir.absolutePath}/libmsvcrt.a",
                "-o", stubOutFile.absolutePath
            ).redirectErrorStream(true).start()
            val ldOut = ldProc.inputStream.bufferedReader().readText()
            check(ldProc.waitFor() == 0) { "ld ($baseName) failed: $ldOut" }
            return stubOutFile
        }

        val portableStubExeFile = compileWin32Stub(
            baseName = "glidedrop_bootstrap",
            fileDesc = "GlideDrop Cross-Platform P2P Transfer (KMP Self-Contained)",
            origFilename = "GlideDrop-v$versionStr.exe",
            isSetupInstaller = false
        )
        val setupStubExeFile = compileWin32Stub(
            baseName = "glidedrop_setup",
            fileDesc = "GlideDrop Setup Installer (x64 Self-Contained with Java 21)",
            origFilename = "GlideDrop-Setup-v$versionStr.exe",
            isSetupInstaller = true
        )

        // 4. Prepare self-contained LZ4-compressed Windows x64 Temurin 21 JRE pack
        val cacheDir = jreCacheDir.get().asFile
        val jreZipFile = ensureWindowsJreZip(cacheDir)
        val packKey = "${TEMURIN21_WIN_X64_JRE_SHA256.take(12)}_${JRE_SKIP_SUFFIXES.joinToString(",").hashCode().toUInt()}"
        val cachedPackFile = File(cacheDir, "temurin21-win-x64-jre-$packKey.lz4pack")
        val cachedCountFile = File(cacheDir, "temurin21-win-x64-jre-$packKey.count")
        val jreFileCount = if (cachedPackFile.isFile && cachedPackFile.length() > 1_000_000L && cachedCountFile.isFile) {
            cachedCountFile.readText().trim().toInt()
        } else {
            println("[*] Compressing Windows x64 Temurin 21 JRE into LZ4 runtime pack...")
            val count = buildCompressedJrePack(jreZipFile, cachedPackFile)
            cachedCountFile.writeText(count.toString())
            count
        }
        val jreHash = sha256Prefix64(cachedPackFile)
        val jarHash = sha256Prefix64(fatJarFile)
        val jarSize = fatJarFile.length()

        fun assembleSelfContainedWindowsExe(stubFile: File, workOutFile: File, releaseOutFile: File) {
            val stubLen = stubFile.length()
            val packOffset = ((stubLen + 4095L) / 4096L) * 4096L
            check(packOffset <= 262_144L) { "PE stub packOffset $packOffset exceeds bootstrapper scan window (262144)" }
            val padLen = (packOffset - stubLen).toInt()
            val headerSize = 52L
            val jarOffset = packOffset + headerSize + cachedPackFile.length()

            val headerBuf = ByteBuffer.allocate(headerSize.toInt()).order(ByteOrder.LITTLE_ENDIAN)
            val magicBytes = "GLIDEDROP_JRE21\u0000".toByteArray(Charsets.US_ASCII)
            check(magicBytes.size == 16)
            headerBuf.put(magicBytes)
            headerBuf.putLong(jreHash)
            headerBuf.putLong(jarHash)
            headerBuf.putLong(jarOffset)
            headerBuf.putLong(jarSize)
            headerBuf.putInt(jreFileCount)

            workOutFile.outputStream().buffered(1_048_576).use { exeOut ->
                stubFile.inputStream().use { it.copyTo(exeOut) }
                if (padLen > 0) {
                    exeOut.write(ByteArray(padLen))
                }
                exeOut.write(headerBuf.array())
                cachedPackFile.inputStream().buffered(1_048_576).use { it.copyTo(exeOut, 1_048_576) }
                fatJarFile.inputStream().buffered(1_048_576).use { it.copyTo(exeOut, 1_048_576) }
            }
            workOutFile.copyTo(releaseOutFile, overwrite = true)
        }

        val finalExeFile = File(workDir, "GlideDrop-v$versionStr.exe")
        val finalSetupExeFile = File(workDir, "GlideDrop-Setup-v$versionStr.exe")
        assembleSelfContainedWindowsExe(portableStubExeFile, finalExeFile, releaseExeFile)
        assembleSelfContainedWindowsExe(setupStubExeFile, finalSetupExeFile, releaseSetupExeFile)

        println(
            "[+] Generated Self-Contained Windows x64 Portable Executable: " +
                "${releaseExeFile.absolutePath} (${releaseExeFile.length() / (1024 * 1024)} MB, $jreFileCount JRE files)"
        )
        println(
            "[+] Generated Self-Contained Windows x64 Setup Installer: " +
                "${releaseSetupExeFile.absolutePath} (${releaseSetupExeFile.length() / (1024 * 1024)} MB, $jreFileCount JRE files)"
        )
    }
}

tasks.register<PackageWindowsExeTask>("packageWindowsExe") {
    group = "distribution"
    description = "Packages GlideDrop KMP Desktop app for Windows x64 as both a portable .exe and a Windows Setup Installer .exe with bundled Java 21 runtime"
    val desktopJarTask = tasks.named<org.gradle.jvm.tasks.Jar>("desktopJar")
    dependsOn(desktopJarTask)
    desktopJarFile.set(desktopJarTask.flatMap { it.archiveFile })
    windowsRuntimeJars.from(windowsDesktopRuntime)
    launch4jWorkdirJars.from(launch4jWorkdir)
    appVersion.set(appVersionName)
    jreCacheDir.set(rootProject.file(".gradle/windows-jre-cache"))
    workOutputDir.set(layout.buildDirectory.dir("windows"))
    releaseExeOutputFile.set(rootProject.file("../../release/GlideDrop-v$appVersionName.exe"))
    releaseSetupExeOutputFile.set(rootProject.file("../../release/GlideDrop-Setup-v$appVersionName.exe"))
}

tasks.named("desktopTest") {
    mustRunAfter("packageWindowsExe")
}
