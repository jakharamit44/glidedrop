package io.github.jakharamit44.glidedrop

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.net.toUri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger

class GlideDropService : Service() {

    companion object {
        const val ACTION_STOP = "io.github.jakharamit44.glidedrop.ACTION_STOP"
        const val ACTION_COPY_TEXT = "io.github.jakharamit44.glidedrop.ACTION_COPY_TEXT"
        const val EXTRA_COPY_TEXT = "extra_copy_text"
        const val EXTRA_NOTIF_ID = "extra_notif_id"
        const val EXTRA_COPY_TOKEN = "extra_copy_token"
        private const val CHANNEL_STATUS = "glidedrop_status"
        private const val CHANNEL_RX = "glidedrop_rx"
        private const val NOTIF_ID_STATUS = 1001
        private const val NOTIF_ID_CONSENT = 1998
        private const val NOTIF_ID_PROGRESS = 1999
        private val rxNotifId = AtomicInteger(2000)

        internal val COPY_ACTION_TOKEN: String = ByteArray(32).let { buf ->
            SecureRandom().nextBytes(buf)
            Base64.getUrlEncoder().withoutPadding().encodeToString(buf)
        }

        internal fun isValidCopyToken(candidate: String?): Boolean {
            if (candidate.isNullOrEmpty()) return false
            return MessageDigest.isEqual(
                COPY_ACTION_TOKEN.toByteArray(Charsets.UTF_8),
                candidate.toByteArray(Charsets.UTF_8)
            )
        }

        @OptIn(ExperimentalCoroutinesApi::class)
        private val nodeControlDispatcher = Dispatchers.IO.limitedParallelism(1)
        private val nodeControlScope = CoroutineScope(SupervisorJob() + nodeControlDispatcher)

        internal fun dispatchNodeStart(node: GlideDropNode?) {
            node ?: return
            nodeControlScope.launch {
                runCatching { node.start() }
            }
        }

        internal fun dispatchNodeStop(node: GlideDropNode?) {
            node ?: return
            nodeControlScope.launch {
                runCatching { node.stop() }
            }
        }

        @Volatile
        private var sharedNode: GlideDropNode? = null

        private fun peekNode(): GlideDropNode? = sharedNode

        fun getNode(context: Context): GlideDropNode {
            sharedNode?.let { return it }
            return synchronized(this) {
                sharedNode?.let { return it }
                GlideDropNode(context.applicationContext).also { sharedNode = it }
            }
        }
    }

