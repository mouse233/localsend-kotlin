package io.github.mouse233.localsendkotlin.transfer

import android.content.Context
import android.net.Uri
import android.util.Log
import io.github.mouse233.localsendkotlin.model.DeviceInfo
import io.github.mouse233.localsendkotlin.model.ReceivedFile
import io.github.mouse233.localsendkotlin.settings.AppSettings
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import kotlinx.serialization.Serializable

/** Where one incoming file is written. Lets the session logic run in JVM tests without Android storage. */
internal interface IncomingFileSink {
    fun openOutput(): OutputStream
    /** Best-effort removal of partial output; must not throw. */
    fun discard()
    val file: ReceivedFile
    /** Publishes the finished file. */
    fun complete()
}

internal fun interface IncomingFileSinkFactory {
    fun create(file: IncomingTransferManager.IncomingFile, receiveDirectoryUri: Uri?, saveMediaToGallery: Boolean): IncomingFileSink
}

/** Stores incoming LocalSend uploads without buffering entire files in memory. */
class IncomingTransferManager internal constructor(
    private val sinks: IncomingFileSinkFactory,
    private val verifyChecksums: () -> Boolean,
    private val onTransferRequested: (PrepareUploadRequest, (IncomingReceiveOptions?) -> Unit) -> Unit,
    private val onSessionPrepared: (String, PrepareUploadRequest) -> Unit,
    private val onTransferCancelRequested: (DeviceInfo, String, String) -> Unit,
    private val onFileProgress: (String, String, String, Long, Long) -> Unit,
    private val onFileReceiveCancelled: (String, String, String, Boolean) -> Unit,
    private val onFileReceiveFailed: (String, String, String, Boolean) -> Unit,
    private val onFileReceived: (sessionId: String, fileId: String, file: ReceivedFile, sessionComplete: Boolean, senderAlias: String) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis
) {
    constructor(
        context: Context,
        onTransferRequested: (PrepareUploadRequest, (IncomingReceiveOptions?) -> Unit) -> Unit,
        onSessionPrepared: (String, PrepareUploadRequest) -> Unit,
        onTransferCancelRequested: (DeviceInfo, String, String) -> Unit,
        onFileProgress: (String, String, String, Long, Long) -> Unit,
        onFileReceiveCancelled: (String, String, String, Boolean) -> Unit,
        onFileReceiveFailed: (String, String, String, Boolean) -> Unit,
        onFileReceived: (sessionId: String, fileId: String, file: ReceivedFile, sessionComplete: Boolean, senderAlias: String) -> Unit
    ) : this(
        StoreSinkFactory(IncomingFileStore(context)),
        AppSettings(context)::verifyReceivedChecksums,
        onTransferRequested,
        onSessionPrepared,
        onTransferCancelRequested,
        onFileProgress,
        onFileReceiveCancelled,
        onFileReceiveFailed,
        onFileReceived
    )

    // Serializes lifecycle changes and callback order. Callbacks under this lock must return
    // promptly. Storage and network I/O run outside it.
    private val stateLock = Any()
    private var closed = false
    private var retiring = false
    private val pendingDecisions = HashSet<PendingDecision>()
    private val sessions = LinkedHashMap<String, Session>()
    /**
     * Sessions the peer cancelled, with the time of cancellation, so an upload that arrives
     * afterwards gets "cancelled" rather than "rejected". Pruned by the idle sweep.
     */
    private val cancelledSessions = HashMap<String, Long>()

    /**
     * Accepted sessions whose sender never finishes (it timed out, disconnected, or only
     * sent prepare-upload) would otherwise stay in memory and in the transfer UI forever.
     */
    private val idleSweeper: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "LocalSendIncomingSweeper").apply { isDaemon = true }
    }.also { executor ->
        executor.scheduleWithFixedDelay(::expireIdleSessions, SWEEP_INTERVAL_MS, SWEEP_INTERVAL_MS, TimeUnit.MILLISECONDS)
    }

    fun prepare(request: PrepareUploadRequest, remoteAddress: String): PrepareUploadResponse? {
        val decision = PendingDecision()
        val options = try {
            synchronized(stateLock) {
                if (closed || retiring) return null
                pendingDecisions.add(decision)
                onTransferRequested(request) { options ->
                    synchronized(stateLock) {
                        if (decision in pendingDecisions && decision.ready.count != 0L) {
                            decision.options = options
                            decision.ready.countDown()
                        }
                    }
                }
            }
            if (!decision.ready.await(DECISION_TIMEOUT_SECONDS, TimeUnit.SECONDS)) return null
            decision.options ?: return null
        } finally {
            synchronized(stateLock) { pendingDecisions.remove(decision) }
        }
        val selectedFiles = options.selectedFiles(request)
        if (selectedFiles.isEmpty()) return null

        // LocalSend messages are represented by one text item whose content
        // is carried in the optional preview field. They are acknowledged at
        // prepare time and must never create a .txt destination file.
        if (request.messageText() != null) {
            return synchronized(stateLock) { if (closed || retiring) null else PrepareUploadResponse("", emptyMap()) }
        }

        val sessionId = UUID.randomUUID().toString()
        val effectiveFiles = selectedFiles.mapValues { (fileId, file) ->
            file.copy(fileName = options.displayName(fileId, file.fileName))
        }
        // Destinations are created on the first upload request for each file, not here:
        // a sender that never uploads must not leave empty files in the user's folders.
        val targets = effectiveFiles.mapValues { (_, file) -> Target(UUID.randomUUID().toString(), file) }
        val response = PrepareUploadResponse(sessionId, targets.mapValues { it.value.token })
        synchronized(stateLock) {
            if (closed || retiring) return null
            sessions[sessionId] = Session(
                targets, request.info, remoteAddress, options.receiveDirectoryUri,
                options.saveMediaToGallery, lastActivityMillis = clock()
            )
            onSessionPrepared(sessionId, request.copy(files = effectiveFiles))
        }
        return response
    }

    fun write(
        sessionId: String,
        fileId: String,
        token: String,
        input: InputStream,
        contentLength: Long?,
        isChunked: Boolean
    ): WriteResult {
        val (session, target) = synchronized(stateLock) {
            val session = sessions[sessionId]
                ?: return if (cancelledSessions.remove(sessionId) != null) WriteResult.CANCELLED else WriteResult.REJECTED
            val target = session.files[fileId] ?: return WriteResult.REJECTED
            if (target.token != token || target.state != TargetState.WAITING) return WriteResult.REJECTED
            if (contentLength != null && contentLength != target.file.size) {
                return failTarget(sessionId, session, target)
            }
            target.state = TargetState.WRITING
            session.lastActivityMillis = clock()
            session to target
        }
        try {
            return writeTarget(sessionId, fileId, session, target, input, isChunked)
        } finally {
            synchronized(stateLock) {
                session.lastActivityMillis = clock()
                if (target.state == TargetState.WRITING) {
                    target.state = TargetState.WAITING
                }
            }
        }
    }

    private fun writeTarget(
        sessionId: String,
        fileId: String,
        session: Session,
        target: Target,
        input: InputStream,
        isChunked: Boolean
    ): WriteResult {
        if (target.state == TargetState.CANCELLED) return WriteResult.CANCELLED
        val sink = try {
            sinks.create(target.file, session.receiveDirectoryUri, session.saveMediaToGallery)
        } catch (exception: Exception) {
            Log.w(TAG, "Unable to create destination for ${target.file.fileName}", exception)
            return discardAsCancelled(sessionId, session, target)
        }
        var retained = false
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            val source = if (isChunked) ChunkedInputStream(input) else input
            if (target.state == TargetState.CANCELLED) return WriteResult.CANCELLED
            sink.openOutput().use { output ->
                val buffer = ByteArray(BUFFER_SIZE)
                var received = 0L
                if (isChunked) {
                    // Chunked bodies have no Content-Length. Read through the terminal chunk.
                    while (true) {
                        if (target.state == TargetState.CANCELLED) return WriteResult.CANCELLED
                        val count = source.read(buffer)
                        if (count < 0) break
                        if (received + count > target.file.size) return failTarget(sessionId, session, target)
                        output.write(buffer, 0, count)
                        digest.update(buffer, 0, count)
                        received += count
                        reportProgress(sessionId, fileId, target, received)
                    }
                } else {
                    // A keep-alive HTTP connection does not close after the request body.
                    // For a Content-Length request, stop exactly at the declared file size.
                    while (received < target.file.size) {
                        if (target.state == TargetState.CANCELLED) return WriteResult.CANCELLED
                        val count = source.read(buffer, 0, minOf(buffer.size.toLong(), target.file.size - received).toInt())
                        if (count < 0) return discardAsCancelled(sessionId, session, target)
                        output.write(buffer, 0, count)
                        digest.update(buffer, 0, count)
                        received += count
                        reportProgress(sessionId, fileId, target, received)
                    }
                }
                if (received != target.file.size) return failTarget(sessionId, session, target)
            }
            if (verifyChecksums() && target.file.sha256 != null &&
                !target.file.sha256.equals(digest.digest().joinToString("") { "%02x".format(it) }, ignoreCase = true)
            ) return failTarget(sessionId, session, target)
            if (target.state == TargetState.CANCELLED) return WriteResult.CANCELLED
            sink.complete()
            synchronized(stateLock) {
                // Cancellation can win while the storage provider is publishing the file.
                // Only this writer owns the sink and can discard it once publication returns.
                if (target.state == TargetState.CANCELLED) return WriteResult.CANCELLED
                val file = sink.file
                target.state = TargetState.COMPLETED
                retained = true
                onFileReceived(sessionId, fileId, file, finishIfDone(sessionId, session), session.info.alias)
            }
            return WriteResult.COMPLETED
        } catch (_: Exception) {
            return discardAsCancelled(sessionId, session, target)
        } finally {
            if (!retained) sink.discard()
        }
    }

    private fun reportProgress(sessionId: String, fileId: String, target: Target, received: Long) {
        synchronized(stateLock) {
            if (target.state == TargetState.WRITING) {
                onFileProgress(sessionId, fileId, target.file.fileName, received, target.file.size)
            }
        }
    }

    /** The peer cancelled the session (POST /cancel). */
    fun cancel(sessionId: String) {
        synchronized(stateLock) { cancelPreparedSession(sessionId) }
    }

    fun cancelFile(sessionId: String, fileId: String): Boolean = synchronized(stateLock) {
        val session = sessions[sessionId] ?: return false
        val target = session.files[fileId] ?: return false
        cancelTarget(sessionId, session, target)
    }

    fun cancelCurrent(): Boolean {
        val sessionId = synchronized(stateLock) { sessions.entries.lastOrNull()?.key } ?: return false
        return cancelSession(sessionId)
    }

    /** This device cancelled the session; the peer is told so. */
    fun cancelSession(sessionId: String): Boolean {
        val session = synchronized(stateLock) { cancelPreparedSession(sessionId) } ?: return false
        onTransferCancelRequested(session.info, session.remoteAddress, sessionId)
        return true
    }

    private fun cancelPreparedSession(sessionId: String): Session? {
        val session = sessions[sessionId] ?: return null
        cancelledSessions[sessionId] = clock()
        abandonSession(sessionId, session)
        return session
    }

    // Check the session map and stop admission under the same lock used by prepare().
    // The service's progress snapshot can lag behind a newly accepted session.
    internal fun reserveForRebind(onBusy: () -> Unit): Boolean = synchronized(stateLock) {
        if (sessions.isNotEmpty()) {
            onBusy()
            return false
        }
        retiring = true
        true
    }

    /** Rejects pending decisions and cancels unfinished sessions when the server stops. */
    fun close() {
        synchronized(stateLock) {
            if (closed) return
            closed = true
            pendingDecisions.forEach { it.ready.countDown() }
            pendingDecisions.clear()
            for ((sessionId, session) in sessions.toMap()) abandonSession(sessionId, session)
            cancelledSessions.clear()
        }
        idleSweeper.shutdownNow()
    }

    internal fun expireIdleSessions() {
        try {
            synchronized(stateLock) {
                if (closed) return
                val now = clock()
                for ((sessionId, session) in sessions.toMap()) {
                    val writing = session.files.values.any { it.state == TargetState.WRITING }
                    if (isIdleExpired(session.lastActivityMillis, now, writing, SESSION_IDLE_TIMEOUT_MS)) {
                        abandonSession(sessionId, session)
                    }
                }
                cancelledSessions.entries.removeAll { now - it.value >= SESSION_IDLE_TIMEOUT_MS }
            }
        } catch (exception: Exception) {
            // An exception would cancel all later runs of a scheduled task.
            Log.w(TAG, "Idle session sweep failed", exception)
        }
    }

    private fun abandonSession(sessionId: String, session: Session) {
        session.files.values.forEach { cancelTarget(sessionId, session, it) }
    }

    private fun cancelTarget(sessionId: String, session: Session, target: Target): Boolean {
        if (target.state.isTerminal) return false
        target.state = TargetState.CANCELLED
        onFileReceiveCancelled(sessionId, target.file.id, target.file.fileName, finishIfDone(sessionId, session))
        return true
    }

    /** The token was valid, but this file's size or checksum did not match the offer. */
    private fun failTarget(sessionId: String, session: Session, target: Target): WriteResult =
        synchronized(stateLock) {
            if (target.state == TargetState.CANCELLED) return WriteResult.CANCELLED
            target.state = TargetState.FAILED
            onFileReceiveFailed(sessionId, target.file.id, target.file.fileName, finishIfDone(sessionId, session))
            WriteResult.REJECTED
        }

    private fun finishIfDone(sessionId: String, session: Session): Boolean {
        if (!session.files.values.all { it.state.isTerminal }) return false
        sessions.remove(sessionId)
        return true
    }

    private fun discardAsCancelled(sessionId: String, session: Session, target: Target): WriteResult {
        synchronized(stateLock) { cancelTarget(sessionId, session, target) }
        return WriteResult.CANCELLED
    }

    data class PrepareUploadRequest(
        val info: DeviceInfo,
        val files: Map<String, IncomingFile>,
        /**
         * True only when [info].fingerprint was checked against the sender's TLS client
         * certificate. Over plain HTTP the fingerprint is just a claim in the request body.
         */
        val identityVerified: Boolean = false
    ) {
        fun messageText(): String? {
            if (files.size != 1) return null
            val file = files.values.first()
            if (!file.fileType.equals("text", ignoreCase = true) && !file.fileType.startsWith("text/", ignoreCase = true)) return null
            return file.preview
        }
    }
    data class IncomingFile(val id: String, val fileName: String, val size: Long, val fileType: String, val sha256: String?, val preview: String? = null)
    @Serializable
    data class PrepareUploadResponse(val sessionId: String, val files: Map<String, String>)
    enum class WriteResult { COMPLETED, CANCELLED, REJECTED }
    private class PendingDecision {
        val ready = CountDownLatch(1)
        var options: IncomingReceiveOptions? = null
    }

    private class Session(
        val files: Map<String, Target>,
        val info: DeviceInfo,
        val remoteAddress: String,
        val receiveDirectoryUri: Uri?,
        val saveMediaToGallery: Boolean,
        var lastActivityMillis: Long
    )
    private class Target(val token: String, val file: IncomingFile) {
        @Volatile var state = TargetState.WAITING
    }

    private enum class TargetState(val isTerminal: Boolean) {
        WAITING(false), WRITING(false), COMPLETED(true), CANCELLED(true), FAILED(true)
    }

    /** Production storage: shared Downloads, the chosen SAF directory, or the gallery. */
    private class StoreSinkFactory(private val store: IncomingFileStore) : IncomingFileSinkFactory {
        override fun create(file: IncomingFile, receiveDirectoryUri: Uri?, saveMediaToGallery: Boolean): IncomingFileSink {
            val destination = store.create(file.fileName, file.fileType, file.size, receiveDirectoryUri, saveMediaToGallery)
            return object : IncomingFileSink {
                override fun openOutput(): OutputStream = store.openOutput(destination)
                override fun discard() = store.discard(destination)
                override val file: ReceivedFile = destination.file
                override fun complete() = store.complete(destination)
            }
        }
    }

    companion object {
        private const val TAG = "IncomingTransferManager"
        private const val BUFFER_SIZE = 32 * 1024
        /** Senders must wait longer than this; see UploadClient.PREPARE_RESPONSE_TIMEOUT_SECONDS. */
        internal const val DECISION_TIMEOUT_SECONDS = 60L
        internal const val SESSION_IDLE_TIMEOUT_MS = 5 * 60 * 1000L
        private const val SWEEP_INTERVAL_MS = 30 * 1000L

        /** A session expires only when no file is being written and nothing happened for [timeoutMillis]. */
        internal fun isIdleExpired(lastActivityMillis: Long, nowMillis: Long, anyFileWriting: Boolean, timeoutMillis: Long): Boolean =
            !anyFileWriting && nowMillis - lastActivityMillis >= timeoutMillis
    }
}
