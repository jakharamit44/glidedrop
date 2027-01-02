package io.github.jakharamit44.glidedrop

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Size
import android.view.Surface
import android.view.TextureView
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import ds.tokens.DsShapes
import ds.tokens.DsSpacing
import ds.tokens.DsType
import ds.tokens.LocalDsColors
import ds.tokens.liquidGlassCard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

private val QR_DECODE_HINTS = mapOf(
    DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
    DecodeHintType.TRY_HARDER to true
)

private fun tryDecodeSource(source: LuminanceSource): String? {
    val reader = QRCodeReader()
    val normal = runCatching { reader.decode(BinaryBitmap(HybridBinarizer(source)), QR_DECODE_HINTS).text }.getOrNull()
    if (!normal.isNullOrBlank()) return normal.trim()
    val inverted = runCatching {
        reader.decode(BinaryBitmap(HybridBinarizer(source.invert())), QR_DECODE_HINTS).text
    }.getOrNull()
    return inverted?.trim()?.takeIf { it.isNotEmpty() }
}

private fun decodeQrFromYuvPlane(yData: ByteArray, width: Int, height: Int): String? {
    if (width <= 0 || height <= 0 || yData.size < width * height) return null
    val source = PlanarYUVLuminanceSource(yData, width, height, 0, 0, width, height, false)
    return tryDecodeSource(source)
}

private const val MAX_QR_IMAGE_BYTES = 20 * 1024 * 1024
private const val MAX_QR_SOURCE_DIM = 16_384
private const val MAX_QR_DECODE_DIM = 1_400

internal fun computeQrSampleSize(
    width: Int,
    height: Int,
    maxDim: Int = MAX_QR_DECODE_DIM,
    maxSourceDim: Int = MAX_QR_SOURCE_DIM
): Int? {
    if (width <= 0 || height <= 0) return null
    if (width > maxSourceDim || height > maxSourceDim) return null
    var sampleSize = 1
    while ((width / sampleSize) > maxDim || (height / sampleSize) > maxDim) {
        sampleSize *= 2
    }
    return sampleSize
}

private fun readBoundedStreamBytes(inp: java.io.InputStream, maxBytes: Int = MAX_QR_IMAGE_BYTES): ByteArray? {
    val baos = java.io.ByteArrayOutputStream()
    val buf = ByteArray(16 * 1024)
    var total = 0
    while (true) {
        val n = inp.read(buf)
        if (n < 0) break
        total += n
        if (total > maxBytes) return null
        baos.write(buf, 0, n)
    }
    return baos.toByteArray()
}

private fun decodeQrFromImageUri(context: Context, uri: Uri): String? {
    if (!UriSecurity.isSafeShareUri(context, uri)) return null
    return runCatching {
        val imageBytes = context.contentResolver.openInputStream(uri)?.use { inp ->
            readBoundedStreamBytes(inp, MAX_QR_IMAGE_BYTES)
        } ?: return null
        val boundsOpts = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size, boundsOpts)
        val sampleSize = computeQrSampleSize(boundsOpts.outWidth, boundsOpts.outHeight) ?: return null
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = android.graphics.Bitmap.Config.RGB_565
        }
        val rawBmp = BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size, decodeOpts) ?: return null
        val bmp = if (rawBmp.width > MAX_QR_DECODE_DIM || rawBmp.height > MAX_QR_DECODE_DIM) {
            val scale = minOf(
                MAX_QR_DECODE_DIM.toFloat() / rawBmp.width,
                MAX_QR_DECODE_DIM.toFloat() / rawBmp.height
            )
            val scaled = android.graphics.Bitmap.createScaledBitmap(
                rawBmp,
                (rawBmp.width * scale).toInt().coerceAtLeast(1),
                (rawBmp.height * scale).toInt().coerceAtLeast(1),
                true
            )
            if (scaled !== rawBmp) rawBmp.recycle()
            scaled
        } else {
            rawBmp
        }
        try {
            val w = bmp.width
            val h = bmp.height
            val pixels = IntArray(w * h)
            bmp.getPixels(pixels, 0, w, 0, 0, w, h)
            tryDecodeSource(RGBLuminanceSource(w, h, pixels))
        } finally {
            bmp.recycle()
        }
    }.getOrNull()
}

