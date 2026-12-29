package io.github.jakharamit44.glidedrop

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.Notification
import androidx.compose.ui.window.Tray
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberTrayState
import androidx.compose.ui.window.rememberWindowState
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.shapes.Capsule
import ds.tokens.DsShapes
import ds.tokens.DsSpacing
import ds.tokens.DsType
import ds.tokens.LiquidGlassStyle
import ds.tokens.LocalChromeBackdrop
import ds.tokens.LocalDsColors
import ds.tokens.LocalLiquidGlassIntensity
import ds.tokens.LocalLiquidGlassStyle
import ds.tokens.liquidGlassCard
import ds.tokens.liquidGlassChrome
import ds.tokens.normalizeLiquidGlassStyle
import io.github.jakharamit44.glidedrop.theme.GlideDropTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.Desktop
import java.awt.Dimension
import java.awt.FileDialog
import java.awt.Frame
import java.awt.Image
import java.awt.RenderingHints
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.awt.datatransfer.Transferable
import java.awt.datatransfer.UnsupportedFlavorException
import java.awt.dnd.DnDConstants
import java.awt.dnd.DropTarget
import java.awt.dnd.DropTargetAdapter
import java.awt.dnd.DropTargetDropEvent
import java.awt.image.BufferedImage
import java.io.File
import java.io.FilenameFilter
import java.net.URI
import java.nio.file.Files
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Collections
import java.util.Locale
import javax.imageio.ImageIO
import javax.swing.ImageIcon
import javax.swing.JFileChooser
import javax.swing.SwingUtilities
import javax.swing.UIManager

private class GlideDropLogoPainter : Painter() {
    override val intrinsicSize: Size = Size(128f, 128f)

    override fun DrawScope.onDraw() {
        val w = size.width
        val h = size.height
        drawRoundRect(
            brush = Brush.linearGradient(
                colors = listOf(Color(0xFF0A84FF), Color(0xFF007AFF)),
                start = Offset.Zero,
                end = Offset(w, h)
            ),
            size = size,
            cornerRadius = CornerRadius(w * 0.24f, h * 0.24f)
        )
        val stroke = Stroke(width = w * 0.085f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val plane = Path().apply {
            moveTo(w * 0.22f, h * 0.50f)
            lineTo(w * 0.78f, h * 0.24f)
            lineTo(w * 0.56f, h * 0.78f)
            lineTo(w * 0.45f, h * 0.56f)
            close()
        }
        drawPath(plane, color = Color.White, style = stroke)
    }
}

private fun pickDesktopFiles(
    parentFrame: Frame?,
    title: String,
    allowedExtensions: Set<String> = emptySet()
): List<File> {
    val dialog = FileDialog(parentFrame, title, FileDialog.LOAD).apply {
        isMultipleMode = true
        if (allowedExtensions.isNotEmpty()) {
            filenameFilter = FilenameFilter { _, name ->
                val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
                ext in allowedExtensions
            }
        }
    }
    dialog.isVisible = true
    return dialog.files?.toList().orEmpty()
}

private var desktopLafInitialized = false

private fun pickDesktopFolders(
    parentFrame: Frame?,
    title: String
): List<File> {
    var result: List<File> = emptyList()
    val pickBlock = {
        runCatching {
            if (!desktopLafInitialized) {
                desktopLafInitialized = true
                runCatching { UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()) }
            }
            val chooser = JFileChooser().apply {
                dialogTitle = title
                fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
                isMultiSelectionEnabled = true
                isAcceptAllFileFilterUsed = false
            }
            if (chooser.showOpenDialog(parentFrame) == JFileChooser.APPROVE_OPTION) {
                result = chooser.selectedFiles?.filter { it.isDirectory }.orEmpty()
                    .ifEmpty { chooser.selectedFile?.takeIf { it.isDirectory }?.let { listOf(it) }.orEmpty() }
            }
        }
    }
    if (SwingUtilities.isEventDispatchThread()) {
        pickBlock()
    } else {
        runCatching { SwingUtilities.invokeAndWait { pickBlock() } }
    }
    return result
}

private fun readSystemClipboardText(): String {
    return runCatching {
        val cb = Toolkit.getDefaultToolkit().systemClipboard
        if (cb.isDataFlavorAvailable(DataFlavor.stringFlavor)) {
            (cb.getData(DataFlavor.stringFlavor) as? String).orEmpty()
        } else {
            ""
        }
    }.getOrDefault("")
}

private fun writeSystemClipboardText(text: String) {
    runCatching {
        val cb = Toolkit.getDefaultToolkit().systemClipboard
        cb.setContents(StringSelection(text), null)
    }
}

private class ImageSelection(private val image: Image) : Transferable {
    override fun getTransferDataFlavors(): Array<DataFlavor> = arrayOf(DataFlavor.imageFlavor)
    override fun isDataFlavorSupported(flavor: DataFlavor): Boolean = DataFlavor.imageFlavor.equals(flavor)
    override fun getTransferData(flavor: DataFlavor): Any {
        if (!isDataFlavorSupported(flavor)) throw UnsupportedFlavorException(flavor)
        return image
    }
}

private fun writeSystemClipboardImage(image: BufferedImage): Boolean {
    return runCatching {
        Toolkit.getDefaultToolkit().systemClipboard.setContents(ImageSelection(image), null)
        true
    }.getOrDefault(false)
}

private fun renderQrCodeBufferedImage(url: String): BufferedImage? {
    val matrix = runCatching { QrCodeMatrix.encode(url) }.getOrNull() ?: return null
    val size = 760
    val qrArea = 600
    val pad = (size - qrArea) / 2
    val img = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
    val g = img.createGraphics()
    try {
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.color = java.awt.Color.WHITE
        g.fillRect(0, 0, size, size)
        g.color = java.awt.Color(0x0A, 0x0F, 0x1D)
        val cell = qrArea.toDouble() / matrix.size.toDouble()
        for (r in 0 until matrix.size) {
            for (c in 0 until matrix.size) {
                if (matrix.isDark(r, c)) {
                    val x = kotlin.math.floor(pad + c * cell).toInt()
                    val y = kotlin.math.floor(64 + r * cell).toInt()
                    val x2 = kotlin.math.ceil(pad + (c + 1) * cell).toInt()
                    val y2 = kotlin.math.ceil(64 + (r + 1) * cell).toInt()
                    g.fillRect(x, y, maxOf(1, x2 - x), maxOf(1, y2 - y))
                }
            }
        }
        g.color = java.awt.Color(0x00, 0x6C, 0xE0)
        g.font = java.awt.Font("SansSerif", java.awt.Font.BOLD, 24)
        val title = "GlideDrop Encrypted Share"
        val fm = g.fontMetrics
        g.drawString(title, (size - fm.stringWidth(title)) / 2, 42)
        g.color = java.awt.Color(0x52, 0x58, 0x66)
        g.font = java.awt.Font("SansSerif", java.awt.Font.PLAIN, 18)
        val foot = "Scan in GlideDrop or browser · Key stays local"
        val fm2 = g.fontMetrics
        g.drawString(foot, (size - fm2.stringWidth(foot)) / 2, size - 32)
    } finally {
        g.dispose()
    }
    return img
}

private fun copyQrCodeImage(url: String): Boolean {
    val img = renderQrCodeBufferedImage(url) ?: return false
    return writeSystemClipboardImage(img)
}

