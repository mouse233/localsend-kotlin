package io.github.mouse233.localsendkotlin.transfer

import android.content.Context
import io.github.mouse233.localsendkotlin.model.DeviceInfo
import io.github.mouse233.localsendkotlin.model.ReceivedFile
import io.github.mouse233.localsendkotlin.settings.AppSettings
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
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
    private val onFileReceived: (sessionId: String, fileId: String, file: ReceivedFile, sessionComplete: Boolean, senderAlias: String) -> Unit
) {
    private val fileStore = IncomingFileStore(context)
    private val settings = AppSettings(context)
    private val sessions = ConcurrentHashMap<String, Session>()
    // Use the map keys as a set; ConcurrentHashMap.newKeySet() requires API 24.
    private val cancelledSessions = ConcurrentHashMap<String, Boolean>()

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
        val targets = effectiveFiles.mapValues { (_, file) ->
            val token = UUID.randomUUID().toString()
            Target(token, file, fileStore.create(file.fileName, file.fileType, file.size, options.receiveDirectoryUri, options.saveMediaToGallery))
        }
        sessions[sessionId] = Session(targets, request.info, remoteAddress)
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
        val digest = MessageDigest.getInstance("SHA-256")
        val source = if (isChunked) ChunkedInputStream(input) else input
        try {
            fileStore.withOutput(target.destination) { output ->
                val buffer = ByteArray(BUFFER_SIZE)
                var received = 0L
                if (isChunked) {
                    // Chunked bodies have no Content-Length. Read through the terminal chunk.
                    while (true) {
                        if (!isSessionActive(sessionId, fileId, target)) return discardAsCancelled(sessionId, target)
                        val count = source.read(buffer)
                        if (count < 0) break
                        if (received + count > target.file.size) {
                            fileStore.discard(target.destination)
                            return WriteResult.REJECTED
                        }
                        output.write(buffer, 0, count)
                        digest.update(buffer, 0, count)
                        received += count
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
                        onFileProgress(sessionId, fileId, target.file.fileName, received, target.file.size)
                    }
                }
                if (received != target.file.size) {
                    fileStore.discard(target.destination)
                    return WriteResult.REJECTED
                }
            }
        } catch (_: Exception) {
            return discardAsCancelled(sessionId, target)
        }
        if (!isSessionActive(sessionId, fileId, target)) return discardAsCancelled(sessionId, target)
        if (settings.verifyReceivedChecksums() && target.file.sha256 != null && !target.file.sha256.equals(digest.digest().joinToString("") { "%02x".format(it) }, true)) {
            fileStore.discard(target.destination); return WriteResult.REJECTED
        }
        fileStore.complete(target.destination)
        target.completed = true
        val sessionComplete = sessions[sessionId]?.files?.values?.all { it.completed || it.cancelled } == true
        if (sessionComplete) sessions.remove(sessionId)
        if (sessionComplete && activeSessionId == sessionId) activeSessionId = null
        onFileReceived(sessionId, fileId, target.destination.file, sessionComplete, session.info.alias)
        return WriteResult.COMPLETED
    }

    fun cancel(sessionId: String) {
        cancelledSessions[sessionId] = true
        sessions.remove(sessionId)?.files?.values?.filterNot { it.completed }?.forEach {
            it.cancelled = true
            fileStore.discard(it.destination)
            onFileReceiveCancelled(sessionId, it.file.id, it.file.fileName, true)
        }
        if (activeSessionId == sessionId) activeSessionId = null
    }

    fun cancelFile(sessionId: String, fileId: String): Boolean {
        val target = sessions[sessionId]?.files?.get(fileId) ?: return false
        if (target.completed || target.cancelled) return false
        target.cancelled = true
        fileStore.discard(target.destination)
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
        if (sessionId !in sessions.keys) return false
        if (cancelledSessions.putIfAbsent(sessionId, true) != null) return false
        val session = sessions.remove(sessionId) ?: return false
        if (activeSessionId == sessionId) activeSessionId = null
        session.files.values.filterNot { it.completed }.forEach {
            it.cancelled = true
            fileStore.discard(it.destination)
            onFileReceiveCancelled(sessionId, it.file.id, it.file.fileName, true)
        }
        onTransferCancelRequested(session.info, session.remoteAddress, sessionId)
        return true
    }

    private fun isSessionActive(sessionId: String, fileId: String, target: Target): Boolean =
        sessions[sessionId]?.files?.get(fileId) === target && !target.cancelled

    private fun discardAsCancelled(sessionId: String, target: Target): WriteResult {
        fileStore.discard(target.destination)
        cancelledSessions.remove(sessionId)
        target.cancelled = true
        onFileReceiveCancelled(sessionId, target.file.id, target.file.fileName, false)
        return WriteResult.CANCELLED
    }

    data class PrepareUploadRequest(val info: DeviceInfo, val files: Map<String, IncomingFile>) {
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
    private data class Session(val files: Map<String, Target>, val info: DeviceInfo, val remoteAddress: String)
    private data class Target(val token: String, val file: IncomingFile, val destination: IncomingFileStore.Destination, var completed: Boolean = false, @Volatile var cancelled: Boolean = false)
    private companion object {
        const val BUFFER_SIZE = 32 * 1024
        const val DECISION_TIMEOUT_SECONDS = 60L
    }
}