private class Camera2QrController(
    private val context: Context,
    private val onQrDetected: (String) -> Unit,
    private val onCameraError: (String) -> Unit
) {
    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private var bgThread: HandlerThread? = null
    private var bgHandler: Handler? = null
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var previewBuilder: CaptureRequest.Builder? = null
    private var imageReader: ImageReader? = null
    private var previewSurface: Surface? = null
    private var hasFlash = false
    private var torchEnabled = false
    private var lastAnalyzeMs = 0L
    private val decodedOnce = AtomicBoolean(false)
    private var started = false

    fun attachTextureView(textureView: TextureView) {
        textureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                openCamera(textureView, surface, width, height)
            }

            override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
                configureTransform(textureView, width, height)
            }
            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                stop()
                return true
            }
            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
        }
        if (textureView.isAvailable) {
            textureView.surfaceTexture?.let { openCamera(textureView, it, textureView.width, textureView.height) }
        }
    }

    private var activePreviewSize: Size = Size(1280, 960)

    private fun configureTransform(textureView: TextureView, viewWidth: Int, viewHeight: Int) {
        if (viewWidth <= 0 || viewHeight <= 0) return
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        @Suppress("DEPRECATION")
        val displayRotation = wm?.defaultDisplay?.rotation ?: Surface.ROTATION_0
        val matrix = Matrix()
        val viewRect = RectF(0f, 0f, viewWidth.toFloat(), viewHeight.toFloat())
        val bufferRect = RectF(0f, 0f, activePreviewSize.height.toFloat(), activePreviewSize.width.toFloat())
        val centerX = viewRect.centerX()
        val centerY = viewRect.centerY()
        if (displayRotation == Surface.ROTATION_90 || displayRotation == Surface.ROTATION_270) {
            bufferRect.offset(centerX - bufferRect.centerX(), centerY - bufferRect.centerY())
            matrix.setRectToRect(viewRect, bufferRect, Matrix.ScaleToFit.FILL)
            val scale = maxOf(
                viewHeight.toFloat() / activePreviewSize.height.toFloat(),
                viewWidth.toFloat() / activePreviewSize.width.toFloat()
            )
            matrix.postScale(scale, scale, centerX, centerY)
            matrix.postRotate((90 * (displayRotation - 2)).toFloat(), centerX, centerY)
        } else {
            val scale = maxOf(
                viewWidth.toFloat() / activePreviewSize.height.toFloat(),
                viewHeight.toFloat() / activePreviewSize.width.toFloat()
            )
            val sx = (scale * activePreviewSize.height.toFloat()) / viewWidth.toFloat()
            val sy = (scale * activePreviewSize.width.toFloat()) / viewHeight.toFloat()
            matrix.setScale(sx, sy, centerX, centerY)
            if (displayRotation == Surface.ROTATION_180) {
                matrix.postRotate(180f, centerX, centerY)
            }
        }
        textureView.setTransform(matrix)
    }

    fun setTorch(enabled: Boolean): Boolean {
        if (!hasFlash) return false
        torchEnabled = enabled
        val session = captureSession ?: return false
        val builder = previewBuilder ?: return false
        return runCatching {
            builder.set(
                CaptureRequest.FLASH_MODE,
                if (enabled) CameraMetadata.FLASH_MODE_TORCH else CameraMetadata.FLASH_MODE_OFF
            )
            session.setRepeatingRequest(builder.build(), null, bgHandler)
            true
        }.getOrDefault(false)
    }

    private fun openCamera(textureView: TextureView, surfaceTexture: SurfaceTexture, viewWidth: Int, viewHeight: Int) {
        if (started) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            return
        }
        started = true
        val thread = HandlerThread("GlideDropQrCamera").apply { start() }
        val handler = Handler(thread.looper)
        bgThread = thread
        bgHandler = handler

        runCatching {
            val cameraId = selectBackCameraId() ?: run {
                onCameraError("No back camera available")
                return
            }
            val chars = cameraManager.getCameraCharacteristics(cameraId)
            hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val previewSize = chooseSize(map?.getOutputSizes(SurfaceTexture::class.java), 1280, 960)
            activePreviewSize = previewSize
            val analysisSize = chooseSize(map?.getOutputSizes(ImageFormat.YUV_420_888), 960, 720)

            surfaceTexture.setDefaultBufferSize(previewSize.width, previewSize.height)
            Handler(context.mainLooper).post {
                configureTransform(textureView, viewWidth, viewHeight)
            }
            val surf = Surface(surfaceTexture)
            previewSurface = surf

            val reader = ImageReader.newInstance(analysisSize.width, analysisSize.height, ImageFormat.YUV_420_888, 2)
            reader.setOnImageAvailableListener({ ir ->
                val img = ir.acquireLatestImage() ?: return@setOnImageAvailableListener
                try {
                    if (decodedOnce.get()) return@setOnImageAvailableListener
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastAnalyzeMs < 130L) return@setOnImageAvailableListener
                    lastAnalyzeMs = now
                    val plane = img.planes.firstOrNull() ?: return@setOnImageAvailableListener
                    val w = img.width
                    val h = img.height
                    val rowStride = plane.rowStride
                    val buf = plane.buffer
                    val yBytes = ByteArray(w * h)
                    if (rowStride == w) {
                        buf.get(yBytes, 0, w * h)
                    } else {
                        val rowBuf = ByteArray(rowStride)
                        for (r in 0 until h) {
                            buf.position(r * rowStride)
                            val remaining = buf.remaining()
                            if (remaining >= w) {
                                buf.get(rowBuf, 0, minOf(rowStride, remaining))
                                System.arraycopy(rowBuf, 0, yBytes, r * w, w)
                            }
                        }
                    }
                    val decoded = decodeQrFromYuvPlane(yBytes, w, h)
                    if (!decoded.isNullOrBlank() && decodedOnce.compareAndSet(false, true)) {
                        Handler(context.mainLooper).post { onQrDetected(decoded) }
                    }
                } finally {
                    img.close()
                }
            }, handler)
            imageReader = reader

            cameraManager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    cameraDevice = camera
                    runCatching {
                        val builder = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                            addTarget(surf)
                            addTarget(reader.surface)
                            set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                            if (torchEnabled && hasFlash) {
                                set(CaptureRequest.FLASH_MODE, CameraMetadata.FLASH_MODE_TORCH)
                            }
                        }
                        previewBuilder = builder
                        @Suppress("DEPRECATION")
                        camera.createCaptureSession(
                            listOf(surf, reader.surface),
                            object : CameraCaptureSession.StateCallback() {
                                override fun onConfigured(session: CameraCaptureSession) {
                                    captureSession = session
                                    runCatching {
                                        session.setRepeatingRequest(builder.build(), null, handler)
                                    }
                                }

                                override fun onConfigureFailed(session: CameraCaptureSession) {
                                    Handler(context.mainLooper).post {
                                        onCameraError("Camera preview setup failed")
                                    }
                                }
                            },
                            handler
                        )
                    }.onFailure { err ->
                        Handler(context.mainLooper).post {
                            onCameraError(err.message ?: "Camera error")
                        }
                    }
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    cameraDevice = null
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    cameraDevice = null
                    Handler(context.mainLooper).post {
                        onCameraError("Camera unavailable ($error)")
                    }
                }
            }, handler)
        }.onFailure { err ->
            onCameraError(err.message ?: "Unable to start camera")
        }
    }

    private fun selectBackCameraId(): String? {
        val ids = cameraManager.cameraIdList
        return ids.firstOrNull { id ->
            cameraManager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) ==
                CameraCharacteristics.LENS_FACING_BACK
        } ?: ids.firstOrNull()
    }

    private fun chooseSize(sizes: Array<Size>?, maxW: Int, maxH: Int): Size {
        val list = sizes?.toList().orEmpty()
        return list
            .filter { it.width <= maxW && it.height <= maxH }
            .maxByOrNull { it.width * it.height }
            ?: list.minByOrNull { it.width * it.height }
            ?: Size(640, 480)
    }

    fun stop() {
        started = false
        runCatching { captureSession?.close() }
        captureSession = null
        runCatching { cameraDevice?.close() }
        cameraDevice = null
        runCatching { imageReader?.close() }
        imageReader = null
        runCatching { previewSurface?.release() }
        previewSurface = null
        previewBuilder = null
        runCatching { bgThread?.quitSafely() }
        bgThread = null
        bgHandler = null
    }
}

