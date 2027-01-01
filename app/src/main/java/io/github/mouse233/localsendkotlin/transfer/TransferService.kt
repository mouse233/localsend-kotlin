package io.github.mouse233.localsendkotlin.transfer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import androidx.annotation.StringRes
import android.content.Intent
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkRequest
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import io.github.mouse233.localsendkotlin.MainActivity
import io.github.mouse233.localsendkotlin.R
import io.github.mouse233.localsendkotlin.discovery.DeferredRebind
import io.github.mouse233.localsendkotlin.discovery.DiscoveryLifecycle
import io.github.mouse233.localsendkotlin.discovery.DiscoveryListener
import io.github.mouse233.localsendkotlin.discovery.DiscoveryManager
import io.github.mouse233.localsendkotlin.discovery.LocalIdentity
import io.github.mouse233.localsendkotlin.discovery.ManualDeviceConnector
import io.github.mouse233.localsendkotlin.discovery.ManualEndpoint
import io.github.mouse233.localsendkotlin.discovery.VerifiedHttpsFingerprints
import io.github.mouse233.localsendkotlin.history.ReceiveHistoryStore
import io.github.mouse233.localsendkotlin.history.TransferHistoryStore
import io.github.mouse233.localsendkotlin.model.DeviceSendStatus
import io.github.mouse233.localsendkotlin.model.ReceivedFile
import io.github.mouse233.localsendkotlin.model.RemoteDevice
import io.github.mouse233.localsendkotlin.model.ActiveTransferFile
import io.github.mouse233.localsendkotlin.settings.AppLocale
import io.github.mouse233.localsendkotlin.settings.AppSettings
import io.github.mouse233.localsendkotlin.model.finalizeOutgoingSessions
import io.github.mouse233.localsendkotlin.model.isFinishedTransferSession
import io.github.mouse233.localsendkotlin.model.removeFinishedTransferSession
import io.github.mouse233.localsendkotlin.model.removeFinishedTransferSessions
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Owns discovery and transfers independently of the Activity lifecycle. */
class TransferService : Service(), DiscoveryListener {
    interface Listener {
        fun onDevicesChanged(devices: List<RemoteDevice>)
        fun onDiscoveryError(message: String)
        fun onIncomingTransferRequest(request: IncomingTransferManager.PrepareUploadRequest, decide: (IncomingReceiveOptions?) -> Unit)
        fun onIncomingSessionPrepared(sessionId: String, request: IncomingTransferManager.PrepareUploadRequest)
        fun onOutgoingSessionPreparing(sessionId: String, files: List<ActiveTransferFile>)
        fun onOutgoingChecksumProgress(sessionId: String, current: Int, total: Int)
        fun onOutgoingSessionPrepared(sessionId: String, files: List<ActiveTransferFile>)
        fun onOutgoingSessionStarted(preparationSessionId: String, sessionId: String, files: List<ActiveTransferFile>)
        fun onActiveTransfersRestored(files: List<ActiveTransferFile>)
        fun onTransferHistoryChanged() = Unit
        fun onTransferHistoryClearFailed() = Unit
        fun onSessionRemovalFailed() = Unit
        fun onDeviceSendStatusesChanged(statuses: Map<String, DeviceSendStatus>) = Unit
        /** Discovery now listens on other interfaces, so its bind address changed. */
        fun onLocalEndpointChanged() = Unit
        fun onFileReceiveProgress(file: ActiveTransferFile)
        fun onFileSendProgress(file: ActiveTransferFile)
        fun onFileReceiveCancelled(file: ActiveTransferFile, sessionComplete: Boolean)
        fun onFileReceiveFailed(file: ActiveTransferFile)
        fun onFileReceived(sessionId: String, fileId: String, file: ReceivedFile, sessionComplete: Boolean)
        fun onIncomingSessionCompleted(sessionId: String)
        fun onOutgoingSessionCompleted(sessionId: String)
        fun onUploadStatus(message: String)
        fun onPinRequired(device: RemoteDevice, attempt: Int, reply: (String?) -> Unit)
        fun onUploadProgress(fileName: String, fileIndex: Int, fileCount: Int, sent: Long, total: Long, totalSent: Long, totalBytes: Long)
        fun onTransferStateRestored(title: String, percent: Int)
        fun onTransferFinished(message: String)
        fun onUploadCompleted(names: List<String>)
        fun onUploadError(message: String)
    }

    inner class LocalBinder : Binder() {
        fun service(): TransferService = this@TransferService
    }

    private fun text(@StringRes resource: Int, vararg arguments: Any): String = AppLocale.text(this, resource, *arguments)