private fun saveQrCodePng(parentFrame: Frame?, url: String): File? {
    val img = renderQrCodeBufferedImage(url) ?: return null
    val dialog = FileDialog(parentFrame, "Save GlideDrop QR Code", FileDialog.SAVE).apply {
        file = "glidedrop-qr.png"
    }
    dialog.isVisible = true
    val dir = dialog.directory ?: return null
    val name = dialog.file ?: return null
    val outFile = File(dir, if (name.endsWith(".png", ignoreCase = true)) name else "$name.png")
    return runCatching {
        ImageIO.write(img, "png", outFile)
        outFile
    }.getOrNull()
}

private fun decodeQrFromBufferedImage(src: BufferedImage): String? {
    val hints = mapOf(
        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
        DecodeHintType.TRY_HARDER to true
    )
    val rawW = src.width
    val rawH = src.height
    if (rawW <= 0 || rawH <= 0) return null
    val maxDim = 1400
    val bi = if (rawW > maxDim || rawH > maxDim) {
        val scale = minOf(maxDim.toDouble() / rawW.toDouble(), maxDim.toDouble() / rawH.toDouble())
        val nw = (rawW * scale).toInt().coerceAtLeast(1)
        val nh = (rawH * scale).toInt().coerceAtLeast(1)
        BufferedImage(nw, nh, BufferedImage.TYPE_INT_ARGB).also { scaled ->
            val g = scaled.createGraphics()
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            g.drawImage(src, 0, 0, nw, nh, null)
            g.dispose()
        }
    } else {
        src
    }
    val w = bi.width
    val h = bi.height
    val pixels = IntArray(w * h)
    bi.getRGB(0, 0, w, h, pixels, 0, w)
    val source = RGBLuminanceSource(w, h, pixels)
    val reader = QRCodeReader()
    val normal = runCatching { reader.decode(BinaryBitmap(HybridBinarizer(source)), hints).text }.getOrNull()
    if (!normal.isNullOrBlank()) return normal.trim()
    val inverted = runCatching { reader.decode(BinaryBitmap(HybridBinarizer(source.invert())), hints).text }.getOrNull()
    return inverted?.trim()?.takeIf { it.isNotEmpty() }
}

private val DESKTOP_QR_IMAGE_EXTS = setOf("png", "jpg", "jpeg", "bmp", "gif", "tif", "tiff")
private val CLIPBOARD_IMAGE_TS_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS", Locale.US)

private sealed interface ClipboardStagePayload {
    data class Files(val files: List<File>, val tempFile: File? = null) : ClipboardStagePayload
    data class Text(val value: String) : ClipboardStagePayload
}

private fun imageToBufferedImage(img: Image): BufferedImage? {
    if (img is BufferedImage) return img
    val loaded = if (img.getWidth(null) <= 0 || img.getHeight(null) <= 0) {
        ImageIcon(img).image
    } else {
        img
    }
    val w = loaded.getWidth(null)
    val h = loaded.getHeight(null)
    if (w <= 0 || h <= 0) return null
    return BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB).also { bi ->
        val g = bi.createGraphics()
        g.drawImage(loaded, 0, 0, null)
        g.dispose()
    }
}

private fun readClipboardForStaging(tempDir: File): ClipboardStagePayload? {
    return runCatching {
        val cb = Toolkit.getDefaultToolkit().systemClipboard
        if (cb.isDataFlavorAvailable(DataFlavor.javaFileListFlavor)) {
            @Suppress("UNCHECKED_CAST")
            val files = (cb.getData(DataFlavor.javaFileListFlavor) as? List<File>)
                ?.filter { !Files.isSymbolicLink(it.toPath()) && (it.isFile || it.isDirectory) && it.canRead() }
                .orEmpty()
            if (files.isNotEmpty()) return@runCatching ClipboardStagePayload.Files(files)
        }
        if (cb.isDataFlavorAvailable(DataFlavor.imageFlavor)) {
            val img = cb.getData(DataFlavor.imageFlavor) as? Image
            val bi = img?.let(::imageToBufferedImage)
            if (bi != null) {
                tempDir.mkdirs()
                val stamp = LocalDateTime.now().format(CLIPBOARD_IMAGE_TS_FORMATTER)
                val outFile = File(tempDir, "clipboard-$stamp.png")
                if (ImageIO.write(bi, "png", outFile)) {
                    return@runCatching ClipboardStagePayload.Files(listOf(outFile), tempFile = outFile)
                }
            }
        }
        if (cb.isDataFlavorAvailable(DataFlavor.stringFlavor)) {
            val text = (cb.getData(DataFlavor.stringFlavor) as? String)?.trim().orEmpty()
            if (text.isNotEmpty()) return@runCatching ClipboardStagePayload.Text(text)
        }
        null
    }.getOrNull()
}

private fun readSystemClipboardQr(): String? {
    return runCatching {
        val cb = Toolkit.getDefaultToolkit().systemClipboard
        if (cb.isDataFlavorAvailable(DataFlavor.imageFlavor)) {
            val img = cb.getData(DataFlavor.imageFlavor) as? Image
            val bi = img?.let(::imageToBufferedImage)
            if (bi != null) {
                val decoded = decodeQrFromBufferedImage(bi)
                if (!decoded.isNullOrBlank()) return@runCatching decoded
            }
        }
        if (cb.isDataFlavorAvailable(DataFlavor.javaFileListFlavor)) {
            @Suppress("UNCHECKED_CAST")
            val files = cb.getData(DataFlavor.javaFileListFlavor) as? List<File>
            val imgFile = files?.firstOrNull { f ->
                f.isFile && f.extension.lowercase(Locale.US) in DESKTOP_QR_IMAGE_EXTS
            }
            if (imgFile != null) {
                val decoded = ImageIO.read(imgFile)?.let { decodeQrFromBufferedImage(it) }
                if (!decoded.isNullOrBlank()) return@runCatching decoded
            }
        }
        if (cb.isDataFlavorAvailable(DataFlavor.stringFlavor)) {
            (cb.getData(DataFlavor.stringFlavor) as? String)?.trim()?.takeIf { it.isNotEmpty() }
        } else {
            null
        }
    }.getOrNull()
}

private fun openDesktopFileOrFolder(file: File): Boolean {
    return runCatching {
        if (!file.exists() || Files.isSymbolicLink(file.toPath())) return false
        val target = file.canonicalFile
        if (Files.isSymbolicLink(target.toPath())) return false
        if (target.isDirectory) {
            if (Desktop.isDesktopSupported()) {
                Desktop.getDesktop().open(target)
                return true
            }
            return false
        }
        // Reveal received/regular files in the OS file manager instead of executing untrusted binaries.
        val os = System.getProperty("os.name").orEmpty().lowercase(Locale.US)
        when {
            os.contains("mac") || os.contains("darwin") -> {
                ProcessBuilder("open", "-R", target.absolutePath).start()
                true
            }
            os.contains("win") -> {
                if (Files.isSymbolicLink(target.toPath())) return false
                ProcessBuilder("explorer.exe", "/select,${target.absolutePath}").start()
                true
            }
            Desktop.isDesktopSupported() -> {
                Desktop.getDesktop().open(target.parentFile ?: target)
                true
            }
            else -> false
        }
    }.getOrDefault(false)
}

private fun openDesktopWebUrl(rawUrl: String): Boolean {
    if (!GlideDropProtocolCore.isSafeWebUrl(rawUrl)) return false
    return runCatching {
        if (Desktop.isDesktopSupported()) {
            Desktop.getDesktop().browse(URI(rawUrl.trim()))
            true
        } else {
            false
        }
    }.getOrDefault(false)
}