@Composable
fun AndroidQrScannerDialog(
    onDismiss: () -> Unit,
    onResult: (String) -> Unit
) {
    val context = LocalContext.current
    val c = LocalDsColors.current
    val scope = rememberCoroutineScope()

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var cameraError by remember { mutableStateOf<String?>(null) }
    var imageStatus by remember { mutableStateOf<String?>(null) }
    var torchOn by remember { mutableStateOf(false) }
    var manualLink by remember { mutableStateOf("") }

    val cameraPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
        if (!granted) {
            cameraError = "Camera permission denied. You can still scan a saved QR image."
        }
    }

    val imagePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            if (!UriSecurity.isSafeShareUri(context, uri)) {
                imageStatus = "Blocked unsafe image URI."
                return@rememberLauncherForActivityResult
            }
            scope.launch {
                val decoded = withContext(Dispatchers.IO) { decodeQrFromImageUri(context, uri) }
                if (!decoded.isNullOrBlank()) {
                    onResult(decoded)
                } else {
                    imageStatus = "No QR code found in selected image."
                }
            }
        }
    }

    val controller = remember {
        Camera2QrController(
            context = context.applicationContext,
            onQrDetected = onResult,
            onCameraError = { cameraError = it }
        )
    }

    DisposableEffect(Unit) {
        onDispose { controller.stop() }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .padding(16.dp)
                .widthIn(max = 460.dp)
                .fillMaxWidth()
                .liquidGlassCard(
                    shape = DsShapes.feature,
                    tintColor = c.surfaceOverlay.copy(alpha = if (ds.tokens.LocalIsDarkTheme.current) 0.92f else 0.95f),
                    borderColor = c.borderDefault,
                    borderWidth = 1.dp,
                    preserveAlpha = true
                )
                .padding(DsSpacing.cardPadding)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Scan GlideDrop QR",
                            style = DsType.titleMd,
                            color = c.textPrimary
                        )
                        Text(
                            text = "Point at a share QR code or choose a QR image",
                            style = DsType.bodySm,
                            color = c.textSecondary
                        )
                    }
                    Surface(
                        color = c.bgNeutralSubtle,
                        shape = DsShapes.control,
                        modifier = Modifier
                            .defaultMinSize(minWidth = DsSpacing.touchTarget, minHeight = DsSpacing.touchTarget)
                            .pressableScale(
                                pressedScale = 0.94f,
                                role = Role.Button,
                                contentDesc = "Close scanner",
                                onClick = onDismiss
                            )
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            QuickVectorIcon(kind = QuickIconKind.CLOSE, tint = c.iconDefault, size = 16.dp)
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .clip(DsShapes.control)
                        .background(Color(0xFF060911))
                        .border(DsSpacing.borderHairline, c.borderSubtle, DsShapes.control),
                    contentAlignment = Alignment.Center
                ) {
                    if (hasCameraPermission && cameraError == null) {
                        AndroidView(
                            factory = { ctx ->
                                TextureView(ctx).also { tv ->
                                    controller.attachTextureView(tv)
                                }
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val pad = size.minDimension * 0.16f
                            val left = pad
                            val top = pad
                            val right = size.width - pad
                            val bottom = size.height - pad
                            val arm = size.minDimension * 0.12f
                            val strokeW = 3.5.dp.toPx()
                            val frameColor = Color.White.copy(alpha = 0.92f)
                            // Top-left
                            drawLine(frameColor, Offset(left, top), Offset(left + arm, top), strokeW, StrokeCap.Round)
                            drawLine(frameColor, Offset(left, top), Offset(left, top + arm), strokeW, StrokeCap.Round)
                            // Top-right
                            drawLine(frameColor, Offset(right, top), Offset(right - arm, top), strokeW, StrokeCap.Round)
                            drawLine(frameColor, Offset(right, top), Offset(right, top + arm), strokeW, StrokeCap.Round)
                            // Bottom-left
                            drawLine(frameColor, Offset(left, bottom), Offset(left + arm, bottom), strokeW, StrokeCap.Round)
                            drawLine(frameColor, Offset(left, bottom), Offset(left, bottom - arm), strokeW, StrokeCap.Round)
                            // Bottom-right
                            drawLine(frameColor, Offset(right, bottom), Offset(right - arm, bottom), strokeW, StrokeCap.Round)
                            drawLine(frameColor, Offset(right, bottom), Offset(right, bottom - arm), strokeW, StrokeCap.Round)
                        }
                    } else {
                        Column(
                            modifier = Modifier.padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Surface(
                                color = Color.White.copy(alpha = 0.10f),
                                shape = CircleShape,
                                modifier = Modifier.size(52.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    QuickVectorIcon(kind = QuickIconKind.QR_SCAN, tint = Color.White, size = 24.dp)
                                }
                            }
                            Text(
                                text = cameraError ?: "Camera permission lets you scan share QR codes live.",
                                style = DsType.bodySm,
                                color = Color.White.copy(alpha = 0.85f),
                                textAlign = TextAlign.Center
                            )
                            if (!hasCameraPermission) {
                                PrimaryButton(
                                    text = "Allow Camera",
                                    onClick = { cameraPermLauncher.launch(Manifest.permission.CAMERA) }
                                )
                            }
                        }
                    }
                }

                if (!imageStatus.isNullOrBlank()) {
                    Text(
                        text = imageStatus!!,
                        style = DsType.bodySm,
                        color = c.textDanger,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (hasCameraPermission && cameraError == null) {
                        SecondaryButton(
                            text = if (torchOn) "Flash On" else "Flashlight",
                            onClick = {
                                val next = !torchOn
                                if (controller.setTorch(next)) {
                                    torchOn = next
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .semantics {
                                    role = Role.Switch
                                    toggleableState = ToggleableState(torchOn)
                                    stateDescription = if (torchOn) "On" else "Off"
                                }
                        )
                    }
                    SecondaryButton(
                        text = "Pick QR Image",
                        icon = QuickIconKind.IMAGE,
                        onClick = { imagePickerLauncher.launch("image/*") },
                        modifier = Modifier.weight(1f)
                    )
                }

                SecondaryButton(
                    text = "From Clipboard",
                    icon = QuickIconKind.COPY,
                    onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        val item = cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)
                        val clipUri = item?.uri
                        val clipText = item?.coerceToText(context)?.toString()?.trim().orEmpty()
                        if (clipUri != null && UriSecurity.isSafeShareUri(context, clipUri)) {
                            scope.launch {
                                val decoded = withContext(Dispatchers.IO) { decodeQrFromImageUri(context, clipUri) }
                                if (!decoded.isNullOrBlank()) {
                                    onResult(decoded)
                                } else if (clipText.isNotEmpty()) {
                                    onResult(clipText)
                                } else {
                                    imageStatus = "Clipboard has no QR code or link."
                                }
                            }
                        } else if (clipText.isNotEmpty()) {
                            onResult(clipText)
                        } else {
                            imageStatus = "Clipboard has no QR code or link."
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = manualLink,
                    onValueChange = {
                        manualLink = it
                        imageStatus = null
                    },
                    singleLine = true,
                    placeholder = { Text("Paste GlideDrop share link…", color = c.textTertiary) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            val clean = manualLink.trim()
                            if (clean.isNotEmpty()) onResult(clean)
                        }
                    ),
                    colors = glideTextFieldColors(),
                    shape = DsShapes.control,
                    modifier = Modifier.fillMaxWidth()
                )

                if (manualLink.trim().isNotEmpty()) {
                    PrimaryButton(
                        text = "Open Link",
                        icon = QuickIconKind.LINK,
                        onClick = { onResult(manualLink.trim()) },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }
}