    private var activeNode: GlideDropNode? = null
    private var wakeLock: PowerManager.WakeLock? = null
    @OptIn(ExperimentalCoroutinesApi::class)
    private val notifDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val serviceScope = CoroutineScope(SupervisorJob() + notifDispatcher)
    private val progressGen = java.util.concurrent.atomic.AtomicLong(0L)
    @Volatile
    private var lastProgressNotifMs = 0L
    @Volatile
    private var lastRxAlertMs = 0L

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_STATUS,
                "GlideDrop Receiver Status",
                NotificationManager.IMPORTANCE_LOW
            )
        )
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_RX,
                "Incoming GlideDrop Files",
                NotificationManager.IMPORTANCE_HIGH
            )
        )

        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, GlideDropService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val statusNotif = NotificationCompat.Builder(this, CHANNEL_STATUS)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("GlideDrop Active")
            .setContentText("Encrypted BLE L2CAP + 5GHz Wi-Fi Direct P2P")
            .setContentIntent(openAppIntent)
            .addAction(0, "Stop", stopIntent)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= 34) {
            try {
                startForeground(
                    NOTIF_ID_STATUS,
                    statusNotif,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                )
            } catch (se: SecurityException) {
                android.util.Log.w("GlideDropService", "Skipping startForeground until runtime permissions granted", se)
                foregroundStarted = false
                stopSelf()
                return
            }
        } else {
            startForeground(NOTIF_ID_STATUS, statusNotif)
        }
        foregroundStarted = true

        runCatching {
            val pm = getSystemService(PowerManager::class.java)
            wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "glidedrop:transfer_lock")?.apply {
                setReferenceCounted(false)
            }
        }

        val node = getNode(applicationContext)
        activeNode = node
        node.onTransferProgress = { fileName, pct, doneBytes, totalBytes, speedBps, isSending, isConnecting, phase ->
            if (pct >= 100 || pct < 0) {
                val gen = progressGen.incrementAndGet()
                lastProgressNotifMs = 0L
                synchronized(wakeLockStateLock) {
                    runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
                }
                serviceScope.launch {
                    if (progressGen.get() == gen) {
                        runCatching { nm.cancel(NOTIF_ID_PROGRESS) }
                    }
                }
            } else {
                synchronized(wakeLockStateLock) {
                    if (!isServiceDestroyed && wakeLock?.isHeld != true) {
                        runCatching { wakeLock?.acquire(15 * 60 * 1000L) }
                    }
                }
                val now = android.os.SystemClock.elapsedRealtime()
                val shouldPost = isConnecting || (now - lastProgressNotifMs >= 750L)
                if (shouldPost) {
                    if (!isConnecting) lastProgressNotifMs = now
                    val gen = progressGen.get()
                    serviceScope.launch {
                        if (progressGen.get() != gen || isServiceDestroyed) return@launch
                        val progressNotif = if (isConnecting) {
                            val connectTitle = if (isSending) "Connecting to GlideDrop peer…" else "Incoming GlideDrop connection…"
                            val connectBody = phase.ifEmpty { fileName }
                            NotificationCompat.Builder(this@GlideDropService, CHANNEL_RX)
                                .setSmallIcon(R.mipmap.ic_launcher)
                                .setContentTitle(connectTitle)
                                .setContentText(connectBody)
                                .setProgress(100, 0, true)
                                .setOngoing(true)
                                .setOnlyAlertOnce(true)
                                .setPriority(NotificationCompat.PRIORITY_HIGH)
                                .build()
                        } else {
                            val speedStr = if (speedBps > 0L) " • ${GlideDropNode.formatSpeed(speedBps)}" else ""
                            val etaSec = if (speedBps > 0L && totalBytes > doneBytes && doneBytes >= 65_536L) {
                                (totalBytes - doneBytes) / speedBps
                            } else {
                                0L
                            }
                            val etaStr = GlideDropNode.formatDuration(etaSec).let {
                                if (it.isNotEmpty()) " • $it left" else ""
                            }
                            val actionTitle = if (isSending) "Sending via GlideDrop" else "Receiving via GlideDrop"
                            NotificationCompat.Builder(this@GlideDropService, CHANNEL_RX)
                                .setSmallIcon(R.mipmap.ic_launcher)
                                .setContentTitle("$actionTitle ($pct%)$speedStr")
                                .setContentText("$fileName (${GlideDropNode.formatBytes(doneBytes)} / ${GlideDropNode.formatBytes(totalBytes)})$etaStr")
                                .setProgress(100, pct, false)
                                .setOngoing(true)
                                .setOnlyAlertOnce(true)
                                .setPriority(NotificationCompat.PRIORITY_HIGH)
                                .build()
                        }
                        if (progressGen.get() == gen && !isServiceDestroyed) {
                            runCatching { nm.notify(NOTIF_ID_PROGRESS, progressNotif) }
                        }
                    }
                }
            }
        }
        node.onConsentNotification = { title, body ->
            if (title == null) {
                nm.cancel(NOTIF_ID_CONSENT)
            } else {
                val consentIntent = PendingIntent.getActivity(
                    this,
                    3,
                    Intent(this, MainActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    },
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                val consentNotif = NotificationCompat.Builder(this, CHANNEL_RX)
                    .setSmallIcon(R.mipmap.ic_launcher)
                    .setContentTitle(title)
                    .setContentText(body.orEmpty())
                    .setStyle(NotificationCompat.BigTextStyle().bigText(body.orEmpty()))
                    .setCategory(NotificationCompat.CATEGORY_CALL)
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setContentIntent(consentIntent)
                    .setAutoCancel(true)
                    .setTimeoutAfter(90_000L)
                    .build()
                nm.notify(NOTIF_ID_CONSENT, consentNotif)
            }
        }
        node.onItemReceived = { item ->
            runCatching {
                val gen = progressGen.incrementAndGet()
                lastProgressNotifMs = 0L
                nm.cancel(NOTIF_ID_PROGRESS)
                nm.cancel(NOTIF_ID_CONSENT)
                val nowMs = android.os.SystemClock.elapsedRealtime()
                val silentInBurst = (nowMs - lastRxAlertMs) < 1_500L
                lastRxAlertMs = nowMs
                val notifId = 2000 + ((rxNotifId.getAndIncrement() and 0x7fffffff) % 50)
                val targetIntent = if (item.isUrl) {
                    val safeUri = UriSecurity.parseSafeWebUri(item.pathOrUrl)
                    if (safeUri != null) {
                        Intent(Intent.ACTION_VIEW, safeUri)
                    } else {
                        Intent(this, MainActivity::class.java).apply {
                            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                        }
                    }
                } else if (item.pathOrUrl.startsWith("content://")) {
                    val uri = item.pathOrUrl.toUri()
                    if (UriSecurity.isSafeContentAuthority(packageName, uri.authority)) {
                        Intent(Intent.ACTION_VIEW).apply {
                            setDataAndType(uri, contentResolver.getType(uri) ?: "application/octet-stream")
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                    } else {
                        Intent(this, MainActivity::class.java).apply {
                            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                        }
                    }
                } else {
                    Intent(this, MainActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    }
                }
                val pi = PendingIntent.getActivity(
                    this,
                    notifId,
                    targetIntent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                val notifText = when {
                    !item.textContent.isNullOrBlank() && item.pathOrUrl.startsWith("content://") ->
                        "${item.textContent!!.take(160)} (Saved to Downloads/GlideDrop)"
                    !item.textContent.isNullOrBlank() ->
                        item.textContent!!.take(200)
                    item.pathOrUrl.startsWith("content://") ->
                        "Saved to Downloads/GlideDrop (tap to open)"
                    else ->
                        item.pathOrUrl
                }
                val safeTitle = GlideDropProtocolCore.sanitizeUiText(item.title, 120, "Item")
                val builder = NotificationCompat.Builder(this, CHANNEL_RX)
                    .setSmallIcon(R.mipmap.ic_launcher)
                    .setContentTitle("GlideDrop Received: $safeTitle")
                    .setContentText(notifText)
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setOnlyAlertOnce(silentInBurst)
                    .setSilent(silentInBurst)
                    .setAutoCancel(true)
                    .setContentIntent(pi)
                if (item.isUrl || !item.textContent.isNullOrBlank()) {
                    val copyPayload = receivedItemCopyPayload(item).take(65_536)
                    if (copyPayload.isNotEmpty()) {
                        val copyIntent = Intent(this, MainActivity::class.java).apply {
                            action = ACTION_COPY_TEXT
                            putExtra(EXTRA_COPY_TEXT, copyPayload)
                            putExtra(EXTRA_NOTIF_ID, notifId)
                            putExtra(EXTRA_COPY_TOKEN, COPY_ACTION_TOKEN)
                            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                        }
                        val copyPi = PendingIntent.getActivity(
                            this,
                            notifId + 1000,
                            copyIntent,
                            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                        )
                        builder.setStyle(NotificationCompat.BigTextStyle().bigText(copyPayload.take(512)))
                            .addAction(0, "Copy", copyPi)
                    }
                }
                val rxNotif = builder.build()
                if (progressGen.get() == gen) {
                    nm.notify(notifId, rxNotif)
                }
            }.onFailure { err ->
                android.util.Log.w("GlideDropService", "onItemReceived notification error", err)
            }
        }
        dispatchNodeStart(node)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            dispatchNodeStop(activeNode ?: peekNode())
            stopSelf()
            return START_NOT_STICKY
        }
        if (!foregroundStarted) {
            stopSelf()
            return START_NOT_STICKY
        }
        val node = getNode(applicationContext)
        activeNode = node
        dispatchNodeStart(node)
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        // If no active file transfer is running, cleanly exit service when app is dismissed from recents
        val node = activeNode ?: peekNode()
        if (node?.isTransferInProgress != true) {
            dispatchNodeStop(node)
            stopSelf()
        }
    }

    private val wakeLockStateLock = Any()
    @Volatile
    private var foregroundStarted = false
    @Volatile
    private var isServiceDestroyed = false

    override fun onDestroy() {
        synchronized(wakeLockStateLock) {
            isServiceDestroyed = true
        }
        progressGen.incrementAndGet()
        serviceScope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        val node = activeNode ?: peekNode()
        node?.onTransferProgress = null
        node?.onItemReceived = null
        node?.onConsentNotification = null
        dispatchNodeStop(node)
        activeNode = null
        synchronized(wakeLockStateLock) {
            runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
            wakeLock = null
        }
        runCatching {
            val nm = getSystemService(NotificationManager::class.java)
            nm.cancelAll()
            stopForeground(STOP_FOREGROUND_REMOVE)
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
