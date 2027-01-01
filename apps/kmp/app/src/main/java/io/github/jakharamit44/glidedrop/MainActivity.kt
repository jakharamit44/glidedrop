package io.github.jakharamit44.glidedrop

import android.Manifest
import android.app.DownloadManager
import android.app.NotificationManager
import android.bluetooth.BluetoothAdapter
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import ds.tokens.DsShapes
import ds.tokens.DsSpacing
import ds.tokens.DsType
import ds.tokens.LiquidGlassStyle
import ds.tokens.LocalAnimatorsEnabled
import ds.tokens.LocalDsColors
import ds.tokens.LocalLiquidGlassIntensity
import ds.tokens.LocalLiquidGlassStyle
import ds.tokens.normalizeLiquidGlassStyle
import io.github.jakharamit44.glidedrop.theme.GlideDropTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

data class StagedFileItem(
    val id: String,
    val uri: Uri? = null,
    val textOrUrl: String? = null,
    val name: String,
    val sizeBytes: Long,
    val category: String,
    val isFolder: Boolean = false,
    val fileCount: Int = 1,
    val subfolderCount: Int = 0,
    val folderSpecs: List<OutgoingUriSpec> = emptyList()
)

private fun StagedFileItem.toSharedStagedItem(): SharedStagedItem = SharedStagedItem(
    id = id,
    localPathOrUri = uri?.toString(),
    textOrUrl = textOrUrl,
    name = name,
    sizeBytes = sizeBytes,
    category = category,
    isFolder = isFolder,
    fileCount = fileCount,
    subfolderCount = subfolderCount
)

/**
 * Starts the "Files" document picker on the live ExternalStorage Download directory
 * so files written without a MediaStore index (e.g. 1DM/Compressed archives) stay visible.
 */
private class OpenMultipleStorageDocuments(
    private val initialDocumentId: String = "primary:Download"
) : ActivityResultContracts.OpenMultipleDocuments() {
    override fun createIntent(context: Context, input: Array<String>): Intent {
        return super.createIntent(context, input).apply {
            putExtra(
                DocumentsContract.EXTRA_INITIAL_URI,
                DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", initialDocumentId)
            )
        }
    }
}

class MainActivity : ComponentActivity() {

    private lateinit var node: GlideDropNode
    private lateinit var viewModel: GlideDropViewModel
    private val sharedUris = MutableStateFlow<List<Uri>>(emptyList())
    private val sharedText = MutableStateFlow<String?>(null)
    private var resumeWarmupJob: Job? = null
    private var pendingInstallApkFile: File? = null
    private var pendingCopyFromNotification: String? = null

    companion object {
        internal const val MAX_SHARED_TEXT_BYTES = 1024 * 1024

        internal fun capSharedText(raw: String, maxBytes: Int = MAX_SHARED_TEXT_BYTES): String {
            val trimmed = raw.trim()
            if (trimmed.length <= maxBytes / 4) return trimmed
            val encoded = trimmed.toByteArray(Charsets.UTF_8)
            if (encoded.size <= maxBytes) return trimmed
            var end = maxBytes
            while (end > 0 && (encoded[end].toInt() and 0xC0) == 0x80) {
                end--
            }
            return String(encoded, 0, end, Charsets.UTF_8).trim()
        }
    }