    private val binder = LocalBinder()
    private val listenerLock = Any()
    private val listeners = LinkedHashSet<Listener>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val discoveryLifecycle = DiscoveryLifecycle(discoveryWorker, DiscoveryManager::stop)
    private val discoveryManager get() = discoveryLifecycle.current
    private lateinit var uploadClient: UploadClient
    private lateinit var receiveHistory: ReceiveHistoryStore
    private lateinit var transferHistory: TransferHistoryStore
    @Volatile private var restoredTransfers: List<ActiveTransferFile> = emptyList()
    private var restorePending = true
    private val expireTransferHistory = Runnable { refreshTransferHistory() }
    private lateinit var settings: AppSettings
    private val cancellationExecutor = Executors.newSingleThreadExecutor()
    private val networkExecutor = Executors.newSingleThreadExecutor()
    private val screenAwakeLock = Any()
    private val activeScreenAwakeSessions = LinkedHashSet<String>()
    private var wakeLock: PowerManager.WakeLock? = null
    private var activeNotificationTitle: String? = null
    private var activeNotificationProgress = 0
    private var hasActiveTransfer = false
    @Volatile private var currentDevices: List<RemoteDevice> = emptyList()
    private var lastTransferMessage: String? = null
    private var activeTransferredBytes = 0L
    private var activeTotalBytes = -1L
    private var progressStartedAt = 0L
    private var transferSpeedBytesPerSecond = 0L
    @Volatile private var notificationGeneration = 0L
    @Volatile private var cancellationRequested = false
    @Volatile private var serviceDestroyed = false
    private val cancellationInProgress = AtomicBoolean(false)
    @Volatile private var pendingIncoming: PendingIncoming? = null
    // Both directions share one start order, including when sessions start together.
    private val sessionSequence = AtomicLong()
    private val incomingFiles = LinkedHashMap<String, LinkedHashMap<String, ActiveTransferFile>>()
    private val outgoingFiles = LinkedHashMap<String, LinkedHashMap<String, ActiveTransferFile>>()
    private val outgoingSessionsInProgress = LinkedHashMap<String, String>()
    private val outgoingTargets = LinkedHashMap<String, OutgoingTarget>()
    private val outgoingSessionLeases = LinkedHashMap<String, String>()
    private val multiRecipientLock = Any()
    private val multiRecipientStatuses = LinkedHashMap<String, DeviceSendStatus>()
    private val multiRecipientTokens = LinkedHashMap<String, String>()
    private val multiRecipientActivePayloads = LinkedHashMap<String, OutgoingPayloadKey>()
    private val incomingProgressGates = LinkedHashMap<String, ProgressGate>()
    private val notificationProgressGate = ProgressGate()
    private val connectivity get() = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private val networkRebind = DeferredRebind(::isReceivingFile, ::rebindToCurrentNetwork)
    private val networkRecheck = Runnable { networkRebind.request() }
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = scheduleNetworkRecheck()
        override fun onLost(network: Network) = scheduleNetworkRecheck()
        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) = scheduleNetworkRecheck()
    }
    private var listeningForNetworkChanges = false

    override fun onCreate() {
        super.onCreate()
        TransferServiceState.markRunning(true)
        createNotificationChannels()
        startForeground(NOTIFICATION_ID, baseNotification())
        settings = AppSettings(this)
        uploadClient = UploadClient(this, LocalIdentity(this)) { device ->
            verifiedHttpsFingerprints.isDowngrade(device, settings::httpsFavoriteFingerprints)
        }
        receiveHistory = ReceiveHistoryStore(this)
        transferHistory = TransferHistoryStore(this)
        val retention = settings.transferHistoryRetention()
        val cutoff = retention.cutoff(System.currentTimeMillis())
        if (!retention.persist) {
            refreshTransferHistory()
        } else {
            historyWorker.execute {
                val records = runCatching { transferHistory.list(cutoff ?: Long.MIN_VALUE) }
                    .onFailure { Log.w(HISTORY_LOG_TAG, "Could not load transfer history", it) }
                    .getOrDefault(emptyList())
                mainHandler.post {
                    if (serviceDestroyed || !restorePending) return@post
                    restorePending = false
                    restoredTransfers = records
                    refreshTransferHistory()
                    if (restoredTransfers.isNotEmpty()) notifyListeners { it.onTransferHistoryChanged() }
                }
            }
        }
        networkExecutor.execute {
            if (!serviceDestroyed) SendResourceStore.sweepStaleTempFiles(this)
        }
        restartNetwork()
        startListeningForNetworkChanges()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            // Cancel only the active transfer. Keep the foreground receiver
            // alive so the next sender can still reach port 53317.
            ACTION_CANCEL -> cancelCurrent()
            ACTION_ACCEPT_INCOMING -> resolveIncoming(true)
            ACTION_REJECT_INCOMING -> resolveIncoming(false)
            ACTION_RELOAD_SETTINGS -> restartNetwork()
            ACTION_REFRESH_SCREEN_AWAKE -> updateScreenAwakeLock()
            ACTION_REFRESH_LANGUAGE -> refreshLanguage()
            ACTION_REFRESH_TRANSFER_HISTORY -> refreshTransferHistory()
            ACTION_STOP_SERVICE -> cancelCurrent(stopService = true)
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder = binder

    fun addListener(listener: Listener) {
        synchronized(listenerLock) { listeners += listener }
        mainHandler.post {
            listener.onDevicesChanged(currentDevices)
            if (hasActiveTransfer) listener.onTransferStateRestored(activeNotificationTitle ?: text(R.string.notification_service_title), activeNotificationProgress)
            else lastTransferMessage?.let(listener::onTransferFinished)
            pendingIncoming?.let { pending ->
                listener.onIncomingTransferRequest(pending.request) { options -> resolveIncoming(options) }
            }
            synchronized(outgoingFiles) {
                outgoingFiles.forEach { (sessionId, files) ->
                    listener.onOutgoingSessionPrepared(sessionId, files.values.toList())
                }
            }
            listener.onActiveTransfersRestored(transferFilesSnapshot())
            listener.onDeviceSendStatusesChanged(deviceSendStatusesSnapshot())
        }
    }

    fun removeListener(listener: Listener) {
        synchronized(listenerLock) { listeners -= listener }
    }

    internal fun transferFilesSnapshot(): List<ActiveTransferFile> = restoredTransfers + synchronized(incomingFiles) {
        incomingFiles.values.flatMap { it.values }
    } + synchronized(outgoingFiles) {
        outgoingFiles.values.flatMap { it.values }
    }

    internal fun clearFinishedTransferSessions() {
        val releasedLeases = mutableListOf<String>()
        // Queue the delete while both maps are locked. An immediately following completion
        // must queue its insert after the delete and remain in the Transfer Center.
        synchronized(incomingFiles) {
            synchronized(outgoingFiles) {
                removeFinishedTransferSessions(incomingFiles)
                removeFinishedOutgoingSessions(releasedLeases) { true }
                historyWorker.execute {
                    clearSavedTransferHistory()
                    releasedLeases.forEach { SendResourceStore.releaseLease(this, it) }
                }
            }
        }
        restorePending = false
        restoredTransfers = emptyList()
        scheduleTransferHistoryExpiry()
        clearTerminalDeviceStatuses()
        notifyListeners { it.onTransferHistoryChanged() }
    }

    /** The selected file identifies its entire session, even if the peer reuses its id. */
    internal fun removeFinishedTransferSession(selected: ActiveTransferFile) {
        if (serviceDestroyed) return
        val sequence = selected.sessionSequence
        if (restoredTransfers.any { it.sessionSequence == sequence }) {
            deleteSavedSession(selected)
            return
        }

        val incoming = selected.direction == ActiveTransferFile.Direction.INCOMING
        val sessions = if (incoming) incomingFiles else outgoingFiles
        synchronized(sessions) {
            val files = sessions[selected.sessionId]?.values ?: return
            if (files.firstOrNull()?.sessionSequence != sequence || !files.isFinishedTransferSession()) return
            if (!incoming && selected.sessionId in outgoingSessionsInProgress) return
            // Insert and delete are submitted under the same session lock to a FIFO worker.
            if (files.first().finishedAtMillis != null) {
                deleteSavedSession(selected)
                return
            }
            if (!removeLiveSessionLocked(selected)) return
        }
        onSessionRemoved()
    }

    private fun deleteSavedSession(selected: ActiveTransferFile) {
        historyWorker.execute {
            try {
                transferHistory.deleteSession(selected.sessionSequence)
            } catch (failure: Exception) {
                Log.w(HISTORY_LOG_TAG, "Could not remove transfer session", failure)
                notifyListeners { it.onSessionRemovalFailed() }
                return@execute
            }
            mainHandler.post {
                if (serviceDestroyed) return@post
                if (restoredTransfers.any { it.sessionSequence == selected.sessionSequence }) {
                    restoredTransfers = restoredTransfers.filterNot { it.sessionSequence == selected.sessionSequence }
                } else {
                    val sessions = if (selected.direction == ActiveTransferFile.Direction.INCOMING) incomingFiles else outgoingFiles
                    synchronized(sessions) {
                        if (!removeLiveSessionLocked(selected)) return@post
                    }
                }
                onSessionRemoved()
            }
        }
    }

    /** A delayed database callback must never remove a replacement with the same peer id. */
    private fun removeLiveSessionLocked(selected: ActiveTransferFile): Boolean {
        val id = selected.sessionId
        if (selected.direction == ActiveTransferFile.Direction.INCOMING) {
            return removeFinishedTransferSession(incomingFiles, id, selected.sessionSequence)
        }
        if (!removeFinishedTransferSession(outgoingFiles, id, selected.sessionSequence, outgoingSessionsInProgress.keys)) return false
        outgoingTargets.remove(id)
        outgoingSessionLeases.remove(id)?.let { lease ->
            historyWorker.execute { SendResourceStore.releaseLease(this, lease) }
        }
        return true
    }

    private fun onSessionRemoved() {
        scheduleTransferHistoryExpiry()
        notifyListeners { it.onTransferHistoryChanged() }
    }

    internal fun refreshTransferHistory() {
        if (serviceDestroyed) return
        val retention = settings.transferHistoryRetention()
        val cutoff = retention.cutoff(System.currentTimeMillis())
        if (!retention.persist) {
            restorePending = false
            mainHandler.removeCallbacks(expireTransferHistory)
            synchronized(incomingFiles) {
                synchronized(outgoingFiles) {
                    historyWorker.execute { clearSavedTransferHistory() }
                }
            }
            if (restoredTransfers.isNotEmpty()) {
                restoredTransfers = emptyList()
                notifyListeners { it.onTransferHistoryChanged() }
            }
            return
        }

        // FOREVER persists without expiry: a cutoff of Long.MIN_VALUE never expires anything.
        val effectiveCutoff = cutoff ?: Long.MIN_VALUE
        fun expired(files: Collection<ActiveTransferFile>): Boolean =
            files.first().finishedAtMillis?.let { it <= effectiveCutoff } == true

        val restoredCount = restoredTransfers.size
        restoredTransfers = restoredTransfers.filter { (it.finishedAtMillis ?: Long.MAX_VALUE) > effectiveCutoff }
        val removedIncoming = synchronized(incomingFiles) {
            removeFinishedTransferSessions(incomingFiles, shouldRemove = ::expired)
        }
        val releasedLeases = mutableListOf<String>()
        val removedOutgoing = synchronized(outgoingFiles) {
            removeFinishedOutgoingSessions(releasedLeases, ::expired)
        }
        historyWorker.execute {
            runCatching { transferHistory.deleteExpired(effectiveCutoff) }.onFailure {
                Log.w(HISTORY_LOG_TAG, "Could not expire transfer history", it)
            }
            releasedLeases.forEach { SendResourceStore.releaseLease(this, it) }
        }
        if (restoredCount != restoredTransfers.size || removedIncoming.isNotEmpty() || removedOutgoing.isNotEmpty()) {
            notifyListeners { it.onTransferHistoryChanged() }
        }
        scheduleTransferHistoryExpiry()
    }

    private fun clearSavedTransferHistory() {
        runCatching { transferHistory.clear() }.onFailure {
            Log.w(HISTORY_LOG_TAG, "Could not clear transfer history", it)
            notifyListeners { listener -> listener.onTransferHistoryClearFailed() }
        }
    }

    private fun removeFinishedOutgoingSessions(
        releasedLeases: MutableList<String>,
        shouldRemove: (Collection<ActiveTransferFile>) -> Boolean
    ): Set<String> = removeFinishedTransferSessions(outgoingFiles, outgoingSessionsInProgress.keys, shouldRemove)
        .also { removed ->
            removed.forEach { sessionId ->
                outgoingTargets.remove(sessionId)
                outgoingSessionLeases.remove(sessionId)?.let(releasedLeases::add)
            }
        }

    private fun scheduleTransferHistoryExpiry() {
        mainHandler.removeCallbacks(expireTransferHistory)
        if (serviceDestroyed) return
        val earliest = transferFilesSnapshot().mapNotNull { it.finishedAtMillis }.minOrNull() ?: return
        val duration = settings.transferHistoryRetention().durationMillis ?: return
        val expiresAt = earliest + duration
        mainHandler.postDelayed(expireTransferHistory, (expiresAt - System.currentTimeMillis()).coerceAtLeast(0))
    }

    /** Call with the session map locked, after the session has reached a terminal state. */
    private fun archiveFinishedSession(files: MutableMap<String, ActiveTransferFile>?) {
        if (serviceDestroyed || files == null || !files.values.isFinishedTransferSession()) return
        if (files.values.first().finishedAtMillis != null || !settings.transferHistoryRetention().persist) return
        val finishedAt = System.currentTimeMillis()
        files.entries.forEach { entry -> entry.setValue(entry.value.copy(finishedAtMillis = finishedAt)) }
        val snapshot = files.values.toList()
        historyWorker.execute {
            if (!settings.transferHistoryRetention().persist) return@execute
            runCatching { transferHistory.add(snapshot, finishedAt) }.onFailure {
                Log.w(HISTORY_LOG_TAG, "Could not save finished transfer", it)
            }
        }
        mainHandler.post { scheduleTransferHistoryExpiry() }
    }

    fun announce() = discoveryManager?.announce()

    fun refreshDevices() {
        clearTerminalDeviceStatuses()
        recheckNetwork(refresh = true)
    }

    /**
     * Rebinds discovery if the network changed without a rebind, for example while the system
     * did not report it. Goes through [networkRebind] like the system callbacks, so a file
     * being received is not interrupted by the listener restart.
     */
    fun recheckNetwork(refresh: Boolean = false) {
        mainHandler.removeCallbacks(networkRecheck)
        networkRebind.request(refresh)
    }

    fun recordReceivedMessage(message: String, senderAlias: String?) {
        if (!settings.saveReceiveHistory()) return
        networkExecutor.execute {
            if (!serviceDestroyed) receiveHistory.addMessage(message, senderAlias)
        }
    }

    private fun restartNetwork() {
        if (serviceDestroyed) return
        discoveryLifecycle.restart { startDiscovery() }
    }

    /** Runs on the discovery worker: starting a manager enumerates the network interfaces. */
    private fun startDiscovery(): DiscoveryManager = DiscoveryManager(this, this, verifiedHttpsFingerprints).also { manager ->
        if (settings.serverEnabled()) manager.start() else onDevicesChanged(emptyList())
    }

    /**
     * Registers for network changes so that discovery keeps listening on the interfaces that
     * exist. The callbacks only schedule the work on the main thread; they never enumerate.
     */
    private fun startListeningForNetworkChanges() {
        try {
            // No transport is required: the configured interfaces may belong to any network.
            connectivity?.registerNetworkCallback(NetworkRequest.Builder().build(), networkCallback)
            listeningForNetworkChanges = true
        } catch (exception: RuntimeException) {
            // Discovery then still rebinds through the Refresh button.
            Log.w(TAG, "Unable to listen for network changes", exception)
        }
    }

    private fun stopListeningForNetworkChanges() {
        mainHandler.removeCallbacks(networkRecheck)
        if (!listeningForNetworkChanges) return
        listeningForNetworkChanges = false
        try {
            connectivity?.unregisterNetworkCallback(networkCallback)
        } catch (_: RuntimeException) {
        }
    }

    /** Address assignment follows a network change with a delay, so wait for it to settle. */
    private fun scheduleNetworkRecheck() {
        mainHandler.removeCallbacks(networkRecheck)
        mainHandler.postDelayed(networkRecheck, NETWORK_SETTLE_DELAY_MS)
    }

    /**
     * Makes discovery listen on the interfaces that exist now, as if the app had just started
     * on this network. The interfaces are enumerated on the discovery worker, never on the
     * calling thread.
     */
    private fun rebindToCurrentNetwork(refresh: Boolean) {
        if (serviceDestroyed) return
        discoveryLifecycle.restartWhen({ manager ->
            if (!manager.isSelectionOutdated()) {
                // A replacement announces during startup. Only refresh a listener we keep.
                if (refresh) manager.refresh()
                false
            } else {
                manager.reserveForRebind { networkRebind.defer(refresh) }
            }
        }) {
            // Devices found through the previous interfaces may be unreachable now.
            onDevicesChanged(emptyList())
            notifyListeners { it.onLocalEndpointChanged() }
            startDiscovery()
        }
    }

    // Any active incoming file counts, including one still WAITING for its first bytes:
    // its session is owned by the current listener, so restarting it would cancel the session.
    private fun isReceivingFile(): Boolean = synchronized(incomingFiles) {
        incomingFiles.values.any { files -> files.values.any { it.isActive } }
    }

    fun send(uri: Uri, device: RemoteDevice) = send(listOf(uri), device)

    fun sendManual(uris: List<Uri>, endpoint: ManualEndpoint, messageText: String? = null, concurrent: Boolean = false) {
        if (uris.isEmpty() || serviceDestroyed) return
        val manualLeaseId = "manual-lease-${UUID.randomUUID()}"
        SendResourceStore.acquireLease(manualLeaseId, uris)
        notifyListeners { it.onUploadStatus(text(R.string.manual_send_connecting)) }
        networkExecutor.execute {
            try {
                // A discovered device already carries its announced protocol and, for HTTPS,
                // the certificate fingerprint. Reuse that information instead of probing the
                // same endpoint again and guessing between HTTP and HTTPS.
                val discoveredDevice = currentDevices.firstOrNull { device ->
                    endpoint.matches(device.address, device.port)
                }
                if (discoveredDevice != null) {
                    mainHandler.post {
                        if (!serviceDestroyed) {
                            send(uris, discoveredDevice, messageText, concurrent = concurrent)
                        }
                        SendResourceStore.releaseLease(this, manualLeaseId)
                    }
                    return@execute
                }
                val device = ManualDeviceConnector(this).resolve(endpoint)
                mainHandler.post {
                    if (!serviceDestroyed) {
                        send(uris, device, messageText, concurrent = concurrent)
                    }
                    SendResourceStore.releaseLease(this, manualLeaseId)
                }
            } catch (_: Exception) {
                SendResourceStore.releaseLease(this, manualLeaseId)
                notifyListeners { it.onUploadError(text(R.string.manual_send_failed, endpoint.host, endpoint.port)) }
            }
        }
    }

    fun send(
        uris: List<Uri>,
        device: RemoteDevice,
        messageText: String? = null,
        concurrent: Boolean = false,
        deduplicateActive: Boolean = false
    ): Boolean {
        if (serviceDestroyed || uris.isEmpty()) return false
        val key = device.selectionKey()
        val payloadKey = OutgoingPayloadKey(uris.map { it.toString() }, messageText)
        val token = "send-${UUID.randomUUID()}"
        val sequence = sessionSequence.incrementAndGet()
        val startedAtMillis = System.currentTimeMillis()
        val leaseId = "outgoing-lease-${UUID.randomUUID()}"
        SendResourceStore.acquireLease(leaseId, uris)
        val duplicate = synchronized(multiRecipientLock) {
            val existing = multiRecipientStatuses[key]
            if (existing?.state?.isActive == true &&
                (deduplicateActive || multiRecipientActivePayloads[key] == payloadKey)
            ) {
                true
            } else {
                multiRecipientTokens[key] = token
                multiRecipientActivePayloads[key] = payloadKey
                multiRecipientStatuses[key] = DeviceSendStatus(
                    sessionId = null,
                    state = DeviceSendStatus.State.PREPARING,
                    message = text(R.string.send_status_preparing)
                )
                false
            }
        }
        if (duplicate) {
            SendResourceStore.releaseLease(this, leaseId)
            return false
        }
        notifyDeviceSendStatuses()
        val listener = createOutgoingListener(
            uris = uris,
            device = device,
            messageText = messageText,
            sequence = sequence,
            startedAtMillis = startedAtMillis,
            leaseId = leaseId,
            multiRecipientKey = key,
            multiRecipientToken = token
        )
        uploadClient.send(uris, device, messageText, listener, concurrent = concurrent)
        return true
    }

    fun clearDeviceSendStatuses() {
        val hadEntries = synchronized(multiRecipientLock) {
            val nonEmpty = multiRecipientStatuses.isNotEmpty() || multiRecipientTokens.isNotEmpty()
            multiRecipientStatuses.clear()
            multiRecipientTokens.clear()
            multiRecipientActivePayloads.clear()
            nonEmpty
        }
        if (hadEntries) notifyDeviceSendStatuses()
    }

    private fun clearTerminalDeviceStatuses() {
        val changed = synchronized(multiRecipientLock) {
            val iterator = multiRecipientStatuses.entries.iterator()
            var removed = false
            while (iterator.hasNext()) {
                val (key, status) = iterator.next()
                if (!status.state.isActive) {
                    iterator.remove()
                    multiRecipientTokens.remove(key)
                    multiRecipientActivePayloads.remove(key)
                    removed = true
                }
            }
            removed
        }
        if (changed) notifyDeviceSendStatuses()
    }

    internal fun deviceSendStatusesSnapshot(): Map<String, DeviceSendStatus> = synchronized(multiRecipientLock) {
        LinkedHashMap(multiRecipientStatuses)
    }

    private fun updateMultiRecipientStatus(
        key: String,
        token: String,
        status: DeviceSendStatus
    ) {
        val updated = synchronized(multiRecipientLock) {
            if (multiRecipientTokens[key] != token) return@synchronized false
            multiRecipientStatuses[key] = status
            if (!status.state.isActive) {
                multiRecipientActivePayloads.remove(key)
            }
            true
        }
        if (updated) notifyDeviceSendStatuses()
    }

    private fun notifyDeviceSendStatuses() {
        val snapshot = deviceSendStatusesSnapshot()
        notifyListeners { it.onDeviceSendStatusesChanged(snapshot) }
    }

    internal fun canRetryOutgoingSession(sessionId: String): Boolean = synchronized(outgoingFiles) {
        outgoingTargets.containsKey(sessionId)
    }

    internal fun retryOutgoingSession(sessionId: String): Boolean {
        if (serviceDestroyed) return false
        val target = synchronized(outgoingFiles) { outgoingTargets[sessionId] } ?: return false
        send(target.uris, target.device, target.messageText)
        return true
    }

    private fun createOutgoingListener(
        uris: List<Uri>,
        device: RemoteDevice,
        messageText: String?,
        sequence: Long,
        startedAtMillis: Long,
        leaseId: String,
        multiRecipientKey: String? = null,
        multiRecipientToken: String? = null
    ): UploadClient.Listener = object : UploadClient.Listener {
        private var started = false
        private var displayedSessionId: String? = null
        private var screenAwakeSessionId: String? = null
        private val sessionProgressGate = ProgressGate()

        private fun updateMultiStatus(
            state: DeviceSendStatus.State,
            message: String,
            progressPercent: Int? = null,
            sessionId: String? = displayedSessionId
        ) {
            val key = multiRecipientKey ?: return
            val token = multiRecipientToken ?: return
            updateMultiRecipientStatus(key, token, DeviceSendStatus(sessionId, state, message, progressPercent))
        }

        override fun onStarted(fileCount: Int) {
            started = true
            notificationGeneration++
            hasActiveTransfer = true
            lastTransferMessage = null
            onStatus(text(R.string.upload_preparing_files, fileCount))
        }

        override fun onStatus(message: String) {
            if (!started) return
            refreshNotificationState(fallbackTitle = message, force = false)
            notifyListeners { it.onUploadStatus(message) }
        }

        override fun onPinRequired(device: RemoteDevice, attempt: Int, reply: (String?) -> Unit) {
            updateMultiStatus(DeviceSendStatus.State.WAITING, text(R.string.pin_required_title))
            val hasForegroundListener = synchronized(listenerLock) { listeners.isNotEmpty() }
            if (hasForegroundListener) {
                notifyListeners { it.onPinRequired(device, attempt, reply) }
            } else {
                reply(null)
            }
        }

        override fun onPreparationStarted(sessionId: String, files: List<UploadClient.QueueFile>) {
            updateMultiStatus(DeviceSendStatus.State.PREPARING, text(R.string.send_status_preparing), sessionId = sessionId)
            val queue = LinkedHashMap<String, ActiveTransferFile>()
            files.forEach { file ->
                queue[file.id] = ActiveTransferFile(
                    sessionId = sessionId,
                    fileId = file.id,
                    fileName = file.fileName,
                    receivedBytes = 0L,
                    totalBytes = file.size,
                    status = ActiveTransferFile.Status.WAITING,
                    sessionSequence = sequence,
                    sessionStartedAtMillis = startedAtMillis,
                    direction = ActiveTransferFile.Direction.OUTGOING,
                    uri = file.uri,
                    mimeType = file.fileType,
                    peerAlias = device.alias,
                    messageText = file.messageText
                )
            }
            synchronized(outgoingFiles) {
                outgoingFiles[sessionId] = queue
                outgoingSessionsInProgress[sessionId] = sessionId
                outgoingTargets[sessionId] = OutgoingTarget(uris, device, messageText)
                outgoingSessionLeases[sessionId] = leaseId
                displayedSessionId = sessionId
            }
            hasActiveTransfer = true
            refreshNotificationState(fallbackTitle = text(R.string.upload_preparing_files, files.size), force = true)
            notifyListeners { it.onOutgoingSessionPreparing(sessionId, queue.values.toList()) }
        }

        override fun onChecksumProgress(sessionId: String, current: Int, total: Int) {
            updateMultiStatus(
                DeviceSendStatus.State.PREPARING,
                text(R.string.transfer_checksum_progress, current, total),
                sessionId = displayedSessionId ?: sessionId
            )
            notifyListeners { it.onOutgoingChecksumProgress(sessionId, current, total) }
        }

        override fun onAwaitingResponse(sessionId: String) {
            updateMultiStatus(
                DeviceSendStatus.State.WAITING,
                text(R.string.send_status_waiting_response),
                sessionId = displayedSessionId ?: sessionId
            )
        }

        override fun onSessionPrepared(preparationSessionId: String, sessionId: String, files: List<UploadClient.QueueFile>) {
            val (effectiveSessionId, queue) = synchronized(outgoingFiles) {
                val preparing = outgoingFiles.remove(preparationSessionId) ?: return
                val resolvedId = uniqueOutgoingSessionKeyLocked(sessionId)
                val accepted = files.associateTo(LinkedHashMap()) { file ->
                    preparing.getValue(file.id).copy(sessionId = resolvedId).let { file.id to it }
                }
                outgoingFiles[resolvedId] = accepted
                outgoingSessionsInProgress.remove(preparationSessionId)
                outgoingSessionsInProgress[resolvedId] = preparationSessionId
                outgoingTargets.remove(preparationSessionId)?.let { outgoingTargets[resolvedId] = it }
                outgoingSessionLeases.remove(preparationSessionId)?.let { outgoingSessionLeases[resolvedId] = it }
                displayedSessionId = resolvedId
                resolvedId to accepted
            }
            beginScreenAwakeSession(effectiveSessionId)
            screenAwakeSessionId = effectiveSessionId
            updateMultiStatus(
                DeviceSendStatus.State.SENDING,
                text(R.string.send_status_sending_progress, 0),
                progressPercent = 0,
                sessionId = effectiveSessionId
            )
            notifyListeners { it.onOutgoingSessionStarted(preparationSessionId, effectiveSessionId, queue.values.toList()) }
        }

        override fun onProgress(sessionId: String, fileId: String, fileName: String, fileIndex: Int, fileCount: Int, sent: Long, total: Long, totalSent: Long, totalBytes: Long) {
            val targetSessionId = displayedSessionId ?: sessionId
            hasActiveTransfer = true
            val state = synchronized(outgoingFiles) {
                outgoingFiles[targetSessionId]?.get(fileId)?.takeIf { it.isActive }?.copy(
                    receivedBytes = sent,
                    totalBytes = total,
                    status = ActiveTransferFile.Status.TRANSFERRING
                )?.also { outgoingFiles[targetSessionId]?.set(fileId, it) }
            }
            if (state != null && sessionProgressGate.shouldDispatch(totalSent, totalBytes)) {
                val percent = if (totalBytes > 0L) ((totalSent * 100L) / totalBytes).toInt().coerceIn(0, 100) else 0
                updateMultiStatus(
                    DeviceSendStatus.State.SENDING,
                    text(R.string.send_status_sending_progress, percent),
                    progressPercent = percent,
                    sessionId = targetSessionId
                )
                notifyListeners { listener ->
                    listener.onFileSendProgress(state)
                    listener.onUploadProgress(fileName, fileIndex, fileCount, sent, total, totalSent, totalBytes)
                }
            }
            refreshNotificationState(fallbackTitle = text(R.string.notification_uploading), force = false)
        }

        override fun onFileCompleted(sessionId: String, fileId: String) {
            val targetSessionId = displayedSessionId ?: sessionId
            val state = synchronized(outgoingFiles) {
                outgoingFiles[targetSessionId]?.get(fileId)?.copy(
                    receivedBytes = outgoingFiles[targetSessionId]?.get(fileId)?.totalBytes ?: 0L,
                    status = ActiveTransferFile.Status.COMPLETED
                )?.also { outgoingFiles[targetSessionId]?.set(fileId, it) }
            }
            if (state != null) notifyListeners { it.onFileSendProgress(state) }
            refreshNotificationState(fallbackTitle = text(R.string.notification_uploading), force = true)
        }

        override fun onCompleted(names: List<String>) {
            updateMultiStatus(
                DeviceSendStatus.State.COMPLETED,
                text(R.string.send_status_finished),
                progressPercent = 100,
                sessionId = displayedSessionId
            )
            finish(ActiveTransferFile.Status.COMPLETED, text(R.string.upload_completed, names.joinToString(text(R.string.file_name_separator))))
            notifyListeners { it.onUploadCompleted(names) }
        }

        override fun onCancelled() {
            val message = text(R.string.upload_cancelled)
            updateMultiStatus(
                DeviceSendStatus.State.CANCELLED,
                text(R.string.transfer_cancelled),
                sessionId = displayedSessionId
            )
            finish(ActiveTransferFile.Status.CANCELLED, message)
            notifyListeners { it.onTransferFinished(message) }
        }

        override fun onError(message: String) {
            updateMultiStatus(
                DeviceSendStatus.State.FAILED,
                message,
                sessionId = displayedSessionId
            )
            finish(ActiveTransferFile.Status.FAILED, message)
            notifyListeners { it.onUploadError(message) }
        }

        private fun finish(status: ActiveTransferFile.Status, message: String) {
            if (serviceDestroyed) {
                SendResourceStore.releaseLease(this@TransferService, leaseId)
                return
            }
            screenAwakeSessionId?.let(::endScreenAwakeSession)
            val existingSessionId = displayedSessionId
            if (existingSessionId != null) {
                finishOutgoingSession(existingSessionId, status, if (status == ActiveTransferFile.Status.FAILED) message else null)
            } else if (status == ActiveTransferFile.Status.FAILED) {
                val failedSessionId = "failed-${UUID.randomUUID()}"
                val failedFiles = LinkedHashMap<String, ActiveTransferFile>()
                uris.forEachIndexed { index, uri ->
                    val fileId = "file-$index"
                    val name = uri.lastPathSegment?.substringAfterLast('/').orEmpty().ifBlank { text(R.string.shared_file) }
                    failedFiles[fileId] = ActiveTransferFile(
                        sessionId = failedSessionId,
                        fileId = fileId,
                        fileName = name,
                        receivedBytes = 0L,
                        totalBytes = 0L,
                        status = ActiveTransferFile.Status.FAILED,
                        sessionSequence = sequence,
                        sessionStartedAtMillis = startedAtMillis,
                        direction = ActiveTransferFile.Direction.OUTGOING,
                        uri = uri,
                        peerAlias = device.alias,
                        messageText = messageText.takeIf { uris.size == 1 },
                        errorMessage = message
                    )
                }
                synchronized(outgoingFiles) {
                    outgoingFiles[failedSessionId] = failedFiles
                    outgoingTargets[failedSessionId] = OutgoingTarget(uris, device, messageText)
                    outgoingSessionLeases[failedSessionId] = leaseId
                    displayedSessionId = failedSessionId
                    archiveFinishedSession(failedFiles)
                }
                notifyListeners { it.onOutgoingSessionCompleted(failedSessionId) }
            } else {
                SendResourceStore.releaseLease(this@TransferService, leaseId)
            }
            hasActiveTransfer = hasActiveTransferEntries()
            lastTransferMessage = message
            if (!hasActiveTransfer) {
                clearTransferNotification()
            } else {
                refreshNotificationState(force = true)
            }
        }
    }

    private fun uniqueOutgoingSessionKeyLocked(sessionId: String): String {
        if (!outgoingFiles.containsKey(sessionId) && !outgoingSessionsInProgress.containsKey(sessionId)) {
            return sessionId
        }
        return "$sessionId#${sessionSequence.incrementAndGet()}"
    }

    fun cancelOutgoingSession(sessionId: String) {
        // A confirmation dialog may have opened before the receiver assigned its ID.
        val preparationId = synchronized(outgoingFiles) { outgoingSessionsInProgress[sessionId] } ?: sessionId
        uploadClient.cancelOutgoing(preparationId)
    }

    fun cancelIncomingSession(sessionId: String) {
        cancellationExecutor.execute { discoveryManager?.cancelIncomingTransfer(sessionId) }
    }

    fun cancelCurrent(stopService: Boolean = false) {
        if (!cancellationInProgress.compareAndSet(false, true)) return
        // Block progress callbacks immediately while the remote cancellation
        // request is still in flight.
        cancellationRequested = true
        hasActiveTransfer = false
        endAllScreenAwakeSessions()
        if (stopService) removeNotificationsAndStopForeground()
        cancellationExecutor.execute {
            uploadClient.cancelAll()
            // DiscoveryManager performs the peer cancellation synchronously
            // on this worker, before the local session is removed.
            discoveryManager?.cancelIncomingTransfer()
            mainHandler.post {
                lastTransferMessage = text(R.string.upload_cancelled)
                if (!stopService) {
                    cancellationRequested = false
                    hasActiveTransfer = hasActiveTransferEntries()
                    if (!hasActiveTransfer) clearTransferNotification()
                }
                cancellationInProgress.set(false)
                if (stopService) {
                    removeNotificationsAndStopForeground()
                    stopSelf()
                }
            }
        }
    }

    fun cancelIncomingFile(sessionId: String, fileId: String): Boolean = discoveryManager?.cancelIncomingFile(sessionId, fileId) == true

    override fun onDevicesChanged(devices: List<RemoteDevice>) {
        if (serviceDestroyed) return
        val previousKeys = currentDevices.mapTo(HashSet()) { it.selectionKey() }
        val currentKeys = devices.mapTo(HashSet()) { it.selectionKey() }
        currentDevices = devices
        val statusChanged = synchronized(multiRecipientLock) {
            val iterator = multiRecipientStatuses.entries.iterator()
            var changed = false
            while (iterator.hasNext()) {
                val (key, status) = iterator.next()
                // Clear finished/failed/cancelled logs once a device leaves or returns after absence.
                if (!status.state.isActive && (key !in currentKeys || key !in previousKeys)) {
                    iterator.remove()
                    multiRecipientTokens.remove(key)
                    multiRecipientActivePayloads.remove(key)
                    changed = true
                }
            }
            changed
        }
        val snapshot = if (statusChanged) deviceSendStatusesSnapshot() else null
        notifyListeners { listener ->
            if (snapshot != null) listener.onDeviceSendStatusesChanged(snapshot)
            listener.onDevicesChanged(devices)
        }
    }
    override fun onDiscoveryError(message: String) {
        if (!serviceDestroyed) notifyListeners { it.onDiscoveryError(message) }
    }

    override fun onIncomingTransferRequest(
        request: IncomingTransferManager.PrepareUploadRequest,
        decide: (IncomingReceiveOptions?) -> Unit
    ) {
        if (serviceDestroyed) {
            decide(null)
            return
        }
        // A message must reach the foreground UI even when automatic file
        // saving is enabled; otherwise it would be acknowledged and silently
        // disappear because it has no file session to display.
        if (request.messageText() != null) {
            val listener = listeners.firstOrNull()
            if (listener == null) {
                pendingIncoming?.decide?.invoke(null)
                pendingIncoming = PendingIncoming(request, decide)
                showIncomingRequestNotification(request)
            } else {
                mainHandler.post { listener.onIncomingTransferRequest(request, decide) }
            }
            return
        }
        // The favorite shortcut trusts the sender's fingerprint, which is only proven when it
        // came with a matching TLS client certificate. Over plain HTTP any device could claim
        // a favorite's (publicly announced) fingerprint, so ask the user instead.
        val shouldAutoSave = settings.autoSaveReceivedFiles() ||
            (settings.autoSaveFavoriteReceivedFiles() && request.identityVerified &&
                settings.isFavorite(request.info.fingerprint))
        if (shouldAutoSave) {
            decide(IncomingReceiveOptions.forAll(request, settings))
            return
        }
        val listener = listeners.firstOrNull()
        if (listener == null) {
            pendingIncoming?.decide?.invoke(null)
            pendingIncoming = PendingIncoming(request, decide)
            showIncomingRequestNotification(request)
        } else {
            mainHandler.post { listener.onIncomingTransferRequest(request, decide) }
        }
    }

    override fun onIncomingSessionPrepared(sessionId: String, request: IncomingTransferManager.PrepareUploadRequest) {
        if (serviceDestroyed) return
        val sequence = sessionSequence.incrementAndGet()
        val startedAtMillis = System.currentTimeMillis()
        beginScreenAwakeSession(sessionId)
        val files = LinkedHashMap<String, ActiveTransferFile>()
        request.files.forEach { (fileId, file) ->
            files[fileId] = ActiveTransferFile(
                sessionId = sessionId,
                fileId = fileId,
                fileName = file.fileName,
                receivedBytes = 0L,
                totalBytes = file.size,
                status = ActiveTransferFile.Status.WAITING,
                sessionSequence = sequence,
                sessionStartedAtMillis = startedAtMillis,
                direction = ActiveTransferFile.Direction.INCOMING,
                mimeType = file.fileType,
                peerAlias = request.info.alias
            )
        }
        synchronized(incomingFiles) {
            incomingFiles[sessionId] = files
            incomingProgressGates[sessionId] = ProgressGate()
        }
        notifyListeners { it.onIncomingSessionPrepared(sessionId, request) }
    }

    override fun onFileReceiveProgress(sessionId: String, fileId: String, fileName: String, received: Long, total: Long) {
        if (serviceDestroyed || cancellationRequested) return
        val (state, aggregate, gate) = synchronized(incomingFiles) {
            val files = incomingFiles[sessionId] ?: return
            val previous = files[fileId]?.takeIf { it.isActive } ?: return
            val updated = previous.copy(receivedBytes = received, totalBytes = total, status = ActiveTransferFile.Status.TRANSFERRING)
                .also { files[fileId] = it }
            val sessionAggregate = files.values.sumOf { it.receivedBytes } to files.values.sumOf { it.totalBytes }
            Triple(updated, sessionAggregate, incomingProgressGates.getOrPut(sessionId) { ProgressGate() })
        }
        hasActiveTransfer = true
        if (gate.shouldDispatch(aggregate.first, aggregate.second)) {
            notifyListeners { it.onFileReceiveProgress(state) }
        }
        refreshNotificationState(fallbackTitle = text(R.string.notification_receiving_files), force = false)
    }

    override fun onFileReceiveCancelled(sessionId: String, fileId: String, fileName: String, sessionComplete: Boolean) {
        onIncomingFileStopped(sessionId, fileId, fileName, sessionComplete, ActiveTransferFile.Status.CANCELLED)
    }

    override fun onFileReceiveFailed(sessionId: String, fileId: String, fileName: String, sessionComplete: Boolean) {
        onIncomingFileStopped(sessionId, fileId, fileName, sessionComplete, ActiveTransferFile.Status.FAILED)
    }

    private fun onIncomingFileStopped(
        sessionId: String,
        fileId: String,
        fileName: String,
        sessionComplete: Boolean,
        status: ActiveTransferFile.Status
    ) {
        if (serviceDestroyed) return
        val state = synchronized(incomingFiles) {
            val files = incomingFiles[sessionId] ?: return
            val previous = files[fileId] ?: return
            previous.copy(status = status).also { files[fileId] = it }
        }
        if (status == ActiveTransferFile.Status.FAILED) {
            lastTransferMessage = text(R.string.download_failed, fileName)
            notifyListeners { it.onFileReceiveFailed(state) }
        } else {
            lastTransferMessage = text(R.string.download_cancelled, fileName)
            notifyListeners { it.onFileReceiveCancelled(state, sessionComplete) }
        }
        if (sessionComplete) {
            endScreenAwakeSession(sessionId)
            finishIncomingSession(sessionId, status)
            synchronized(incomingFiles) { incomingProgressGates.remove(sessionId) }
            notifyListeners { it.onIncomingSessionCompleted(sessionId) }
            networkRebind.resume()
            if (!hasActiveTransfer && !cancellationRequested) {
                clearTransferNotification()
            } else if (hasActiveTransfer && !cancellationRequested) {
                refreshNotificationState(force = true)
            }
        }
    }

    override fun onFileReceived(sessionId: String, fileId: String, file: ReceivedFile, sessionComplete: Boolean, senderAlias: String) {
        if (serviceDestroyed || cancellationRequested) return
        synchronized(incomingFiles) {
            incomingFiles[sessionId]?.get(fileId)?.let { existing ->
                val resolvedSize = if (file.size >= 0L) file.size else existing.totalBytes
                incomingFiles[sessionId]?.set(
                    fileId,
                    existing.copy(
                        fileName = file.displayName,
                        receivedBytes = resolvedSize,
                        totalBytes = resolvedSize,
                        status = ActiveTransferFile.Status.COMPLETED,
                        uri = file.uri,
                        mimeType = file.mimeType
                    )
                )
            }
        }
        if (settings.saveReceiveHistory()) receiveHistory.add(file, senderAlias)
        lastTransferMessage = text(R.string.download_completed, file.displayName)
        notifyListeners { it.onFileReceived(sessionId, fileId, file, sessionComplete) }
        if (sessionComplete) {
            endScreenAwakeSession(sessionId)
            finishIncomingSession(sessionId, ActiveTransferFile.Status.COMPLETED)
            synchronized(incomingFiles) { incomingProgressGates.remove(sessionId) }
            notifyListeners { it.onIncomingSessionCompleted(sessionId) }
            networkRebind.resume()
            if (!hasActiveTransfer) clearTransferNotification() else refreshNotificationState(force = true)
        }
    }

    private fun finishOutgoingSession(sessionId: String, status: ActiveTransferFile.Status, errorMessage: String? = null) {
        val updated = synchronized(outgoingFiles) {
            outgoingSessionsInProgress.remove(sessionId)
            val finalized = finalizeOutgoingSessions(outgoingFiles, setOf(sessionId), status)
            if (errorMessage != null) {
                outgoingFiles[sessionId]?.let { queue ->
                    queue.entries.forEach { (id, file) ->
                        queue[id] = file.copy(errorMessage = errorMessage)
                    }
                }
            }
            archiveFinishedSession(outgoingFiles[sessionId])
            finalized
        }
        updated.forEach { state -> notifyListeners { it.onFileSendProgress(state) } }
        notifyListeners { it.onOutgoingSessionCompleted(sessionId) }
    }

    private fun finishIncomingSession(sessionId: String, status: ActiveTransferFile.Status) {
        val updated = synchronized(incomingFiles) {
            incomingFiles[sessionId]?.values?.mapNotNull { file ->
                if (!file.isActive) return@mapNotNull null
                file.copy(
                    receivedBytes = if (status == ActiveTransferFile.Status.COMPLETED) file.totalBytes else file.receivedBytes,
                    status = status
                ).also { incomingFiles[sessionId]?.set(file.fileId, it) }
            }.orEmpty().also { archiveFinishedSession(incomingFiles[sessionId]) }
        }
        updated.forEach { state -> notifyListeners { it.onFileReceiveProgress(state) } }
        hasActiveTransfer = hasActiveTransferEntries()
    }

    private fun hasActiveTransferEntries(): Boolean {
        val incomingActive = synchronized(incomingFiles) {
            incomingFiles.values.any { files -> files.values.any(ActiveTransferFile::isActive) }
        }
        val outgoingActive = synchronized(outgoingFiles) {
            outgoingFiles.values.any { files -> files.values.any(ActiveTransferFile::isActive) }
        }
        return incomingActive || outgoingActive
    }

    private fun clearTransferHistory() {
        synchronized(incomingFiles) {
            incomingFiles.clear()
            incomingProgressGates.clear()
        }
        synchronized(outgoingFiles) {
            outgoingFiles.clear()
            outgoingSessionsInProgress.clear()
            outgoingTargets.clear()
            outgoingSessionLeases.clear()
        }
        synchronized(multiRecipientLock) {
            multiRecipientStatuses.clear()
            multiRecipientTokens.clear()
            multiRecipientActivePayloads.clear()
        }
        SendResourceStore.releaseAllLeases(this)
    }

    /** Activity callbacks must always run on the main thread because they update Views. */
    private fun notifyListeners(callback: (Listener) -> Unit) {
        val snapshot = synchronized(listenerLock) { listeners.toList() }
        mainHandler.post { snapshot.forEach(callback) }
    }

    private fun refreshNotificationState(fallbackTitle: String? = null, force: Boolean) {
        if (serviceDestroyed || cancellationRequested) return
        val summary = aggregateActiveProgress() ?: return
        val title = when {
            summary.activeIncomingSessions > 0 && summary.activeOutgoingSessions > 0 -> text(R.string.transfer_center_active)
            summary.activeOutgoingSessions > 1 -> text(R.string.notification_uploading_multiple, summary.activeOutgoingSessions)
            summary.activeOutgoingSessions == 1 -> fallbackTitle ?: text(R.string.notification_uploading)
            else -> fallbackTitle ?: text(R.string.notification_receiving_files)
        }
        if (!force && !notificationProgressGate.shouldDispatch(summary.transferredBytes, summary.totalBytes)) return
        activeNotificationTitle = title
        activeNotificationProgress = if (summary.totalBytes > 0L) {
            ((summary.transferredBytes * 100L) / summary.totalBytes).toInt().coerceIn(0, 100)
        } else 0
        updateTransferMetrics(summary.transferredBytes, summary.totalBytes)
        notifyProgress()
    }

    private fun aggregateActiveProgress(): ActiveProgressSummary? {
        var transferred = 0L
        var total = 0L
        var activeIncoming = 0
        var activeOutgoing = 0
        synchronized(incomingFiles) {
            incomingFiles.values.forEach { sessionFiles ->
                val files = sessionFiles.values
                if (files.any(ActiveTransferFile::isActive)) {
                    activeIncoming++
                    transferred += files.sumOf { it.receivedBytes.coerceAtLeast(0L) }
                    total += files.sumOf { it.totalBytes.coerceAtLeast(0L) }
                }
            }
        }
        synchronized(outgoingFiles) {
            outgoingFiles.values.forEach { sessionFiles ->
                val files = sessionFiles.values
                if (files.any(ActiveTransferFile::isActive)) {
                    activeOutgoing++
                    transferred += files.sumOf { it.receivedBytes.coerceAtLeast(0L) }
                    total += files.sumOf { it.totalBytes.coerceAtLeast(0L) }
                }
            }
        }
        if (activeIncoming == 0 && activeOutgoing == 0) return null
        return ActiveProgressSummary(transferred, total, activeIncoming, activeOutgoing)
    }

    private fun resetTransferMetrics() {
        synchronized(progressLock) {
            activeTransferredBytes = 0L
            activeTotalBytes = -1L
            progressStartedAt = 0L
            transferSpeedBytesPerSecond = 0L
        }
        notificationProgressGate.reset()
    }

    private fun updateTransferMetrics(transferred: Long, total: Long) {
        synchronized(progressLock) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (progressStartedAt == 0L || total != activeTotalBytes || transferred < activeTransferredBytes) {
                progressStartedAt = now
                transferSpeedBytesPerSecond = 0L
            }
            activeTransferredBytes = transferred
            activeTotalBytes = total
            val elapsed = now - progressStartedAt
            if (elapsed >= METRICS_MIN_SAMPLE_MS && transferred > 0L) {
                transferSpeedBytesPerSecond = transferred * 1000L / elapsed
            }
        }
    }

    private fun resolveIncoming(accepted: Boolean) {
        val pending = pendingIncoming ?: return
        resolveIncoming(if (accepted) IncomingReceiveOptions.forAll(pending.request, settings) else null)
    }

    private fun resolveIncoming(options: IncomingReceiveOptions?) {
        val pending = pendingIncoming ?: return
        pendingIncoming = null
        notificationManager().cancel(INCOMING_NOTIFICATION_ID)
        pending.decide(options)
    }

    private fun showIncomingRequestNotification(request: IncomingTransferManager.PrepareUploadRequest) {
        val message = request.messageText()
        val files = message ?: request.files.values.joinToString(", ") { it.fileName }
        val notification = NotificationCompat.Builder(this, CHANNEL_INCOMING)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(text(if (message == null) R.string.notification_incoming_title else R.string.incoming_message_title, request.info.alias))
            .setContentText(files)
            .setContentIntent(openAppIntent())
            .setOngoing(true)
            .setAutoCancel(false)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .addAction(0, text(R.string.incoming_request_accept), acceptIncomingIntent())
            .addAction(0, text(R.string.incoming_request_reject), rejectIncomingIntent())
            .build()
        notificationManager().notify(INCOMING_NOTIFICATION_ID, notification)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Match the normal LocalSend lifecycle: swiping the app task away is
        // an explicit request to stop accepting or sending files.
        resolveIncoming(false)
        cancelCurrent(stopService = true)
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        serviceDestroyed = true
        discoveryLifecycle.close()
        stopListeningForNetworkChanges()
        uploadClient.close()
        TransferServiceState.markRunning(false)
        resolveIncoming(false)
        endAllScreenAwakeSessions()
        cancellationExecutor.shutdownNow()
        networkExecutor.shutdownNow()
        mainHandler.removeCallbacks(expireTransferHistory)
        clearTransferHistory()
        historyWorker.execute { transferHistory.close() }
        if (::receiveHistory.isInitialized) receiveHistory.close()
        stopForegroundAndRemoveNotification()
        notificationManager().cancel(NOTIFICATION_ID)
        notificationManager().cancel(PROGRESS_NOTIFICATION_ID)
        notificationManager().cancel(INCOMING_NOTIFICATION_ID)
        super.onDestroy()
    }

    private fun refreshLanguage() {
        notificationGeneration++
        createNotificationChannels()
        if (hasActiveTransfer) {
            // Progress callbacks will supply the next detailed title in the new language.
            activeNotificationTitle = text(R.string.notification_service_title)
            notifyProgress()
        } else {
            startForeground(NOTIFICATION_ID, baseNotification())
        }
        pendingIncoming?.let { showIncomingRequestNotification(it.request) }
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = notificationManager()
            manager.createNotificationChannel(NotificationChannel(
                CHANNEL_TRANSFER, text(R.string.notification_channel_transfer), NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = text(R.string.notification_channel_transfer_description)
                setSound(null, null)
                enableVibration(false)
            })
            manager.createNotificationChannel(NotificationChannel(
                CHANNEL_INCOMING, text(R.string.notification_channel_incoming), NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = text(R.string.notification_channel_incoming_description)
            })
        }
    }

    private fun baseNotification(): Notification = NotificationCompat.Builder(this, CHANNEL_TRANSFER)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(text(R.string.notification_service_title))
        .setContentText(text(R.string.notification_service_text))
        .setContentIntent(openAppIntent())
        .setOngoing(true)
        .setProgress(0, 0, false)
        .setOnlyAlertOnce(true)
        .setPriority(NotificationCompat.PRIORITY_LOW)
        .build()

    private fun notifyProgress() {
        val generation = notificationGeneration
        val title = activeNotificationTitle ?: text(R.string.notification_service_title)
        val progress = activeNotificationProgress
        val transferred = activeTransferredBytes
        val total = activeTotalBytes
        val speed = transferSpeedBytesPerSecond
        mainHandler.post {
            if (generation != notificationGeneration || !hasActiveTransfer) return@post
            val firstLine = if (total > 0L) {
                "${progress}% (${formatBytes(transferred)}/${formatBytes(total)})"
            } else {
                "${progress}% (${formatBytes(transferred)})"
            }
            val secondLine = if (speed > 0L && total >= transferred) {
                val remaining = (total - transferred) / speed
                text(R.string.notification_eta_speed, formatDuration(remaining), formatBytes(speed))
            } else {
                text(R.string.notification_eta_speed, "--:--", formatBytes(speed))
            }
            val builder = NotificationCompat.Builder(this, CHANNEL_TRANSFER)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(title)
                .setContentText(firstLine)
                .setSubText(secondLine)
                .setContentIntent(openAppIntent())
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .addAction(0, text(R.string.cancel_transfer), cancelIntent())
                .setStyle(NotificationCompat.BigTextStyle().bigText("$firstLine\n$secondLine"))
                .setProgress(100, progress, false)
            startForeground(NOTIFICATION_ID, builder.build())
        }
    }

    private fun formatBytes(bytes: Long): String = when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> "%.1f KB".format(bytes / 1024.0)
        bytes < 1024L * 1024L * 1024L -> "%.1f MB".format(bytes / (1024.0 * 1024.0))
        else -> "%.1f GB".format(bytes / (1024.0 * 1024.0 * 1024.0))
    }

    private fun formatDuration(seconds: Long): String {
        val minutes = seconds / 60L
        val remainingSeconds = seconds % 60L
        return "%d:%02d".format(minutes, remainingSeconds)
    }

    private fun clearTransferNotification() {
        val generation = ++notificationGeneration
        mainHandler.post {
            if (generation != notificationGeneration || serviceDestroyed || hasActiveTransferEntries()) return@post
            notificationManager().cancel(NOTIFICATION_ID)
            notificationManager().cancel(PROGRESS_NOTIFICATION_ID)
            // Return the foreground service to its idle notification after the
            // transfer progress has been removed.
            startForeground(NOTIFICATION_ID, baseNotification())
        }
    }

    private fun removeNotificationsAndStopForeground() {
        notificationManager().cancel(NOTIFICATION_ID)
        notificationManager().cancel(PROGRESS_NOTIFICATION_ID)
        notificationManager().cancel(INCOMING_NOTIFICATION_ID)
        stopForegroundAndRemoveNotification()
    }

    @Suppress("DEPRECATION")
    private fun stopForegroundAndRemoveNotification() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            stopForeground(true)
        }
    }

    private fun beginScreenAwakeSession(sessionId: String) {
        synchronized(screenAwakeLock) {
            activeScreenAwakeSessions += sessionId
            updateScreenAwakeLockLocked()
        }
    }

    private fun endScreenAwakeSession(sessionId: String) {
        synchronized(screenAwakeLock) {
            activeScreenAwakeSessions -= sessionId
            updateScreenAwakeLockLocked()
        }
    }

    private fun endAllScreenAwakeSessions() {
        synchronized(screenAwakeLock) {
            activeScreenAwakeSessions.clear()
            updateScreenAwakeLockLocked()
        }
    }

    private fun updateScreenAwakeLock() {
        synchronized(screenAwakeLock) {
            updateScreenAwakeLockLocked()
        }
    }

    @Suppress("DEPRECATION", "WakelockTimeout")
    private fun updateScreenAwakeLockLocked() {
        val shouldHold = settings.keepScreenAwakeDuringTransfer() && activeScreenAwakeSessions.isNotEmpty()
        if (shouldHold && wakeLock?.isHeld != true) {
            val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = powerManager.newWakeLock(
                PowerManager.SCREEN_DIM_WAKE_LOCK,
                "$packageName:transfer-screen-awake"
            ).apply {
                setReferenceCounted(false)
                acquire()
            }
        } else if (!shouldHold) {
            wakeLock?.let { lock ->
                if (lock.isHeld) lock.release()
            }
            wakeLock = null
        }
    }

    @Suppress("DEPRECATION")
    private fun notificationManager(): NotificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun openAppIntent(): PendingIntent = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), pendingIntentFlags())
    private fun cancelIntent(): PendingIntent = PendingIntent.getService(this, 1, Intent(this, TransferService::class.java).setAction(ACTION_CANCEL), pendingIntentFlags())
    private fun acceptIncomingIntent(): PendingIntent = PendingIntent.getService(this, 2, Intent(this, TransferService::class.java).setAction(ACTION_ACCEPT_INCOMING), pendingIntentFlags())
    private fun rejectIncomingIntent(): PendingIntent = PendingIntent.getService(this, 3, Intent(this, TransferService::class.java).setAction(ACTION_REJECT_INCOMING), pendingIntentFlags())
    private fun pendingIntentFlags(): Int = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0

    companion object {
        const val ACTION_CANCEL = "io.github.mouse233.localsendkotlin.CANCEL_TRANSFER"
        const val ACTION_RELOAD_SETTINGS = "io.github.mouse233.localsendkotlin.RELOAD_SETTINGS"
        const val ACTION_REFRESH_LANGUAGE = "io.github.mouse233.localsendkotlin.REFRESH_LANGUAGE"
        internal const val ACTION_REFRESH_TRANSFER_HISTORY = "io.github.mouse233.localsendkotlin.REFRESH_TRANSFER_HISTORY"
        const val ACTION_REFRESH_SCREEN_AWAKE = "io.github.mouse233.localsendkotlin.REFRESH_SCREEN_AWAKE"
        const val ACTION_STOP_SERVICE = "io.github.mouse233.localsendkotlin.STOP_SERVICE"
        private const val ACTION_ACCEPT_INCOMING = "io.github.mouse233.localsendkotlin.ACCEPT_INCOMING"
        private const val ACTION_REJECT_INCOMING = "io.github.mouse233.localsendkotlin.REJECT_INCOMING"
        private const val CHANNEL_TRANSFER = "transfer_progress"
        private const val CHANNEL_INCOMING = "incoming_request"
        private const val NOTIFICATION_ID = 53317
        private const val PROGRESS_NOTIFICATION_ID = 53319
        private const val INCOMING_NOTIFICATION_ID = 53318
        private const val PROGRESS_INTERVAL_MS = 200L
        private const val METRICS_MIN_SAMPLE_MS = 500L
        private const val CANCEL_SHUTDOWN_DELAY_MS = 1500L
        // A new network gets its addresses shortly after it connects.
        private const val NETWORK_SETTLE_DELAY_MS = 2_000L
        private const val TAG = "TransferService"
        // Same worker across service instances so the old listener releases the port before the next bind.
        private val discoveryWorker = Executors.newSingleThreadExecutor()
        // An orderly stop must finish queued history writes before a new instance reads them.
        private val historyWorker = Executors.newSingleThreadExecutor()

        // Serialize opt-out with the previous service's final writes and the next restore.
        internal fun clearHistoryWhileStopped(context: Context, onFailure: () -> Unit) {
            val app = context.applicationContext
            historyWorker.execute {
                runCatching { TransferHistoryStore(app).use { it.clear() } }.onFailure {
                    Log.w(HISTORY_LOG_TAG, "Could not clear transfer history", it)
                    onFailure()
                }
            }
        }

        private const val HISTORY_LOG_TAG = "TransferHistory"
        private val verifiedHttpsFingerprints = VerifiedHttpsFingerprints()
    }

    private val progressLock = Any()

    private data class PendingIncoming(
        val request: IncomingTransferManager.PrepareUploadRequest,
        val decide: (IncomingReceiveOptions?) -> Unit
    )

    private data class OutgoingPayloadKey(
        val uriStrings: List<String>,
        val messageText: String?
    )

    private data class OutgoingTarget(
        val uris: List<Uri>,
        val device: RemoteDevice,
        val messageText: String?
    )

    private data class ActiveProgressSummary(
        val transferredBytes: Long,
        val totalBytes: Long,
        val activeIncomingSessions: Int,
        val activeOutgoingSessions: Int
    )

    /**
     * Progress arrives once per 32KB chunk. Do not enqueue every chunk on the
     * main looper or synchronously update NotificationManager: large files can
     * otherwise starve Activity rendering and cause an ANR.
     */
    private class ProgressGate {
        private var lastDispatchAt = 0L
        private var lastDispatchPercent = -1

        @Synchronized
        fun shouldDispatch(received: Long, total: Long): Boolean {
            val now = android.os.SystemClock.elapsedRealtime()
            val percent = if (total > 0L) ((received * 100L) / total).toInt().coerceIn(0, 100) else -1
            val due = now - lastDispatchAt >= PROGRESS_INTERVAL_MS
            val changedEnough = percent >= 0 && percent != lastDispatchPercent
            return if (due || changedEnough || (total > 0L && received >= total)) {
                lastDispatchAt = now
                lastDispatchPercent = percent
                true
            } else {
                false
            }
        }

        @Synchronized
        fun reset() {
            lastDispatchAt = 0L
            lastDispatchPercent = -1
        }
    }
}