fun main(args: Array<String>) {
    val launchPayload = DesktopLaunchHandoff.resolveLaunchStagePayload(args)
    if (DesktopLaunchHandoff.tryForwardPayloadToRunningInstance(launchPayload)) {
        return
    }
    application {
        val node = remember { DesktopGlideDropNode().apply { start() } }
        val iconPainter = remember { GlideDropLogoPainter() }
        val windowState = rememberWindowState(size = DpSize(1020.dp, 720.dp))
        val trayState = rememberTrayState()
        var isWindowVisible by remember { mutableStateOf(true) }
        var externalTabRequest by remember { mutableStateOf<Int?>(null) }
        var externalQrScanRequest by remember { mutableStateOf(false) }
        var bringToFrontNonce by remember { mutableStateOf(0) }
        val activeIncomingAsk by node.incomingAsk.collectAsState()
        val sharedTempDir = remember(node.stateDir) { File(node.stateDir, "clipboard_tmp") }
        val trackedTempFiles = remember { Collections.synchronizedSet(LinkedHashSet<File>()) }

        LaunchedEffect(Unit) {
            if (!launchPayload.isEmpty) {
                if (launchPayload.files.isNotEmpty()) {
                    node.stageFiles(launchPayload.files)
                }
                for (url in launchPayload.urls) {
                    node.stageTextOrUrl(url)
                }
                externalTabRequest = 0
            }
        }

        LaunchedEffect(activeIncomingAsk) {
            activeIncomingAsk?.let { ask ->
                isWindowVisible = true
                trayState.sendNotification(
                    Notification(
                        "Incoming GlideDrop from ${ask.senderName}",
                        ask.summary,
                        Notification.Type.Info
                    )
                )
            }
        }

        DisposableEffect(Unit) {
            val ipcServer = DesktopLaunchHandoff.startPayloadServer { incoming ->
                if (!incoming.isEmpty) {
                    if (incoming.files.isNotEmpty()) {
                        node.stageFiles(incoming.files)
                    }
                    for (url in incoming.urls) {
                        node.stageTextOrUrl(url)
                    }
                    externalTabRequest = 0
                }
                isWindowVisible = true
                bringToFrontNonce++
            }
            onDispose {
                runCatching { ipcServer?.close() }
                node.close()
            }
        }

    Tray(
        icon = iconPainter,
        state = trayState,
        tooltip = "GlideDrop (${DesktopGlideDropNode.detectPlatformName()})",
        onAction = { isWindowVisible = true },
        menu = {
            Item("Open GlideDrop") {
                isWindowVisible = true
            }
            Item("Send Files\u2026") {
                isWindowVisible = true
                externalTabRequest = 0
                val picked = pickDesktopFiles(null, "Select Files to Send")
                if (picked.isNotEmpty()) {
                    node.stageFiles(picked)
                }
            }
            Item("Send Folder\u2026") {
                isWindowVisible = true
                externalTabRequest = 0
                val picked = pickDesktopFolders(null, "Select Folders to Send")
                if (picked.isNotEmpty()) {
                    node.stageFiles(picked)
                }
            }
            Item("Scan QR / Link\u2026") {
                isWindowVisible = true
                externalQrScanRequest = true
                bringToFrontNonce++
            }
            Item("Rescan Nearby Devices") {
                node.refreshP2p()
            }
            Separator()
            Item("Quit GlideDrop") {
                node.close()
                exitApplication()
            }
        }
    )

    if (isWindowVisible) {
        val keyPreviewHandler = remember { mutableStateOf<(KeyEvent) -> Boolean>({ false }) }
        Window(
            onCloseRequest = {
                node.close()
                exitApplication()
            },
            state = windowState,
            title = "GlideDrop",
            icon = iconPainter,
            onPreviewKeyEvent = { event -> keyPreviewHandler.value(event) }
        ) {
            LaunchedEffect(window) {
                window.minimumSize = Dimension(380, 660)
                window.dropTarget = object : DropTarget() {
                    init {
                        runCatching {
                            addDropTargetListener(object : DropTargetAdapter() {
                                override fun drop(dtde: DropTargetDropEvent) {
                                    runCatching {
                                        dtde.acceptDrop(DnDConstants.ACTION_COPY)
                                        val transferable = dtde.transferable
                                        var stagedAny = false
                                        if (transferable.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) {
                                            @Suppress("UNCHECKED_CAST")
                                            val dropped = transferable.getTransferData(DataFlavor.javaFileListFlavor) as? List<File>
                                            if (!dropped.isNullOrEmpty()) {
                                                node.stageFiles(dropped)
                                                stagedAny = true
                                            }
                                        }
                                        if (!stagedAny && transferable.isDataFlavorSupported(DataFlavor.imageFlavor)) {
                                            val img = transferable.getTransferData(DataFlavor.imageFlavor) as? Image
                                            val bi = img?.let(::imageToBufferedImage)
                                            if (bi != null) {
                                                sharedTempDir.mkdirs()
                                                val stamp = LocalDateTime.now().format(CLIPBOARD_IMAGE_TS_FORMATTER)
                                                val outFile = File(sharedTempDir, "drop-$stamp.png")
                                                if (ImageIO.write(bi, "png", outFile)) {
                                                    synchronized(trackedTempFiles) { trackedTempFiles.add(outFile) }
                                                    node.stageFiles(listOf(outFile))
                                                    stagedAny = true
                                                }
                                            }
                                        }
                                        if (!stagedAny && transferable.isDataFlavorSupported(DataFlavor.stringFlavor)) {
                                            val text = (transferable.getTransferData(DataFlavor.stringFlavor) as? String)?.trim().orEmpty()
                                            if (text.isNotEmpty()) {
                                                val fileCandidate = if (text.startsWith("file://", ignoreCase = true)) {
                                                    runCatching { File(URI(text)) }.getOrNull()?.takeIf {
                                                        !Files.isSymbolicLink(it.toPath()) && (it.isFile || it.isDirectory) && it.canRead()
                                                    }
                                                } else {
                                                    null
                                                }
                                                if (fileCandidate != null) {
                                                    node.stageFiles(listOf(fileCandidate))
                                                } else {
                                                    node.stageTextOrUrl(text)
                                                }
                                                stagedAny = true
                                            }
                                        }
                                        if (stagedAny) {
                                            externalTabRequest = 0
                                        }
                                        dtde.dropComplete(stagedAny)
                                    }.onFailure {
                                        runCatching { dtde.dropComplete(false) }
                                    }
                                }
                            })
                        }
                    }
                }
            }

            LaunchedEffect(window, activeIncomingAsk, bringToFrontNonce) {
                if (activeIncomingAsk != null || bringToFrontNonce > 0) {
                    runCatching {
                        window.isVisible = true
                        window.toFront()
                        window.requestFocus()
                    }
                }
            }

            GlideDropDesktopApp(
                node = node,
                hostFrame = window,
                externalTabRequest = externalTabRequest,
                onConsumeExternalTabRequest = { externalTabRequest = null },
                externalQrScanRequest = externalQrScanRequest,
                onConsumeExternalQrScanRequest = { externalQrScanRequest = false },
                onRegisterPreviewKeyEvent = { handler -> keyPreviewHandler.value = handler },
                sharedTempDir = sharedTempDir,
                trackedTempFiles = trackedTempFiles,
                onRequestExit = {
                    node.close()
                    exitApplication()
                }
            )
        }
    }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun GlideDropDesktopApp(
    node: DesktopGlideDropNode,
    hostFrame: Frame? = null,
    externalTabRequest: Int? = null,
    onConsumeExternalTabRequest: () -> Unit = {},
    externalQrScanRequest: Boolean = false,
    onConsumeExternalQrScanRequest: () -> Unit = {},
    onRegisterPreviewKeyEvent: (((KeyEvent) -> Boolean) -> Unit)? = null,
    sharedTempDir: File = File(node.stateDir, "clipboard_tmp"),
    trackedTempFiles: MutableSet<File> = Collections.synchronizedSet(LinkedHashSet()),
    onRequestExit: () -> Unit = {}
) {
    val rawThemeMode by node.themeModeFlow.collectAsState()
    val themeMode = when (rawThemeMode.lowercase(Locale.US)) {
        "light", "day" -> "light"
        "dark", "night" -> "dark"
        else -> "system"
    }
    val systemDark = isSystemInDarkTheme()
    val isDark = when (themeMode) {
        "light" -> false
        "dark" -> true
        else -> systemDark
    }

    val running by node.running.collectAsState()
    val endpoints by node.localEndpoints.collectAsState()
    val peers by node.peers.collectAsState()
    val incomingAsk by node.incomingAsk.collectAsState()
    val receivedItems by node.receivedItems.collectAsState()
    val transferProgress by node.transferProgress.collectAsState()
    val p2pStatus by node.p2pStatus.collectAsState()
    val deviceName by node.deviceNameFlow.collectAsState()
    val glassIntensity by node.glassIntensityFlow.collectAsState()
    val glassStyle by node.glassStyleFlow.collectAsState()
    val resolvedGlassStyle = if (normalizeLiquidGlassStyle(glassStyle) == "crystal") {
        LiquidGlassStyle.CRYSTAL
    } else {
        LiquidGlassStyle.FROSTED
    }
    val backgroundStyle by node.backgroundStyleFlow.collectAsState()
    val autoAccept by node.autoAcceptFlow.collectAsState()
    val shareCellularInternet by node.shareCellularInternetFlow.collectAsState()
    val proxyActualPort by node.proxyActualPortFlow.collectAsState()
    val logs by node.logs.collectAsState()
    val stagedItems by node.stagedItems.collectAsState()
    val showTextModal by node.showTextModal.collectAsState()
    val textSnippetDraft by node.textSnippetDraft.collectAsState()
    val showRenameDialog by node.showRenameDialog.collectAsState()
    val renameText by node.renameText.collectAsState()
    val storageState by node.storageState.collectAsState()
    val browserShareState by node.browserShareStateFlow.collectAsState()
    val qrReceiveState by node.qrReceiveStateFlow.collectAsState()
    val relayWorkerUrl by node.relayWorkerUrlFlow.collectAsState()
    val cacheSizeBytes by node.cacheSizeBytesFlow.collectAsState()
    val updateState by node.appUpdateStateFlow.collectAsState()

    val appScope = rememberCoroutineScope()
    val explorerRepo = remember { JvmExplorerRepository() }
    val explorerController = remember { ExplorerController(explorerRepo, appScope) }
    val explorerState by explorerController.state.collectAsState()
    var activeSharedTab by remember { mutableIntStateOf(GlideTab.SEND) }
    var openBrowserShareDialogNonce by remember { mutableIntStateOf(0) }
    var toastMessage by remember { mutableStateOf<String?>(null) }
    var tabOverride by remember { mutableStateOf<Int?>(null) }
    var showDesktopQrScanDialog by remember { mutableStateOf(false) }
    var pendingScannedQrUrl by remember { mutableStateOf<String?>(null) }
    var textInputSessionActive by remember { mutableStateOf(false) }
    var overlayBlockingShortcut by remember { mutableStateOf(false) }

    LaunchedEffect(explorerController) {
        explorerController.initialize(node.downloadsDir.takeIf { it.isDirectory }?.absolutePath)
    }

    DisposableEffect(explorerController) {
        onDispose { explorerController.close() }
    }
    val localSendInteropEnabled by node.localSendInteropEnabledFlow.collectAsState()
    val quickShareInteropEnabled by node.quickShareInteropEnabledFlow.collectAsState()
    val pinnedPeerId by node.pinnedPeerIdFlow.collectAsState()
    val localSendPinRequiredHost by node.localSendPinRequiredHostFlow.collectAsState()
    val incomingLocalSendPin by node.incomingLocalSendPinFlow.collectAsState()
    val autoRelayToPinnedEnabled by node.autoRelayToPinnedEnabledFlow.collectAsState()
    val clipboardTempDir = sharedTempDir
    val trackedClipboardTempFiles = trackedTempFiles
    val focusManager = LocalFocusManager.current

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            runCatching { clipboardTempDir.deleteRecursively() }
        }
        node.refreshCacheSizeAsync()
    }

    LaunchedEffect(stagedItems) {
        val activePaths = stagedItems.mapNotNullTo(HashSet()) { it.localPathOrUri }
        val stale = synchronized(trackedClipboardTempFiles) {
            trackedClipboardTempFiles.filter { f ->
                val path = runCatching { f.canonicalPath }.getOrNull() ?: f.absolutePath
                path !in activePaths
            }.also { trackedClipboardTempFiles.removeAll(it.toSet()) }
        }
        if (stale.isNotEmpty()) {
            withContext(Dispatchers.IO) {
                stale.forEach { runCatching { it.delete() } }
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            val toDelete = synchronized(trackedClipboardTempFiles) {
                trackedClipboardTempFiles.toList().also { trackedClipboardTempFiles.clear() }
            }
            toDelete.forEach { runCatching { it.delete() } }
            runCatching { clipboardTempDir.deleteRecursively() }
        }
    }

    LaunchedEffect(externalTabRequest) {
        if (externalTabRequest != null) {
            tabOverride = externalTabRequest
            onConsumeExternalTabRequest()
        }
    }

    LaunchedEffect(externalQrScanRequest) {
        if (externalQrScanRequest) {
            showDesktopQrScanDialog = true
            onConsumeExternalQrScanRequest()
        }
    }

    LaunchedEffect(receivedItems) {
        node.warmHistoryOpenableCache(receivedItems)
    }

    LaunchedEffect(toastMessage) {
        if (toastMessage != null) {
            delay(2_800L)
            toastMessage = null
        }
    }

    fun showToast(msg: String) {
        toastMessage = msg
    }

    fun stageFromClipboard(showEmptyToast: Boolean = false) {
        appScope.launch {
            val payload = withContext(Dispatchers.IO) { readClipboardForStaging(clipboardTempDir) }
            when (payload) {
                is ClipboardStagePayload.Files -> {
                    payload.tempFile?.let { tmp ->
                        synchronized(trackedClipboardTempFiles) { trackedClipboardTempFiles.add(tmp) }
                    }
                    node.stageFiles(payload.files)
                    tabOverride = 0
                    val msg = if (payload.tempFile != null) {
                        "Staged screenshot from clipboard"
                    } else {
                        "Staged ${payload.files.size} clipboard item(s)"
                    }
                    showToast(msg)
                }
                is ClipboardStagePayload.Text -> {
                    node.stageTextOrUrl(payload.value)
                    tabOverride = 0
                    val isLink = GlideDropProtocolCore.isSafeWebUrl(payload.value)
                    showToast(if (isLink) "Staged clipboard link" else "Staged clipboard text")
                }
                null -> if (showEmptyToast) {
                    showToast("Clipboard has no files, image, or text")
                }
            }
        }
    }

    fun stageExplorerEntries(
        entries: List<ExplorerEntry>,
        replaceExisting: Boolean,
        afterStage: (count: Int) -> Unit
    ) {
        val files = entries.map { File(it.path) }.filter { it.exists() && it.canRead() }
        if (files.isEmpty()) {
            showToast("Selected items are not readable")
            return
        }
        appScope.launch {
            val count = node.stageFilesNow(files, replaceExisting = replaceExisting)
            if (count > 0) {
                afterStage(count)
            } else {
                showToast("No readable files or folders found")
            }
        }
    }

    val explorerActions = remember(explorerController, node) {
        ExplorerActions(
            onOpenDirectory = { path -> explorerController.openDirectory(path) },
            onSelectRoot = { root -> explorerController.selectRoot(root) },
            onNavigateUp = { explorerController.navigateUp() },
            onNavigateBack = { explorerController.navigateBack() },
            onNavigateForward = { explorerController.navigateForward() },
            onRefresh = { explorerController.refresh() },
            onSelectCategory = { cat -> explorerController.setCategory(cat) },
            onSelectSort = { field, order -> explorerController.setSort(field, order) },
            onToggleShowHidden = { explorerController.toggleShowHidden() },
            onSetViewMode = { mode -> explorerController.setViewMode(mode) },
            onSearchQueryChange = { q -> explorerController.updateSearchQuery(q) },
            onClearSearch = { explorerController.clearSearch() },
            onToggleSearchAllRoots = { all -> explorerController.setSearchAllRoots(all) },
            onToggleSelection = { path, range, multi -> explorerController.toggleSelection(path, range, multi) },
            onSelectAll = { explorerController.selectAll() },
            onClearSelection = { explorerController.clearSelection() },
            onSendToNearby = { entries ->
                stageExplorerEntries(entries, replaceExisting = false) { count ->
                    explorerController.clearSelection()
                    tabOverride = GlideTab.SEND
                    showToast("Staged $count item(s) — pick a device to send")
                }
            },
            onAddToQueue = { entries ->
                stageExplorerEntries(entries, replaceExisting = false) { count ->
                    explorerController.clearSelection()
                    showToast("Added $count item(s) to send queue")
                }
            },
            onShareViaLink = { entries ->
                stageExplorerEntries(entries, replaceExisting = true) {
                    explorerController.clearSelection()
                    openBrowserShareDialogNonce++
                }
            },
            onOpenExternal = { entry ->
                if (!openDesktopFileOrFolder(File(entry.path))) {
                    showToast("Unable to open ${entry.name}")
                }
            },
            onRevealInFileManager = { entry ->
                if (!openDesktopFileOrFolder(File(entry.path))) {
                    showToast("Unable to reveal ${entry.name}")
                }
            },
            onOpenDetails = { entry -> explorerController.openDetails(entry) },
            onCloseDetails = { explorerController.closeDetails() },
            onOpenNewFolderDialog = { explorerController.openNewFolderDialog() },
            onDismissNewFolderDialog = { explorerController.dismissNewFolderDialog() },
            onCreateFolder = { name ->
                explorerController.createFolder(
                    rawName = name,
                    onSuccess = { created -> showToast("Created \"${created.name}\"") },
                    onError = { err -> showToast(err) }
                )
            },
            onOpenRenameDialog = { entry -> explorerController.openRenameDialog(entry) },
            onDismissRenameDialog = { explorerController.dismissRenameDialog() },
            onRenameEntry = { entry, newName ->
                explorerController.renameEntry(
                    entry = entry,
                    rawNewName = newName,
                    onSuccess = { renamed -> showToast("Renamed to \"${renamed.name}\"") },
                    onError = { err -> showToast(err) }
                )
            },
            onOpenDeleteDialog = { targets -> explorerController.openDeleteDialog(targets) },
            onDismissDeleteDialog = { explorerController.dismissDeleteDialog() },
            onConfirmDelete = { useTrash ->
                explorerController.confirmDelete(useTrash = useTrash) { count, err ->
                    if (err != null) {
                        showToast(err)
                    } else if (count > 0) {
                        showToast(
                            if (useTrash) "Moved $count item(s) to Trash" else "Deleted $count item(s)"
                        )
                    }
                }
            }
        )
    }

    val handlePreviewKeyEvent: (KeyEvent) -> Boolean = { event ->
        val mod = event.isCtrlPressed xor event.isMetaPressed
        val isKeyDown = event.type == KeyEventType.KeyDown
        val modalOpen = overlayBlockingShortcut ||
            showTextModal ||
            showRenameDialog ||
            showDesktopQrScanDialog ||
            pendingScannedQrUrl != null ||
            incomingAsk != null ||
            !localSendPinRequiredHost.isNullOrBlank() ||
            (qrReceiveState?.active == true) ||
            isExplorerOverlayOpen(explorerState)

        if (!isKeyDown || modalOpen) {
            false
        } else if (activeSharedTab == GlideTab.FILES && mod && !event.isAltPressed && !event.isShiftPressed && event.key == Key.F) {
            explorerController.requestSearchFocus()
            true
        } else if (activeSharedTab == GlideTab.FILES && mod && event.isShiftPressed && !event.isAltPressed && event.key == Key.N) {
            explorerController.openNewFolderDialog()
            true
        } else if (activeSharedTab == GlideTab.FILES && !textInputSessionActive && mod && !event.isAltPressed && !event.isShiftPressed && event.key == Key.A) {
            explorerController.selectAll()
            true
        } else if (activeSharedTab == GlideTab.FILES && !textInputSessionActive &&
            ((event.isAltPressed && event.key == Key.DirectionUp) || (mod && event.key == Key.DirectionUp))
        ) {
            explorerController.navigateUp()
            true
        } else if (activeSharedTab == GlideTab.FILES && !textInputSessionActive &&
            ((event.isAltPressed && event.key == Key.DirectionLeft) || (event.isMetaPressed && event.key == Key.LeftBracket))
        ) {
            explorerController.navigateBack()
            true
        } else if (activeSharedTab == GlideTab.FILES && !textInputSessionActive &&
            ((event.isAltPressed && event.key == Key.DirectionRight) || (event.isMetaPressed && event.key == Key.RightBracket))
        ) {
            explorerController.navigateForward()
            true
        } else if (activeSharedTab == GlideTab.FILES && event.key == Key.Escape) {
            when {
                explorerState.selectedPaths.isNotEmpty() -> {
                    explorerController.clearSelection()
                    true
                }
                explorerState.searchQuery.isNotEmpty() -> {
                    explorerController.clearSearch()
                    true
                }
                else -> false
            }
        } else if (event.key == Key.V && mod && !event.isAltPressed && !event.isShiftPressed && !textInputSessionActive) {
            focusManager.clearFocus(force = false)
            stageFromClipboard(showEmptyToast = true)
            true
        } else {
            false
        }
    }

    SideEffect {
        onRegisterPreviewKeyEvent?.invoke(handlePreviewKeyEvent)
    }

    fun pickAndStage(title: String, exts: Set<String> = emptySet()) {
        val files = pickDesktopFiles(hostFrame, title, exts)
        if (files.isNotEmpty()) {
            node.stageFiles(files)
            tabOverride = 0
            showToast("${files.size} file(s) staged — click Send when ready")
        }
    }

    val platformName = remember { DesktopGlideDropNode.detectPlatformName() }
    val resolvedAppVersion = remember { node.resolveAppVersion() }

    GlideDropTheme(darkTheme = isDark) {
        val c = LocalDsColors.current
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .onPreviewKeyEvent { event ->
                    if (onRegisterPreviewKeyEvent == null) handlePreviewKeyEvent(event) else false
                },
            color = c.surfaceBase
        ) {
            InterceptPlatformTextInput(
                interceptor = { request, nextHandler ->
                    textInputSessionActive = true
                    try {
                        nextHandler.startInputMethod(request)
                    } finally {
                        textInputSessionActive = false
                    }
                }
            ) {
            val desktopOverlayBackdrop = rememberLayerBackdrop()
            val captureDesktopOverlay = toastMessage != null && glassIntensity > 0.02f
            Box(modifier = Modifier.fillMaxSize()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .then(if (captureDesktopOverlay) Modifier.layerBackdrop(desktopOverlayBackdrop) else Modifier)
                ) {
                    GlideDropSharedScreen(
                    running = running,
                    isDark = isDark,
                    themeMode = themeMode,
                    glassIntensity = glassIntensity,
                    onGlassIntensityChange = { node.glassIntensity = it },
                    glassStyle = glassStyle,
                    onSelectGlassStyle = { node.glassStyle = it },
                    backgroundStyle = backgroundStyle,
                    onSelectBackgroundStyle = { node.backgroundStyle = it },
                    deviceName = deviceName,
                    platformSubtitle = "GlideDrop for $platformName",
                    appVersion = resolvedAppVersion,
                    saveLocationLabel = "Downloads/GlideDrop",
                    autoAccept = autoAccept,
                    shareCellularInternet = shareCellularInternet,
                    proxyActualPort = proxyActualPort,
                    p2pStatus = p2pStatus,
                    endpoints = endpoints,
                    peers = peers,
                    stagedItems = stagedItems,
                    receivedItems = receivedItems,
                    transferProgress = transferProgress,
                    incomingAsk = incomingAsk,
                    storageState = storageState,
                    logs = logs,
                    btEnabled = true,
                    wifiEnabled = true,
                    permsGranted = true,
                    showTextModal = showTextModal,
                    textSnippetDraft = textSnippetDraft,
                    showRenameDialog = showRenameDialog,
                    renameText = renameText,
                    externalTabRequest = tabOverride,
                    onConsumeExternalTabRequest = { tabOverride = null },
                    onToggleTheme = {
                        node.themeMode = if (isDark) "light" else "dark"
                    },
                    onSelectThemeMode = { node.themeMode = it },
                    onToggleRunning = { enabled ->
                        if (enabled) node.start() else node.stop()
                    },
                    onSelectAutoAccept = { node.autoAccept = it },
                    onToggleShareCellularInternet = { node.shareCellularInternet = it },
                    onOpenRenameDialog = { node.openRenameDialog() },
                    onDismissRenameDialog = { node.dismissRenameDialog() },
                    onUpdateRenameText = { node.updateRenameText(it) },
                    onConfirmRenameDevice = { node.deviceName = it },
                    onOpenTextModal = { node.openTextModal() },
                    onDismissTextModal = { node.dismissTextModal() },
                    onUpdateTextSnippetDraft = { node.updateTextSnippetDraft(it) },
                    onPasteClipboardToDraft = {
                        val pasted = readSystemClipboardText()
                        if (pasted.isNotBlank()) node.updateTextSnippetDraft(pasted)
                    },
                    onStageTextOrUrl = { raw ->
                        node.stageTextOrUrl(raw)
                        tabOverride = 0
                    },
                    onPickImages = {
                        pickAndStage(
                            "Select Images",
                            setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "gif", "bmp", "svg")
                        )
                    },
                    onPickVideos = {
                        pickAndStage(
                            "Select Videos",
                            setOf("mp4", "mkv", "mov", "avi", "webm", "m4v", "ts")
                        )
                    },
                    onPickDocs = {
                        pickAndStage(
                            "Select Documents",
                            setOf("pdf", "doc", "docx", "txt", "md", "rtf", "xls", "xlsx", "ppt", "pptx", "csv", "json")
                        )
                    },
                    onPickAudio = {
                        pickAndStage(
                            "Select Music & Audio",
                            setOf("mp3", "m4a", "flac", "wav", "aac", "ogg", "opus")
                        )
                    },
                    onPickAnyFiles = {
                        pickAndStage("Select Files to Send")
                    },
                    onPickFolder = {
                        val picked = pickDesktopFolders(hostFrame, "Select Folders to Send")
                        if (picked.isNotEmpty()) {
                            node.stageFiles(picked)
                            tabOverride = 0
                        }
                    },
                    onRemoveStagedItem = { node.removeStagedItem(it) },
                    onClearStagedItems = { node.clearStagedItems() },
                    onSendStaged = { selectedPeerId ->
                        node.sendStagedAsync(selectedPeerId) { _, msg ->
                            showToast(msg)
                        }
                    },
                    onCancelActiveTransfer = { node.cancelActiveTransfer() },
                    onRescan = { node.refreshP2p() },
                    onRescanFromTopBar = {
                        node.refreshP2p()
                        showToast(GlideDropStrings.SCANNING_NEARBY_TOAST)
                    },
                    onRescanFromSettings = {
                        node.refreshP2p()
                        showToast("Refreshed BLE + 5GHz P2P radio")
                    },
                    onCanOpenOrShareHistoryItem = { item -> node.canOpenOrShareHistoryItem(item) },
                    onOpenRecentSent = { sent ->
                        if (sent.isUrl) {
                            if (!node.openQrShareLink(sent.pathOrUrl) && !openDesktopWebUrl(sent.pathOrUrl)) {
                                showToast(GlideDropStrings.INVALID_URL_TOAST)
                            }
                        } else if (node.canOpenOrShareHistoryItem(sent)) {
                            if (!openDesktopFileOrFolder(File(sent.pathOrUrl))) {
                                showToast("Source file no longer accessible")
                            }
                        } else {
                            writeSystemClipboardText(sent.title)
                            showToast("Copied filename: ${sent.title}")
                        }
                    },
                    onOpenRecentReceived = { item ->
                        if (item.isUrl && node.canOpenOrShareHistoryItem(item)) {
                            if (!node.openQrShareLink(item.pathOrUrl)) {
                                openDesktopWebUrl(item.pathOrUrl)
                            }
                        } else if (node.canOpenOrShareHistoryItem(item)) {
                            if (!openDesktopFileOrFolder(File(item.pathOrUrl))) {
                                openDesktopFileOrFolder(node.downloadsDir)
                            }
                        } else {
                            writeSystemClipboardText(item.title)
                            showToast("Copied: ${item.title}")
                        }
                    },
                    onOpenHistoryItem = { item ->
                        if (item.isUrl) {
                            if (!node.openQrShareLink(item.pathOrUrl) && !openDesktopWebUrl(item.pathOrUrl)) {
                                showToast(GlideDropStrings.INVALID_URL_TOAST)
                            }
                        } else if (!openDesktopFileOrFolder(File(item.pathOrUrl))) {
                            if (item.isOutgoing) {
                                showToast("Source file no longer accessible")
                            } else {
                                openDesktopFileOrFolder(node.downloadsDir)
                            }
                        }
                    },
                    onShareHistoryItem = { item ->
                        if (item.isUrl) {
                            writeSystemClipboardText(item.pathOrUrl)
                            showToast("Copied link to clipboard")
                        } else {
                            val file = File(item.pathOrUrl)
                            if (file.exists()) {
                                openDesktopFileOrFolder(file.parentFile ?: node.downloadsDir)
                            } else {
                                showToast("Unable to share file")
                            }
                        }
                    },
                    onCopyText = { txt ->
                        writeSystemClipboardText(txt)
                        showToast("Copied to clipboard")
                    },
                    onClearHistory = { f ->
                        node.clearReceivedItems(f)
                        showToast("History cleared. Your files were not deleted.")
                    },
                    onOpenDownloads = {
                        node.downloadsDir.mkdirs()
                        openDesktopFileOrFolder(node.downloadsDir)
                    },
                    onResetTrustedDevices = {
                        node.forgetTrustedPeers()
                        showToast("Trusted devices reset")
                    },
                    onClearLogs = { node.clearLogs() },
                    onRefreshStorage = { node.refreshStorage() },
                    probeProtocolsForPeer = { peerId, payloadBytes ->
                        node.probeProtocols(peerId, payloadBytes, forceRefresh = true)
                    },
                    onSendToPeerWithProtocol = { peerId, protocol ->
                        node.sendStagedAsync(peerId, protocol) { _, msg ->
                            showToast(msg)
                        }
                    },
                    browserShareState = browserShareState,
                    relayWorkerUrl = relayWorkerUrl,
                    onStartBrowserShare = { pin ->
                        node.startBrowserShareAsync(pin) { err -> showToast(err) }
                    },
                    onStopBrowserShare = { node.stopBrowserShare() },
                    onSaveRelayWorkerUrl = { newUrl ->
                        node.relayWorkerUrl = newUrl
                        showToast(if (newUrl.isBlank()) "Cleared Cloudflare Relay URL" else "Saved Cloudflare Relay URL")
                    },
                    onShareQr = { link ->
                        val ok = copyQrCodeImage(link)
                        showToast(if (ok) "Copied QR code image to clipboard" else "Unable to render QR image")
                    },
                    onSaveQr = { link ->
                        val saved = saveQrCodePng(hostFrame, link)
                        if (saved != null) {
                            showToast("Saved QR (${saved.name})")
                        }
                    },
                    onScanQr = {
                        showDesktopQrScanDialog = true
                    },
                    qrReceiveState = qrReceiveState,
                    onConfirmQrCustomRelay = { node.confirmQrCustomRelay() },
                    onSubmitQrReceivePin = { pin -> node.submitQrReceivePin(pin) },
                    onDownloadQrFile = { idx -> node.downloadQrFile(idx) },
                    onDownloadAllQrFiles = { node.downloadAllQrFiles() },
                    onCancelQrDownload = { node.cancelQrDownload() },
                    onCloseQrReceive = { node.closeQrReceive() },
                    cacheSizeBytes = cacheSizeBytes,
                    onClearCache = {
                        node.clearCacheAsync { freed ->
                            showToast(
                                if (freed > 0L) "Cleared ${formatBytesShared(freed)} cache" else "Cache is already empty"
                            )
                        }
                    },
                    updateState = updateState,
                    onToggleAutoCheckUpdates = { enabled ->
                        node.autoCheckUpdates = enabled
                    },
                    onCheckForUpdates = {
                        node.checkForUpdatesAsync(manual = true)
                    },
                    onDownloadAndInstallUpdate = {
                        node.downloadAndInstallUpdateAsync {
                            val isWin = System.getProperty("os.name").orEmpty().lowercase(Locale.US).contains("win")
                            if (isWin) {
                                appScope.launch {
                                    delay(350L)
                                    onRequestExit()
                                }
                            }
                        }
                    },
                    localSendInteropEnabled = localSendInteropEnabled,
                    onToggleLocalSendInterop = { enabled ->
                        node.localSendInteropEnabled = enabled
                        showToast(if (enabled) "LocalSend discovery enabled" else "LocalSend discovery paused")
                    },
                    quickShareInteropEnabled = quickShareInteropEnabled,
                    onToggleQuickShareInterop = { enabled ->
                        node.quickShareInteropEnabled = enabled
                        showToast(if (enabled) "Quick Share discovery enabled" else "Quick Share discovery paused")
                    },
                    pinnedPeerId = pinnedPeerId,
                    onTogglePinPeer = { peerId ->
                        val nextPinned = if (pinnedPeerId == peerId) null else peerId
                        node.pinnedPeerId = nextPinned
                        val peerLabel = peers.firstOrNull { it.id == peerId }?.name?.substringBefore(" (PSM")
                        showToast(
                            if (nextPinned != null) {
                                "Pinned ${peerLabel ?: "device"} as default target"
                            } else {
                                "Cleared pinned default target"
                            }
                        )
                    },
                    onStageClipboard = { stageFromClipboard(showEmptyToast = true) },
                    onOverlayBlockingShortcutChanged = { overlayBlockingShortcut = it },
                    localSendPinRequiredHost = localSendPinRequiredHost,
                    onSubmitLocalSendPin = { pin -> node.submitLocalSendPin(pin) },
                    onDismissLocalSendPin = { node.dismissLocalSendPin() },
                    incomingLocalSendPin = incomingLocalSendPin,
                    onUpdateIncomingLocalSendPin = { newPin ->
                        node.incomingLocalSendPin = newPin
                        showToast(
                            if (newPin.isBlank()) {
                                "LocalSend incoming PIN disabled"
                            } else {
                                "LocalSend incoming PIN updated"
                            }
                        )
                    },
                    autoRelayToPinnedEnabled = autoRelayToPinnedEnabled,
                    onToggleAutoRelayToPinned = { enabled ->
                        node.autoRelayToPinnedEnabled = enabled
                        showToast(
                            if (enabled) {
                                "Auto-relay to pinned peer enabled"
                            } else {
                                "Auto-relay to pinned peer disabled"
                            }
                        )
                    },
                    onCopyReceivedItem = { item ->
                        val payload = receivedItemCopyPayload(item)
                        writeSystemClipboardText(payload)
                        val msg = when {
                            item.isUrl -> "Copied link to clipboard"
                            !item.textContent.isNullOrBlank() -> "Copied text to clipboard"
                            else -> "Copied name to clipboard"
                        }
                        showToast(msg)
                    },
                    explorerState = explorerState,
                    explorerActions = explorerActions,
                    onActiveTabChanged = { tab -> activeSharedTab = tab },
                    openBrowserShareDialogNonce = openBrowserShareDialogNonce
                )
                }

                val animatorsEnabled = rememberPlatformAnimatorsEnabled()
                AnimatedVisibility(
                    visible = toastMessage != null,
                    enter = fadeIn(tween(if (!animatorsEnabled) 80 else 160)),
                    exit = fadeOut(tween(if (!animatorsEnabled) 80 else 120)),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 96.dp, start = 20.dp, end = 20.dp)
                ) {
                    toastMessage?.let { msg ->
                        CompositionLocalProvider(
                            LocalChromeBackdrop provides desktopOverlayBackdrop,
                            LocalLiquidGlassIntensity provides glassIntensity,
                            LocalLiquidGlassStyle provides resolvedGlassStyle
                        ) {
                            Box(
                                modifier = Modifier.liquidGlassChrome(
                                    shape = Capsule(),
                                    shadowElevation = 12.dp
                                )
                            ) {
                                Text(
                                    text = msg,
                                    color = c.textPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                                )
                            }
                        }
                    }
                }

                if (showDesktopQrScanDialog) {
                    androidx.compose.runtime.CompositionLocalProvider(
                        LocalLiquidGlassIntensity provides glassIntensity,
                        LocalLiquidGlassStyle provides resolvedGlassStyle
                    ) {
                        DesktopQrScanDialog(
                            hostFrame = hostFrame,
                            onDismiss = { showDesktopQrScanDialog = false },
                            onResult = { scanned ->
                                showDesktopQrScanDialog = false
                                val trimmed = scanned.trim()
                                if (trimmed.isEmpty()) return@DesktopQrScanDialog
                                if (node.openQrShareLink(trimmed)) {
                                    showToast("Connected to encrypted GlideDrop link in-app")
                                } else if (GlideDropProtocolCore.isSafeWebUrl(trimmed)) {
                                    pendingScannedQrUrl = trimmed
                                } else {
                                    writeSystemClipboardText(trimmed)
                                    showToast("Copied scanned QR text to clipboard")
                                }
                            }
                        )
                    }
                }

                pendingScannedQrUrl?.let { scannedUrl ->
                    AlertDialog(
                        onDismissRequest = { pendingScannedQrUrl = null },
                        containerColor = c.surfaceOverlay,
                        titleContentColor = c.textPrimary,
                        textContentColor = c.textSecondary,
                        shape = DsShapes.feature,
                        title = { Text("Open Scanned Link?", style = DsType.titleMd) },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Scanned QR code points to:", style = DsType.bodySm)
                                Surface(
                                    color = c.surfaceSunken,
                                    shape = DsShapes.control,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = scannedUrl,
                                        style = DsType.labelSm.copy(fontFamily = FontFamily.Monospace),
                                        color = c.textPrimary,
                                        modifier = Modifier.padding(10.dp)
                                    )
                                }
                            }
                        },
                        confirmButton = {
                            androidx.compose.material3.Button(
                                onClick = {
                                    pendingScannedQrUrl = null
                                    openDesktopWebUrl(scannedUrl)
                                },
                                shape = DsShapes.pill,
                                colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                                    containerColor = c.bgActionPrimary,
                                    contentColor = c.textOnAction
                                ),
                                modifier = Modifier.defaultMinSize(minHeight = DsSpacing.touchTarget)
                            ) {
                                Text("Open Link", fontWeight = FontWeight.SemiBold)
                            }
                        },
                        dismissButton = {
                            TextButton(
                                onClick = {
                                    writeSystemClipboardText(scannedUrl)
                                    pendingScannedQrUrl = null
                                    showToast("Copied link to clipboard")
                                },
                                modifier = Modifier.defaultMinSize(minHeight = DsSpacing.touchTarget)
                            ) {
                                Text("Copy", color = c.textSecondary)
                            }
                        }
                    )
                }
            }
            }
        }
    }
}