    private fun hasMatchingSigningCertificate(appCtx: Context, apkFile: File): Boolean {
        return runCatching {
            val pm = appCtx.packageManager
            val flags = PackageManager.GET_SIGNING_CERTIFICATES
            val installedInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(appCtx.packageName, PackageManager.PackageInfoFlags.of(flags.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(appCtx.packageName, flags)
            }
            val archiveInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageArchiveInfo(apkFile.canonicalPath, PackageManager.PackageInfoFlags.of(flags.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageArchiveInfo(apkFile.canonicalPath, flags)
            } ?: return@runCatching false
            if (archiveInfo.packageName != appCtx.packageName) return@runCatching false
            val installedSigners = installedInfo.signingInfo?.apkContentsSigners
                ?.map { it.toByteArray() }
                ?.takeIf { it.isNotEmpty() }
                ?: return@runCatching false
            val archiveSigners = archiveInfo.signingInfo?.apkContentsSigners
                ?.map { it.toByteArray() }
                ?.takeIf { it.isNotEmpty() }
                ?: return@runCatching false
            installedSigners.size == archiveSigners.size &&
                archiveSigners.all { arch ->
                    installedSigners.any { inst -> java.security.MessageDigest.isEqual(arch, inst) }
                }
        }.getOrDefault(false)
    }

    private fun launchApkInstaller(apkFile: File) {
        val appCtx = applicationContext
        val updatesDir = File(appCtx.cacheDir, "updates")
        val canonicalOk = runCatching {
            val dirPath = updatesDir.toPath()
            val filePath = apkFile.toPath()
            !java.nio.file.Files.isSymbolicLink(dirPath) &&
                !java.nio.file.Files.isSymbolicLink(filePath) &&
                apkFile.isFile &&
                apkFile.canonicalFile.toPath().startsWith(updatesDir.canonicalFile.toPath())
        }.getOrDefault(false)
        if (!canonicalOk) {
            Toast.makeText(appCtx, "Blocked invalid update package", Toast.LENGTH_LONG).show()
            return
        }
        val expectedSha = if (::node.isInitialized) node.cachedUpdateExpectedSha256() else null
        if (!AppUpdateManager.verifyCachedInstaller(apkFile, updatesDir, expectedSha)) {
            Toast.makeText(appCtx, "Update integrity check failed; please re-download", Toast.LENGTH_LONG).show()
            return
        }
        if (!hasMatchingSigningCertificate(appCtx, apkFile)) {
            Toast.makeText(appCtx, "Update signature mismatch; refusing to install", Toast.LENGTH_LONG).show()
            return
        }
        if (!appCtx.packageManager.canRequestPackageInstalls()) {
            pendingInstallApkFile = apkFile
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${appCtx.packageName}")
            )
            runCatching { startActivity(intent) }.onFailure {
                pendingInstallApkFile = null
                Toast.makeText(
                    appCtx,
                    "Enable 'Install unknown apps' in Settings to update",
                    Toast.LENGTH_LONG
                ).show()
            }
            return
        }
        pendingInstallApkFile = null
        val uri = FileProvider.getUriForFile(
            appCtx,
            "${appCtx.packageName}.fileprovider",
            apkFile.canonicalFile
        )
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { startActivity(installIntent) }.onFailure { err ->
            Toast.makeText(
                appCtx,
                "Failed to launch installer: ${err.message}",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun hasConnectedDeviceForegroundPermission(): Boolean {
        if (Build.VERSION.SDK_INT < 34) return true
        return ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_ADVERTISE) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.NEARBY_WIFI_DEVICES) == PackageManager.PERMISSION_GRANTED
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        node = GlideDropService.getNode(applicationContext)
        viewModel = ViewModelProvider(this)[GlideDropViewModel::class.java]
        viewModel.ensureExplorer(applicationContext)
        if (savedInstanceState == null) {
            captureShareIntent(intent)
        }

        enableEdgeToEdge()
        setContent {
            // Defer foreground service startup until after the first frame renders.
            LaunchedEffect(Unit) {
                withFrameNanos { }
                withContext(Dispatchers.IO) {
                    if (hasConnectedDeviceForegroundPermission()) {
                        runCatching {
                            startForegroundService(Intent(this@MainActivity, GlideDropService::class.java))
                        }
                    }
                }
            }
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
            LaunchedEffect(isDark) {
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(
                        android.graphics.Color.TRANSPARENT,
                        android.graphics.Color.TRANSPARENT
                    ) { isDark },
                    navigationBarStyle = SystemBarStyle.auto(
                        android.graphics.Color.TRANSPARENT,
                        android.graphics.Color.TRANSPARENT
                    ) { isDark }
                )
            }

            GlideDropTheme(darkTheme = isDark) {
                val colors = LocalDsColors.current
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = colors.surfaceBase
                ) {
                    GlideDropScreen(
                        node = node,
                        viewModel = viewModel,
                        isDark = isDark,
                        themeMode = themeMode,
                        pendingSharedUris = sharedUris.collectAsState().value,
                        pendingSharedText = sharedText.collectAsState().value,
                        onClearPendingShare = {
                            sharedUris.value = emptyList()
                            sharedText.value = null
                        },
                        onOpenUrl = { url ->
                            val safeUri = UriSecurity.parseSafeWebUri(url)
                            if (safeUri != null) {
                                runCatching {
                                    startActivity(Intent(Intent.ACTION_VIEW, safeUri))
                                }
                            } else {
                                Toast.makeText(
                                    this@MainActivity,
                                    getString(R.string.invalid_url_toast),
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        },
                        onOpenDownloads = {
                            runCatching {
                                startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS))
                            }
                        },
                        onInstallApk = { apkFile ->
                            launchApkInstaller(apkFile)
                        }
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val pendingApk = pendingInstallApkFile
        if (pendingApk != null && applicationContext.packageManager.canRequestPackageInstalls()) {
            pendingInstallApkFile = null
            launchApkInstaller(pendingApk)
        }
        if (::viewModel.isInitialized) {
            viewModel.refreshExplorerAccess(applicationContext)
        }
        if (::node.isInitialized) {
            if (node.browserShareStateFlow.value?.active != true) {
                clearCachedQrShareImage(applicationContext)
            }
            window?.decorView?.post {
                if (isDestroyed || !::node.isInitialized) return@post
                resumeWarmupJob?.cancel()
                resumeWarmupJob = lifecycleScope.launch(Dispatchers.IO) {
                    node.refreshSystemReadiness()
                    if (node.running.value) {
                        node.refreshDesktopDiscoveryAsync()
                    }
                }
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            val pending = pendingCopyFromNotification ?: return
            pendingCopyFromNotification = null
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("GlideDrop", pending))
            Toast.makeText(applicationContext, "Copied to clipboard", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        captureShareIntent(intent)
    }

    private fun captureShareIntent(intent: Intent?) {
        if (intent == null) return
        when (intent.action) {
            GlideDropService.ACTION_COPY_TEXT -> {
                val token = intent.getStringExtra(GlideDropService.EXTRA_COPY_TOKEN)
                if (!GlideDropService.isValidCopyToken(token)) return
                val notifId = intent.getIntExtra(GlideDropService.EXTRA_NOTIF_ID, -1)
                if (notifId >= 0) {
                    runCatching {
                        getSystemService(NotificationManager::class.java)?.cancel(notifId)
                    }
                }
                val text = intent.getStringExtra(GlideDropService.EXTRA_COPY_TEXT)?.takeIf { it.isNotBlank() }
                    ?: return
                if (hasWindowFocus()) {
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("GlideDrop", text))
                    Toast.makeText(applicationContext, "Copied to clipboard", Toast.LENGTH_SHORT).show()
                } else {
                    pendingCopyFromNotification = text
                }
            }
            Intent.ACTION_SEND -> {
                val stream = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
                if (stream != null) {
                    if (UriSecurity.isSafeShareUri(this, stream)) {
                        sharedText.value = null
                        sharedUris.value = listOf(stream)
                    } else {
                        Toast.makeText(applicationContext, "Blocked unsafe file share URI", Toast.LENGTH_LONG).show()
                    }
                    return
                }
                val text = intent.getStringExtra(Intent.EXTRA_TEXT)
                if (!text.isNullOrBlank()) {
                    sharedUris.value = emptyList()
                    sharedText.value = capSharedText(text)
                }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val streams = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                }
                if (!streams.isNullOrEmpty()) {
                    val safeStreams = streams.filter { UriSecurity.isSafeShareUri(this, it) }
                    if (safeStreams.size < streams.size) {
                        Toast.makeText(applicationContext, "Skipped unsafe share URI(s)", Toast.LENGTH_LONG).show()
                    }
                    if (safeStreams.isNotEmpty()) {
                        sharedText.value = null
                        sharedUris.value = safeStreams
                    }
                }
            }
        }
    }
}

@Composable
fun GlideDropScreen(
    node: GlideDropNode,
    viewModel: GlideDropViewModel,
    isDark: Boolean,
    themeMode: String,
    pendingSharedUris: List<Uri>,
    pendingSharedText: String?,
    onClearPendingShare: () -> Unit,
    onOpenUrl: (String) -> Unit,
    onOpenDownloads: () -> Unit,
    onInstallApk: (File) -> Unit
) {
    val context = LocalContext.current
    val running by node.running.collectAsState()
    val endpoints by node.localEndpoints.collectAsState()
    val peers by node.peers.collectAsStateWithLifecycle()
    val incomingAsk by node.incomingAsk.collectAsState()
    val receivedItems by node.receivedItems.collectAsState()
    val transferProgress by node.transferProgress.collectAsStateWithLifecycle()
    val p2pStatus by node.p2pStatus.collectAsStateWithLifecycle()
    val deviceName by node.deviceNameFlow.collectAsState()
    val glassIntensity by node.glassIntensityFlow.collectAsState()
    val glassStyle by node.glassStyleFlow.collectAsState()
    val backgroundStyle by node.backgroundStyleFlow.collectAsState()
    val autoAccept by node.autoAcceptFlow.collectAsState()
    val shareCellularInternet by node.shareCellularInternetFlow.collectAsState()
    val proxyActualPort by node.proxyActualPortFlow.collectAsState()
    val browserShareState by node.browserShareStateFlow.collectAsStateWithLifecycle()
    val qrReceiveState by node.qrReceiveStateFlow.collectAsStateWithLifecycle()
    val relayWorkerUrl by node.relayWorkerUrlFlow.collectAsState()
    val cacheSizeBytes by node.cacheSizeBytesFlow.collectAsState()
    val updateState by node.appUpdateStateFlow.collectAsState()
    val localSendInteropEnabled by node.localSendInteropEnabledFlow.collectAsState()
    val quickShareInteropEnabled by node.quickShareInteropEnabledFlow.collectAsState()
    val pinnedPeerId by node.pinnedPeerIdFlow.collectAsState()
    val localSendPinRequiredHost by node.localSendPinRequiredHostFlow.collectAsState()
    val incomingLocalSendPin by node.incomingLocalSendPinFlow.collectAsState()
    val autoRelayToPinnedEnabled by node.autoRelayToPinnedEnabledFlow.collectAsState()
    val btEnabled by node.bluetoothEnabled.collectAsState()
    val wifiEnabled by node.wifiEnabled.collectAsState()
    val permsGranted by node.permissionsGranted.collectAsState()
    val logs by node.logs.collectAsStateWithLifecycle()

    val stagedItems by viewModel.stagedItems.collectAsState()
    val showTextModal by viewModel.showTextModal.collectAsState()
    val textSnippetDraft by viewModel.textSnippetDraft.collectAsState()
    val showRenameDialog by viewModel.showRenameDialog.collectAsState()
    val renameText by viewModel.renameText.collectAsState()
    val storageState by viewModel.storageState.collectAsState()
    val appContext = context.applicationContext
    val explorerController = remember(viewModel, appContext) { viewModel.ensureExplorer(appContext) }
    val explorerState by explorerController.state.collectAsState()

    var activeTab by rememberSaveable { mutableIntStateOf(GlideTab.SEND) }
    var externalTabRequest by rememberSaveable { mutableStateOf<Int?>(null) }
    var openBrowserShareDialogNonce by rememberSaveable { mutableIntStateOf(0) }

    LaunchedEffect(deviceName) {
        viewModel.syncDeviceNameIfClosed(deviceName)
    }

    LaunchedEffect(Unit) {
        node.refreshCacheSizeAsync()
    }

    val appScope = rememberCoroutineScope()
    var showQrScannerDialog by rememberSaveable { mutableStateOf(false) }
    var pendingScannedQrUrl by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingScannedQrText by rememberSaveable { mutableStateOf<String?>(null) }

    fun handleScannedQrValue(raw: String) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return
        if (node.openQrShareLink(trimmed)) {
            return
        }
        val safeUri = UriSecurity.parseSafeWebUri(trimmed)
        if (safeUri != null) {
            pendingScannedQrUrl = trimmed
        } else {
            pendingScannedQrText = trimmed
        }
    }

    var appVersion by remember { mutableStateOf("1.2.2") }
    LaunchedEffect(appContext) {
        withFrameNanos { }
        val resolved = withContext(Dispatchers.IO) {
            runCatching {
                val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    appContext.packageManager.getPackageInfo(
                        appContext.packageName,
                        PackageManager.PackageInfoFlags.of(0)
                    )
                } else {
                    @Suppress("DEPRECATION")
                    appContext.packageManager.getPackageInfo(appContext.packageName, 0)
                }
                info.versionName?.takeIf { it.isNotBlank() }
            }.getOrNull()
        }
        if (resolved != null && resolved != appVersion) {
            appVersion = resolved
        }
    }

    fun stageUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        externalTabRequest = 0
        viewModel.stageUris(context, node, uris) { _, totalCount ->
            Toast.makeText(appContext, "$totalCount file(s) staged — tap Send when ready", Toast.LENGTH_SHORT).show()
        }
    }

    fun copyToClipboard(text: String, toastMessage: String = "Copied to clipboard") {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("GlideDrop", text))
        Toast.makeText(appContext, toastMessage, Toast.LENGTH_SHORT).show()
    }

