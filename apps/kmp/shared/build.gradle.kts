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

val proguardTool = configurations.create("proguardTool") {
    isCanBeConsumed = false
    isCanBeResolved = true
}

val zstdJniTool = configurations.create("zstdJniTool") {
    isCanBeConsumed = false
    isCanBeResolved = true
}

dependencies {
    proguardTool("com.guardsquare:proguard-base:7.10.0")
    zstdJniTool("com.github.luben:zstd-jni:1.5.7-29")
}

@DisableCachingByDefault(because = "Produces platform release executable")
abstract class PackageWindowsExeTask : DefaultTask() {
    @get:InputFile
    abstract val desktopJarFile: RegularFileProperty

    @get:InputFiles
    abstract val windowsRuntimeJars: ConfigurableFileCollection

    @get:InputFiles
    abstract val launch4jWorkdirJars: ConfigurableFileCollection

    @get:InputFiles
    abstract val proguardClasspath: ConfigurableFileCollection

    @get:InputFiles
    abstract val zstdJniClasspath: ConfigurableFileCollection

    @get:InputFile
    abstract val proguardRulesFile: RegularFileProperty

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
        private const val TEMURIN21_TAG = "21.0.13.1_2"
        private const val TEMURIN21_WIN_X64_JDK_NAME = "OpenJDK21U-jdk_x64_windows_hotspot_21.0.13.1_2.zip"
        private const val TEMURIN21_WIN_X64_JDK_URL =
            "https://github.com/adoptium/temurin21-binaries/releases/download/jdk-21.0.13.1%2B2/$TEMURIN21_WIN_X64_JDK_NAME"
        private const val TEMURIN21_WIN_X64_JDK_SHA256 =
            "bbebea1469996b276683c9299c227b294f85c847039c82633218186a4ad4fbf2"

        private const val TEMURIN21_MAC_AARCH64_JDK_NAME = "OpenJDK21U-jdk_aarch64_mac_hotspot_21.0.13.1_2.tar.gz"
        private const val TEMURIN21_MAC_AARCH64_JDK_URL =
            "https://github.com/adoptium/temurin21-binaries/releases/download/jdk-21.0.13.1%2B2/$TEMURIN21_MAC_AARCH64_JDK_NAME"
        private const val TEMURIN21_MAC_AARCH64_JDK_SHA256 =
            "48067f2b7c958ed104a9d8a5749be7d25220b0a356b4d2d1bcfaab3e16ad0b14"

        private const val TEMURIN21_MAC_X64_JDK_NAME = "OpenJDK21U-jdk_x64_mac_hotspot_21.0.13.1_2.tar.gz"
        private const val TEMURIN21_MAC_X64_JDK_URL =
            "https://github.com/adoptium/temurin21-binaries/releases/download/jdk-21.0.13.1%2B2/$TEMURIN21_MAC_X64_JDK_NAME"
        private const val TEMURIN21_MAC_X64_JDK_SHA256 =
            "1b5eff1741bb83d32e2e19aade71452bb42e40f047c01d3e178d438304c9a26d"

        private const val TEMURIN21_LINUX_X64_JDK_NAME = "OpenJDK21U-jdk_x64_linux_hotspot_21.0.13.1_2.tar.gz"
        private const val TEMURIN21_LINUX_X64_JDK_URL =
            "https://github.com/adoptium/temurin21-binaries/releases/download/jdk-21.0.13.1%2B2/$TEMURIN21_LINUX_X64_JDK_NAME"
        private const val TEMURIN21_LINUX_X64_JDK_SHA256 =
            "bb8a93f9ae6e7a693b2b721e85dbeff26ae1a77447985a8d7afcdd9c7cf6222e"

        private const val TEMURIN21_LINUX_AARCH64_JDK_NAME = "OpenJDK21U-jdk_aarch64_linux_hotspot_21.0.13.1_2.tar.gz"
        private const val TEMURIN21_LINUX_AARCH64_JDK_URL =
            "https://github.com/adoptium/temurin21-binaries/releases/download/jdk-21.0.13.1%2B2/$TEMURIN21_LINUX_AARCH64_JDK_NAME"
        private const val TEMURIN21_LINUX_AARCH64_JDK_SHA256 =
            "8c72816a6b308842d5ed1f13e5826b69c567da4784f7238d7e800efa71fe54b1"

        private const val ZSTD_SRC_ARCHIVE_NAME = "zstd-1.5.7.tar.gz"
        private const val ZSTD_SRC_URL =
            "https://github.com/facebook/zstd/releases/download/v1.5.7/$ZSTD_SRC_ARCHIVE_NAME"
        private const val ZSTD_SRC_SHA256 =
            "eb33e51f49a15e023950cd7825ca74a4a2b43db8354825ac24fc1b7ee09e6fa3"

        private const val EMBEDDED_JRE_MAJOR_VERSION = 21
        private const val EMBEDDED_JRE_MAX_CLASS_MAJOR = 65
        private const val ZSTD_LEVEL = 19

        private val REQUIRED_DYNAMIC_MODULES = listOf(
            "java.base",
            "java.desktop",
            "java.logging",
            "java.prefs",
            "jdk.crypto.ec",
            "jdk.unsupported"
        )