@Composable
private fun DesktopQrScanDialog(
    hostFrame: Frame?,
    onDismiss: () -> Unit,
    onResult: (String) -> Unit
) {
    val c = LocalDsColors.current
    val scope = rememberCoroutineScope()
    var linkDraft by remember { mutableStateOf("") }
    var errorText by remember { mutableStateOf<String?>(null) }
    var decoding by remember { mutableStateOf(false) }

    Dialog(onDismissRequest = onDismiss) {
        val isDark = ds.tokens.LocalIsDarkTheme.current
        Box(
            modifier = Modifier
                .widthIn(max = 440.dp)
                .fillMaxWidth()
                .liquidGlassCard(
                    shape = DsShapes.feature,
                    tintColor = c.surfaceOverlay.copy(alpha = if (isDark) 0.92f else 0.95f),
                    borderColor = c.borderDefault,
                    borderWidth = 1.dp,
                    preserveAlpha = true
                )
                .padding(DsSpacing.cardPadding)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Scan or Open QR Link",
                        style = DsType.titleMd,
                        color = c.textPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    Surface(
                        color = c.bgNeutralSubtle,
                        shape = DsShapes.control,
                        modifier = Modifier
                            .defaultMinSize(minWidth = DsSpacing.touchTarget, minHeight = DsSpacing.touchTarget)
                            .pressableScale(
                                pressedScale = 0.94f,
                                role = Role.Button,
                                contentDesc = "Close QR dialog",
                                onClick = onDismiss
                            )
                    ) {
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(34.dp)) {
                            QuickVectorIcon(kind = QuickIconKind.CLOSE, tint = c.iconDefault, size = 15.dp)
                        }
                    }
                }
                Text(
                    text = "Decode a QR image file, read a QR screenshot from clipboard, or paste a GlideDrop share link.",
                    style = DsType.bodySm,
                    color = c.textSecondary
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SecondaryButton(
                        text = "Pick QR Image",
                        icon = QuickIconKind.IMAGE,
                        enabled = !decoding,
                        onClick = {
                            val picked = pickDesktopFiles(
                                hostFrame,
                                "Select QR Code Image",
                                DESKTOP_QR_IMAGE_EXTS
                            ).firstOrNull()
                            if (picked != null) {
                                decoding = true
                                errorText = null
                                scope.launch {
                                    val decoded = withContext(Dispatchers.IO) {
                                        runCatching {
                                            ImageIO.read(picked)?.let { decodeQrFromBufferedImage(it) }
                                        }.getOrNull()
                                    }
                                    decoding = false
                                    if (!decoded.isNullOrBlank()) {
                                        onResult(decoded)
                                    } else {
                                        errorText = "No QR code found in ${picked.name}."
                                    }
                                }
                            }
                        },
                        modifier = Modifier.weight(1f)
                    )
                    SecondaryButton(
                        text = "From Clipboard",
                        icon = QuickIconKind.COPY,
                        enabled = !decoding,
                        onClick = {
                            decoding = true
                            errorText = null
                            scope.launch {
                                val decoded = withContext(Dispatchers.IO) { readSystemClipboardQr() }
                                decoding = false
                                if (!decoded.isNullOrBlank()) {
                                    onResult(decoded)
                                } else {
                                    errorText = "Clipboard has no QR image or link."
                                }
                            }
                        },
                        modifier = Modifier.weight(1f)
                    )
                }
                OutlinedTextField(
                    value = linkDraft,
                    onValueChange = {
                        linkDraft = it
                        errorText = null
                    },
                    singleLine = true,
                    placeholder = { Text("https://glidedrop.vercel.app/receive#...", color = c.textTertiary) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            val clean = linkDraft.trim()
                            if (clean.isNotEmpty()) onResult(clean)
                        }
                    ),
                    colors = glideTextFieldColors(),
                    shape = DsShapes.control,
                    modifier = Modifier.fillMaxWidth()
                )
                if (!errorText.isNullOrBlank()) {
                    Text(errorText!!, style = DsType.bodySm, color = c.textDanger)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SecondaryButton(
                        text = "Cancel",
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f)
                    )
                    PrimaryButton(
                        text = "Open Link",
                        enabled = !decoding && linkDraft.trim().isNotEmpty(),
                        onClick = { onResult(linkDraft.trim()) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}