    fun stageTextOrUrl(raw: String) {
        if (raw.trim().isEmpty()) return
        viewModel.stageTextOrUrl(raw)
        externalTabRequest = 0
    }

    fun stageClipboard() {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val clip = cm?.primaryClip
        if (clip == null || clip.itemCount <= 0) {
            Toast.makeText(appContext, "Clipboard is empty", Toast.LENGTH_SHORT).show()
            return
        }
        val safeUris = ArrayList<Uri>()
        var sawUnsafeUri = false
        for (i in 0 until clip.itemCount) {
            val uri = clip.getItemAt(i)?.uri ?: continue
            if (UriSecurity.isSafeShareUri(context, uri)) {
                safeUris.add(uri)
            } else {
                sawUnsafeUri = true
            }
        }
        if (safeUris.isNotEmpty()) {
            stageUris(safeUris)
            return
        }
        if (sawUnsafeUri) {
            Toast.makeText(appContext, "Clipboard item cannot be staged", Toast.LENGTH_SHORT).show()
            return
        }
        var pastedText: String? = null
        for (i in 0 until clip.itemCount) {
            val candidate = clip.getItemAt(i)?.coerceToText(context)?.toString()?.trim()
            if (!candidate.isNullOrEmpty()) {
                pastedText = candidate
                break
            }
        }
        if (!pastedText.isNullOrEmpty()) {
            stageTextOrUrl(pastedText)
            val label = if (UriSecurity.isSafeWebUrl(pastedText)) "link" else "text"
            Toast.makeText(appContext, "Staged clipboard $label", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(appContext, "Clipboard is empty", Toast.LENGTH_SHORT).show()
        }
    }

    LaunchedEffect(pendingSharedUris, pendingSharedText) {
        if (pendingSharedUris.isNotEmpty()) {
            stageUris(pendingSharedUris)
            onClearPendingShare()
        } else if (!pendingSharedText.isNullOrBlank()) {
            stageTextOrUrl(pendingSharedText)
            onClearPendingShare()
        }
    }

    val anyFilePicker = rememberLauncherForActivityResult(
        contract = OpenMultipleStorageDocuments()
    ) { uris -> stageUris(uris) }

    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris -> stageUris(uris) }