        private val JRE_SKIP_SUFFIXES = listOf(
            ".jsa", ".pdb", ".map", ".lib", "jrt-fs.jar", "jdwp.dll", "dt_socket.dll", "dt_shmem.dll",
            "rmiregistry.exe", "keytool.exe", "jfr.exe", "jrunscript.exe", "jabswitch.exe",
            "jaccessinspector.exe", "jaccesswalker.exe", "kinit.exe", "klist.exe", "ktab.exe"
        )
    }

    private data class HostArchiveSpec(
        val fileName: String,
        val url: String,
        val sha256: String,
        val isZip: Boolean
    )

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

    private fun downloadAndVerify(cacheDir: File, fileName: String, url: String, expectedSha256: String, label: String): File {
        cacheDir.mkdirs()
        val dest = File(cacheDir, fileName)
        if (dest.isFile && sha256Hex(dest).equals(expectedSha256, ignoreCase = true)) {
            return dest
        }
        println("[*] Downloading $label...")
        val tmp = File(cacheDir, "$fileName.tmp")
        URI(url).toURL().openStream().use { inp ->
            tmp.outputStream().buffered(262_144).use { out ->
                inp.copyTo(out, 262_144)
            }
        }
        val actualSha = sha256Hex(tmp)
        check(actualSha.equals(expectedSha256, ignoreCase = true)) {
            "$label SHA-256 mismatch: expected $expectedSha256, got $actualSha"
        }
        tmp.copyTo(dest, overwrite = true)
        tmp.delete()
        return dest
    }

    private fun extractZip(zipFile: File, destDir: File, prefixStrip: Boolean = false) {
        destDir.mkdirs()
        val canonicalDest = destDir.canonicalPath
        ZipFile(zipFile).use { zf ->
            val entries = zf.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                var name = entry.name.replace('\\', '/')
                if (prefixStrip && name.contains('/')) {
                    name = name.substringAfter('/')
                }
                if (name.isEmpty()) continue
                val target = File(destDir, name)
                val canonicalTarget = target.canonicalPath
                check(canonicalTarget == canonicalDest || canonicalTarget.startsWith(canonicalDest + File.separator)) {
                    "Unsafe zip entry path: ${entry.name}"
                }
                if (entry.isDirectory) {
                    target.mkdirs()
                } else {
                    target.parentFile.mkdirs()
                    zf.getInputStream(entry).use { inp ->
                        target.outputStream().buffered(65_536).use { out ->
                            inp.copyTo(out, 65_536)
                        }
                    }
                    if (name.startsWith("bin/") || name.contains("/bin/")) {
                        target.setExecutable(true)
                    }
                }
            }
        }
    }

    private fun extractTarGz(tarGzFile: File, destDir: File, stripComponents: Int = 1) {
        if (destDir.exists()) destDir.deleteRecursively()
        destDir.mkdirs()
        val proc = ProcessBuilder(
            "tar", "-xzf", tarGzFile.absolutePath,
            "-C", destDir.absolutePath,
            "--strip-components=$stripComponents"
        ).redirectErrorStream(true).start()
        val out = proc.inputStream.bufferedReader().readText()
        check(proc.waitFor() == 0) { "tar extraction failed for ${tarGzFile.name}: $out" }
    }

    private fun findJdkHome(rootDir: File, requireJmods: Boolean = false): File? {
        val candidates = listOf(
            rootDir,
            File(rootDir, "Contents/Home"),
            *(rootDir.listFiles()?.filter { it.isDirectory }?.flatMap { listOf(it, File(it, "Contents/Home")) }?.toTypedArray() ?: emptyArray())
        )
        return candidates.firstOrNull { dir ->
            val rel = File(dir, "release")
            val okRel = rel.isFile && rel.readText(Charsets.UTF_8).contains("JAVA_VERSION=\"${EMBEDDED_JRE_MAJOR_VERSION}.")
            val okJmods = !requireJmods || File(dir, "jmods/java.base.jmod").isFile
            okRel && okJmods
        }
    }

    private fun hostTool(jdkHome: File, toolName: String): File {
        val isWin = System.getProperty("os.name").orEmpty().lowercase().contains("win")
        val ext = if (isWin) ".exe" else ""
        val f = File(jdkHome, "bin/$toolName$ext")
        check(f.isFile) { "Missing JDK 21 tool: ${f.absolutePath}" }
        return f
    }

    private fun ensureWindowsJdk21Home(cacheDir: File): File {
        val winJdkZip = downloadAndVerify(
            cacheDir = cacheDir,
            fileName = TEMURIN21_WIN_X64_JDK_NAME,
            url = TEMURIN21_WIN_X64_JDK_URL,
            expectedSha256 = TEMURIN21_WIN_X64_JDK_SHA256,
            label = "Temurin 21 Windows x64 JDK"
        )
        val extractRoot = File(cacheDir, "win-jdk-$TEMURIN21_TAG")
        val marker = File(extractRoot, ".sha256")
        val existing = if (marker.isFile && marker.readText().trim().equals(TEMURIN21_WIN_X64_JDK_SHA256, ignoreCase = true)) {
            findJdkHome(extractRoot, requireJmods = true)
        } else {
            null
        }
        if (existing != null) return existing

        if (extractRoot.exists()) extractRoot.deleteRecursively()
        println("[*] Extracting Temurin 21 Windows x64 JDK (for jmods)...")
        extractZip(winJdkZip, extractRoot, prefixStrip = false)
        val home = findJdkHome(extractRoot, requireJmods = true)
            ?: error("Extracted Windows JDK 21 is missing release or jmods/java.base.jmod in ${extractRoot.absolutePath}")
        marker.writeText(TEMURIN21_WIN_X64_JDK_SHA256)
        return home
    }

    private fun ensureHostJdk21Home(cacheDir: File, winJdkHome: File): File {
        val currentJavaHome = File(System.getProperty("java.home"))
        val currentRel = File(currentJavaHome, "release")
        if (currentRel.isFile && currentRel.readText(Charsets.UTF_8).contains("JAVA_VERSION=\"${EMBEDDED_JRE_MAJOR_VERSION}.")) {
            val hasJlink = File(currentJavaHome, "bin/jlink").canExecute() || File(currentJavaHome, "bin/jlink.exe").canExecute()
            val hasJdeps = File(currentJavaHome, "bin/jdeps").canExecute() || File(currentJavaHome, "bin/jdeps.exe").canExecute()
            if (hasJlink && hasJdeps) {
                return currentJavaHome
            }
        }

        val os = System.getProperty("os.name").orEmpty().lowercase()
        val arch = System.getProperty("os.arch").orEmpty().lowercase()
        if (os.contains("win") && (arch.contains("amd64") || arch.contains("x86_64"))) {
            return winJdkHome
        }
        val spec = when {
            (os.contains("mac") || os.contains("darwin")) && (arch.contains("aarch64") || arch.contains("arm64")) ->
                HostArchiveSpec(TEMURIN21_MAC_AARCH64_JDK_NAME, TEMURIN21_MAC_AARCH64_JDK_URL, TEMURIN21_MAC_AARCH64_JDK_SHA256, false)
            (os.contains("mac") || os.contains("darwin")) ->
                HostArchiveSpec(TEMURIN21_MAC_X64_JDK_NAME, TEMURIN21_MAC_X64_JDK_URL, TEMURIN21_MAC_X64_JDK_SHA256, false)
            os.contains("linux") && (arch.contains("aarch64") || arch.contains("arm64")) ->
                HostArchiveSpec(TEMURIN21_LINUX_AARCH64_JDK_NAME, TEMURIN21_LINUX_AARCH64_JDK_URL, TEMURIN21_LINUX_AARCH64_JDK_SHA256, false)
            os.contains("linux") ->
                HostArchiveSpec(TEMURIN21_LINUX_X64_JDK_NAME, TEMURIN21_LINUX_X64_JDK_URL, TEMURIN21_LINUX_X64_JDK_SHA256, false)
            else -> error("Unsupported build host OS/arch for Temurin 21 JDK download: $os / $arch")
        }

        val archiveFile = downloadAndVerify(
            cacheDir = cacheDir,
            fileName = spec.fileName,
            url = spec.url,
            expectedSha256 = spec.sha256,
            label = "Temurin 21 Host JDK ($os/$arch)"
        )
        val extractRoot = File(cacheDir, "host-jdk-$TEMURIN21_TAG")
        val existing = findJdkHome(extractRoot, requireJmods = false)
        if (existing != null) {
            val jl = File(existing, "bin/jlink")
            val jd = File(existing, "bin/jdeps")
            if (jl.canExecute() && jd.canExecute()) {
                return existing
            }
        }
        println("[*] Extracting Temurin 21 Host JDK...")
        extractTarGz(archiveFile, extractRoot, stripComponents = 1)
        return findJdkHome(extractRoot, requireJmods = false)
            ?: error("Extracted host JDK 21 invalid at ${extractRoot.absolutePath}")
    }

    private fun ensureZstd157LibDir(cacheDir: File): File {
        val tgz = downloadAndVerify(
            cacheDir = cacheDir,
            fileName = ZSTD_SRC_ARCHIVE_NAME,
            url = ZSTD_SRC_URL,
            expectedSha256 = ZSTD_SRC_SHA256,
            label = "Zstandard 1.5.7 source"
        )
        val extractRoot = File(cacheDir, "zstd-src-1.5.7")
        val libDir = File(extractRoot, "lib")
        val checkFile = File(libDir, "decompress/zstd_decompress.c")
        val marker = File(extractRoot, ".sha256")
        if (checkFile.isFile && marker.isFile && marker.readText().trim().equals(ZSTD_SRC_SHA256, ignoreCase = true)) {
            return libDir
        }
        println("[*] Extracting Zstandard 1.5.7 decompressor sources...")
        extractTarGz(tgz, extractRoot, stripComponents = 1)
        check(checkFile.isFile) { "Missing zstd_decompress.c after extraction at ${checkFile.absolutePath}" }
        marker.writeText(ZSTD_SRC_SHA256)
        return libDir
    }

    private fun findHostZstdBinary(): String? {
        val candidates = listOf(
            "/opt/homebrew/bin/zstd",
            "/usr/local/bin/zstd",
            "/usr/bin/zstd",
            "zstd"
        )
        for (cand in candidates) {
            if (cand != "zstd" && !File(cand).canExecute()) continue
            val ok = runCatching {
                val p = ProcessBuilder(cand, "--version").redirectErrorStream(true).start()
                p.waitFor() == 0
            }.getOrDefault(false)
            if (ok) return cand
        }
        return null
    }

    private fun compressWithZstd19(inFile: File, outFile: File, hostJavaBin: File, workDir: File) {
        outFile.parentFile.mkdirs()
        val tmpOut = File(outFile.parentFile, "${outFile.name}.tmp")
        val zstdBin = findHostZstdBinary()
        if (zstdBin != null) {
            val proc = ProcessBuilder(
                zstdBin, "-$ZSTD_LEVEL", "-T0", "--force", "-q", "-o", tmpOut.absolutePath, inFile.absolutePath
            ).redirectErrorStream(true).start()
            val out = proc.inputStream.bufferedReader().readText()
            check(proc.waitFor() == 0 && tmpOut.isFile) { "zstd -$ZSTD_LEVEL failed: $out" }
        } else {
            val zstdToolDir = File(workDir, "zstd-tool")
            zstdToolDir.mkdirs()
            val helperSrc = File(zstdToolDir, "ZstdPackHelper.java")
            helperSrc.writeText(
                """
                import com.github.luben.zstd.ZstdOutputStream;
                import java.io.*;
                public class ZstdPackHelper {
                    public static void main(String[] args) throws Exception {
                        File inp = new File(args[0]);
                        File outp = new File(args[1]);
                        int level = Integer.parseInt(args[2]);
                        byte[] buf = new byte[262144];
                        try (InputStream is = new BufferedInputStream(new FileInputStream(inp), 262144);
                             ZstdOutputStream zos = new ZstdOutputStream(new BufferedOutputStream(new FileOutputStream(outp), 262144), level)) {
                            zos.setChecksum(true);
                            int n;
                            while ((n = is.read(buf)) > 0) zos.write(buf, 0, n);
                        }
                    }
                }
                """.trimIndent()
            )
            val cp = zstdJniClasspath.files.joinToString(File.pathSeparator) { it.absolutePath }
            val javacBin = File(hostJavaBin.parentFile, if (hostJavaBin.name.endsWith(".exe")) "javac.exe" else "javac")
            val jc = ProcessBuilder(javacBin.absolutePath, "-cp", cp, helperSrc.absolutePath, "-d", zstdToolDir.absolutePath)
                .redirectErrorStream(true).start()
            val jcOut = jc.inputStream.bufferedReader().readText()
            check(jc.waitFor() == 0) { "javac ZstdPackHelper failed: $jcOut" }
            val jr = ProcessBuilder(
                hostJavaBin.absolutePath, "-cp", "${zstdToolDir.absolutePath}${File.pathSeparator}$cp",
                "ZstdPackHelper", inFile.absolutePath, tmpOut.absolutePath, ZSTD_LEVEL.toString()
            ).redirectErrorStream(true).start()
            val jrOut = jr.inputStream.bufferedReader().readText()
            check(jr.waitFor() == 0 && tmpOut.isFile) { "ZstdPackHelper failed: $jrOut" }
        }
        tmpOut.copyTo(outFile, overwrite = true)
        tmpOut.delete()
    }

    private fun runJdepsModules(jdepsBin: File, targetJar: File): Set<String> {
        val proc = ProcessBuilder(
            jdepsBin.absolutePath,
            "--ignore-missing-deps",
            "--multi-release", EMBEDDED_JRE_MAJOR_VERSION.toString(),
            "--print-module-deps",
            targetJar.absolutePath
        ).redirectErrorStream(true).start()
        val output = proc.inputStream.bufferedReader().readText()
        check(proc.waitFor() == 0) { "jdeps failed on ${targetJar.name}: $output" }
        val lastLine = output.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("Warning:") }
            .lastOrNull()
            .orEmpty()
        return lastLine.split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()
    }

    private fun buildRawJrePack(jreDir: File, outRawPackFile: File): Int {
        var fileCount = 0
        val collected = ArrayList<Pair<String, File>>()
        jreDir.walkTopDown().forEach { f ->
            if (!f.isFile) return@forEach
            val rel = f.relativeTo(jreDir).path.replace('\\', '/')
            if (rel.isEmpty() || rel.startsWith("legal/") || rel.startsWith("man/")) return@forEach
            if (JRE_SKIP_SUFFIXES.any { rel.endsWith(it, ignoreCase = true) }) return@forEach
            val winRel = "jre\\" + rel.replace('/', '\\')
            collected.add(winRel to f)
        }
        check(collected.any { it.first.equals("jre\\bin\\javaw.exe", ignoreCase = true) }) {
            "jlink Windows JRE missing bin/javaw.exe at ${jreDir.absolutePath}"
        }
        check(collected.any { it.first.equals("jre\\lib\\modules", ignoreCase = true) }) {
            "jlink Windows JRE missing lib/modules at ${jreDir.absolutePath}"
        }
        collected.sortBy { it.first }

        DataOutputStream(outRawPackFile.outputStream().buffered(262_144)).use { dos ->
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
            for ((winRel, file) in collected) {
                val pathBytes = winRel.toByteArray(Charsets.UTF_8)
                check(pathBytes.size in 1 until 500) { "Invalid JRE path length for $winRel" }
                val lenLong = file.length()
                check(lenLong in 0L..268_435_456L) { "JRE file size out of range: $winRel ($lenLong)" }
                writeU16LE(pathBytes.size)
                dos.write(pathBytes)
                writeU32LE(lenLong.toInt())
                file.inputStream().buffered(262_144).use { inp -> inp.copyTo(dos, 262_144) }
                fileCount++
            }
        }
        return fileCount
    }

    private fun writeZstdUnpackCommonHeader(outFile: File) {
        val code = """
            #ifndef GLIDEDROP_ZSTD_UNPACK_COMMON_H
            #define GLIDEDROP_ZSTD_UNPACK_COMMON_H

            #include <stdint.h>
            #include <stddef.h>
            #include "zstd.h"

            typedef size_t (*gd_read_fn)(void* ctx, void* buf, size_t len);
            typedef void* (*gd_open_out_fn)(void* ctx, const char* rel_path, uint32_t path_len);
            typedef int (*gd_write_out_fn)(void* ctx, void* out_handle, const void* buf, size_t len);
            typedef void (*gd_close_out_fn)(void* ctx, void* out_handle);
            typedef void (*gd_progress_fn)(void* ctx, uint32_t files_done);

            static int gd_is_safe_rel_entry(const char* rel, int len) {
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

            static int gd_unpack_zstd_to_file(
                void* ctx,
                gd_read_fn read_fn,
                gd_write_out_fn write_fn,
                gd_progress_fn progress_fn,
                void* out_handle,
                uint64_t pack_size,
                uint64_t expected_uncomp_size,
                uint8_t* in_buf,
                size_t in_cap,
                uint8_t* out_buf,
                size_t out_cap
            ) {
                if (!out_handle || pack_size == 0) return 30;
                ZSTD_DStream* zds = ZSTD_createDStream();
                if (!zds) return 31;

                ZSTD_inBuffer zin = { in_buf, 0, 0 };
                ZSTD_outBuffer zout = { out_buf, out_cap, 0 };
                uint64_t pack_rem = pack_size;
                uint64_t total_out = 0;
                int frame_done = 0;
                int err = 0;

                for (;;) {
                    if (zin.pos == zin.size && pack_rem > 0) {
                        size_t want = (pack_rem > (uint64_t)in_cap) ? in_cap : (size_t)pack_rem;
                        size_t got = read_fn(ctx, in_buf, want);
                        if (got != want) { err = 32; break; }
                        pack_rem -= (uint64_t)got;
                        zin.size = got;
                        zin.pos = 0;
                    }
                    zout.pos = 0;
                    size_t prev_in = zin.pos;
                    size_t rc = ZSTD_decompressStream(zds, &zout, &zin);
                    if (ZSTD_isError(rc)) { err = 33; break; }
                    if (zout.pos > 0) {
                        if (!write_fn(ctx, out_handle, out_buf, zout.pos)) { err = 34; break; }
                        total_out += (uint64_t)zout.pos;
                    }
                    if (progress_fn) progress_fn(ctx, 0);
                    if (rc == 0) {
                        frame_done = 1;
                        break;
                    }
                    if (zin.pos == prev_in && zout.pos == 0 && pack_rem == 0) {
                        err = 35;
                        break;
                    }
                }

                ZSTD_freeDStream(zds);
                if (!err && (!frame_done || pack_rem != 0 || zin.pos != zin.size || total_out != expected_uncomp_size)) {
                    err = 36;
                }
                return err;
            }

            static int gd_unpack_jre_zstd_stream(
                void* ctx,
                gd_read_fn read_fn,
                gd_open_out_fn open_fn,
                gd_write_out_fn write_fn,
                gd_close_out_fn close_fn,
                gd_progress_fn progress_fn,
                uint64_t pack_size,
                uint32_t expected_file_count,
                uint8_t* in_buf,
                size_t in_cap,
                uint8_t* out_buf,
                size_t out_cap
            ) {
                if (pack_size == 0 || expected_file_count == 0) return 40;
                ZSTD_DStream* zds = ZSTD_createDStream();
                if (!zds) return 41;

                enum { ST_PATH_LEN = 0, ST_PATH = 1, ST_FILE_SIZE = 2, ST_FILE_DATA = 3, ST_DONE = 4 };
                int state = ST_PATH_LEN;
                uint8_t hdr2[2];
                uint8_t hdr4[4];
                int hdr_pos = 0;
                uint16_t path_len = 0;
                uint16_t path_pos = 0;
                char rel_path[512];
                uint32_t file_rem = 0;
                uint32_t files_done = 0;
                void* cur_file = 0;

                ZSTD_inBuffer zin = { in_buf, 0, 0 };
                ZSTD_outBuffer zout = { out_buf, out_cap, 0 };
                uint64_t pack_rem = pack_size;
                int frame_done = 0;
                int err = 0;

                for (;;) {
                    if (zin.pos == zin.size && pack_rem > 0) {
                        size_t want = (pack_rem > (uint64_t)in_cap) ? in_cap : (size_t)pack_rem;
                        size_t got = read_fn(ctx, in_buf, want);
                        if (got != want) { err = 42; break; }
                        pack_rem -= (uint64_t)got;
                        zin.size = got;
                        zin.pos = 0;
                    }
                    zout.pos = 0;
                    size_t prev_in = zin.pos;
                    size_t rc = ZSTD_decompressStream(zds, &zout, &zin);
                    if (ZSTD_isError(rc)) { err = 43; break; }

                    size_t idx = 0;
                    while (idx < zout.pos && !err) {
                        if (state == ST_PATH_LEN) {
                            hdr2[hdr_pos++] = out_buf[idx++];
                            if (hdr_pos == 2) {
                                path_len = (uint16_t)(hdr2[0] | ((uint16_t)hdr2[1] << 8));
                                if (path_len == 0 || path_len >= 500) { err = 44; break; }
                                hdr_pos = 0;
                                path_pos = 0;
                                state = ST_PATH;
                            }
                        } else if (state == ST_PATH) {
                            size_t avail = zout.pos - idx;
                            size_t need = (size_t)(path_len - path_pos);
                            size_t take = (avail < need) ? avail : need;
                            for (size_t k = 0; k < take; k++) {
                                rel_path[path_pos + k] = (char)out_buf[idx + k];
                            }
                            idx += take;
                            path_pos += (uint16_t)take;
                            if (path_pos == path_len) {
                                rel_path[path_len] = 0;
                                if (!gd_is_safe_rel_entry(rel_path, (int)path_len)) { err = 45; break; }
                                hdr_pos = 0;
                                state = ST_FILE_SIZE;
                            }
                        } else if (state == ST_FILE_SIZE) {
                            hdr4[hdr_pos++] = out_buf[idx++];
                            if (hdr_pos == 4) {
                                file_rem = (uint32_t)hdr4[0]
                                         | ((uint32_t)hdr4[1] << 8)
                                         | ((uint32_t)hdr4[2] << 16)
                                         | ((uint32_t)hdr4[3] << 24);
                                if (file_rem > 268435456U) { err = 46; break; }
                                hdr_pos = 0;
                                cur_file = open_fn(ctx, rel_path, (uint32_t)path_len);
                                if (!cur_file) { err = 47; break; }
                                if (file_rem == 0) {
                                    close_fn(ctx, cur_file);
                                    cur_file = 0;
                                    files_done++;
                                    if (progress_fn && (files_done & 7U) == 0U) progress_fn(ctx, files_done);
                                    state = (files_done == expected_file_count) ? ST_DONE : ST_PATH_LEN;
                                } else {
                                    state = ST_FILE_DATA;
                                }
                            }
                        } else if (state == ST_FILE_DATA) {
                            size_t avail = zout.pos - idx;
                            size_t take = (avail < (size_t)file_rem) ? avail : (size_t)file_rem;
                            if (!write_fn(ctx, cur_file, out_buf + idx, take)) { err = 48; break; }
                            idx += take;
                            file_rem -= (uint32_t)take;
                            if (file_rem == 0) {
                                close_fn(ctx, cur_file);
                                cur_file = 0;
                                files_done++;
                                if (progress_fn && (files_done & 7U) == 0U) progress_fn(ctx, files_done);
                                state = (files_done == expected_file_count) ? ST_DONE : ST_PATH_LEN;
                            }
                        } else {
                            err = 49;
                            break;
                        }
                    }

                    if (err) break;
                    if (rc == 0) {
                        frame_done = 1;
                        break;
                    }
                    if (zin.pos == prev_in && zout.pos == 0 && pack_rem == 0) {
                        err = 50;
                        break;
                    }
                }

                if (cur_file) {
                    close_fn(ctx, cur_file);
                    cur_file = 0;
                }
                ZSTD_freeDStream(zds);
                if (!err && (!frame_done || pack_rem != 0 || zin.pos != zin.size || state != ST_DONE || files_done != expected_file_count)) {
                    err = 51;
                }
                return err;
            }

            #endif
        """.trimIndent() + "\n"
        outFile.writeText(code, Charsets.US_ASCII)
    }

    private fun writeWin32BootstrapSource(outFile: File, versionStr: String, isSetupInstaller: Boolean = false) {
        val setupDefaultFlag = if (isSetupInstaller) "1" else "0"
        val cCode = """
            #include <stdint.h>
            #include <stddef.h>
            #include "zstd_unpack_common.h"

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

            extern __attribute__((dllimport)) LPWSTR __attribute__((stdcall)) GetCommandLineW(void);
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

            static int resolve_valid_local_appdata(LPWSTR outDir, int capChars) {
                outDir[0] = 0;
                DWORD len = GetEnvironmentVariableW(L"LOCALAPPDATA", outDir, (DWORD)(capChars - 1));
                if (len == 0 || (int)len >= capChars) {
                    outDir[0] = 0;
                    return 0;
                }
                outDir[len] = 0;
                int bl = w_len(outDir);
                if (bl > 0 && (outDir[bl - 1] == '\\' || outDir[bl - 1] == '/')) outDir[bl - 1] = 0;
                if (!dir_exists_w(outDir) || !is_safe_path_str(outDir)) {
                    outDir[0] = 0;
                    return 0;
                }
                return 1;
            }

            static int resolve_appcds_archive_path(LPCWSTR localAppDataDir, LPWSTR outArchivePath, int capChars) {
                if (!localAppDataDir || !localAppDataDir[0]) return 0;
                if (!dir_exists_w(localAppDataDir) || !is_safe_path_str(localAppDataDir)) return 0;
                static wchar_t_win cacheDir[4096];
                w_copy_n(cacheDir, 4096, localAppDataDir);
                w_cat_n(cacheDir, 4096, L"\\GlideDrop");
                if (!is_safe_path_str(cacheDir) || w_len(cacheDir) >= 3500) return 0;
                ensure_dir_tree(cacheDir);
                if (!dir_exists_w(cacheDir)) return 0;
                w_copy_n(outArchivePath, capChars, cacheDir);
                w_cat_n(outArchivePath, capChars, L"\\appcds.jsa");
                return is_safe_path_str(outArchivePath) && w_len(outArchivePath) < capChars - 32;
            }

            static void append_forwarded_args_w(LPWSTR cmdLine, int capChars) {
                LPCWSTR raw = GetCommandLineW();
                if (!raw || !raw[0]) return;
                int i = 0;
                if (raw[i] == L'"') {
                    i++;
                    while (raw[i] && raw[i] != L'"') i++;
                    if (raw[i] == L'"') i++;
                } else {
                    while (raw[i] && raw[i] != L' ' && raw[i] != L'\t') i++;
                }
                while (raw[i] == L' ' || raw[i] == L'\t') i++;
                if (!raw[i]) return;
                w_cat_n(cmdLine, capChars, L" ");
                w_cat_n(cmdLine, capChars, raw + i);
            }

            static void build_javaw_cmdline(
                LPWSTR cmdLine,
                int capChars,
                LPCWSTR javawPath,
                LPCWSTR jarPath,
                LPCWSTR localAppDataDir
            ) {
                static wchar_t_win appCdsPath[4096];
                w_copy_n(cmdLine, capChars, L"\"");
                w_cat_n(cmdLine, capChars, javawPath);
                w_cat_n(cmdLine, capChars, L"\" -Xms32m -Xmx256m -XX:+UseSerialGC");
                if (resolve_appcds_archive_path(localAppDataDir, appCdsPath, 4096)) {
                    w_cat_n(cmdLine, capChars, L" -XX:AutoCreateSharedArchive \"-XX:SharedArchiveFile=");
                    w_cat_n(cmdLine, capChars, appCdsPath);
                    w_cat_n(cmdLine, capChars, L"\"");
                }
                w_cat_n(cmdLine, capChars, L" -Dsun.java2d.dpiaware=true -jar \"");
                w_cat_n(cmdLine, capChars, jarPath);
                w_cat_n(cmdLine, capChars, L"\"");
                append_forwarded_args_w(cmdLine, capChars);
            }

            typedef struct {
                HANDLE hExe;
                LPCWSTR runtimeDir;
                wchar_t_win pathTmp[4096];
            } WinUnpackCtx;

            static size_t win_read_fn(void* vctx, void* buf, size_t len) {
                WinUnpackCtx* ctx = (WinUnpackCtx*)vctx;
                DWORD got = 0;
                if (!ReadFile(ctx->hExe, buf, (DWORD)len, &got, 0)) return 0;
                return (size_t)got;
            }

            static void* win_open_out_fn(void* vctx, const char* rel_path, uint32_t path_len) {
                WinUnpackCtx* ctx = (WinUnpackCtx*)vctx;
                w_copy(ctx->pathTmp, ctx->runtimeDir);
                w_cat(ctx->pathTmp, L"\\");
                w_cat_ascii(ctx->pathTmp, rel_path, (int)path_len);
                ensure_dir_for_file(ctx->pathTmp);
                HANDLE hOut = CreateFileW(ctx->pathTmp, GENERIC_WRITE, FILE_SHARE_READ, 0, CREATE_ALWAYS, FILE_ATTRIBUTE_NORMAL, 0);
                if (hOut == INVALID_HANDLE_VALUE) return 0;
                return (void*)hOut;
            }

            static int win_write_out_fn(void* vctx, void* out_handle, const void* buf, size_t len) {
                (void)vctx;
                return write_exact((HANDLE)out_handle, buf, (uint32_t)len);
            }

            static void win_close_out_fn(void* vctx, void* out_handle) {
                (void)vctx;
                if (out_handle) CloseHandle((HANDLE)out_handle);
            }

            static void win_progress_fn(void* vctx, uint32_t files_done) {
                (void)vctx;
                (void)files_done;
                pump_messages();
            }

            int __attribute__((stdcall)) WinMain(HINSTANCE hInst, HINSTANCE hPrev, char* lpCmdLine, int nShowCmd) {
                (void)hPrev;
                (void)nShowCmd;
                static wchar_t_win exePath[4096];
                static wchar_t_win exeDir[4096];
                static wchar_t_win localAppDataDir[4096];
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
                static wchar_t_win staleCdsPath[4096];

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

                int hasLocalAppData = resolve_valid_local_appdata(localAppDataDir, 3000);
                DWORD envLen = 0;
                baseDir[0] = 0;
                if (hasLocalAppData) {
                    w_copy(baseDir, localAppDataDir);
                    envLen = (DWORD)w_len(baseDir);
                } else {
                    envLen = GetTempPathW(3000, baseDir);
                    if (envLen > 0) {
                        int bl = w_len(baseDir);
                        if (bl > 0 && (baseDir[bl - 1] == '\\' || baseDir[bl - 1] == '/')) baseDir[bl - 1] = 0;
                        if (!dir_exists_w(baseDir) || !is_safe_path_str(baseDir)) {
                            envLen = 0;
                            baseDir[0] = 0;
                        }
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
                            "${'$'}sendToLnk = Join-Path ([Environment]::GetFolderPath('SendTo')) 'GlideDrop.lnk'\r\n"
                            "if (Test-Path ${'$'}sendToLnk) { Remove-Item -Path ${'$'}sendToLnk -Force }\r\n"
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
                        build_javaw_cmdline(cmdLine, 16384, javawPath, jarPath, hasLocalAppData ? localAppDataDir : 0);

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
                        L"  - Create Desktop, Start Menu & Send To shortcuts\r\n"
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
                    'G','L','I','D','E','D','R','O','P','_','Z','S','T','2','1',0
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

                uint64_t jreHash = 0, jarHash = 0, jrePackSize = 0, jarOffset = 0, jarPackSize = 0, jarUncompSize = 0;
                uint32_t fileCount = 0, reserved = 0;
                if (!read_exact(hExe, &jreHash, 8) ||
                    !read_exact(hExe, &jarHash, 8) ||
                    !read_exact(hExe, &jrePackSize, 8) ||
                    !read_exact(hExe, &jarOffset, 8) ||
                    !read_exact(hExe, &jarPackSize, 8) ||
                    !read_exact(hExe, &jarUncompSize, 8) ||
                    !read_exact(hExe, &fileCount, 4) ||
                    !read_exact(hExe, &reserved, 4)) {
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

                if ((needJre || needJar) && hasLocalAppData &&
                    resolve_appcds_archive_path(localAppDataDir, staleCdsPath, 4096)) {
                    DeleteFileW(staleCdsPath);
                }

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
                uint8_t* inBuf = 0;
                uint8_t* outBuf = 0;
                if (needJre || needJar) {
                    inBuf = (uint8_t*)VirtualAlloc(0, 128 * 1024, MEM_COMMIT | MEM_RESERVE, PAGE_READWRITE);
                    outBuf = (uint8_t*)VirtualAlloc(0, 256 * 1024, MEM_COMMIT | MEM_RESERVE, PAGE_READWRITE);
                    if (!inBuf || !outBuf) {
                        extractErr = 5;
                    }
                }

                WinUnpackCtx uctx;
                uctx.hExe = hExe;
                uctx.runtimeDir = runtimeDir;

                if (!extractErr && needJre) {
                    DeleteFileW(jreStampPath);
                    extractErr = gd_unpack_jre_zstd_stream(
                        &uctx,
                        win_read_fn,
                        win_open_out_fn,
                        win_write_out_fn,
                        win_close_out_fn,
                        win_progress_fn,
                        jrePackSize,
                        fileCount,
                        inBuf,
                        128 * 1024,
                        outBuf,
                        256 * 1024
                    );
                    if (!extractErr) {
                        write_stamp64(jreStampPath, jreHash);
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
                            extractErr = gd_unpack_zstd_to_file(
                                &uctx,
                                win_read_fn,
                                win_write_out_fn,
                                win_progress_fn,
                                (void*)hJar,
                                jarPackSize,
                                jarUncompSize,
                                inBuf,
                                128 * 1024,
                                outBuf,
                                256 * 1024
                            );
                            CloseHandle(hJar);
                            if (!extractErr) {
                                write_stamp64(jarStampPath, jarHash);
                            }
                        }
                    }
                }

                if (inBuf) VirtualFree(inBuf, 0, MEM_RELEASE);
                if (outBuf) VirtualFree(outBuf, 0, MEM_RELEASE);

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
                            "${'$'}sendToDir = [Environment]::GetFolderPath('SendTo')\r\n"
                            "if (${'$'}sendToDir) {\r\n"
                            "    ${'$'}lnk3 = ${'$'}wsh.CreateShortcut((Join-Path ${'$'}sendToDir 'GlideDrop.lnk'))\r\n"
                            "    ${'$'}lnk3.TargetPath = ${'$'}exePath\r\n"
                            "    ${'$'}lnk3.WorkingDirectory = ${'$'}installDir\r\n"
                            "    ${'$'}lnk3.IconLocation = \"${'$'}exePath,0\"\r\n"
                            "    ${'$'}lnk3.Description = 'Send with GlideDrop'\r\n"
                            "    ${'$'}lnk3.Save()\r\n"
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
                            "New-ItemProperty -Path ${'$'}regPath -Name 'EstimatedSize' -Value 81920 -PropertyType DWord -Force | Out-Null\r\n"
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
                        L"  - Desktop, Start Menu & Send To shortcuts created\r\n"
                        L"  - Installed to %LOCALAPPDATA%\\Programs\\GlideDrop\r\n\r\n"
                        L"Click OK to launch GlideDrop.",
                        L"GlideDrop v$versionStr Setup",
                        MB_OK | MB_ICONINFORMATION
                    );
                }
                if (isSetupMode && isSilent) {
                    return 0;
                }

                build_javaw_cmdline(cmdLine, 16384, javawPath, jarPath, hasLocalAppData ? localAppDataDir : 0);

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

    private fun writeHostVerifierSource(outFile: File) {
        val cCode = """
            #include <stdio.h>
            #include <stdlib.h>
            #include <string.h>
            #include <stdint.h>
            #include <sys/stat.h>
            #include "zstd_unpack_common.h"

            typedef struct {
                FILE* fp;
                const char* outDir;
                char pathBuf[4096];
            } HostUnpackCtx;

            static void ensure_parent_dirs(const char* filePath) {
                char tmp[4096];
                size_t len = strlen(filePath);
                if (len >= sizeof(tmp)) return;
                memcpy(tmp, filePath, len + 1);
                for (size_t i = 1; i < len; i++) {
                    if (tmp[i] == '/' || tmp[i] == '\\') {
                        tmp[i] = 0;
                        mkdir(tmp, 0755);
                        tmp[i] = '/';
                    }
                }
            }

            static size_t host_read_fn(void* vctx, void* buf, size_t len) {
                HostUnpackCtx* ctx = (HostUnpackCtx*)vctx;
                return fread(buf, 1, len, ctx->fp);
            }

            static void* host_open_out_fn(void* vctx, const char* rel_path, uint32_t path_len) {
                HostUnpackCtx* ctx = (HostUnpackCtx*)vctx;
                snprintf(ctx->pathBuf, sizeof(ctx->pathBuf), "%s/", ctx->outDir);
                size_t baseLen = strlen(ctx->pathBuf);
                for (uint32_t i = 0; i < path_len && baseLen + i + 1 < sizeof(ctx->pathBuf); i++) {
                    char ch = rel_path[i];
                    ctx->pathBuf[baseLen + i] = (ch == '\\') ? '/' : ch;
                }
                ctx->pathBuf[baseLen + path_len] = 0;
                ensure_parent_dirs(ctx->pathBuf);
                return (void*)fopen(ctx->pathBuf, "wb");
            }

            static int host_write_out_fn(void* vctx, void* out_handle, const void* buf, size_t len) {
                (void)vctx;
                return fwrite(buf, 1, len, (FILE*)out_handle) == len;
            }

            static void host_close_out_fn(void* vctx, void* out_handle) {
                (void)vctx;
                if (out_handle) fclose((FILE*)out_handle);
            }

            static uint16_t read_u16le(const uint8_t* p) {
                return (uint16_t)p[0] | ((uint16_t)p[1] << 8);
            }

            static uint32_t read_u32le(const uint8_t* p) {
                return (uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
            }

            static uint64_t read_u64le(const uint8_t* p) {
                uint64_t lo = read_u32le(p);
                uint64_t hi = read_u32le(p + 4);
                return lo | (hi << 32);
            }

            int main(int argc, char** argv) {
                if (argc != 3) {
                    fprintf(stderr, "Usage: %s <exe_path> <extract_dir>\n", argv[0]);
                    return 1;
                }
                FILE* fp = fopen(argv[1], "rb");
                if (!fp) { fprintf(stderr, "Cannot open %s\n", argv[1]); return 2; }

                uint8_t peHdr[512];
                if (fread(peHdr, 1, sizeof(peHdr), fp) != sizeof(peHdr) || peHdr[0] != 'M' || peHdr[1] != 'Z') {
                    fprintf(stderr, "Invalid DOS MZ header\n");
                    fclose(fp);
                    return 3;
                }
                uint32_t lfanew = read_u32le(peHdr + 0x3C);
                if (lfanew > 4096) {
                    fprintf(stderr, "Unexpected e_lfanew=%u\n", lfanew);
                    fclose(fp);
                    return 3;
                }
                uint8_t peSig[4];
                if (fseeko(fp, (off_t)lfanew, SEEK_SET) != 0 || fread(peSig, 1, 4, fp) != 4 ||
                    peSig[0] != 'P' || peSig[1] != 'E' || peSig[2] != 0 || peSig[3] != 0) {
                    fprintf(stderr, "Invalid PE00 signature\n");
                    fclose(fp);
                    return 3;
                }

                const char expectedMagic[16] = {
                    'G','L','I','D','E','D','R','O','P','_','Z','S','T','2','1',0
                };
                uint64_t packOff = 0;
                uint8_t magicBuf[16];
                for (uint64_t off = 4096; off <= 262144; off += 4096) {
                    if (fseeko(fp, (off_t)off, SEEK_SET) != 0) break;
                    if (fread(magicBuf, 1, 16, fp) != 16) break;
                    if (memcmp(magicBuf, expectedMagic, 16) == 0) {
                        packOff = off;
                        break;
                    }
                }
                if (packOff == 0) {
                    fprintf(stderr, "GLIDEDROP_ZST21 header not found in 4096..262144\n");
                    fclose(fp);
                    return 4;
                }

                uint8_t hdrBytes[56];
                if (fread(hdrBytes, 1, 56, fp) != 56) {
                    fprintf(stderr, "Truncated GLIDEDROP_ZST21 header\n");
                    fclose(fp);
                    return 5;
                }
                uint64_t jreHash = read_u64le(hdrBytes + 0);
                uint64_t jarHash = read_u64le(hdrBytes + 8);
                uint64_t jrePackSize = read_u64le(hdrBytes + 16);
                uint64_t jarOffset = read_u64le(hdrBytes + 24);
                uint64_t jarPackSize = read_u64le(hdrBytes + 32);
                uint64_t jarUncompSize = read_u64le(hdrBytes + 40);
                uint32_t fileCount = read_u32le(hdrBytes + 48);
                (void)jreHash;
                (void)jarHash;

                uint8_t* inBuf = (uint8_t*)malloc(128 * 1024);
                uint8_t* outBuf = (uint8_t*)malloc(256 * 1024);
                if (!inBuf || !outBuf) {
                    fclose(fp);
                    return 6;
                }

                mkdir(argv[2], 0755);
                HostUnpackCtx ctx;
                ctx.fp = fp;
                ctx.outDir = argv[2];

                int err = gd_unpack_jre_zstd_stream(
                    &ctx, host_read_fn, host_open_out_fn, host_write_out_fn, host_close_out_fn, 0,
                    jrePackSize, fileCount, inBuf, 128 * 1024, outBuf, 256 * 1024
                );
                if (err != 0) {
                    fprintf(stderr, "JRE Zstd roundtrip unpack failed: err=%d\n", err);
                    free(inBuf); free(outBuf); fclose(fp);
                    return err;
                }

                if (fseeko(fp, (off_t)jarOffset, SEEK_SET) != 0) {
                    fprintf(stderr, "Seek to jarOffset failed\n");
                    free(inBuf); free(outBuf); fclose(fp);
                    return 7;
                }
                char jarOutPath[4096];
                snprintf(jarOutPath, sizeof(jarOutPath), "%s/GlideDrop.jar", argv[2]);
                FILE* fJar = fopen(jarOutPath, "wb");
                if (!fJar) {
                    free(inBuf); free(outBuf); fclose(fp);
                    return 8;
                }
                err = gd_unpack_zstd_to_file(
                    &ctx, host_read_fn, host_write_out_fn, 0, fJar,
                    jarPackSize, jarUncompSize, inBuf, 128 * 1024, outBuf, 256 * 1024
                );
                fclose(fJar);
                free(inBuf);
                free(outBuf);
                fclose(fp);
                if (err != 0) {
                    fprintf(stderr, "JAR Zstd roundtrip unpack failed: err=%d\n", err);
                    return err;
                }

                char javawPath[4096];
                snprintf(javawPath, sizeof(javawPath), "%s/jre/bin/javaw.exe", argv[2]);
                FILE* fj = fopen(javawPath, "rb");
                uint8_t jmz[2] = {0, 0};
                if (!fj || fread(jmz, 1, 2, fj) != 2 || jmz[0] != 'M' || jmz[1] != 'Z') {
                    if (fj) fclose(fj);
                    fprintf(stderr, "Extracted jre/bin/javaw.exe missing or invalid PE\n");
                    return 9;
                }
                fclose(fj);

                printf("ROUNDTRIP_OK packOff=%llu jreFiles=%u jrePack=%llu jarPack=%llu jarUncomp=%llu\n",
                       (unsigned long long)packOff, fileCount,
                       (unsigned long long)jrePackSize, (unsigned long long)jarPackSize,
                       (unsigned long long)jarUncompSize);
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

    private fun ieeeCrc32(bytes: ByteArray): Long {
        var crc = 0xFFFFFFFFL
        for (b in bytes) {
            var c = crc xor (b.toLong() and 0xFFL)
            for (k in 0 until 8) {
                c = if ((c and 1L) != 0L) (c ushr 1) xor 0xEDB88320L else (c ushr 1)
            }
            crc = c
        }
        return crc xor 0xFFFFFFFFL
    }

    private fun repackJarStored(srcJar: File, outStoredJar: File) {
        ZipFile(srcJar).use { zf ->
            ZipOutputStream(outStoredJar.outputStream().buffered(262_144)).use { zos ->
                zos.setMethod(ZipOutputStream.STORED)
                val entries = zf.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (entry.isDirectory) continue
                    val bytes = zf.getInputStream(entry).use { it.readBytes() }
                    val outEntry = ZipEntry(entry.name).apply {
                        method = ZipEntry.STORED
                        size = bytes.size.toLong()
                        compressedSize = bytes.size.toLong()
                        crc = ieeeCrc32(bytes)
                    }
                    zos.putNextEntry(outEntry)
                    zos.write(bytes)
                    zos.closeEntry()
                }
            }
        }
    }

    @TaskAction
    fun buildExe() {
        val versionStr = appVersion.get()
        val workDir = workOutputDir.get().asFile
        val cacheDir = jreCacheDir.get().asFile
        val releaseExeFile = releaseExeOutputFile.get().asFile
        val releaseSetupExeFile = releaseSetupExeOutputFile.get().asFile
        workDir.mkdirs()
        cacheDir.mkdirs()
        releaseExeFile.parentFile.mkdirs()
        releaseSetupExeFile.parentFile.mkdirs()

        // 0. Ensure pinned Temurin 21 Windows x64 JDK (for jmods) + Host JDK 21 (for jdeps/jlink) + Zstd 1.5.7 source
        val winJdkHome = ensureWindowsJdk21Home(cacheDir)
        val hostJdkHome = ensureHostJdk21Home(cacheDir, winJdkHome)
        val hostJavaBin = hostTool(hostJdkHome, "java")
        val hostJavacBin = hostTool(hostJdkHome, "javac")
        val hostJdepsBin = hostTool(hostJdkHome, "jdeps")
        val hostJlinkBin = hostTool(hostJdkHome, "jlink")
        val zstdLibDir = ensureZstd157LibDir(cacheDir)
        val winJmodsDir = File(winJdkHome, "jmods")
        check(winJmodsDir.isDirectory) { "Missing Windows jmods directory at ${winJmodsDir.absolutePath}" }

        // 1. Assemble stripped Windows x64 Fat JAR (pre-ProGuard)
        val rawFatJarFile = File(workDir, "GlideDrop-v$versionStr-windows-x64-raw.jar")
        val seenEntries = HashSet<String>()
        val mergedServices = LinkedHashMap<String, LinkedHashSet<String>>()
        ZipOutputStream(rawFatJarFile.outputStream().buffered(262_144)).use { zos ->
            seenEntries.add("META-INF/MANIFEST.MF")
            zos.putNextEntry(ZipEntry("META-INF/MANIFEST.MF"))
            val manifestText = "Manifest-Version: 1.0\r\nMain-Class: io.github.jakharamit44.glidedrop.MainKt\r\nImplementation-Version: $versionStr\r\nMulti-Release: true\r\n\r\n"
            zos.write(manifestText.toByteArray(Charsets.UTF_8))
            zos.closeEntry()

            val sourceJars = listOf(desktopJarFile.get().asFile) + windowsRuntimeJars.files
            for (jar in sourceJars) {
                if (!jar.isFile || !jar.name.endsWith(".jar")) continue
                val isDesktopAppJar = jar == desktopJarFile.get().asFile
                if (!isDesktopAppJar) {
                    val jarNameLower = jar.name.lowercase()
                    if (jarNameLower.contains("macos") || jarNameLower.contains("darwin") || jarNameLower.contains("linux")) {
                        continue
                    }
                }
                ZipFile(jar).use { zf ->
                    val entries = zf.entries()
                    while (entries.hasMoreElements()) {
                        val entry = entries.nextElement()
                        val name = entry.name
                        if (entry.isDirectory) continue
                        if (name.equals("META-INF/MANIFEST.MF", ignoreCase = true)) continue
                        if (name.equals("module-info.class", ignoreCase = true) || name.endsWith("/module-info.class", ignoreCase = true)) continue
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
                        if (name.startsWith("META-INF/native/darwin/") || name.startsWith("META-INF/native/linux/")) {
                            continue
                        }
                        if (name == "DebugProbesKt.bin" || name.endsWith("/DebugProbesKt.bin")) {
                            continue
                        }
                        if (name.endsWith(".kotlin_builtins")) {
                            continue
                        }
                        if (name.startsWith("META-INF/maven/") ||
                            name.startsWith("META-INF/proguard/") ||
                            name.startsWith("META-INF/com.android.tools/")
                        ) {
                            continue
                        }
                        if (name.startsWith("META-INF/")) {
                            val base = name.substringAfterLast('/')
                            if (base.startsWith("LICENSE", ignoreCase = true) ||
                                base.startsWith("NOTICE", ignoreCase = true) ||
                                base.startsWith("DEPENDENCIES", ignoreCase = true) ||
                                base.endsWith(".version", ignoreCase = true) ||
                                name.endsWith(".SF", ignoreCase = true) ||
                                name.endsWith(".DSA", ignoreCase = true) ||
                                name.endsWith(".RSA", ignoreCase = true) ||
                                name.endsWith(".EC", ignoreCase = true)
                            ) {
                                continue
                            }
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
        val rawFatJarBytes = rawFatJarFile.length()

        // 2. Run ProGuard on the stripped Windows fat JAR using apps/kmp/shared/proguard-desktop.pro
        val proguardOutJarFile = File(workDir, "GlideDrop-v$versionStr-windows-x64-proguard.jar")
        val fatJarFile = File(workDir, "GlideDrop-v$versionStr-windows-x64.jar")
        val jmodLibraryArgs = ArrayList<String>()
        val libraryModules = (REQUIRED_DYNAMIC_MODULES + listOf("java.datatransfer", "java.xml", "java.management")).distinct().sorted()
        for (mod in libraryModules) {
            val jmod = File(winJmodsDir, "$mod.jmod")
            if (jmod.isFile) {
                jmodLibraryArgs.add("-libraryjars")
                jmodLibraryArgs.add("${jmod.absolutePath}(!**.jar;!module-info.class)")
            }
        }
        val dynamicServiceKeeps = ArrayList<String>()
        for (provider in mergedServices.values.flatten().distinct()) {
            dynamicServiceKeeps.add("-keep class $provider { *; }")
        }
        val dynRulesFile = File(workDir, "proguard-dynamic-services.pro")
        dynRulesFile.writeText(dynamicServiceKeeps.joinToString("\n") + "\n", Charsets.UTF_8)

        val proguardCp = proguardClasspath.files.joinToString(File.pathSeparator) { it.absolutePath }
        val pgCmd = ArrayList<String>().apply {
            add(hostJavaBin.absolutePath)
            add("-Xmx1024m")
            add("-cp")
            add(proguardCp)
            add("proguard.ProGuard")
            add("@${proguardRulesFile.get().asFile.absolutePath}")
            add("@${dynRulesFile.absolutePath}")
            add("-injars")
            add(rawFatJarFile.absolutePath)
            add("-outjars")
            add(proguardOutJarFile.absolutePath)
            addAll(jmodLibraryArgs)
        }
        val pgProc = ProcessBuilder(pgCmd).redirectErrorStream(true).start()
        val pgOutput = pgProc.inputStream.bufferedReader().readText()
        check(pgProc.waitFor() == 0 && proguardOutJarFile.isFile) {
            "ProGuard desktop shrink failed:\n$pgOutput"
        }
        val proguardDeflatedBytes = proguardOutJarFile.length()

        // Re-pack ProGuard JAR with STORED entries so Zstd-19 achieves solid cross-file compression & fast Windows classloading
        repackJarStored(proguardOutJarFile, fatJarFile)
        val proguardStoredBytes = fatJarFile.length()
        println("[+] Fat JAR shrink: raw=${rawFatJarBytes} B -> ProGuard(deflated)=${proguardDeflatedBytes} B -> ProGuard(stored)=${proguardStoredBytes} B")

        // Verify every bundled .class entry is <= 65 AND verify runtime classloading of MainKt/DesktopGlideDropNode/NativeCoreBridge/Skiko/Swing
        var checkedClasses = 0
        var maxSeenMajor = 0
        ZipFile(fatJarFile).use { zf ->
            val hdr = ByteArray(8)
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
        }

        val jarVerifierDir = File(workDir, "jar-verify")
        jarVerifierDir.mkdirs()
        val jarVerifierSrc = File(jarVerifierDir, "VerifyShrunkFatJar.java")
        jarVerifierSrc.writeText(
            """
            import java.io.File;
            import java.lang.reflect.Method;
            import java.net.URL;
            import java.net.URLClassLoader;
            import java.util.zip.ZipFile;

            public class VerifyShrunkFatJar {
                public static void main(String[] args) throws Exception {
                    File jar = new File(args[0]);
                    try (ZipFile zf = new ZipFile(jar)) {
                        if (zf.getEntry("skiko-windows-x64.dll") == null) throw new IllegalStateException("Missing skiko-windows-x64.dll");
                        if (zf.getEntry("icudtl.dat") == null) throw new IllegalStateException("Missing icudtl.dat");
                        if (zf.getEntry("META-INF/services/kotlinx.coroutines.internal.MainDispatcherFactory") == null) {
                            throw new IllegalStateException("Missing MainDispatcherFactory service");
                        }
                    }
                    try (URLClassLoader cl = new URLClassLoader(new URL[]{jar.toURI().toURL()}, ClassLoader.getPlatformClassLoader())) {
                        Class<?> mainKt = Class.forName("io.github.jakharamit44.glidedrop.MainKt", false, cl);
                        Method mainMethod = mainKt.getMethod("main", String[].class);
                        Class<?> nodeCls = Class.forName("io.github.jakharamit44.glidedrop.DesktopGlideDropNode", false, cl);
                        Class<?> bridgeCls = Class.forName("io.github.jakharamit44.glidedrop.NativeCoreBridge", false, cl);
                        Object dispatcher = Class.forName("kotlinx.coroutines.swing.SwingDispatcherFactory", true, cl)
                            .getDeclaredConstructor().newInstance();
                        Class.forName("org.jetbrains.skiko.SkiaLayer", false, cl);
                        Class.forName("org.jetbrains.skia.Surface", false, cl);
                        Class.forName("javax.swing.JFileChooser", false, cl);
                        System.out.println("JAR_VERIFY_OK main=" + mainMethod.getName() +
                            " nodePkg=" + nodeCls.getName() +
                            " bridgeMethods=" + bridgeCls.getDeclaredMethods().length +
                            " dispatcher=" + dispatcher.getClass().getName());
                    }
                }
            }
            """.trimIndent()
        )
        val vjCompile = ProcessBuilder(hostJavacBin.absolutePath, jarVerifierSrc.absolutePath, "-d", jarVerifierDir.absolutePath)
            .redirectErrorStream(true).start()
        val vjCompileOut = vjCompile.inputStream.bufferedReader().readText()
        check(vjCompile.waitFor() == 0) { "VerifyShrunkFatJar javac failed: $vjCompileOut" }
        val vjRun = ProcessBuilder(hostJavaBin.absolutePath, "-cp", jarVerifierDir.absolutePath, "VerifyShrunkFatJar", fatJarFile.absolutePath)
            .redirectErrorStream(true).start()
        val vjRunOut = vjRun.inputStream.bufferedReader().readText()
        check(vjRun.waitFor() == 0 && vjRunOut.contains("JAR_VERIFY_OK")) { "VerifyShrunkFatJar failed: $vjRunOut" }
        println("[+] Verified $checkedClasses classes in ProGuard fat JAR (maxMajor=$maxSeenMajor <= $EMBEDDED_JRE_MAX_CLASS_MAJOR): ${vjRunOut.trim()}")

        // 3. Inspect required JDK modules with jdeps and build stripped Windows x64 jlink runtime
        val jdepsRawModules = runJdepsModules(hostJdepsBin, rawFatJarFile)
        val jdepsShrunkModules = runJdepsModules(hostJdepsBin, fatJarFile)
        val finalModules = (jdepsShrunkModules + REQUIRED_DYNAMIC_MODULES).distinct().sorted()
        val modulesArg = finalModules.joinToString(",")
        println("[+] jdeps (pre-ProGuard): ${jdepsRawModules.sorted().joinToString(",")}")
        println("[+] jdeps (ProGuard JAR): ${jdepsShrunkModules.sorted().joinToString(",")}")
        println("[+] jlink module set: $modulesArg")

        val jlinkKeyRaw = "${TEMURIN21_WIN_X64_JDK_SHA256.take(12)}_${modulesArg}_${JRE_SKIP_SUFFIXES.joinToString(",")}_zst${ZSTD_LEVEL}_zip0"
        val jlinkKey = MessageDigest.getInstance("SHA-256")
            .digest(jlinkKeyRaw.toByteArray(Charsets.UTF_8))
            .take(8)
            .joinToString("") { "%02x".format(it) }

        val jlinkJreDir = File(cacheDir, "win-jlink-jre-$jlinkKey")
        val cachedJrePackFile = File(cacheDir, "temurin21-win-x64-jlink-$jlinkKey.zstpack")
        val cachedJreCountFile = File(cacheDir, "temurin21-win-x64-jlink-$jlinkKey.count")
        val cachedLibModulesBytesFile = File(cacheDir, "temurin21-win-x64-jlink-$jlinkKey.modulesbytes")
        val cachedJreRawBytesFile = File(cacheDir, "temurin21-win-x64-jlink-$jlinkKey.rawbytes")

        val (jreFileCount, jlinkModulesBytes, jlinkRawPackBytes) = if (
            cachedJrePackFile.isFile && cachedJrePackFile.length() > 1_000_000L &&
            cachedJreCountFile.isFile && cachedLibModulesBytesFile.isFile && cachedJreRawBytesFile.isFile
        ) {
            Triple(
                cachedJreCountFile.readText().trim().toInt(),
                cachedLibModulesBytesFile.readText().trim().toLong(),
                cachedJreRawBytesFile.readText().trim().toLong()
            )
        } else {
            if (jlinkJreDir.exists()) jlinkJreDir.deleteRecursively()
            println("[*] Running Temurin 21 jlink for Windows x64 minimal runtime...")
            // Use --compress=zip-0 so solid Zstd-19 achieves cross-module compression (<19 MB vs >30 MB with zip-9)
            val jlinkProc = ProcessBuilder(
                hostJlinkBin.absolutePath,
                "--module-path", winJmodsDir.absolutePath,
                "--add-modules", modulesArg,
                "--strip-debug",
                "--no-man-pages",
                "--no-header-files",
                "--compress=zip-0",
                "--output", jlinkJreDir.absolutePath
            ).redirectErrorStream(true).start()
            val jlinkOut = jlinkProc.inputStream.bufferedReader().readText()
            check(jlinkProc.waitFor() == 0) { "jlink failed: $jlinkOut" }

            val libModulesFile = File(jlinkJreDir, "lib/modules")
            check(libModulesFile.isFile) { "jlink output missing lib/modules" }
            val modBytes = libModulesFile.length()

            val rawJrePack = File(workDir, "temurin21-win-x64-jlink.rawpack")
            val count = buildRawJrePack(jlinkJreDir, rawJrePack)
            val rawPackBytes = rawJrePack.length()

            println("[*] Compressing Windows x64 jlink runtime ($count files, ${rawPackBytes} B) with Zstd -$ZSTD_LEVEL...")
            compressWithZstd19(rawJrePack, cachedJrePackFile, hostJavaBin, workDir)
            rawJrePack.delete()
            cachedJreCountFile.writeText(count.toString())
            cachedLibModulesBytesFile.writeText(modBytes.toString())
            cachedJreRawBytesFile.writeText(rawPackBytes.toString())
            Triple(count, modBytes, rawPackBytes)
        }
        println("[+] jlink JRE: lib/modules=${jlinkModulesBytes} B, uncompPack=${jlinkRawPackBytes} B, zstdPack=${cachedJrePackFile.length()} B ($jreFileCount files)")

        // Compress ProGuard stored JAR with Zstd -19
        val compressedJarFile = File(workDir, "GlideDrop-v$versionStr-windows-x64.jar.zst")
        compressWithZstd19(fatJarFile, compressedJarFile, hostJavaBin, workDir)
        println("[+] JAR Zstd -$ZSTD_LEVEL pack: ${fatJarFile.length()} B -> ${compressedJarFile.length()} B")

        // 4. Extract Launch4j Windows PE linker & resource compiler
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

        // 5. Write shared Zstd stream unpacker header + compile Zstd 1.5.7 objects & Win32 stubs
        val commonHeaderFile = File(workDir, "zstd_unpack_common.h")
        writeZstdUnpackCommonHeader(commonHeaderFile)

        val shimIncDir = File(workDir, "win32-shim-inc")
        shimIncDir.mkdirs()
        File(shimIncDir, "string.h").writeText(
            """
            #pragma once
            #include <stddef.h>
            void* memcpy(void* d, const void* s, size_t n);
            void* memmove(void* d, const void* s, size_t n);
            void* memset(void* s, int c, size_t n);
            int memcmp(const void* s1, const void* s2, size_t n);
            size_t strlen(const char* s);
            """.trimIndent() + "\n"
        )
        File(shimIncDir, "stdlib.h").writeText(
            """
            #pragma once
            #include <stddef.h>
            void* malloc(size_t size);
            void* calloc(size_t nmemb, size_t size);
            void free(void* ptr);
            void abort(void);
            """.trimIndent() + "\n"
        )
        File(shimIncDir, "stdio.h").writeText("#pragma once\n")
        File(shimIncDir, "assert.h").writeText("#pragma once\n#define assert(x) ((void)0)\n")

        val clangBin = listOf("/usr/bin/clang", "clang").firstOrNull { cand ->
            cand == "clang" || File(cand).canExecute()
        } ?: "clang"

        val zstdCSources = listOf(
            "common/debug.c",
            "common/entropy_common.c",
            "common/error_private.c",
            "common/fse_decompress.c",
            "common/xxhash.c",
            "common/zstd_common.c",
            "decompress/huf_decompress.c",
            "decompress/zstd_ddict.c",
            "decompress/zstd_decompress.c",
            "decompress/zstd_decompress_block.c"
        ).map { File(zstdLibDir, it) }

        val win32ZstdObjDir = File(workDir, "win32-zstd-objs")
        win32ZstdObjDir.mkdirs()
        val win32ZstdObjs = ArrayList<File>()
        for (srcFile in zstdCSources) {
            val objOut = File(win32ZstdObjDir, "${srcFile.nameWithoutExtension}.o")
            val zcc = ProcessBuilder(
                clangBin,
                "--target=i686-pc-windows-gnu",
                "-Os",
                "-ffunction-sections",
                "-fdata-sections",
                "-fno-stack-protector",
                "-mno-sse",
                "-DZSTD_LEGACY_SUPPORT=0",
                "-DZSTD_DISABLE_ASM=1",
                "-DZSTD_STRIP_ERROR_STRINGS=1",
                "-DXXH_NAMESPACE=ZSTD_",
                "-DZSTD_TRACE=0",
                "-I${shimIncDir.absolutePath}",
                "-I${zstdLibDir.absolutePath}",
                "-I${File(zstdLibDir, "common").absolutePath}",
                "-I${File(zstdLibDir, "decompress").absolutePath}",
                "-c", srcFile.absolutePath,
                "-o", objOut.absolutePath
            ).redirectErrorStream(true).start()
            val zccOut = zcc.inputStream.bufferedReader().readText()
            check(zcc.waitFor() == 0) { "clang Win32 zstd compile (${srcFile.name}) failed: $zccOut" }
            win32ZstdObjs.add(objOut)
        }

        val vParts = versionStr.split('.').map { it.toIntOrNull() ?: 0 }
        val vMaj = vParts.getOrElse(0) { 1 }
        val vMin = vParts.getOrElse(1) { 1 }
        val vPat = vParts.getOrElse(2) { 0 }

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
                "-Os",
                "-ffunction-sections",
                "-fdata-sections",
                "-fno-stack-protector",
                "-mno-sse",
                "-I${workDir.absolutePath}",
                "-I${zstdLibDir.absolutePath}",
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

            val ldCmd = ArrayList<String>().apply {
                add(ldBin.absolutePath)
                add("-mi386pe")
                add("--oformat"); add("pei-i386")
                add("--nxcompat")
                add("--subsystem"); add("windows")
                add("-s")
                add("--gc-sections")
                add("${w32apiDir.absolutePath}/crt2.o")
                add(objFile.absolutePath)
                add(resObjFile.absolutePath)
                win32ZstdObjs.forEach { add(it.absolutePath) }
                add("${w32apiDir.absolutePath}/libmingw32.a")
                add("${w32apiDir.absolutePath}/libgcc.a")
                add("${w32apiDir.absolutePath}/libmoldname.a")
                add("${w32apiDir.absolutePath}/libmingwex.a")
                add("${w32apiDir.absolutePath}/libmsvcrt.a")
                add("${w32apiDir.absolutePath}/libkernel32.a")
                add("${w32apiDir.absolutePath}/libuser32.a")
                add("${w32apiDir.absolutePath}/libadvapi32.a")
                add("${w32apiDir.absolutePath}/libshell32.a")
                add("${w32apiDir.absolutePath}/libmingw32.a")
                add("${w32apiDir.absolutePath}/libgcc.a")
                add("${w32apiDir.absolutePath}/libmoldname.a")
                add("${w32apiDir.absolutePath}/libmingwex.a")
                add("${w32apiDir.absolutePath}/libmsvcrt.a")
                add("-o"); add(stubOutFile.absolutePath)
            }
            val ldProc = ProcessBuilder(ldCmd).redirectErrorStream(true).start()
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

        val jreHash = sha256Prefix64(cachedJrePackFile)
        val jarHash = sha256Prefix64(fatJarFile)
        val expectedJarSha256 = sha256Hex(fatJarFile)
        val jrePackSize = cachedJrePackFile.length()
        val jarPackSize = compressedJarFile.length()
        val jarUncompSize = fatJarFile.length()

        fun assembleSelfContainedWindowsExe(stubFile: File, workOutFile: File, releaseOutFile: File) {
            val stubLen = stubFile.length()
            val packOffset = ((stubLen + 4095L) / 4096L) * 4096L
            check(packOffset <= 262_144L) { "PE stub packOffset $packOffset exceeds bootstrapper scan window (262144)" }
            val padLen = (packOffset - stubLen).toInt()
            val headerSize = 72L
            val jarOffset = packOffset + headerSize + jrePackSize

            val headerBuf = ByteBuffer.allocate(headerSize.toInt()).order(ByteOrder.LITTLE_ENDIAN)
            val magicBytes = "GLIDEDROP_ZST21\u0000".toByteArray(Charsets.US_ASCII)
            check(magicBytes.size == 16)
            headerBuf.put(magicBytes)
            headerBuf.putLong(jreHash)
            headerBuf.putLong(jarHash)
            headerBuf.putLong(jrePackSize)
            headerBuf.putLong(jarOffset)
            headerBuf.putLong(jarPackSize)
            headerBuf.putLong(jarUncompSize)
            headerBuf.putInt(jreFileCount)
            headerBuf.putInt(0)

            workOutFile.outputStream().buffered(1_048_576).use { exeOut ->
                stubFile.inputStream().use { it.copyTo(exeOut) }
                if (padLen > 0) {
                    exeOut.write(ByteArray(padLen))
                }
                exeOut.write(headerBuf.array())
                cachedJrePackFile.inputStream().buffered(1_048_576).use { it.copyTo(exeOut, 1_048_576) }
                compressedJarFile.inputStream().buffered(1_048_576).use { it.copyTo(exeOut, 1_048_576) }
            }
            workOutFile.copyTo(releaseOutFile, overwrite = true)
        }

        val finalExeFile = File(workDir, "GlideDrop-v$versionStr.exe")
        val finalSetupExeFile = File(workDir, "GlideDrop-Setup-v$versionStr.exe")
        assembleSelfContainedWindowsExe(portableStubExeFile, finalExeFile, releaseExeFile)
        assembleSelfContainedWindowsExe(setupStubExeFile, finalSetupExeFile, releaseSetupExeFile)

        // 6. Compile host round-trip verifier using the exact same C Zstd unpacker and verify both EXEs
        val hostVerifierSrc = File(workDir, "host_verify_pack.c")
        val hostVerifierBin = File(workDir, "host_verify_pack")
        writeHostVerifierSource(hostVerifierSrc)
        val hvCmd = ArrayList<String>().apply {
            add(clangBin)
            add("-O2")
            add("-DZSTD_LEGACY_SUPPORT=0")
            add("-DZSTD_DISABLE_ASM=1")
            add("-DZSTD_STRIP_ERROR_STRINGS=1")
            add("-DXXH_NAMESPACE=ZSTD_")
            add("-DZSTD_TRACE=0")
            add("-I${workDir.absolutePath}")
            add("-I${zstdLibDir.absolutePath}")
            add("-I${File(zstdLibDir, "common").absolutePath}")
            add("-I${File(zstdLibDir, "decompress").absolutePath}")
            add(hostVerifierSrc.absolutePath)
            zstdCSources.forEach { add(it.absolutePath) }
            add("-o"); add(hostVerifierBin.absolutePath)
        }
        val hvCompile = ProcessBuilder(hvCmd).redirectErrorStream(true).start()
        val hvCompileOut = hvCompile.inputStream.bufferedReader().readText()
        check(hvCompile.waitFor() == 0) { "Host C verifier compile failed: $hvCompileOut" }

        for ((label, exeFile) in listOf("portable" to releaseExeFile, "setup" to releaseSetupExeFile)) {
            val verifyOutDir = File(workDir, "roundtrip-$label")
            if (verifyOutDir.exists()) verifyOutDir.deleteRecursively()
            val hvRun = ProcessBuilder(hostVerifierBin.absolutePath, exeFile.absolutePath, verifyOutDir.absolutePath)
                .redirectErrorStream(true).start()
            val hvOut = hvRun.inputStream.bufferedReader().readText()
            check(hvRun.waitFor() == 0 && hvOut.contains("ROUNDTRIP_OK")) {
                "Host C Zstd round-trip verification failed for ${exeFile.name}: $hvOut"
            }
            val extractedJar = File(verifyOutDir, "GlideDrop.jar")
            check(extractedJar.isFile && extractedJar.length() == jarUncompSize) {
                "Extracted JAR size mismatch for ${exeFile.name}: ${extractedJar.length()} != $jarUncompSize"
            }
            val extractedJarSha = sha256Hex(extractedJar)
            check(extractedJarSha == expectedJarSha256) {
                "Extracted JAR SHA-256 mismatch for ${exeFile.name}: $extractedJarSha != $expectedJarSha256"
            }
            val extractedModules = File(verifyOutDir, "jre/lib/modules")
            check(extractedModules.isFile && extractedModules.length() == jlinkModulesBytes) {
                "Extracted jre/lib/modules mismatch for ${exeFile.name}: ${extractedModules.length()} != $jlinkModulesBytes"
            }
            verifyOutDir.deleteRecursively()
            println("[+] Host C round-trip verified ${exeFile.name}: ${hvOut.trim()} jarSha256=${extractedJarSha.take(16)}")
        }

        println(
            "[+] Generated Self-Contained Windows x64 Portable Executable: " +
                "${releaseExeFile.absolutePath} (${releaseExeFile.length()} B / ${"%.2f".format(releaseExeFile.length() / (1024.0 * 1024.0))} MiB, stub=${portableStubExeFile.length()} B, $jreFileCount JRE files)"
        )
        println(
            "[+] Generated Self-Contained Windows x64 Setup Installer: " +
                "${releaseSetupExeFile.absolutePath} (${releaseSetupExeFile.length()} B / ${"%.2f".format(releaseSetupExeFile.length() / (1024.0 * 1024.0))} MiB, stub=${setupStubExeFile.length()} B, $jreFileCount JRE files)"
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
    proguardClasspath.from(proguardTool)
    zstdJniClasspath.from(zstdJniTool)
    proguardRulesFile.set(layout.projectDirectory.file("proguard-desktop.pro"))
    appVersion.set(appVersionName)
    jreCacheDir.set(rootProject.file(".gradle/windows-jre-cache"))
    workOutputDir.set(layout.buildDirectory.dir("windows"))
    releaseExeOutputFile.set(rootProject.file("../../release/GlideDrop-v$appVersionName.exe"))
    releaseSetupExeOutputFile.set(rootProject.file("../../release/GlideDrop-Setup-v$appVersionName.exe"))
}

tasks.named("desktopTest") {
    mustRunAfter("packageWindowsExe")
}
