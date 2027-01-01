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

val versionFile = rootProject.file("../../VERSION")
require(versionFile.isFile) { "VERSION file not found: ${versionFile.path}" }
val appVersionName = versionFile.readText().trim()
require(Regex("""(0|[1-9][0-9]{0,5})[.](0|[1-9][0-9]?)[.](0|[1-9][0-9]?)""").matches(appVersionName)) {
    "VERSION must match MAJOR.MINOR.PATCH (minor/patch 0..99): $appVersionName"
}
require(appVersionName.substringBefore('.').toInt() <= 209_999) {
    "VERSION major must be at most 209999 for Android versionCode encoding: $appVersionName"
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
        val allowUnverifiedCore = providers.gradleProperty("glidedrop.allowUnverifiedCore")
            .orNull?.toBooleanStrictOrNull() ?: false
        val manifestFile = rootProject.file("../../packages/glidedrop-core/manifest.json")
        if (!manifestFile.isFile) {
            if (!allowUnverifiedCore) {
                throw org.gradle.api.GradleException(
                    "Prebuilt GlideDrop Core manifest missing at ${manifestFile.absolutePath}. Pass -Pglidedrop.allowUnverifiedCore=true for local dev only."
                )
            }
        } else {
            val manifestText = manifestFile.readText(Charsets.UTF_8)
            val match = Regex(""""jvm-core"\s*:\s*\{[^}]*"sha256"\s*:\s*"([0-9a-fA-F]{64})"""").find(manifestText)
            val expectedSha = match?.groupValues?.get(1)?.lowercase()
            if (expectedSha.isNullOrEmpty()) {
                if (!allowUnverifiedCore) {
                    throw org.gradle.api.GradleException(
                        "Failed to parse jvm-core.sha256 from ${manifestFile.absolutePath}. Pass -Pglidedrop.allowUnverifiedCore=true for local dev only."
                    )
                }
            } else {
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
        minSdk = 30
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
                api(libs.zxing.core)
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
                implementation(compose.desktop.uiTestJUnit4)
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
    windowsDesktopRuntime(libs.zxing.core)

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

            #ifdef __x86_64__
            #define GD_WINAPI
            #else
            #define GD_WINAPI __attribute__((stdcall))
            #endif

            typedef uint16_t wchar_t_win;
            typedef void* HANDLE;
            typedef void* HWND;
            typedef void* HINSTANCE;
            typedef void* HDC;
            typedef void* HGDIOBJ;
            typedef void* HFONT;
            typedef void* HBRUSH;
            typedef void* HPEN;
            typedef void* HICON;
            typedef void* HMENU;
            typedef uint32_t DWORD;
            typedef uint16_t WORD;
            typedef int32_t LONG;
            typedef int BOOL;
            typedef const wchar_t_win* LPCWSTR;
            typedef wchar_t_win* LPWSTR;
            typedef intptr_t (GD_WINAPI *WNDPROC_GD)(HWND, uint32_t, uintptr_t, intptr_t);

            #define INVALID_HANDLE_VALUE ((HANDLE)(intptr_t)-1)
            #define INVALID_FILE_ATTRIBUTES ((DWORD)0xFFFFFFFFUL)
            #define FILE_ATTRIBUTE_DIRECTORY 0x00000010UL
            #define FILE_ATTRIBUTE_REPARSE_POINT 0x00000400UL
            #define GENERIC_READ 0x80000000UL
            #define GENERIC_WRITE 0x40000000UL
            #define FILE_SHARE_READ 0x00000001UL
            #define FILE_SHARE_WRITE 0x00000002UL
            #define CREATE_NEW 1
            #define CREATE_ALWAYS 2
            #define OPEN_EXISTING 3
            #define FILE_ATTRIBUTE_NORMAL 0x00000080UL
            #define FILE_FLAG_OPEN_REPARSE_POINT 0x00200000UL
            #define LOAD_LIBRARY_SEARCH_SYSTEM32 0x00000800UL
            #define FILE_BEGIN 0
            #define MEM_COMMIT 0x00001000UL
            #define MEM_RESERVE 0x00002000UL
            #define MEM_RELEASE 0x00008000UL
            #define PAGE_READWRITE 0x04UL
            #define WS_OVERLAPPED 0x00000000UL
            #define WS_CAPTION 0x00C00000UL
            #define WS_SYSMENU 0x00080000UL
            #define WS_MINIMIZEBOX 0x00020000UL
            #define WS_CLIPCHILDREN 0x02000000UL
            #define WS_POPUP 0x80000000UL
            #define WS_CHILD 0x40000000UL
            #define WS_VISIBLE 0x10000000UL
            #define WS_TABSTOP 0x00010000UL
            #define WS_BORDER 0x00800000UL
            #define SS_LEFT 0x00000000UL
            #define SS_RIGHT 0x00000002UL
            #define SS_PATHELLIPSIS 0x00008000UL
            #define BS_PUSHBUTTON 0x00000000UL
            #define BS_DEFPUSHBUTTON 0x00000001UL
            #define BS_AUTOCHECKBOX 0x00000003UL
            #define PBS_SMOOTH 0x00000001UL
            #define PBM_SETPOS 0x0402U
            #define PBM_SETRANGE32 0x0406U
            #define BM_GETCHECK 0x00F0U
            #define BM_SETCHECK 0x00F1U
            #define BST_CHECKED 1
            #define WM_DESTROY 0x0002U
            #define WM_CLOSE 0x0010U
            #define WM_PAINT 0x000FU
            #define WM_ERASEBKGND 0x0014U
            #define WM_SETFONT 0x0030U
            #define WM_SETICON 0x0080U
            #define WM_COMMAND 0x0111U
            #define WM_CTLCOLORSTATIC 0x0138U
            #define WM_CTLCOLORBTN 0x0135U
            #define ICON_SMALL 0
            #define ICON_BIG 1
            #define IMAGE_ICON 1
            #define DI_NORMAL 3
            #define SPI_GETWORKAREA 0x0030U
            #define SW_SHOW 5
            #define SW_HIDE 0
            #define WAIT_TIMEOUT_GD 0x00000102UL
            #define STILL_ACTIVE_GD 259UL
            #define MB_OK 0x00000000UL
            #define MB_YESNO 0x00000004UL
            #define MB_ICONERROR 0x00000010UL
            #define MB_ICONQUESTION 0x00000020UL
            #define MB_ICONINFORMATION 0x00000040UL
            #define IDYES 6
            #define CREATE_NO_WINDOW 0x08000000UL
            #define GD_RGB(r,g,b) ((DWORD)(((uint8_t)(r)) | (((uint16_t)(uint8_t)(g)) << 8) | (((DWORD)(uint8_t)(b)) << 16)))
            #define IS_SETUP_INSTALLER_DEFAULT $setupDefaultFlag

            typedef struct {
                LONG left;
                LONG top;
                LONG right;
                LONG bottom;
            } RECT_GD;

            typedef struct {
                uint32_t cbSize;
                uint32_t style;
                WNDPROC_GD lpfnWndProc;
                int cbClsExtra;
                int cbWndExtra;
                HINSTANCE hInstance;
                HICON hIcon;
                HANDLE hCursor;
                HBRUSH hbrBackground;
                LPCWSTR lpszMenuName;
                LPCWSTR lpszClassName;
                HICON hIconSm;
            } WNDCLASSEXW_GD;

            typedef struct {
                HDC hdc;
                BOOL fErase;
                RECT_GD rcPaint;
                BOOL fRestore;
                BOOL fIncUpdate;
                uint8_t rgbReserved[32];
            } PAINTSTRUCT_GD;

            typedef struct {
                DWORD dwSize;
                DWORD dwICC;
            } INITCOMMONCONTROLSEX_GD;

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

            typedef struct _SECURITY_ATTRIBUTES_GD {
                DWORD nLength;
                void* lpSecurityDescriptor;
                BOOL bInheritHandle;
            } SECURITY_ATTRIBUTES_GD;

            typedef struct _BY_HANDLE_FILE_INFORMATION_GD {
                DWORD dwFileAttributes;
                DWORD ftCreationTimeLow;
                DWORD ftCreationTimeHigh;
                DWORD ftLastAccessTimeLow;
                DWORD ftLastAccessTimeHigh;
                DWORD ftLastWriteTimeLow;
                DWORD ftLastWriteTimeHigh;
                DWORD dwVolumeSerialNumber;
                DWORD nFileSizeHigh;
                DWORD nFileSizeLow;
                DWORD nNumberOfLinks;
                DWORD nFileIndexHigh;
                DWORD nFileIndexLow;
            } BY_HANDLE_FILE_INFORMATION_GD;

            extern __attribute__((dllimport)) LPWSTR GD_WINAPI GetCommandLineW(void);
            extern __attribute__((dllimport)) DWORD GD_WINAPI GetModuleFileNameW(HANDLE, LPWSTR, DWORD);
            extern __attribute__((dllimport)) DWORD GD_WINAPI GetSystemDirectoryW(LPWSTR, DWORD);
            extern __attribute__((dllimport)) DWORD GD_WINAPI GetCurrentProcessId(void);
            extern __attribute__((dllimport)) HANDLE GD_WINAPI LocalFree(HANDLE);
            extern __attribute__((dllimport)) DWORD GD_WINAPI GetLastError(void);
            extern __attribute__((dllimport)) DWORD GD_WINAPI GetTickCount(void);
            extern __attribute__((dllimport)) DWORD GD_WINAPI GetEnvironmentVariableW(LPCWSTR, LPWSTR, DWORD);
            extern __attribute__((dllimport)) DWORD GD_WINAPI GetTempPathW(DWORD, LPWSTR);
            extern __attribute__((dllimport)) BOOL GD_WINAPI CreateDirectoryW(LPCWSTR, void*);
            extern __attribute__((dllimport)) BOOL GD_WINAPI RemoveDirectoryW(LPCWSTR);
            extern __attribute__((dllimport)) DWORD GD_WINAPI GetFileAttributesW(LPCWSTR);
            extern __attribute__((dllimport)) BOOL GD_WINAPI GetFileInformationByHandle(HANDLE, BY_HANDLE_FILE_INFORMATION_GD*);
            extern __attribute__((dllimport)) HANDLE GD_WINAPI CreateFileW(
                LPCWSTR, DWORD, DWORD, void*, DWORD, DWORD, HANDLE
            );
            extern __attribute__((dllimport)) BOOL GD_WINAPI ReadFile(
                HANDLE, void*, DWORD, DWORD*, void*
            );
            extern __attribute__((dllimport)) BOOL GD_WINAPI WriteFile(
                HANDLE, const void*, DWORD, DWORD*, void*
            );
            extern __attribute__((dllimport)) DWORD GD_WINAPI SetFilePointer(
                HANDLE, LONG, LONG*, DWORD
            );
            extern __attribute__((dllimport)) void* GD_WINAPI VirtualAlloc(
                void*, size_t, DWORD, DWORD
            );
            extern __attribute__((dllimport)) BOOL GD_WINAPI VirtualFree(
                void*, size_t, DWORD
            );
            extern __attribute__((dllimport)) BOOL GD_WINAPI CreateProcessW(
                LPCWSTR, LPWSTR, void*, void*, BOOL, DWORD, void*, LPCWSTR, STARTUPINFOW*, PROCESS_INFORMATION*
            );
            extern __attribute__((dllimport)) BOOL GD_WINAPI GetExitCodeProcess(HANDLE, DWORD*);
            extern __attribute__((dllimport)) HANDLE GD_WINAPI CreateMutexW(void*, BOOL, LPCWSTR);
            extern __attribute__((dllimport)) DWORD GD_WINAPI WaitForSingleObject(HANDLE, DWORD);
            extern __attribute__((dllimport)) BOOL GD_WINAPI ReleaseMutex(HANDLE);
            extern __attribute__((dllimport)) BOOL GD_WINAPI DeleteFileW(LPCWSTR);
            extern __attribute__((dllimport)) BOOL GD_WINAPI CloseHandle(HANDLE);
            extern __attribute__((dllimport)) HANDLE GD_WINAPI LoadLibraryW(LPCWSTR);
            extern __attribute__((dllimport)) HANDLE GD_WINAPI GetModuleHandleW(LPCWSTR);
            extern __attribute__((dllimport)) void* GD_WINAPI GetProcAddress(HANDLE, const char*);
            extern __attribute__((dllimport)) uint16_t GD_WINAPI RegisterClassExW(const WNDCLASSEXW_GD*);
            extern __attribute__((dllimport)) intptr_t GD_WINAPI DefWindowProcW(HWND, uint32_t, uintptr_t, intptr_t);
            extern __attribute__((dllimport)) HWND GD_WINAPI CreateWindowExW(
                DWORD, LPCWSTR, LPCWSTR, DWORD, int, int, int, int, HWND, HMENU, HINSTANCE, void*
            );
            extern __attribute__((dllimport)) BOOL GD_WINAPI ShowWindow(HWND, int);
            extern __attribute__((dllimport)) BOOL GD_WINAPI UpdateWindow(HWND);
            extern __attribute__((dllimport)) BOOL GD_WINAPI DestroyWindow(HWND);
            extern __attribute__((dllimport)) BOOL GD_WINAPI MoveWindow(HWND, int, int, int, int, BOOL);
            extern __attribute__((dllimport)) BOOL GD_WINAPI SetWindowTextW(HWND, LPCWSTR);
            extern __attribute__((dllimport)) BOOL GD_WINAPI EnableWindow(HWND, BOOL);
            extern __attribute__((dllimport)) BOOL GD_WINAPI InvalidateRect(HWND, const RECT_GD*, BOOL);
            extern __attribute__((dllimport)) BOOL GD_WINAPI GetClientRect(HWND, RECT_GD*);
            extern __attribute__((dllimport)) HDC GD_WINAPI BeginPaint(HWND, PAINTSTRUCT_GD*);
            extern __attribute__((dllimport)) BOOL GD_WINAPI EndPaint(HWND, const PAINTSTRUCT_GD*);
            extern __attribute__((dllimport)) int GD_WINAPI FillRect(HDC, const RECT_GD*, HBRUSH);
            extern __attribute__((dllimport)) HDC GD_WINAPI GetDC(HWND);
            extern __attribute__((dllimport)) int GD_WINAPI ReleaseDC(HWND, HDC);
            extern __attribute__((dllimport)) BOOL GD_WINAPI SystemParametersInfoW(uint32_t, uint32_t, void*, uint32_t);
            extern __attribute__((dllimport)) HANDLE GD_WINAPI LoadImageW(HINSTANCE, LPCWSTR, uint32_t, int, int, uint32_t);
            extern __attribute__((dllimport)) HANDLE GD_WINAPI LoadCursorW(HINSTANCE, LPCWSTR);
            extern __attribute__((dllimport)) BOOL GD_WINAPI DrawIconEx(HDC, int, int, HICON, int, int, uint32_t, HBRUSH, uint32_t);
            extern __attribute__((dllimport)) intptr_t GD_WINAPI SendMessageW(HWND, uint32_t, uintptr_t, intptr_t);
            extern __attribute__((dllimport)) HMENU GD_WINAPI GetSystemMenu(HWND, BOOL);
            extern __attribute__((dllimport)) BOOL GD_WINAPI EnableMenuItem(HMENU, uint32_t, uint32_t);
            extern __attribute__((dllimport)) HWND GD_WINAPI SetFocus(HWND);
            extern __attribute__((dllimport)) BOOL GD_WINAPI GetMessageW(MSG*, HWND, uint32_t, uint32_t);
            extern __attribute__((dllimport)) BOOL GD_WINAPI TranslateMessage(const MSG*);
            extern __attribute__((dllimport)) BOOL GD_WINAPI IsDialogMessageW(HWND, MSG*);
            extern __attribute__((dllimport)) BOOL GD_WINAPI PeekMessageW(MSG*, HWND, uint32_t, uint32_t, uint32_t);
            extern __attribute__((dllimport)) intptr_t GD_WINAPI DispatchMessageW(const MSG*);
            extern __attribute__((dllimport)) int GD_WINAPI MessageBoxW(HWND, LPCWSTR, LPCWSTR, uint32_t);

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

            static void w_cat_uint(LPWSTR dst, int cap, uint32_t val) {
                wchar_t_win tmp[16];
                int n = 0;
                if (val == 0) {
                    tmp[n++] = L'0';
                } else {
                    while (val > 0 && n < 15) {
                        tmp[n++] = (wchar_t_win)(L'0' + (val % 10U));
                        val /= 10U;
                    }
                }
                int d = w_len(dst);
                while (n > 0 && d < cap - 1) {
                    dst[d++] = tmp[--n];
                }
                if (d < cap) dst[d] = 0;
            }

            static void pump_messages(void) {
                MSG msg;
                while (PeekMessageW(&msg, 0, 0, 0, 1)) {
                    TranslateMessage(&msg);
                    DispatchMessageW(&msg);
                }
            }

            #define ID_BTN_PRIMARY 1
            #define ID_BTN_CANCEL  2
            #define ID_CHK_LAUNCH  1003
            #define GD_PAGE_WELCOME   1
            #define GD_PAGE_PROGRESS  2
            #define GD_PAGE_COMPLETE  3
            #define GD_PAGE_UNINSTALL 4

            typedef HFONT (GD_WINAPI *PFN_CreateFontW)(int,int,int,int,int,DWORD,DWORD,DWORD,DWORD,DWORD,DWORD,DWORD,DWORD,LPCWSTR);
            typedef HBRUSH (GD_WINAPI *PFN_CreateSolidBrush)(DWORD);
            typedef HPEN (GD_WINAPI *PFN_CreatePen)(int,int,DWORD);
            typedef HGDIOBJ (GD_WINAPI *PFN_SelectObject)(HDC, HGDIOBJ);
            typedef BOOL (GD_WINAPI *PFN_DeleteObject)(HGDIOBJ);
            typedef int (GD_WINAPI *PFN_SetBkMode)(HDC, int);
            typedef DWORD (GD_WINAPI *PFN_SetTextColor)(HDC, DWORD);
            typedef BOOL (GD_WINAPI *PFN_MoveToEx)(HDC, int, int, void*);
            typedef BOOL (GD_WINAPI *PFN_LineTo)(HDC, int, int);
            typedef int (GD_WINAPI *PFN_GetDeviceCaps)(HDC, int);
            typedef BOOL (GD_WINAPI *PFN_InitCommonControlsEx)(const INITCOMMONCONTROLSEX_GD*);
            typedef uint32_t (GD_WINAPI *PFN_GetDpiForWindow)(HWND);
            typedef int32_t (GD_WINAPI *PFN_DwmSetWindowAttribute)(HWND, DWORD, const void*, DWORD);

            typedef struct {
                PFN_CreateFontW pCreateFontW;
                PFN_CreateSolidBrush pCreateSolidBrush;
                PFN_CreatePen pCreatePen;
                PFN_SelectObject pSelectObject;
                PFN_DeleteObject pDeleteObject;
                PFN_SetBkMode pSetBkMode;
                PFN_SetTextColor pSetTextColor;
                PFN_MoveToEx pMoveToEx;
                PFN_LineTo pLineTo;
                PFN_GetDeviceCaps pGetDeviceCaps;
                PFN_InitCommonControlsEx pInitCommonControlsEx;
                PFN_GetDpiForWindow pGetDpiForWindow;
                PFN_DwmSetWindowAttribute pDwmSetWindowAttribute;
                HINSTANCE hInst;
                HWND hwnd;
                HICON hIconBig;
                HICON hIconSmall;
                HFONT hFontTitle;
                HFONT hFontSub;
                HFONT hFontBold;
                HFONT hFontBody;
                HBRUSH hBrHeader;
                HBRUSH hBrBody;
                HBRUSH hBrFooter;
                HPEN hPenDivider;
                HWND lblTitle;
                HWND lblSub;
                HWND lblHeading;
                HWND lblB1;
                HWND lblB2;
                HWND lblB3;
                HWND lblB4;
                HWND lblPath;
                HWND lblStatus;
                HWND lblPct;
                HWND hProg;
                HWND chkLaunch;
                HWND btnPrimary;
                HWND btnCancel;
                int dpi;
                int headerH;
                int footerH;
                int page;
                int action;
                int locked;
                int lastPct;
                DWORD lastTick;
            } GdUiState;

            static GdUiState gUi;

            static int gd_px(int dip) {
                return (dip * (gUi.dpi > 0 ? gUi.dpi : 96) + 48) / 96;
            }

            typedef BOOL (GD_WINAPI *PFN_SetDefaultDllDirectories)(DWORD);
            typedef BOOL (GD_WINAPI *PFN_ConvertStringSecurityDescriptorToSecurityDescriptorW)(LPCWSTR, DWORD, void**, DWORD*);

            static HANDLE gd_load_system_dll(LPCWSTR dllName) {
                static wchar_t_win sysDllPath[4096];
                DWORD sysLen = GetSystemDirectoryW(sysDllPath, 3900);
                if (sysLen > 0 && sysLen < 3900) {
                    sysDllPath[sysLen] = 0;
                    w_cat_n(sysDllPath, 4096, L"\\");
                    w_cat_n(sysDllPath, 4096, dllName);
                    return LoadLibraryW(sysDllPath);
                }
                return 0;
            }

            static void gd_load_ui_apis(void) {
                HANDLE hK32 = GetModuleHandleW(L"kernel32.dll");
                if (hK32) {
                    PFN_SetDefaultDllDirectories pSetDefaultDllDirs =
                        (PFN_SetDefaultDllDirectories)GetProcAddress(hK32, "SetDefaultDllDirectories");
                    if (pSetDefaultDllDirs) {
                        pSetDefaultDllDirs(LOAD_LIBRARY_SEARCH_SYSTEM32);
                    }
                }
                HANDLE hGdi = gd_load_system_dll(L"gdi32.dll");
                if (hGdi) {
                    gUi.pCreateFontW = (PFN_CreateFontW)GetProcAddress(hGdi, "CreateFontW");
                    gUi.pCreateSolidBrush = (PFN_CreateSolidBrush)GetProcAddress(hGdi, "CreateSolidBrush");
                    gUi.pCreatePen = (PFN_CreatePen)GetProcAddress(hGdi, "CreatePen");
                    gUi.pSelectObject = (PFN_SelectObject)GetProcAddress(hGdi, "SelectObject");
                    gUi.pDeleteObject = (PFN_DeleteObject)GetProcAddress(hGdi, "DeleteObject");
                    gUi.pSetBkMode = (PFN_SetBkMode)GetProcAddress(hGdi, "SetBkMode");
                    gUi.pSetTextColor = (PFN_SetTextColor)GetProcAddress(hGdi, "SetTextColor");
                    gUi.pMoveToEx = (PFN_MoveToEx)GetProcAddress(hGdi, "MoveToEx");
                    gUi.pLineTo = (PFN_LineTo)GetProcAddress(hGdi, "LineTo");
                    gUi.pGetDeviceCaps = (PFN_GetDeviceCaps)GetProcAddress(hGdi, "GetDeviceCaps");
                }
                HANDLE hCc = gd_load_system_dll(L"comctl32.dll");
                if (hCc) {
                    gUi.pInitCommonControlsEx = (PFN_InitCommonControlsEx)GetProcAddress(hCc, "InitCommonControlsEx");
                    if (gUi.pInitCommonControlsEx) {
                        INITCOMMONCONTROLSEX_GD icc;
                        icc.dwSize = sizeof(icc);
                        icc.dwICC = 0x00004020UL;
                        gUi.pInitCommonControlsEx(&icc);
                    }
                }
                HANDLE hU32 = GetModuleHandleW(L"user32.dll");
                if (hU32) {
                    gUi.pGetDpiForWindow = (PFN_GetDpiForWindow)GetProcAddress(hU32, "GetDpiForWindow");
                }
                HANDLE hDwm = gd_load_system_dll(L"dwmapi.dll");
                if (hDwm) {
                    gUi.pDwmSetWindowAttribute = (PFN_DwmSetWindowAttribute)GetProcAddress(hDwm, "DwmSetWindowAttribute");
                }
            }

            static HFONT gd_make_font(int ptPx, int weight) {
                if (!gUi.pCreateFontW) return 0;
                return gUi.pCreateFontW(-gd_px(ptPx), 0, 0, 0, weight, 0, 0, 0, 1, 0, 0, 5, 0, L"Segoe UI");
            }

            static HWND gd_ctl(
                LPCWSTR cls,
                LPCWSTR text,
                DWORD style,
                DWORD exStyle,
                int x, int y, int w, int h,
                uintptr_t id,
                HFONT font
            ) {
                HWND hw = CreateWindowExW(
                    exStyle, cls, text, WS_CHILD | style,
                    gd_px(x), gd_px(y), gd_px(w), gd_px(h),
                    gUi.hwnd, (HMENU)id, gUi.hInst, 0
                );
                if (hw && font) SendMessageW(hw, WM_SETFONT, (uintptr_t)font, 1);
                return hw;
            }

            static intptr_t GD_WINAPI gd_wnd_proc(HWND hwnd, uint32_t msg, uintptr_t wParam, intptr_t lParam) {
                if (msg == WM_ERASEBKGND) {
                    return 1;
                }
                if (msg == WM_PAINT) {
                    PAINTSTRUCT_GD ps;
                    HDC hdc = BeginPaint(hwnd, &ps);
                    RECT_GD rc;
                    GetClientRect(hwnd, &rc);
                    if (gUi.hBrBody) FillRect(hdc, &rc, gUi.hBrBody);
                    RECT_GD rcHead = { 0, 0, rc.right, gUi.headerH };
                    if (gUi.hBrHeader) FillRect(hdc, &rcHead, gUi.hBrHeader);
                    if (gUi.footerH > 0) {
                        RECT_GD rcFoot = { 0, rc.bottom - gUi.footerH, rc.right, rc.bottom };
                        if (gUi.hBrFooter) FillRect(hdc, &rcFoot, gUi.hBrFooter);
                    }
                    if (gUi.pSelectObject && gUi.hPenDivider && gUi.pMoveToEx && gUi.pLineTo) {
                        HGDIOBJ oldP = gUi.pSelectObject(hdc, gUi.hPenDivider);
                        gUi.pMoveToEx(hdc, 0, gUi.headerH, 0);
                        gUi.pLineTo(hdc, rc.right, gUi.headerH);
                        if (gUi.footerH > 0) {
                            gUi.pMoveToEx(hdc, 0, rc.bottom - gUi.footerH, 0);
                            gUi.pLineTo(hdc, rc.right, rc.bottom - gUi.footerH);
                        }
                        gUi.pSelectObject(hdc, oldP);
                    }
                    if (gUi.hIconBig) {
                        DrawIconEx(hdc, gd_px(24), gd_px(20), gUi.hIconBig, gd_px(44), gd_px(44), 0, 0, DI_NORMAL);
                    }
                    EndPaint(hwnd, &ps);
                    return 0;
                }
                if (msg == WM_CTLCOLORSTATIC || msg == WM_CTLCOLORBTN) {
                    HDC hdc = (HDC)wParam;
                    HWND hCtl = (HWND)lParam;
                    if (gUi.pSetBkMode) gUi.pSetBkMode(hdc, 1);
                    if (gUi.pSetTextColor) {
                        if (hCtl == gUi.lblSub || hCtl == gUi.lblPath || hCtl == gUi.lblPct) {
                            gUi.pSetTextColor(hdc, GD_RGB(95, 108, 128));
                        } else {
                            gUi.pSetTextColor(hdc, GD_RGB(15, 23, 42));
                        }
                    }
                    if (hCtl == gUi.lblTitle || hCtl == gUi.lblSub) {
                        return (intptr_t)gUi.hBrHeader;
                    }
                    return (intptr_t)gUi.hBrBody;
                }
                if (msg == WM_COMMAND) {
                    uint32_t id = (uint32_t)(wParam & 0xFFFFU);
                    if (id == ID_BTN_PRIMARY) { gUi.action = 1; return 0; }
                    if (id == ID_BTN_CANCEL && !gUi.locked) { gUi.action = 2; return 0; }
                }
                if (msg == WM_CLOSE) {
                    if (!gUi.locked) gUi.action = 2;
                    return 0;
                }
                return DefWindowProcW(hwnd, msg, wParam, lParam);
            }

            static void gd_ui_show_controls_for_page(int page) {
                gUi.page = page;
                int showWelcome = (page == GD_PAGE_WELCOME || page == GD_PAGE_UNINSTALL);
                int showProg = (page == GD_PAGE_PROGRESS);
                int showDone = (page == GD_PAGE_COMPLETE);
                int showFoot = (page != GD_PAGE_PROGRESS) && (gUi.footerH > 0);
                ShowWindow(gUi.lblHeading, (showWelcome || showDone) ? SW_SHOW : SW_HIDE);
                ShowWindow(gUi.lblB1, showWelcome ? SW_SHOW : SW_HIDE);
                ShowWindow(gUi.lblB2, showWelcome ? SW_SHOW : SW_HIDE);
                ShowWindow(gUi.lblB3, showWelcome ? SW_SHOW : SW_HIDE);
                ShowWindow(gUi.lblB4, showWelcome ? SW_SHOW : SW_HIDE);
                ShowWindow(gUi.lblPath, (showWelcome || showDone) ? SW_SHOW : SW_HIDE);
                ShowWindow(gUi.lblStatus, showProg ? SW_SHOW : SW_HIDE);
                ShowWindow(gUi.lblPct, showProg ? SW_SHOW : SW_HIDE);
                if (gUi.hProg) ShowWindow(gUi.hProg, showProg ? SW_SHOW : SW_HIDE);
                ShowWindow(gUi.chkLaunch, showDone ? SW_SHOW : SW_HIDE);
                ShowWindow(gUi.btnPrimary, showFoot ? SW_SHOW : SW_HIDE);
                ShowWindow(gUi.btnCancel, (showWelcome && showFoot) ? SW_SHOW : SW_HIDE);
                InvalidateRect(gUi.hwnd, 0, 1);
                UpdateWindow(gUi.hwnd);
                pump_messages();
            }

            static int gd_ui_init(HINSTANCE hInst, LPCWSTR winTitle, LPCWSTR headerTitle, LPCWSTR headerSub, int widthDip, int heightDip, int hasFooter) {
                for (int i = 0; i < (int)sizeof(gUi); i++) ((uint8_t*)&gUi)[i] = 0;
                gUi.hInst = hInst;
                gUi.lastPct = -1;
                gd_load_ui_apis();

                HDC hScrn = GetDC(0);
                int sysDpi = (hScrn && gUi.pGetDeviceCaps) ? gUi.pGetDeviceCaps(hScrn, 88) : 96;
                if (hScrn) ReleaseDC(0, hScrn);
                gUi.dpi = sysDpi > 0 ? sysDpi : 96;

                gUi.hIconBig = (HICON)LoadImageW(hInst, (LPCWSTR)(uintptr_t)1, IMAGE_ICON, gd_px(48), gd_px(48), 0);
                gUi.hIconSmall = (HICON)LoadImageW(hInst, (LPCWSTR)(uintptr_t)1, IMAGE_ICON, gd_px(16), gd_px(16), 0);

                WNDCLASSEXW_GD wc;
                for (int i = 0; i < (int)sizeof(wc); i++) ((uint8_t*)&wc)[i] = 0;
                wc.cbSize = sizeof(wc);
                wc.style = 0x0003U;
                wc.lpfnWndProc = gd_wnd_proc;
                wc.hInstance = hInst;
                wc.hIcon = gUi.hIconBig;
                wc.hIconSm = gUi.hIconSmall;
                wc.hCursor = LoadCursorW(0, (LPCWSTR)(uintptr_t)32512);
                wc.lpszClassName = L"GlideDropWizardWnd";
                RegisterClassExW(&wc);

                RECT_GD wa = { 0, 0, 1280, 720 };
                SystemParametersInfoW(SPI_GETWORKAREA, 0, &wa, 0);
                int winW = gd_px(widthDip);
                int winH = gd_px(heightDip);
                int x = wa.left + ((wa.right - wa.left) - winW) / 2;
                int y = wa.top + ((wa.bottom - wa.top) - winH) / 2;

                DWORD style = WS_OVERLAPPED | WS_CAPTION | WS_SYSMENU | WS_MINIMIZEBOX | WS_CLIPCHILDREN;
                gUi.hwnd = CreateWindowExW(
                    0, L"GlideDropWizardWnd", winTitle, style,
                    x, y, winW, winH, 0, 0, hInst, 0
                );
                if (!gUi.hwnd) return 0;

                if (gUi.pGetDpiForWindow) {
                    uint32_t wDpi = gUi.pGetDpiForWindow(gUi.hwnd);
                    if (wDpi >= 96 && (int)wDpi != gUi.dpi) {
                        gUi.dpi = (int)wDpi;
                        winW = gd_px(widthDip);
                        winH = gd_px(heightDip);
                        x = wa.left + ((wa.right - wa.left) - winW) / 2;
                        y = wa.top + ((wa.bottom - wa.top) - winH) / 2;
                        MoveWindow(gUi.hwnd, x, y, winW, winH, 1);
                    }
                }
                if (gUi.pDwmSetWindowAttribute) {
                    DWORD roundPref = 2;
                    gUi.pDwmSetWindowAttribute(gUi.hwnd, 33, &roundPref, sizeof(roundPref));
                }
                if (gUi.hIconBig) SendMessageW(gUi.hwnd, WM_SETICON, ICON_BIG, (intptr_t)gUi.hIconBig);
                if (gUi.hIconSmall) SendMessageW(gUi.hwnd, WM_SETICON, ICON_SMALL, (intptr_t)gUi.hIconSmall);

                gUi.headerH = gd_px(84);
                gUi.footerH = hasFooter ? gd_px(60) : 0;
                gUi.hFontTitle = gd_make_font(18, 600);
                gUi.hFontSub = gd_make_font(13, 400);
                gUi.hFontBold = gd_make_font(13, 600);
                gUi.hFontBody = gd_make_font(13, 400);
                if (gUi.pCreateSolidBrush) {
                    gUi.hBrHeader = gUi.pCreateSolidBrush(GD_RGB(255, 255, 255));
                    gUi.hBrBody = gUi.pCreateSolidBrush(GD_RGB(248, 250, 252));
                    gUi.hBrFooter = gUi.pCreateSolidBrush(GD_RGB(241, 245, 249));
                }
                if (gUi.pCreatePen) {
                    gUi.hPenDivider = gUi.pCreatePen(0, 1, GD_RGB(226, 232, 240));
                }

                int cw = widthDip - 16;
                int bodyTop = 104;
                int progY = hasFooter ? 170 : 122;
                int footBtnY = heightDip - 76;

                gUi.lblTitle = gd_ctl(L"STATIC", headerTitle, SS_LEFT, 0, 82, 20, cw - 92, 24, 0, gUi.hFontTitle);
                gUi.lblSub = gd_ctl(L"STATIC", headerSub, SS_LEFT, 0, 82, 46, cw - 92, 20, 0, gUi.hFontSub);

                gUi.lblHeading = gd_ctl(L"STATIC", L"", SS_LEFT, 0, 26, bodyTop, cw - 44, 22, 0, gUi.hFontBold);
                gUi.lblB1 = gd_ctl(L"STATIC", L"", SS_LEFT, 0, 30, bodyTop + 32, cw - 52, 20, 0, gUi.hFontBody);
                gUi.lblB2 = gd_ctl(L"STATIC", L"", SS_LEFT, 0, 30, bodyTop + 56, cw - 52, 20, 0, gUi.hFontBody);
                gUi.lblB3 = gd_ctl(L"STATIC", L"", SS_LEFT, 0, 30, bodyTop + 80, cw - 52, 20, 0, gUi.hFontBody);
                gUi.lblB4 = gd_ctl(L"STATIC", L"", SS_LEFT, 0, 30, bodyTop + 104, cw - 52, 20, 0, gUi.hFontBody);
                gUi.lblPath = gd_ctl(L"STATIC", L"", SS_LEFT | SS_PATHELLIPSIS, 0, 26, bodyTop + 140, cw - 44, 20, 0, gUi.hFontSub);

                gUi.lblStatus = gd_ctl(L"STATIC", L"Preparing...", SS_LEFT, 0, 26, progY - 26, cw - 100, 20, 0, gUi.hFontBody);
                gUi.lblPct = gd_ctl(L"STATIC", L"0%", SS_RIGHT, 0, cw - 72, progY - 26, 52, 20, 0, gUi.hFontSub);
                gUi.hProg = gd_ctl(L"msctls_progress32", L"", PBS_SMOOTH, 0, 26, progY, cw - 44, 16, 0, 0);
                if (gUi.hProg) SendMessageW(gUi.hProg, PBM_SETRANGE32, 0, 1000);

                gUi.chkLaunch = gd_ctl(L"BUTTON", L"Launch GlideDrop now", BS_AUTOCHECKBOX | WS_TABSTOP, 0, 26, bodyTop + 62, cw - 60, 24, ID_CHK_LAUNCH, gUi.hFontBody);
                if (gUi.chkLaunch) SendMessageW(gUi.chkLaunch, BM_SETCHECK, BST_CHECKED, 0);

                if (hasFooter) {
                    gUi.btnCancel = gd_ctl(L"BUTTON", L"Cancel", BS_PUSHBUTTON | WS_TABSTOP, 0, cw - 224, footBtnY, 96, 32, ID_BTN_CANCEL, gUi.hFontBody);
                    gUi.btnPrimary = gd_ctl(L"BUTTON", L"Install", BS_DEFPUSHBUTTON | WS_TABSTOP, 0, cw - 118, footBtnY, 98, 32, ID_BTN_PRIMARY, gUi.hFontBold);
                }

                ShowWindow(gUi.hwnd, SW_SHOW);
                UpdateWindow(gUi.hwnd);
                return 1;
            }

            static void gd_ui_set_lock(int locked) {
                gUi.locked = locked;
                if (gUi.hwnd) {
                    HMENU hMenu = GetSystemMenu(gUi.hwnd, 0);
                    if (hMenu) EnableMenuItem(hMenu, 0xF060U, locked ? 1U : 0U);
                }
            }

            static int gd_ui_wait_action(void) {
                gUi.action = 0;
                MSG msg;
                while (gUi.action == 0 && GetMessageW(&msg, 0, 0, 0) > 0) {
                    if (!IsDialogMessageW(gUi.hwnd, &msg)) {
                        TranslateMessage(&msg);
                        DispatchMessageW(&msg);
                    }
                }
                return gUi.action;
            }

            static void gd_ui_set_progress(int permille, LPCWSTR statusText) {
                if (!gUi.hwnd) { pump_messages(); return; }
                if (permille < 0) permille = 0;
                if (permille > 1000) permille = 1000;
                int pct = permille / 10;
                DWORD now = GetTickCount();
                if (statusText) SetWindowTextW(gUi.lblStatus, statusText);
                if (pct != gUi.lastPct || statusText || (now - gUi.lastTick) >= 60) {
                    gUi.lastTick = now;
                    if (gUi.hProg) SendMessageW(gUi.hProg, PBM_SETPOS, (uintptr_t)permille, 0);
                    if (pct != gUi.lastPct) {
                        gUi.lastPct = pct;
                        wchar_t_win pbuf[16];
                        pbuf[0] = 0;
                        w_cat_uint(pbuf, 16, (uint32_t)pct);
                        w_cat_n(pbuf, 16, L"%");
                        SetWindowTextW(gUi.lblPct, pbuf);
                    }
                }
                pump_messages();
            }

            static void gd_ui_destroy(void) {
                if (gUi.hwnd) { DestroyWindow(gUi.hwnd); gUi.hwnd = 0; }
                if (gUi.pDeleteObject) {
                    if (gUi.hFontTitle) gUi.pDeleteObject(gUi.hFontTitle);
                    if (gUi.hFontSub) gUi.pDeleteObject(gUi.hFontSub);
                    if (gUi.hFontBold) gUi.pDeleteObject(gUi.hFontBold);
                    if (gUi.hFontBody) gUi.pDeleteObject(gUi.hFontBody);
                    if (gUi.hBrHeader) gUi.pDeleteObject(gUi.hBrHeader);
                    if (gUi.hBrBody) gUi.pDeleteObject(gUi.hBrBody);
                    if (gUi.hBrFooter) gUi.pDeleteObject(gUi.hBrFooter);
                    if (gUi.hPenDivider) gUi.pDeleteObject(gUi.hPenDivider);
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

            static int has_reparse_point_w(LPCWSTR path) {
                DWORD attr = GetFileAttributesW(path);
                return (attr != INVALID_FILE_ATTRIBUTES && (attr & FILE_ATTRIBUTE_REPARSE_POINT));
            }

            static int ensure_dir_for_file(LPCWSTR filePath) {
                wchar_t_win tmp[4096];
                w_copy(tmp, filePath);
                for (int i = 3; tmp[i]; i++) {
                    if (tmp[i] == '\\' || tmp[i] == '/') {
                        wchar_t_win saved = tmp[i];
                        tmp[i] = 0;
                        DWORD attr = GetFileAttributesW(tmp);
                        if (attr != INVALID_FILE_ATTRIBUTES && (attr & FILE_ATTRIBUTE_REPARSE_POINT)) {
                            return 0;
                        }
                        if (attr == INVALID_FILE_ATTRIBUTES) {
                            CreateDirectoryW(tmp, 0);
                        }
                        attr = GetFileAttributesW(tmp);
                        if (attr != INVALID_FILE_ATTRIBUTES && (attr & FILE_ATTRIBUTE_REPARSE_POINT)) {
                            return 0;
                        }
                        tmp[i] = saved;
                    }
                }
                return !has_reparse_point_w(filePath);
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

            static int write_temp_ps1_script(
                LPWSTR outDir,
                LPWSTR outScriptPath,
                LPCWSTR scriptName,
                const char* text
            ) {
                static uint32_t seq = 0;
                static wchar_t_win tmpBase[4096];
                outDir[0] = 0;
                outScriptPath[0] = 0;
                DWORD tmpLen = GetTempPathW(3800, tmpBase);
                if (tmpLen == 0 || tmpLen >= 3800) return 0;
                tmpBase[tmpLen] = 0;
                int tl = w_len(tmpBase);
                if (tl > 0 && (tmpBase[tl - 1] == '\\' || tmpBase[tl - 1] == '/')) tmpBase[tl - 1] = 0;
                if (has_reparse_point_w(tmpBase)) return 0;

                void* sd = 0;
                SECURITY_ATTRIBUTES_GD sa;
                sa.nLength = (DWORD)sizeof(sa);
                sa.lpSecurityDescriptor = 0;
                sa.bInheritHandle = 0;
                HANDLE hAdv = gd_load_system_dll(L"advapi32.dll");
                if (hAdv) {
                    PFN_ConvertStringSecurityDescriptorToSecurityDescriptorW pConv =
                        (PFN_ConvertStringSecurityDescriptorToSecurityDescriptorW)GetProcAddress(
                            hAdv, "ConvertStringSecurityDescriptorToSecurityDescriptorW"
                        );
                    if (pConv) {
                        DWORD sdLen = 0;
                        if (pConv(L"D:P(A;OICI;FA;;;OW)(A;OICI;FA;;;SY)(A;OICI;FA;;;BA)", 1UL, &sd, &sdLen) && sd) {
                            sa.lpSecurityDescriptor = sd;
                        }
                    }
                }

                DWORD pid = GetCurrentProcessId();
                DWORD tick = GetTickCount();
                int dirCreated = 0;
                for (uint32_t attempt = 0; attempt < 32; attempt++) {
                    w_copy_n(outDir, 4096, tmpBase);
                    w_cat_n(outDir, 4096, L"\\gd_ps_");
                    w_cat_uint(outDir, 4096, pid);
                    w_cat_n(outDir, 4096, L"_");
                    w_cat_uint(outDir, 4096, tick);
                    w_cat_n(outDir, 4096, L"_");
                    w_cat_uint(outDir, 4096, ++seq);
                    if (CreateDirectoryW(outDir, sd ? &sa : 0)) {
                        DWORD dAttr = GetFileAttributesW(outDir);
                        if (dAttr != INVALID_FILE_ATTRIBUTES &&
                            (dAttr & FILE_ATTRIBUTE_DIRECTORY) &&
                            !(dAttr & FILE_ATTRIBUTE_REPARSE_POINT)) {
                            dirCreated = 1;
                            break;
                        }
                        RemoveDirectoryW(outDir);
                    }
                }
                if (sd) LocalFree(sd);
                if (!dirCreated) {
                    outDir[0] = 0;
                    return 0;
                }

                w_copy_n(outScriptPath, 4096, outDir);
                w_cat_n(outScriptPath, 4096, L"\\");
                w_cat_n(outScriptPath, 4096, scriptName);
                HANDLE h = CreateFileW(
                    outScriptPath,
                    GENERIC_WRITE,
                    0,
                    0,
                    CREATE_NEW,
                    FILE_ATTRIBUTE_NORMAL | FILE_FLAG_OPEN_REPARSE_POINT,
                    0
                );
                if (h == INVALID_HANDLE_VALUE) {
                    RemoveDirectoryW(outDir);
                    outDir[0] = 0;
                    outScriptPath[0] = 0;
                    return 0;
                }
                BY_HANDLE_FILE_INFORMATION_GD fi;
                for (int i = 0; i < (int)sizeof(fi); i++) ((uint8_t*)&fi)[i] = 0;
                if (!GetFileInformationByHandle(h, &fi) || (fi.dwFileAttributes & FILE_ATTRIBUTE_REPARSE_POINT)) {
                    CloseHandle(h);
                    DeleteFileW(outScriptPath);
                    RemoveDirectoryW(outDir);
                    outDir[0] = 0;
                    outScriptPath[0] = 0;
                    return 0;
                }
                uint32_t len = 0;
                while (text[len]) len++;
                int ok = write_exact(h, text, len);
                CloseHandle(h);
                if (!ok) {
                    DeleteFileW(outScriptPath);
                    RemoveDirectoryW(outDir);
                    outDir[0] = 0;
                    outScriptPath[0] = 0;
                }
                return ok;
            }

            static int write_ascii_file(LPCWSTR path, const char* text) {
                if (!ensure_dir_for_file(path)) return 0;
                HANDLE h = CreateFileW(
                    path,
                    GENERIC_WRITE,
                    FILE_SHARE_READ,
                    0,
                    CREATE_ALWAYS,
                    FILE_ATTRIBUTE_NORMAL | FILE_FLAG_OPEN_REPARSE_POINT,
                    0
                );
                if (h == INVALID_HANDLE_VALUE) return 0;
                BY_HANDLE_FILE_INFORMATION_GD fi;
                for (int i = 0; i < (int)sizeof(fi); i++) ((uint8_t*)&fi)[i] = 0;
                if (!GetFileInformationByHandle(h, &fi) || (fi.dwFileAttributes & FILE_ATTRIBUTE_REPARSE_POINT)) {
                    CloseHandle(h);
                    return 0;
                }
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
                        DWORD waited = 0;
                        while (waited < waitMs) {
                            DWORD wr = WaitForSingleObject(pi.hProcess, 35);
                            pump_messages();
                            if (wr != WAIT_TIMEOUT_GD) break;
                            waited += 35;
                        }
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
                LPCWSTR localAppDataDir,
                int enableAppCds,
                int forwardArgs
            ) {
                static wchar_t_win appCdsPath[4096];
                w_copy_n(cmdLine, capChars, L"\"");
                w_cat_n(cmdLine, capChars, javawPath);
                w_cat_n(cmdLine, capChars, L"\" -Xms32m -Xmx256m -XX:+UseSerialGC");
                if (enableAppCds && resolve_appcds_archive_path(localAppDataDir, appCdsPath, 4096)) {
                    w_cat_n(cmdLine, capChars, L" -XX:+AutoCreateSharedArchive \"-XX:SharedArchiveFile=");
                    w_cat_n(cmdLine, capChars, appCdsPath);
                    w_cat_n(cmdLine, capChars, L"\"");
                }
                w_cat_n(cmdLine, capChars, L" -Dsun.java2d.dpiaware=true -jar \"");
                w_cat_n(cmdLine, capChars, jarPath);
                w_cat_n(cmdLine, capChars, L"\"");
                if (forwardArgs) {
                    append_forwarded_args_w(cmdLine, capChars);
                }
            }

            static int launch_javaw_verified(
                LPWSTR cmdLine,
                int capChars,
                LPCWSTR javawPath,
                LPCWSTR jarPath,
                LPCWSTR localAppDataDir,
                LPCWSTR workDir,
                int forwardArgs,
                int showErrorDialog
            ) {
                for (int attempt = 0; attempt < 2; attempt++) {
                    int useAppCds = (attempt == 0);
                    build_javaw_cmdline(cmdLine, capChars, javawPath, jarPath, localAppDataDir, useAppCds, forwardArgs);
                    STARTUPINFOW si;
                    PROCESS_INFORMATION pi;
                    for (int i = 0; i < (int)sizeof(si); i++) ((uint8_t*)&si)[i] = 0;
                    for (int i = 0; i < (int)sizeof(pi); i++) ((uint8_t*)&pi)[i] = 0;
                    si.cb = (DWORD)sizeof(si);
                    if (!CreateProcessW(javawPath, cmdLine, 0, 0, 0, 0, 0, workDir, &si, &pi)) {
                        if (attempt == 0) continue;
                        if (showErrorDialog) {
                            MessageBoxW(0, L"Failed to launch embedded GlideDrop Java 21 runtime.", L"GlideDrop", MB_OK | MB_ICONERROR);
                        }
                        return 0;
                    }
                    DWORD wr = WaitForSingleObject(pi.hProcess, 1200);
                    DWORD exitCode = 0;
                    int exitedEarly = (wr != WAIT_TIMEOUT_GD) && GetExitCodeProcess(pi.hProcess, &exitCode) && exitCode != STILL_ACTIVE_GD && exitCode != 0;
                    CloseHandle(pi.hThread);
                    CloseHandle(pi.hProcess);
                    if (!exitedEarly) {
                        return 1;
                    }
                }
                if (showErrorDialog) {
                    MessageBoxW(0, L"GlideDrop Java Virtual Machine exited unexpectedly on startup. Please reinstall GlideDrop.", L"GlideDrop", MB_OK | MB_ICONERROR);
                }
                return 0;
            }

            typedef struct {
                HANDLE hExe;
                LPCWSTR runtimeDir;
                wchar_t_win pathTmp[4096];
                int phase;
                uint32_t totalFiles;
                uint64_t jarUncompSize;
                uint64_t jarBytesWritten;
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
                if (!ensure_dir_for_file(ctx->pathTmp)) return 0;
                HANDLE hOut = CreateFileW(
                    ctx->pathTmp,
                    GENERIC_WRITE,
                    FILE_SHARE_READ,
                    0,
                    CREATE_ALWAYS,
                    FILE_ATTRIBUTE_NORMAL | FILE_FLAG_OPEN_REPARSE_POINT,
                    0
                );
                if (hOut == INVALID_HANDLE_VALUE) return 0;
                BY_HANDLE_FILE_INFORMATION_GD fi;
                for (int i = 0; i < (int)sizeof(fi); i++) ((uint8_t*)&fi)[i] = 0;
                if (!GetFileInformationByHandle(hOut, &fi) || (fi.dwFileAttributes & FILE_ATTRIBUTE_REPARSE_POINT)) {
                    CloseHandle(hOut);
                    return 0;
                }
                return (void*)hOut;
            }

            static int win_write_out_fn(void* vctx, void* out_handle, const void* buf, size_t len) {
                WinUnpackCtx* ctx = (WinUnpackCtx*)vctx;
                int ok = write_exact((HANDLE)out_handle, buf, (uint32_t)len);
                if (ok && ctx && ctx->phase == 2) {
                    ctx->jarBytesWritten += (uint64_t)len;
                }
                return ok;
            }

            static void win_close_out_fn(void* vctx, void* out_handle) {
                (void)vctx;
                if (out_handle) CloseHandle((HANDLE)out_handle);
            }

            static void win_progress_fn(void* vctx, uint32_t files_done) {
                WinUnpackCtx* ctx = (WinUnpackCtx*)vctx;
                if (ctx && gUi.hwnd) {
                    if (ctx->phase == 1 && ctx->totalFiles > 0) {
                        int p = (int)(((uint64_t)files_done * 760ULL) / (uint64_t)ctx->totalFiles);
                        gd_ui_set_progress(p, 0);
                        return;
                    }
                    if (ctx->phase == 2 && ctx->jarUncompSize > 0) {
                        int p = 760 + (int)((ctx->jarBytesWritten * 160ULL) / ctx->jarUncompSize);
                        if (p > 920) p = 920;
                        gd_ui_set_progress(p, 0);
                        return;
                    }
                }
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
                static wchar_t_win scriptDir[4096];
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
                    int hasUi = 0;
                    if (!isSilent) {
                        hasUi = gd_ui_init(
                            hInst,
                            L"Uninstall GlideDrop v$versionStr",
                            L"Uninstall GlideDrop",
                            L"v$versionStr \u2022 Remove application and shortcuts",
                            480, 320, 1
                        );
                        if (hasUi) {
                            SetWindowTextW(gUi.lblHeading, L"Remove GlideDrop from your PC?");
                            SetWindowTextW(gUi.lblB1, L"\u2022  Deletes Desktop, Start Menu & Send To shortcuts");
                            SetWindowTextW(gUi.lblB2, L"\u2022  Removes Windows Firewall rules & registry entry");
                            SetWindowTextW(gUi.lblB3, L"\u2022  Deletes GlideDrop runtime files cleanly");
                            SetWindowTextW(gUi.lblB4, L"");
                            SetWindowTextW(gUi.lblPath, L"Target: %LOCALAPPDATA%\\Programs\\GlideDrop");
                            SetWindowTextW(gUi.btnPrimary, L"Uninstall");
                            gd_ui_show_controls_for_page(GD_PAGE_UNINSTALL);
                            SetFocus(gUi.btnPrimary);
                            if (gd_ui_wait_action() != 1) {
                                gd_ui_destroy();
                                return 0;
                            }
                            gd_ui_set_lock(1);
                            gd_ui_show_controls_for_page(GD_PAGE_PROGRESS);
                            gd_ui_set_progress(220, L"Stopping GlideDrop and removing shortcuts...");
                        } else {
                            int ans = MessageBoxW(
                                0,
                                L"Are you sure you want to uninstall GlideDrop v$versionStr and remove its shortcuts and runtime files?",
                                L"GlideDrop v$versionStr Uninstaller",
                                MB_YESNO | MB_ICONQUESTION
                            );
                            if (ans != IDYES) return 0;
                        }
                    }
                    if (envLen > 0) {
                        w_copy(installDir, baseDir);
                        w_cat(installDir, L"\\Programs\\GlideDrop");
                    } else {
                        w_copy(installDir, exeDir);
                    }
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
                    if (write_temp_ps1_script(scriptDir, scriptPath, L"glidedrop_uninstall.ps1", uninstPs1)) {
                        w_copy_n(cmdLine, 16384, L"\"");
                        w_cat_n(cmdLine, 16384, sysPsExe);
                        w_cat_n(cmdLine, 16384, L"\" -NoProfile -NonInteractive -ExecutionPolicy Bypass -WindowStyle Hidden -File \"");
                        w_cat_n(cmdLine, 16384, scriptPath);
                        w_cat_n(cmdLine, 16384, L"\" -InstallDir \"");
                        w_cat_n(cmdLine, 16384, installDir);
                        w_cat_n(cmdLine, 16384, isSilent ? L"\" -Silent" : L"\"");
                        run_hidden_command(sysPsExe, cmdLine, 0, 25000);
                        DeleteFileW(scriptPath);
                        RemoveDirectoryW(scriptDir);
                    }
                    if (hasUi) {
                        gd_ui_set_progress(1000, L"Complete.");
                        gd_ui_set_lock(0);
                        SetWindowTextW(gUi.lblHeading, L"GlideDrop v$versionStr has been uninstalled.");
                        SetWindowTextW(gUi.lblPath, L"Shortcuts, registry keys, and firewall rules were removed.");
                        ShowWindow(gUi.chkLaunch, SW_HIDE);
                        SetWindowTextW(gUi.btnPrimary, L"Close");
                        gd_ui_show_controls_for_page(GD_PAGE_COMPLETE);
                        ShowWindow(gUi.chkLaunch, SW_HIDE);
                        SetFocus(gUi.btnPrimary);
                        gd_ui_wait_action();
                        gd_ui_destroy();
                    } else if (!isSilent) {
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
                        if (launch_javaw_verified(cmdLine, 16384, javawPath, jarPath, hasLocalAppData ? localAppDataDir : 0, exeDir, 1, 1)) {
                            return 0;
                        }
                        return 19;
                    }
                }

                int setupHasUi = 0;
                if (isSetupMode && !isSilent) {
                    setupHasUi = gd_ui_init(
                        hInst,
                        L"GlideDrop v$versionStr Setup",
                        L"GlideDrop v$versionStr",
                        L"Fast peer-to-peer file & link transfer setup",
                        500, 356, 1
                    );
                    if (setupHasUi) {
                        SetWindowTextW(gUi.lblHeading, L"This will install GlideDrop on your computer:");
                        SetWindowTextW(gUi.lblB1, L"\u2022  64-bit native desktop app with bundled Java 21 runtime");
                        SetWindowTextW(gUi.lblB2, L"\u2022  Desktop, Start Menu & Windows Send To shortcuts");
                        SetWindowTextW(gUi.lblB3, L"\u2022  Local P2P discovery & Windows Firewall rules (UDP 52388)");
                        SetWindowTextW(gUi.lblB4, L"\u2022  Clean uninstaller in Windows Installed Apps");
                        SetWindowTextW(gUi.lblPath, L"Install folder: %LOCALAPPDATA%\\Programs\\GlideDrop");
                        SetWindowTextW(gUi.btnPrimary, L"Install");
                        gd_ui_show_controls_for_page(GD_PAGE_WELCOME);
                        SetFocus(gUi.btnPrimary);
                        if (gd_ui_wait_action() != 1) {
                            gd_ui_destroy();
                            return 0;
                        }
                        gd_ui_set_lock(1);
                        SetWindowTextW(gUi.lblSub, L"Installing GlideDrop v$versionStr...");
                        gd_ui_show_controls_for_page(GD_PAGE_PROGRESS);
                        gd_ui_set_progress(20, L"Checking embedded payload...");
                    } else {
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
                    const char* stopPs1 =
                        "param([string]${'$'}InstallDir = '')\r\n"
                        "${'$'}ErrorActionPreference = 'SilentlyContinue'\r\n"
                        "${'$'}instRoot = if (${'$'}InstallDir) { ${'$'}InstallDir } else { Join-Path ${'$'}env:LOCALAPPDATA 'Programs\\GlideDrop' }\r\n"
                        "${'$'}procs = Get-Process -Name javaw -ErrorAction SilentlyContinue | Where-Object { ${'$'}_.Path -and ${'$'}_.Path.StartsWith(${'$'}instRoot, [System.StringComparison]::OrdinalIgnoreCase) }\r\n"
                        "if (${'$'}procs) { ${'$'}procs | Stop-Process -Force; Start-Sleep -Milliseconds 350 }\r\n";
                    if (write_temp_ps1_script(scriptDir, scriptPath, L"stop_running.ps1", stopPs1)) {
                        w_copy_n(cmdLine, 16384, L"\"");
                        w_cat_n(cmdLine, 16384, sysPsExe);
                        w_cat_n(cmdLine, 16384, L"\" -NoProfile -NonInteractive -ExecutionPolicy Bypass -WindowStyle Hidden -File \"");
                        w_cat_n(cmdLine, 16384, scriptPath);
                        w_cat_n(cmdLine, 16384, L"\" -InstallDir \"");
                        w_cat_n(cmdLine, 16384, installDir);
                        w_cat_n(cmdLine, 16384, L"\"");
                        run_hidden_command(sysPsExe, cmdLine, installDir, 10000);
                        DeleteFileW(scriptPath);
                        RemoveDirectoryW(scriptDir);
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

                if ((needJre || needJar) && !isSilent && !setupHasUi) {
                    if (gd_ui_init(
                        hInst,
                        L"GlideDrop v$versionStr",
                        L"GlideDrop v$versionStr",
                        L"Preparing self-contained Java 21 runtime (first run)...",
                        460, 198, 0
                    )) {
                        gd_ui_set_lock(1);
                        gd_ui_show_controls_for_page(GD_PAGE_PROGRESS);
                        gd_ui_set_progress(15, L"Initializing runtime extractor...");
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
                uctx.phase = 0;
                uctx.totalFiles = fileCount;
                uctx.jarUncompSize = jarUncompSize;
                uctx.jarBytesWritten = 0;

                if (!extractErr && needJre) {
                    gd_ui_set_progress(25, L"Extracting bundled Java 21 runtime...");
                    uctx.phase = 1;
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
                    gd_ui_set_progress(760, L"Unpacking GlideDrop application...");
                    uctx.phase = 2;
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
                uctx.phase = 0;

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
                            "New-ItemProperty -Path ${'$'}regPath -Name 'Publisher' -Value 'GlideDrop' -PropertyType String -Force | Out-Null\r\n"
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
                        if (write_temp_ps1_script(scriptDir, scriptPath, L"install_shortcuts.ps1", installPs1)) {
                            w_copy_n(cmdLine, 16384, L"\"");
                            w_cat_n(cmdLine, 16384, sysPsExe);
                            w_cat_n(cmdLine, 16384, L"\" -NoProfile -NonInteractive -ExecutionPolicy Bypass -WindowStyle Hidden -File \"");
                            w_cat_n(cmdLine, 16384, scriptPath);
                            w_cat_n(cmdLine, 16384, L"\" -InstallDir \"");
                            w_cat_n(cmdLine, 16384, installDir);
                            w_cat_n(cmdLine, 16384, isSilent ? L"\" -Silent" : L"\"");
                            gd_ui_set_progress(955, L"Creating shortcuts and firewall rules...");
                            run_hidden_command(sysPsExe, cmdLine, installDir, 25000);
                            DeleteFileW(scriptPath);
                            RemoveDirectoryW(scriptDir);
                        }
                    }
                }

                CloseHandle(hExe);
                if (hMutex) {
                    ReleaseMutex(hMutex);
                    CloseHandle(hMutex);
                }
                if (extractErr) {
                    gd_ui_set_lock(0);
                    gd_ui_destroy();
                    MessageBoxW(0, L"Failed to prepare GlideDrop self-contained runtime. Please check available disk space and try again.", L"GlideDrop", MB_OK | MB_ICONERROR);
                    return extractErr;
                }

                int shouldLaunch = 1;
                if (isSetupMode && !isSilent) {
                    if (gUi.hwnd) {
                        gd_ui_set_progress(1000, L"Installation complete.");
                        gd_ui_set_lock(0);
                        SetWindowTextW(gUi.lblSub, L"Installation complete");
                        SetWindowTextW(gUi.lblHeading, L"GlideDrop v$versionStr is installed and ready.");
                        SetWindowTextW(gUi.lblPath, L"Desktop, Start Menu & Send To shortcuts added.");
                        SetWindowTextW(gUi.btnPrimary, L"Finish");
                        gd_ui_show_controls_for_page(GD_PAGE_COMPLETE);
                        SetFocus(gUi.btnPrimary);
                        int finishAct = gd_ui_wait_action();
                        shouldLaunch = (finishAct == 1 && gUi.chkLaunch && SendMessageW(gUi.chkLaunch, BM_GETCHECK, 0, 0) == BST_CHECKED) ? 1 : 0;
                        gd_ui_destroy();
                    } else {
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
                } else if (gUi.hwnd) {
                    gd_ui_set_progress(1000, L"Launching GlideDrop...");
                    gd_ui_set_lock(0);
                    gd_ui_destroy();
                }

                if ((isSetupMode && isSilent) || !shouldLaunch) {
                    return 0;
                }

                LPCWSTR launchWorkDir = isSetupMode ? installDir : exeDir;
                if (!launch_javaw_verified(cmdLine, 16384, javawPath, jarPath, hasLocalAppData ? localAppDataDir : 0, launchWorkDir, isSetupMode ? 0 : 1, 1)) {
                    return 18;
                }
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
        val sizes = listOf(16, 24, 32, 48, 64, 256)
        val frames = sizes.map { size ->
            val img = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
            val g = img.createGraphics()
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            val pad = (size * 0.03f).coerceAtLeast(1f)
            val arc = (size * 0.25f).coerceAtLeast(3f)
            g.paint = GradientPaint(0f, 0f, AwtColor(0x53, 0x60, 0xF5), size.toFloat(), size.toFloat(), AwtColor(0x3E, 0x4A, 0xE0))
            g.fill(RoundRectangle2D.Float(pad, pad, size - pad * 2f, size - pad * 2f, arc, arc))

            g.color = AwtColor.WHITE
            g.stroke = BasicStroke((size * 0.078f).coerceAtLeast(1.4f), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            val plane = Path2D.Float().apply {
                moveTo(size * 0.22f, size * 0.50f)
                lineTo(size * 0.78f, size * 0.24f)
                lineTo(size * 0.56f, size * 0.78f)
                lineTo(size * 0.45f, size * 0.56f)
                closePath()
            }
            g.draw(plane)
            g.dispose()
            size to ByteArrayOutputStream().also { ImageIO.write(img, "png", it) }.toByteArray()
        }

        val headerBytes = 6 + frames.size * 16
        val totalBytes = headerBytes + frames.sumOf { it.second.size }
        val icoBuf = ByteBuffer.allocate(totalBytes).order(ByteOrder.LITTLE_ENDIAN)
        icoBuf.putShort(0)
        icoBuf.putShort(1)
        icoBuf.putShort(frames.size.toShort())
        var offset = headerBytes
        for ((size, pngBytes) in frames) {
            val dim = if (size >= 256) 0 else size
            icoBuf.put(dim.toByte())
            icoBuf.put(dim.toByte())
            icoBuf.put(0)
            icoBuf.put(0)
            icoBuf.putShort(1)
            icoBuf.putShort(32)
            icoBuf.putInt(pngBytes.size)
            icoBuf.putInt(offset)
            offset += pngBytes.size
        }
        for ((_, pngBytes) in frames) {
            icoBuf.put(pngBytes)
        }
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
                        Class.forName("org.jetbrains.skiko.RenderExceptionsHandler", false, cl);
                        Class.forName("org.jetbrains.skia.Surface", false, cl);
                        Class.forName("org.jetbrains.skia.impl.Native", false, cl);
                        Class<?> fn0Cls = Class.forName("kotlin.jvm.functions.Function0", false, cl);
                        Method fn0Invoke = fn0Cls.getMethod("invoke");
                        if (fn0Invoke.getReturnType() != Object.class) {
                            throw new IllegalStateException("Unexpected Function0.invoke() return type: " + fn0Invoke.getReturnType());
                        }
                        Class.forName("javax.swing.JFileChooser", false, cl);
                        System.out.println("JAR_VERIFY_OK main=" + mainMethod.getName() +
                            " nodePkg=" + nodeCls.getName() +
                            " bridgeMethods=" + bridgeCls.getDeclaredMethods().length +
                            " dispatcher=" + dispatcher.getClass().getName() +
                            " fn0Invoke=" + fn0Invoke.getName());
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

        val mingwGccBin = listOf(
            "/opt/homebrew/bin/x86_64-w64-mingw32-gcc",
            "/usr/local/bin/x86_64-w64-mingw32-gcc",
            "/usr/bin/x86_64-w64-mingw32-gcc",
            "x86_64-w64-mingw32-gcc"
        ).firstOrNull { cand ->
            runCatching {
                val p = ProcessBuilder(cand, "--version").redirectErrorStream(true).start()
                p.waitFor() == 0
            }.getOrDefault(false)
        }
        val mingwWindresBin = listOf(
            "/opt/homebrew/bin/x86_64-w64-mingw32-windres",
            "/usr/local/bin/x86_64-w64-mingw32-windres",
            "/usr/bin/x86_64-w64-mingw32-windres",
            "x86_64-w64-mingw32-windres"
        ).firstOrNull { cand ->
            runCatching {
                val p = ProcessBuilder(cand, "--version").redirectErrorStream(true).start()
                p.waitFor() == 0
            }.getOrDefault(false)
        }
        val useMingw64 = mingwGccBin != null && mingwWindresBin != null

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

        val win32ZstdObjDir = File(workDir, if (useMingw64) "win64-zstd-objs" else "win32-zstd-objs")
        win32ZstdObjDir.mkdirs()
        val win32ZstdObjs = ArrayList<File>()
        for (srcFile in zstdCSources) {
            val objOut = File(win32ZstdObjDir, "${srcFile.nameWithoutExtension}.o")
            val zccCmd = if (useMingw64) {
                listOf(
                    mingwGccBin!!,
                    "-Os",
                    "-ffunction-sections",
                    "-fdata-sections",
                    "-fno-stack-protector",
                    "-fno-asynchronous-unwind-tables",
                    "-DZSTD_LEGACY_SUPPORT=0",
                    "-DZSTD_DISABLE_ASM=1",
                    "-DZSTD_STRIP_ERROR_STRINGS=1",
                    "-DXXH_NAMESPACE=ZSTD_",
                    "-DZSTD_TRACE=0",
                    "-I${zstdLibDir.absolutePath}",
                    "-I${File(zstdLibDir, "common").absolutePath}",
                    "-I${File(zstdLibDir, "decompress").absolutePath}",
                    "-c", srcFile.absolutePath,
                    "-o", objOut.absolutePath
                )
            } else {
                listOf(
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
                )
            }
            val zcc = ProcessBuilder(zccCmd).redirectErrorStream(true).start()
            val zccOut = zcc.inputStream.bufferedReader().readText()
            check(zcc.waitFor() == 0) { "Win32 zstd compile (${srcFile.name}) failed: $zccOut" }
            win32ZstdObjs.add(objOut)
        }

        val vParts = versionStr.split('.').map { it.toIntOrNull() ?: 0 }
        val vMaj = vParts.getOrElse(0) { 1 }
        val vMin = vParts.getOrElse(1) { 1 }
        val vPat = vParts.getOrElse(2) { 0 }

        val manifestFile = File(workDir, "glidedrop.manifest")
        manifestFile.writeText(
            """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <assembly xmlns="urn:schemas-microsoft-com:asm.v1" manifestVersion="1.0">
              <assemblyIdentity version="$vMaj.$vMin.$vPat.0" processorArchitecture="*" name="GlideDrop.Desktop" type="win32"/>
              <description>GlideDrop</description>
              <dependency>
                <dependentAssembly>
                  <assemblyIdentity type="win32" name="Microsoft.Windows.Common-Controls" version="6.0.0.0" processorArchitecture="*" publicKeyToken="6595b64144ccf1df" language="*"/>
                </dependentAssembly>
              </dependency>
              <trustInfo xmlns="urn:schemas-microsoft-com:asm.v3">
                <security>
                  <requestedPrivileges>
                    <requestedExecutionLevel level="asInvoker" uiAccess="false"/>
                  </requestedPrivileges>
                </security>
              </trustInfo>
              <compatibility xmlns="urn:schemas-microsoft-com:compatibility.v1">
                <application>
                  <supportedOS Id="{8e0f7a12-bfb3-4fe8-b9a5-48fd50a15a9a}"/>
                  <supportedOS Id="{1f676c76-80e1-4239-95bb-83d0f6d0da78}"/>
                  <supportedOS Id="{4a2f28e3-53b9-4441-ba9c-d69d4a4a6e38}"/>
                  <supportedOS Id="{35138b9a-5d96-4fbd-8e2d-a2440225f93a}"/>
                </application>
              </compatibility>
              <application xmlns="urn:schemas-microsoft-com:asm.v3">
                <windowsSettings>
                  <dpiAware xmlns="http://schemas.microsoft.com/SMI/2005/WindowsSettings">true/PM</dpiAware>
                  <dpiAwareness xmlns="http://schemas.microsoft.com/SMI/2016/WindowsSettings">PerMonitorV2</dpiAwareness>
                </windowsSettings>
              </application>
            </assembly>
            """.trimIndent() + "\n",
            Charsets.UTF_8
        )

        fun compileWin32Stub(
            baseName: String,
            fileDesc: String,
            origFilename: String,
            isSetupInstaller: Boolean
        ): File {
            val rcFile = File(workDir, "$baseName.rc")
            val rcContent = """
                1 ICON "${icoFile.absolutePath.replace("\\", "\\\\")}"
                1 24 "${manifestFile.absolutePath.replace("\\", "\\\\")}"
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

            if (useMingw64) {
                val ccProc = ProcessBuilder(
                    mingwGccBin!!,
                    "-Os",
                    "-ffunction-sections",
                    "-fno-stack-protector",
                    "-fno-asynchronous-unwind-tables",
                    "-I${workDir.absolutePath}",
                    "-I${zstdLibDir.absolutePath}",
                    "-c",
                    cFile.absolutePath,
                    "-o",
                    objFile.absolutePath
                ).redirectErrorStream(true).start()
                val ccOut = ccProc.inputStream.bufferedReader().readText()
                check(ccProc.waitFor() == 0) { "mingw-w64 Win64 compile ($baseName) failed: $ccOut" }

                val rcProc = ProcessBuilder(
                    mingwWindresBin!!,
                    "-J", "rc",
                    "-O", "coff",
                    "-F", "pe-x86-64",
                    rcFile.absolutePath,
                    resObjFile.absolutePath
                ).redirectErrorStream(true).start()
                val rcOut = rcProc.inputStream.bufferedReader().readText()
                check(rcProc.waitFor() == 0) { "mingw-w64 windres ($baseName) failed: $rcOut" }

                val ldCmd = ArrayList<String>().apply {
                    add(mingwGccBin)
                    add("-mwindows")
                    add("-Wl,--gc-sections,-s,--nxcompat,--dynamicbase,--high-entropy-va,--major-os-version,6,--minor-os-version,0,--major-subsystem-version,6,--minor-subsystem-version,0")
                    add(objFile.absolutePath)
                    add(resObjFile.absolutePath)
                    win32ZstdObjs.forEach { add(it.absolutePath) }
                    add("-lkernel32"); add("-luser32"); add("-ladvapi32"); add("-lshell32")
                    add("-o"); add(stubOutFile.absolutePath)
                }
                val ldProc = ProcessBuilder(ldCmd).redirectErrorStream(true).start()
                val ldOut = ldProc.inputStream.bufferedReader().readText()
                check(ldProc.waitFor() == 0) { "mingw-w64 link ($baseName) failed: $ldOut" }
                return stubOutFile
            }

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

tasks.withType<Test>().configureEach {
    if (name == "desktopTest") {
        // Kyant dependencies require Java 21 bytecode at runtime.
        javaLauncher.set(javaToolchains.launcherFor {
            languageVersion.set(JavaLanguageVersion.of(21))
        })
        mustRunAfter("packageWindowsExe")
        // Ensure IPv4 wildcard binds collide cleanly with native IPv4 listeners (e.g. GlideDrop.app)
        // so ephemeral port fallback engages instead of dual-stack shadowing.
        systemProperty("java.net.preferIPv4Stack", "true")
    }
}