    val videoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris -> stageUris(uris) }

    val audioPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris -> stageUris(uris) }

    val docPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris -> stageUris(uris) }

    val folderPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            externalTabRequest = 0
            viewModel.stageFolderTree(
                context = context,
                treeUri = treeUri,
                onStaged = { folderName, files, subs ->
                    val detail = if (subs > 0) "$files file(s), $subs subfolder(s)" else "$files file(s)"
                    Toast.makeText(appContext, "Staged \"$folderName\" ($detail)", Toast.LENGTH_SHORT).show()
                },
                onError = { err ->
                    Toast.makeText(appContext, err, Toast.LENGTH_LONG).show()
                }
            )
        }
    }

    val requiredPermissions = remember {
        buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_ADVERTISE)
                add(Manifest.permission.BLUETOOTH_CONNECT)
                add(Manifest.permission.BLUETOOTH_SCAN)
            }
            if (Build.VERSION.SDK_INT >= 33) {
                add(Manifest.permission.POST_NOTIFICATIONS)
                add(Manifest.permission.NEARBY_WIFI_DEVICES)
            } else {
                add(Manifest.permission.ACCESS_FINE_LOCATION)
                add(Manifest.permission.ACCESS_COARSE_LOCATION)
                add(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
            if (Build.VERSION.SDK_INT >= 37) {
                add("android.permission.ACCESS_LOCAL_NETWORK")
            }
        }.toTypedArray()
    }

    val permLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        node.refreshSystemReadiness()
        if (node.permissionsGranted.value) {
            runCatching { context.startForegroundService(Intent(context, GlideDropService::class.java)) }
            GlideDropService.dispatchNodeStart(node)
        }
    }

    var didRequestPermissions by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!didRequestPermissions) {
            didRequestPermissions = true
            withFrameNanos { }
            val allGranted = withContext(Dispatchers.IO) {
                requiredPermissions.all { perm ->
                    ContextCompat.checkSelfPermission(appContext, perm) == PackageManager.PERMISSION_GRANTED
                }
            }
            if (!allGranted) {
                permLauncher.launch(requiredPermissions)
            }
        }
    }

    fun triggerSendStaged(selectedPeerId: String?, protocol: TransferProtocol? = null) {
        if (stagedItems.isEmpty() || transferProgress != null) return
        val activePeer = when {
            !selectedPeerId.isNullOrBlank() -> peers.firstOrNull { it.id == selectedPeerId }
            !pinnedPeerId.isNullOrBlank() -> peers.firstOrNull { it.id == pinnedPeerId }
            peers.size == 1 -> peers.firstOrNull()
            else -> null
        }
        if (activePeer == null) {
            node.refreshP2p()
            val msg = when {
                !selectedPeerId.isNullOrBlank() && peers.isNotEmpty() ->
                    "Selected destination device is no longer nearby — please choose a device"
                peers.size > 1 ->
                    "Multiple nearby devices found — please choose a destination device"
                else ->
                    "No nearby device discovered yet — wait or tap Rescan"
            }
            Toast.makeText(appContext, msg, Toast.LENGTH_LONG).show()
            return
        }
        val snapshot = stagedItems.toList()
        val fileItemIds = snapshot.filter { it.uri != null || it.isFolder }.map { it.id }.toSet()
        val textItemIds = snapshot.filter { it.textOrUrl != null }.map { it.id }.toSet()
        val specsToSend = snapshot.flatMap { item ->
            when {
                item.isFolder -> item.folderSpecs
                item.uri != null -> listOf(OutgoingUriSpec(uri = item.uri))
                else -> emptyList()
            }
        }
        val textsToSend = snapshot.mapNotNull { it.textOrUrl }
        val sentFileCount = specsToSend.count { !it.isDirectory }.coerceAtLeast(if (specsToSend.isNotEmpty()) 1 else 0)

        fun formatTransferFailureToast(): String {
            val errDetail = node.lastTransferError
            return when {
                errDetail != null && errDetail.startsWith("USB cable disconnected") -> errDetail
                !errDetail.isNullOrBlank() -> "Transfer did not complete — $errDetail"
                else -> "Transfer did not complete"
            }
        }

        if (specsToSend.isNotEmpty()) {
            node.sendSpecsAsync(activePeer, specsToSend, protocol) { ok ->
                if (ok) {
                    viewModel.removeStagedItemIds(fileItemIds)
                    if (textsToSend.isNotEmpty()) {
                        node.sendTextSnippetAsync(activePeer, textsToSend.joinToString("\n"), protocol) { textOk ->
                            if (textOk) {
                                viewModel.removeStagedItemIds(textItemIds)
                                Toast.makeText(appContext, "Sent $sentFileCount file(s) and text", Toast.LENGTH_SHORT).show()
                            } else {
                                Toast.makeText(appContext, "File(s) sent, but text/link delivery did not complete", Toast.LENGTH_LONG).show()
                            }
                        }
                    } else {
                        Toast.makeText(appContext, "Sent $sentFileCount file(s)", Toast.LENGTH_SHORT).show()
                    }
                } else {
                    Toast.makeText(appContext, formatTransferFailureToast(), Toast.LENGTH_LONG).show()
                }
            }
        } else if (textsToSend.isNotEmpty()) {
            val combined = textsToSend.joinToString("\n")
            node.sendTextSnippetAsync(activePeer, combined, protocol) { ok ->
                if (ok) {
                    viewModel.removeStagedItemIds(textItemIds)
                    Toast.makeText(appContext, "Sent shared link / text", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(appContext, formatTransferFailureToast(), Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    val sharedIncomingAsk = remember(incomingAsk) {
        incomingAsk?.let { ask ->
            SharedIncomingAsk(
                senderName = ask.senderName,
                summary = ask.summary,
                fileNames = ask.fileNames,
                totalBytes = ask.totalBytes,
                verificationCode = ask.verificationCode,
                canRememberPeer = ask.rememberPeer != null,
                detailHint = ask.detailHint,
                isQuickShare = ask.isQuickShare,
                onRespond = { accepted, rememberPeer ->
                    ask.rememberPeer?.set(rememberPeer)
                    ask.decision.complete(accepted)
                }
            )
        }
    }

    val sharedStagedList = remember(stagedItems) {
        stagedItems.map { it.toSharedStagedItem() }
    }

    val mediaPermissions = remember {
        if (Build.VERSION.SDK_INT >= 33) {
            arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_AUDIO
            )
        } else {
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }

    val mediaPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        viewModel.refreshExplorerAccess(appContext)
    }

    fun requestAllFilesAccess() {
        val packageIntent = Intent(
            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
            Uri.parse("package:${appContext.packageName}")
        )
        runCatching {
            context.startActivity(packageIntent)
        }.onFailure {
            val fallbackIntent = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
            runCatching {
                context.startActivity(fallbackIntent)
            }.onFailure {
                Toast.makeText(
                    appContext,
                    "Open Settings > Special app access > All files access",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    fun formatStageSkippedSuffix(skipped: Int): String =
        if (skipped > 0) " ($skipped skipped)" else ""

    val explorerActions = remember(explorerController, viewModel, node, appContext) {
        ExplorerActions(
            onOpenDirectory = { path -> explorerController.openDirectory(path) },
            onSelectRoot = { root ->
                if (!root.available && root.permissionRequired &&
                    root.path.startsWith(AndroidExplorerRepository.TIER2_PREFIX)
                ) {
                    mediaPermLauncher.launch(mediaPermissions)
                } else {
                    explorerController.selectRoot(root)
                }
            },
            onNavigateUp = { explorerController.navigateUp() },
            onNavigateBack = { explorerController.navigateBack() },
            onNavigateForward = { explorerController.navigateForward() },
            onRefresh = {
                viewModel.refreshExplorerAccess(appContext)
                explorerController.refresh()
            },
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
                viewModel.stageLocalPaths(
                    context = context,
                    node = node,
                    paths = entries.map { it.path },
                    replaceExisting = false,
                    onStaged = { added, _, skipped ->
                        explorerController.clearSelection()
                        if (added > 0) {
                            externalTabRequest = GlideTab.SEND
                            Toast.makeText(
                                appContext,
                                "Staged $added item(s)${formatStageSkippedSuffix(skipped)} — choose a device",
                                Toast.LENGTH_SHORT
                            ).show()
                        } else if (skipped > 0) {
                            Toast.makeText(
                                appContext,
                                "Skipped $skipped restricted or symlink item(s)",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    },
                    onError = { err -> Toast.makeText(appContext, err, Toast.LENGTH_LONG).show() }
                )
            },
            onAddToQueue = { entries ->
                viewModel.stageLocalPaths(
                    context = context,
                    node = node,
                    paths = entries.map { it.path },
                    replaceExisting = false,
                    onStaged = { added, total, skipped ->
                        explorerController.clearSelection()
                        Toast.makeText(
                            appContext,
                            "Added $added item(s) to queue ($total total)${formatStageSkippedSuffix(skipped)}",
                            Toast.LENGTH_SHORT
                        ).show()
                    },
                    onError = { err -> Toast.makeText(appContext, err, Toast.LENGTH_LONG).show() }
                )
            },
            onShareViaLink = { entries ->
                viewModel.stageLocalPaths(
                    context = context,
                    node = node,
                    paths = entries.map { it.path },
                    replaceExisting = true,
                    onStaged = { added, _, skipped ->
                        explorerController.clearSelection()
                        if (added > 0) {
                            openBrowserShareDialogNonce++
                        } else if (skipped > 0) {
                            Toast.makeText(
                                appContext,
                                "Skipped $skipped restricted or symlink item(s)",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    },
                    onError = { err -> Toast.makeText(appContext, err, Toast.LENGTH_LONG).show() }
                )
            },
            onOpenExternal = { entry ->
                openExternalFileAsync(appScope, context, entry.path) { err ->
                    Toast.makeText(appContext, err, Toast.LENGTH_SHORT).show()
                }
            },
            onRevealInFileManager = { entry ->
                val parent = File(entry.path).parent
                if (!parent.isNullOrBlank() &&
                    !entry.path.startsWith("content://", ignoreCase = true) &&
                    !entry.path.startsWith(AndroidExplorerRepository.TIER2_PREFIX)
                ) {
                    explorerController.openDirectory(parent)
                } else {
                    onOpenDownloads()
                }
            },
            onOpenDetails = { entry -> explorerController.openDetails(entry) },
            onCloseDetails = { explorerController.closeDetails() },
            onOpenNewFolderDialog = { explorerController.openNewFolderDialog() },
            onDismissNewFolderDialog = { explorerController.dismissNewFolderDialog() },
            onCreateFolder = { name ->
                explorerController.createFolder(
                    rawName = name,
                    onSuccess = { created ->
                        Toast.makeText(appContext, "Created \"${created.name}\"", Toast.LENGTH_SHORT).show()
                    },
                    onError = { err -> Toast.makeText(appContext, err, Toast.LENGTH_LONG).show() }
                )
            },
            onOpenRenameDialog = { entry -> explorerController.openRenameDialog(entry) },
            onDismissRenameDialog = { explorerController.dismissRenameDialog() },
            onRenameEntry = { entry, newName ->
                explorerController.renameEntry(
                    entry = entry,
                    rawNewName = newName,
                    onSuccess = { renamed ->
                        Toast.makeText(appContext, "Renamed to \"${renamed.name}\"", Toast.LENGTH_SHORT).show()
                    },
                    onError = { err -> Toast.makeText(appContext, err, Toast.LENGTH_LONG).show() }
                )
            },
            onOpenDeleteDialog = { targets -> explorerController.openDeleteDialog(targets) },
            onDismissDeleteDialog = { explorerController.dismissDeleteDialog() },
            onConfirmDelete = { useTrash ->
                explorerController.confirmDelete(
                    useTrash = useTrash,
                    onComplete = { deleted, err ->
                        val msg = when {
                            err != null && deleted > 0 -> "Deleted $deleted item(s). Error: $err"
                            err != null -> err
                            else -> "Deleted $deleted item(s)"
                        }
                        Toast.makeText(appContext, msg, Toast.LENGTH_SHORT).show()
                    }
                )
            },
            onRequestAllFilesAccess = { requestAllFilesAccess() },
            onOpenSystemPicker = { anyFilePicker.launch(arrayOf("*/*")) },
            onPickFolderSaf = { folderPicker.launch(null) }
        )
    }

    val handleExplorerBack = activeTab == GlideTab.FILES && (
        isExplorerOverlayOpen(explorerState) ||
            explorerState.selectedPaths.isNotEmpty() ||
            explorerState.isSearchActive ||
            explorerState.canNavigateBack ||
            explorerState.canNavigateUp
        )
    BackHandler(enabled = handleExplorerBack) {
        when {
            explorerState.deleteTargets.isNotEmpty() -> explorerController.dismissDeleteDialog()
            explorerState.renameTarget != null -> explorerController.dismissRenameDialog()
            explorerState.showNewFolderDialog -> explorerController.dismissNewFolderDialog()
            explorerState.details != null || explorerState.detailsLoading -> explorerController.closeDetails()
            explorerState.selectedPaths.isNotEmpty() -> explorerController.clearSelection()
            explorerState.isSearchActive -> explorerController.clearSearch()
            explorerState.canNavigateBack -> explorerController.navigateBack()
            explorerState.canNavigateUp -> explorerController.navigateUp()
        }
    }

    val scanningNearbyToast = stringResource(R.string.scanning_nearby_toast)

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
        platformSubtitle = "GlideDrop for Android",
        appVersion = appVersion,
        saveLocationLabel = "Downloads/GlideDrop",
        autoAccept = autoAccept,
        shareCellularInternet = shareCellularInternet,
        proxyActualPort = proxyActualPort,
        p2pStatus = p2pStatus,
        endpoints = endpoints,
        peers = peers,
        stagedItems = sharedStagedList,
        receivedItems = receivedItems,
        transferProgress = transferProgress,
        incomingAsk = sharedIncomingAsk,
        storageState = storageState,
        logs = logs,
        btEnabled = btEnabled,
        wifiEnabled = wifiEnabled,
        permsGranted = permsGranted,
        showTextModal = showTextModal,
        textSnippetDraft = textSnippetDraft,
        showRenameDialog = showRenameDialog,
        renameText = renameText,
        externalTabRequest = externalTabRequest,
        onConsumeExternalTabRequest = { externalTabRequest = null },
        onToggleTheme = {
            node.themeMode = if (isDark) "light" else "dark"
        },
        onSelectThemeMode = { node.themeMode = it },
        onToggleRunning = { enabled ->
            if (enabled) {
                node.refreshSystemReadiness()
                if (node.permissionsGranted.value) {
                    runCatching { context.startForegroundService(Intent(context, GlideDropService::class.java)) }
                    GlideDropService.dispatchNodeStart(node)
                } else {
                    permLauncher.launch(requiredPermissions)
                }
            } else {
                GlideDropService.dispatchNodeStop(node)
                context.stopService(Intent(context, GlideDropService::class.java))
            }
        },
        onSelectAutoAccept = { node.autoAccept = it },
        onToggleShareCellularInternet = { node.shareCellularInternet = it },
        onOpenRenameDialog = { viewModel.openRenameDialog(deviceName) },
        onDismissRenameDialog = { viewModel.dismissRenameDialog() },
        onUpdateRenameText = { viewModel.updateRenameText(it) },
        onConfirmRenameDevice = { node.deviceName = it },
        onOpenTextModal = { viewModel.openTextModal() },
        onDismissTextModal = { viewModel.dismissTextModal() },
        onUpdateTextSnippetDraft = { viewModel.updateTextSnippetDraft(it) },
        onPasteClipboardToDraft = {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val clip = cm?.primaryClip
            val pasted = if (clip != null && clip.itemCount > 0) {
                clip.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
            } else {
                ""
            }
            if (pasted.isNotBlank()) viewModel.updateTextSnippetDraft(pasted)
        },
        onStageTextOrUrl = { stageTextOrUrl(it) },
        onPickImages = { imagePicker.launch(arrayOf("image/*")) },
        onPickVideos = { videoPicker.launch(arrayOf("video/*")) },
        onPickDocs = {
            docPicker.launch(
                arrayOf(
                    "application/pdf",
                    "text/*",
                    "application/msword",
                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                    "application/vnd.ms-excel",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                    "application/vnd.ms-powerpoint",
                    "application/vnd.openxmlformats-officedocument.presentationml.presentation"
                )
            )
        },
        onPickAudio = { audioPicker.launch(arrayOf("audio/*")) },
        onPickAnyFiles = { anyFilePicker.launch(arrayOf("*/*")) },
        onPickFolder = { folderPicker.launch(null) },
        onRemoveStagedItem = { shared ->
            stagedItems.firstOrNull { it.id == shared.id }?.let { viewModel.removeStagedItem(it) }
        },
        onClearStagedItems = { viewModel.clearStagedItems() },
        onSendStaged = { selectedPeerId -> triggerSendStaged(selectedPeerId) },
        onCancelActiveTransfer = { node.cancelActiveTransfer() },
        onRescan = { node.refreshP2p() },
        onRescanFromTopBar = {
            node.refreshP2p()
            Toast.makeText(context, scanningNearbyToast, Toast.LENGTH_SHORT).show()
        },
        onRescanFromSettings = {
            node.refreshP2p()
            Toast.makeText(context, "Refreshed BLE + 5GHz P2P radio", Toast.LENGTH_SHORT).show()
        },
        onEnableBluetooth = {
            val btConnectGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
            } else {
                ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH) == PackageManager.PERMISSION_GRANTED
            }
            if (btConnectGranted) {
                try {
                    context.startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
                } catch (_: SecurityException) {
                    permLauncher.launch(requiredPermissions)
                } catch (_: Throwable) {
                }
            } else {
                permLauncher.launch(requiredPermissions)
            }
        },
        onEnableWifi = {
            runCatching { context.startActivity(Intent(Settings.Panel.ACTION_WIFI)) }
        },
        onGrantPerms = { permLauncher.launch(requiredPermissions) },
        onCanOpenOrShareHistoryItem = { item -> canOpenOrShareHistoryItem(item) },
        onOpenRecentSent = { sent ->
            if (sent.isUrl) {
                if (!node.openQrShareLink(sent.pathOrUrl)) {
                    onOpenUrl(sent.pathOrUrl)
                }
            } else if (canOpenOrShareHistoryItem(sent)) {
                openFileWithProviderAsync(appScope, context, sent.pathOrUrl) {
                    Toast.makeText(context, "Source file no longer accessible", Toast.LENGTH_SHORT).show()
                }
            } else {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("GlideDrop", sent.title))
                Toast.makeText(context, "Copied filename: ${sent.title}", Toast.LENGTH_SHORT).show()
            }
        },
        onOpenRecentReceived = { item ->
            if (item.isUrl && canOpenOrShareHistoryItem(item)) {
                if (!node.openQrShareLink(item.pathOrUrl)) {
                    onOpenUrl(item.pathOrUrl)
                }
            } else if (canOpenOrShareHistoryItem(item)) {
                openFileWithProviderAsync(appScope, context, item.pathOrUrl, onOpenDownloads)
            } else {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("GlideDrop", item.title))
                Toast.makeText(context, "Copied: ${item.title}", Toast.LENGTH_SHORT).show()
            }
        },
        onOpenHistoryItem = { item ->
            if (item.isUrl) {
                if (!node.openQrShareLink(item.pathOrUrl)) {
                    onOpenUrl(item.pathOrUrl)
                }
            } else {
                openFileWithProviderAsync(appScope, context, item.pathOrUrl) {
                    if (item.isOutgoing) {
                        Toast.makeText(context, "Source file no longer accessible", Toast.LENGTH_SHORT).show()
                    } else {
                        onOpenDownloads()
                    }
                }
            }
        },
        onShareHistoryItem = { item -> shareFileOrUrlAsync(appScope, context, item) },
        onCopyText = { txt ->
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("GlideDrop", txt))
            Toast.makeText(context, "Copied to clipboard", Toast.LENGTH_SHORT).show()
        },
        onClearHistory = { f ->
            node.clearReceivedItems(f)
            Toast.makeText(context, "History cleared. Your files were not deleted.", Toast.LENGTH_SHORT).show()
        },
        onOpenDownloads = onOpenDownloads,
        onResetTrustedDevices = {
            node.forgetTrustedPeers()
            Toast.makeText(context, "Trusted devices reset", Toast.LENGTH_SHORT).show()
        },
        onClearLogs = { node.clearLogs() },
        onRefreshStorage = { viewModel.refreshStorage() },
        probeProtocolsForPeer = { peerId, payloadBytes ->
            val hasFolder = stagedItems.any { it.isFolder }
            val isTextOnly = stagedItems.isNotEmpty() && stagedItems.all { it.textOrUrl != null }
            node.probeProtocols(
                peerId = peerId,
                payloadBytes = payloadBytes,
                forceRefresh = true,
                hasFolderItem = hasFolder,
                isTextOnlyPayload = isTextOnly
            )
        },
        onSendToPeerWithProtocol = { peerId, protocol ->
            triggerSendStaged(peerId, protocol)
        },
        browserShareState = browserShareState,
        relayWorkerUrl = relayWorkerUrl,
        onStartBrowserShare = { pin ->
            val snapshot = stagedItems.toList()
            val specsToShare = snapshot.flatMap { item ->
                when {
                    item.isFolder -> item.folderSpecs
                    item.uri != null -> listOf(OutgoingUriSpec(uri = item.uri))
                    else -> emptyList()
                }
            }
            val textsToShare = snapshot.mapNotNull { it.textOrUrl }
            node.startBrowserShareAsync(specsToShare, textsToShare, pin) { err ->
                Toast.makeText(appContext, err, Toast.LENGTH_LONG).show()
            }
        },
        onStopBrowserShare = { node.stopBrowserShare() },
        onSaveRelayWorkerUrl = { newUrl ->
            node.relayWorkerUrl = newUrl
            Toast.makeText(
                appContext,
                if (newUrl.isBlank()) "Cleared Cloudflare Relay URL" else "Saved Cloudflare Relay URL",
                Toast.LENGTH_SHORT
            ).show()
        },
        onShareText = { link ->
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, link)
            }
            runCatching {
                context.startActivity(Intent.createChooser(shareIntent, "Share GlideDrop Link"))
            }
        },
        onShareQr = { link ->
            shareQrCodeImageAsync(appScope, context, link)
        },
        onSaveQr = { link ->
            saveQrCodeImageToDownloadsAsync(appScope, context, link)
        },
        onScanQr = {
            showQrScannerDialog = true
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
                Toast.makeText(
                    appContext,
                    if (freed > 0L) "Cleared ${formatBytesShared(freed)} cache" else "Cache is already empty",
                    Toast.LENGTH_SHORT
                ).show()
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
            node.downloadUpdateApkAsync { apkFile ->
                onInstallApk(apkFile)
            }
        },
        localSendInteropEnabled = localSendInteropEnabled,
        onToggleLocalSendInterop = { enabled ->
            node.localSendInteropEnabled = enabled
        },
        quickShareInteropEnabled = quickShareInteropEnabled,
        onToggleQuickShareInterop = { enabled ->
            node.quickShareInteropEnabled = enabled
        },
        pinnedPeerId = pinnedPeerId,
        onTogglePinPeer = { peerId ->
            node.togglePinPeer(peerId)
        },
        onStageClipboard = { stageClipboard() },
        localSendPinRequiredHost = localSendPinRequiredHost,
        onSubmitLocalSendPin = { pin -> node.submitLocalSendPin(pin) },
        onDismissLocalSendPin = { node.dismissLocalSendPin() },
        incomingLocalSendPin = incomingLocalSendPin,
        onUpdateIncomingLocalSendPin = { pin -> node.incomingLocalSendPin = pin },
        autoRelayToPinnedEnabled = autoRelayToPinnedEnabled,
        onToggleAutoRelayToPinned = { enabled -> node.autoRelayToPinnedEnabled = enabled },
        onCopyReceivedItem = { item -> copyToClipboard(receivedItemCopyPayload(item)) },
        explorerState = explorerState,
        explorerActions = explorerActions,
        onActiveTabChanged = { tab -> activeTab = tab },
        openBrowserShareDialogNonce = openBrowserShareDialogNonce
    )

    if (showQrScannerDialog) {
        val resolvedGlassStyle = if (normalizeLiquidGlassStyle(glassStyle) == "crystal") {
            LiquidGlassStyle.CRYSTAL
        } else {
            LiquidGlassStyle.FROSTED
        }
        val animatorsEnabled = rememberPlatformAnimatorsEnabled()
        CompositionLocalProvider(
            LocalLiquidGlassIntensity provides glassIntensity,
            LocalLiquidGlassStyle provides resolvedGlassStyle,
            LocalAnimatorsEnabled provides animatorsEnabled
        ) {
            AndroidQrScannerDialog(
                onDismiss = { showQrScannerDialog = false },
                onResult = { scanned ->
                    showQrScannerDialog = false
                    handleScannedQrValue(scanned)
                }
            )
        }
    }

    pendingScannedQrUrl?.let { scannedUrl ->
        val c = LocalDsColors.current
        AlertDialog(
            onDismissRequest = { pendingScannedQrUrl = null },
            containerColor = c.surfaceOverlay,
            titleContentColor = c.textPrimary,
            textContentColor = c.textSecondary,
            shape = DsShapes.feature,
            title = { Text("Open Scanned Link?", style = DsType.titleMd) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Scanned QR code points to:",
                        style = DsType.bodySm,
                        color = c.textSecondary
                    )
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
                Button(
                    onClick = {
                        pendingScannedQrUrl = null
                        onOpenUrl(scannedUrl)
                    },
                    shape = DsShapes.pill,
                    colors = ButtonDefaults.buttonColors(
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
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("GlideDrop QR", scannedUrl))
                        pendingScannedQrUrl = null
                        Toast.makeText(appContext, "Copied link to clipboard", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.defaultMinSize(minHeight = DsSpacing.touchTarget)
                ) {
                    Text("Copy", color = c.textSecondary)
                }
            }
        )
    }

    pendingScannedQrText?.let { scannedText ->
        val c = LocalDsColors.current
        AlertDialog(
            onDismissRequest = { pendingScannedQrText = null },
            containerColor = c.surfaceOverlay,
            titleContentColor = c.textPrimary,
            textContentColor = c.textSecondary,
            shape = DsShapes.feature,
            title = { Text("Copy Scanned Text?", style = DsType.titleMd) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Scanned QR code contains:",
                        style = DsType.bodySm,
                        color = c.textSecondary
                    )
                    Surface(
                        color = c.surfaceSunken,
                        shape = DsShapes.control,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = scannedText.take(512),
                            style = DsType.labelSm.copy(fontFamily = FontFamily.Monospace),
                            color = c.textPrimary,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("GlideDrop QR", scannedText))
                        pendingScannedQrText = null
                        Toast.makeText(appContext, "Copied scanned text to clipboard", Toast.LENGTH_SHORT).show()
                    },
                    shape = DsShapes.pill,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = c.bgActionPrimary,
                        contentColor = c.textOnAction
                    ),
                    modifier = Modifier.defaultMinSize(minHeight = DsSpacing.touchTarget)
                ) {
                    Text("Copy Text", fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingScannedQrText = null },
                    modifier = Modifier.defaultMinSize(minHeight = DsSpacing.touchTarget)
                ) {
                    Text("Dismiss", color = c.textSecondary)
                }
            }
        )
    }
}
