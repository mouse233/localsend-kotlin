package io.github.mouse233.localsendkotlin.transfer

import android.content.Context
import android.net.Uri
import android.util.Log
import io.github.mouse233.localsendkotlin.model.DeviceInfo
import io.github.mouse233.localsendkotlin.model.ReceivedFile
import io.github.mouse233.localsendkotlin.settings.AppSettings
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Stores incoming LocalSend uploads without buffering entire files in memory. */
class IncomingTransferManager(
    context: Context,
    private val onTransferRequested: (PrepareUploadRequest, (IncomingReceiveOptions?) -> Unit) -> Unit,
    private val onSessionPrepared: (String, PrepareUploadRequest) -> Unit,
    private val onTransferCancelRequested: (DeviceInfo, String, String) -> Unit,
    private val onFileProgress: (String, String, String, Long, Long) -> Unit,
    private val onFileReceiveCancelled: (String, String, String, Boolean) -> Unit,
    private val onFileReceived: (sessionId: String, fileId: String, file: ReceivedFile, sessionComplete: Boolean, senderAlias: String) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val fileStore = IncomingFileStore(context)
    private val settings = AppSettings(context)
    private val sessions = ConcurrentHashMap<String, Session>()
    // Use the map keys as a set; ConcurrentHashMap.newKeySet() requires API 24.
    private val cancelledSessions = ConcurrentHashMap<String, Boolean>()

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
        val decisionLatch = CountDownLatch(1)
        val decisionReceived = AtomicBoolean(false)
        val optionsReference = AtomicReference<IncomingReceiveOptions?>(null)
        onTransferRequested(request) { options ->
            if (decisionReceived.compareAndSet(false, true)) {
                optionsReference.set(options)
                decisionLatch.countDown()
            }
        }
        if (!decisionLatch.await(DECISION_TIMEOUT_SECONDS, TimeUnit.SECONDS)) return null
        val options = optionsReference.get() ?: return null
        val selectedFiles = options.selectedFiles(request)
        if (selectedFiles.isEmpty()) return null

        // LocalSend messages are represented by one text item whose content
        // is carried in the optional preview field. They are acknowledged at
        // prepare time and must never create a .txt destination file.
        if (request.messageText() != null) {
            return PrepareUploadResponse("", emptyMap())
        }

        val sessionId = UUID.randomUUID().toString()
        val effectiveFiles = selectedFiles.mapValues { (fileId, file) ->
            file.copy(fileName = options.displayName(fileId, file.fileName))
        }
        // Destinations are created on the first upload request for each file, not here:
        // a sender that never uploads must not leave empty files in the user's folders.
        val targets = effectiveFiles.mapValues { (_, file) -> Target(UUID.randomUUID().toString(), file) }
        sessions[sessionId] = Session(
            targets,
            request.info,
            remoteAddress,
            options.receiveDirectoryUri,
            options.saveMediaToGallery,
            lastActivityMillis = clock()
        )
        activeSessionId = sessionId
        onSessionPrepared(sessionId, request.copy(files = effectiveFiles))
        return PrepareUploadResponse(sessionId, targets.mapValues { it.value.token })
    }

    fun write(
        sessionId: String,
        fileId: String,
        token: String,
        input: InputStream,
        contentLength: Long?,
        isChunked: Boolean
    ): WriteResult {
        val session = sessions[sessionId]
        val target = session?.files?.get(fileId)
            ?: return if (cancelledSessions.remove(sessionId) == true) WriteResult.CANCELLED else WriteResult.REJECTED
        if (target.token != token || contentLength != null && contentLength != target.file.size) return WriteResult.REJECTED
        if (target.completed || target.cancelled) return WriteResult.REJECTED
        // Two requests for the same file would truncate and interleave one destination.
        if (!target.writing.compareAndSet(false, true)) return WriteResult.REJECTED
        try {
            session.lastActivityMillis = clock()
            return writeTarget(sessionId, fileId, session, target, input, isChunked)
        } finally {
            session.lastActivityMillis = clock()
            target.writing.set(false)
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
        if (!isSessionActive(sessionId, fileId, target)) return discardAsCancelled(sessionId, target)
        val destination = try {
            fileStore.create(
                target.file.fileName,
                target.file.fileType,
                target.file.size,
                session.receiveDirectoryUri,
                session.saveMediaToGallery
            )
        } catch (exception: Exception) {
            Log.w(TAG, "Unable to create destination for ${target.file.fileName}", exception)
            return discardAsCancelled(sessionId, target)
        }
        target.destination = destination
        val digest = MessageDigest.getInstance("SHA-256")
        val source = if (isChunked) ChunkedInputStream(input) else input
        try {
            fileStore.withOutput(destination) { output ->
                val buffer = ByteArray(BUFFER_SIZE)
                var received = 0L
                if (isChunked) {
                    // Chunked bodies have no Content-Length. Read through the terminal chunk.
                    while (true) {
                        if (!isSessionActive(sessionId, fileId, target)) return discardAsCancelled(sessionId, target)
                        val count = source.read(buffer)
                        if (count < 0) break
                        if (received + count > target.file.size) {
                            fileStore.discard(destination)
                            return WriteResult.REJECTED
                        }
                        output.write(buffer, 0, count)
                        digest.update(buffer, 0, count)
                        received += count
                        session.lastActivityMillis = clock()
                        onFileProgress(sessionId, fileId, target.file.fileName, received, target.file.size)
                    }
                } else {
                    // A keep-alive HTTP connection does not close after the request body.
                    // For a Content-Length request, stop exactly at the declared file size.
                    while (received < target.file.size) {
                        if (!isSessionActive(sessionId, fileId, target)) return discardAsCancelled(sessionId, target)
                        val count = source.read(buffer, 0, minOf(buffer.size.toLong(), target.file.size - received).toInt())
                        if (count < 0) {
                            return discardAsCancelled(sessionId, target)
                        }
                        output.write(buffer, 0, count)
                        digest.update(buffer, 0, count)
                        received += count
                        session.lastActivityMillis = clock()
                        onFileProgress(sessionId, fileId, target.file.fileName, received, target.file.size)
                    }
                }
                if (received != target.file.size) {
                    fileStore.discard(destination)
                    return WriteResult.REJECTED
                }
            }
        } catch (_: Exception) {
            return discardAsCancelled(sessionId, target)
        }
        if (!isSessionActive(sessionId, fileId, target)) return discardAsCancelled(sessionId, target)
        if (settings.verifyReceivedChecksums() && target.file.sha256 != null && !target.file.sha256.equals(digest.digest().joinToString("") { "%02x".format(it) }, true)) {
            fileStore.discard(destination); return WriteResult.REJECTED
        }
        fileStore.complete(destination)
        target.completed = true
        val sessionComplete = sessions[sessionId]?.files?.values?.all { it.completed || it.cancelled } == true
        if (sessionComplete) sessions.remove(sessionId)
        if (sessionComplete && activeSessionId == sessionId) activeSessionId = null
        onFileReceived(sessionId, fileId, destination.file, sessionComplete, session.info.alias)
        return WriteResult.COMPLETED
    }

    fun cancel(sessionId: String) {
        cancelledSessions[sessionId] = true
        sessions.remove(sessionId)?.let { abandonSession(sessionId, it) }
    }

    fun cancelFile(sessionId: String, fileId: String): Boolean {
        val target = sessions[sessionId]?.files?.get(fileId) ?: return false
        if (target.completed || target.cancelled) return false
        target.cancelled = true
        discardDestination(target)
        val sessionComplete = sessions[sessionId]?.files?.values?.all { it.completed || it.cancelled } == true
        onFileReceiveCancelled(sessionId, fileId, target.file.fileName, sessionComplete)
        if (sessionComplete) {
            sessions.remove(sessionId)
            if (activeSessionId == sessionId) activeSessionId = null
        }
        return true
    }

    fun cancelCurrent(): Boolean = activeSessionId?.let(::cancelSession) == true

    fun cancelSession(sessionId: String): Boolean {
        // containsKey, not `in sessions.keys`: ConcurrentHashMap.keySet() returns KeySetView (API 24+).
        if (!sessions.containsKey(sessionId)) return false
        if (cancelledSessions.putIfAbsent(sessionId, true) != null) return false
        val session = sessions.remove(sessionId) ?: return false
        abandonSession(sessionId, session)
        onTransferCancelRequested(session.info, session.remoteAddress, sessionId)
        return true
    }

    /** Stops the idle sweeper and discards every unfinished session, e.g. when the server stops. */
    fun close() {
        idleSweeper.shutdownNow()
        for (sessionId in sessions.entries.map { it.key }) {
            sessions.remove(sessionId)?.let { abandonSession(sessionId, it) }
        }
    }

    private fun expireIdleSessions() {
        try {
            val now = clock()
            // Iterate a snapshot: ConcurrentHashMap.forEach(BiConsumer) requires API 24.
            for ((sessionId, session) in sessions.entries.toList()) {
                val writing = session.files.values.any { it.writing.get() }
                if (!isIdleExpired(session.lastActivityMillis, now, writing, SESSION_IDLE_TIMEOUT_MS)) continue
                // remove(key, value) so a session that changed meanwhile is left alone.
                if (sessions.remove(sessionId, session)) {
                    Log.i(TAG, "Expiring idle incoming session $sessionId")
                    abandonSession(sessionId, session)
                }
            }
        } catch (exception: Exception) {
            // An exception would cancel all later runs of a scheduled task.
            Log.w(TAG, "Idle session sweep failed", exception)
        }
    }

    /** Marks unfinished files cancelled and removes their partial output. The session must already be removed. */
    private fun abandonSession(sessionId: String, session: Session) {
        session.files.values.filterNot { it.completed || it.cancelled }.forEach {
            it.cancelled = true
            discardDestination(it)
            onFileReceiveCancelled(sessionId, it.file.id, it.file.fileName, true)
        }
        if (activeSessionId == sessionId) activeSessionId = null
    }

    private fun discardDestination(target: Target) {
        target.destination?.let(fileStore::discard)
    }

    private fun isSessionActive(sessionId: String, fileId: String, target: Target): Boolean =
        sessions[sessionId]?.files?.get(fileId) === target && !target.cancelled

    private fun discardAsCancelled(sessionId: String, target: Target): WriteResult {
        discardDestination(target)
        cancelledSessions.remove(sessionId)
        target.cancelled = true
        onFileReceiveCancelled(sessionId, target.file.id, target.file.fileName, false)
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
    data class PrepareUploadResponse(val sessionId: String, val files: Map<String, String>)
    enum class WriteResult { COMPLETED, CANCELLED, REJECTED }
    @Volatile private var activeSessionId: String? = null
    private class Session(
        val files: Map<String, Target>,
        val info: DeviceInfo,
        val remoteAddress: String,
        val receiveDirectoryUri: Uri?,
        val saveMediaToGallery: Boolean,
        @Volatile var lastActivityMillis: Long
    )
    private class Target(val token: String, val file: IncomingFile) {
        /** Created by the first upload request for this file. */
        @Volatile var destination: IncomingFileStore.Destination? = null
        @Volatile var completed: Boolean = false
        @Volatile var cancelled: Boolean = false
        val writing = AtomicBoolean(false)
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
