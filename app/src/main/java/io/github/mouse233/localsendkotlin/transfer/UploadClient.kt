package io.github.mouse233.localsendkotlin.transfer

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.annotation.StringRes
import io.github.mouse233.localsendkotlin.R
import io.github.mouse233.localsendkotlin.discovery.LocalIdentity
import io.github.mouse233.localsendkotlin.model.DeviceInfo
import io.github.mouse233.localsendkotlin.model.RemoteDevice
import io.github.mouse233.localsendkotlin.protocol.LocalSendProtocol
import io.github.mouse233.localsendkotlin.protocol.localSendJson
import io.github.mouse233.localsendkotlin.settings.AppLocale
import io.github.mouse233.localsendkotlin.settings.AppSettings
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeUnit.MILLISECONDS
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink

class UploadClient(
    context: Context,
    private val identity: LocalIdentity,
    private val isProtocolDowngrade: (RemoteDevice) -> Boolean = { false }
) {
    private val appContext = context.applicationContext
    private fun text(@StringRes resource: Int, vararg arguments: Any): String = AppLocale.text(appContext, resource, *arguments)
    private val resolver: ContentResolver = appContext.contentResolver
    private val settings = AppSettings(appContext)
    private val httpClient = OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
    private val preparationExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val uploadExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val batchUploadExecutor: ExecutorService = Executors.newFixedThreadPool(MAX_CONCURRENT_RECIPIENT_UPLOADS)
    private val checksumExecutor: ExecutorService = Executors.newFixedThreadPool(MAX_CONCURRENT_CHECKSUM_WORKERS)
    private val cancelExecutor: ExecutorService = Executors.newCachedThreadPool()
    private val pendingTransfers = ConcurrentHashMap<String, PendingTransfer>()
    private val checksumLock = Any()
    private val checksumCache = object : LinkedHashMap<ChecksumKey, ChecksumEntry>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<ChecksumKey, ChecksumEntry>): Boolean {
            return size > MAX_CACHED_CHECKSUMS &&
                eldest.value.latch.count == 0L &&
                eldest.value.waiters.get() == 0
        }
    }
    @Volatile private var closed = false
    internal val checksumComputationCount = AtomicInteger(0)
    private val pinPromptLock = Any()
    @Volatile private var currentTransfer: PendingTransfer? = null

    fun send(uri: Uri, device: RemoteDevice, listener: Listener) = send(listOf(uri), device, null, listener)

    fun send(uris: List<Uri>, device: RemoteDevice, listener: Listener) = send(uris, device, null, listener)

    fun send(
        uris: List<Uri>,
        device: RemoteDevice,
        messageText: String?,
        listener: Listener,
        concurrent: Boolean = false
    ) {
        val transfer = PendingTransfer("preparing-${UUID.randomUUID()}", device, listener)
        pendingTransfers[transfer.id] = transfer
        preparationExecutor.execute {
            try {
                require(uris.isNotEmpty()) { text(R.string.select_file_first) }
                transfer.report { listener.onStatus(text(R.string.upload_preparing_files, uris.size)) }
                val files = uris.mapIndexed { index, uri ->
                    transfer.report { listener.onStatus(text(R.string.upload_preparing_file, index + 1, uris.size)) }
                    val localFile = readFile(uri, messageText.takeIf { uris.size == 1 })
                    localFile.copy(info = localFile.info.copy(id = UUID.randomUUID().toString()))
                }
                synchronized(transfer) {
                    transfer.checkCancelled()
                    listener.onPreparationStarted(transfer.id, files.map { it.info.toQueueFile() })
                    val executor = if (concurrent) batchUploadExecutor else uploadExecutor
                    executor.execute { sendPrepared(transfer, files) }
                }
            } catch (exception: Exception) {
                fail(transfer, exception)
            }
        }
    }

    private fun sendPrepared(
        transfer: PendingTransfer,
        filesWithoutChecksums: List<PreparedLocalFile>
    ) {
        val device = transfer.device
        val listener = transfer.listener
        try {
            synchronized(transfer) {
                transfer.checkCancelled()
                currentTransfer = transfer
                listener.onStarted(filesWithoutChecksums.size)
            }
            val files = if (settings.createChecksums()) {
                filesWithoutChecksums.mapIndexed { index, localFile ->
                    transfer.report { listener.onChecksumProgress(transfer.id, index + 1, filesWithoutChecksums.size) }
                    val digest = acquireOrComputeSha256(localFile) { transfer.cancelled }
                    localFile.info.copy(sha256 = digest)
                }
            } else {
                filesWithoutChecksums.map { it.info }
            }
            transfer.report {
                listener.onAwaitingResponse(transfer.id)
                listener.onStatus(text(R.string.upload_requesting_receiver, device.alias))
            }
            val prepareResult = prepareWithPin(transfer, files)
            if (prepareResult is PrepareResult.NoTransfer) {
                finish(transfer) { listener.onCompleted(files.map { it.fileName }) }
                return
            }
            val prepared = (prepareResult as PrepareResult.Success).response
            synchronized(transfer) {
                if (transfer.cancelled) cancelPeer(device, prepared.sessionId)
                transfer.checkCancelled()
                transfer.peerSessionId = prepared.sessionId
                activeTransfers[prepared.sessionId] = transfer
            }
            val acceptedFiles = files.filter { it.id in prepared.files }
            if (acceptedFiles.isEmpty()) throw IllegalStateException(text(R.string.upload_not_accepted))
            transfer.report {
                listener.onSessionPrepared(transfer.id, prepared.sessionId, acceptedFiles.map { it.toQueueFile() })
            }
            var totalSent = 0L
            val totalBytes = acceptedFiles.sumOf { it.size }
            acceptedFiles.forEachIndexed { index, file ->
                val token = prepared.files.getValue(file.id)
                transfer.report {
                    listener.onStatus(text(R.string.upload_sending_file, index + 1, acceptedFiles.size, file.fileName))
                }
                upload(transfer, prepared.sessionId, file, token) { sent ->
                    transfer.report {
                        listener.onProgress(prepared.sessionId, file.id, file.fileName, index, acceptedFiles.size, sent, file.size, totalSent + sent, totalBytes)
                    }
                }
                totalSent += file.size
                transfer.report { listener.onFileCompleted(prepared.sessionId, file.id) }
            }
            finish(transfer) { listener.onCompleted(acceptedFiles.map { it.fileName }) }
        } catch (exception: Exception) {
            fail(transfer, exception)
        }
    }

    fun cancelOutgoing(preparationId: String): Boolean = pendingTransfers[preparationId]?.let { cancelTransfer(it) } == true

    fun cancelCurrent() {
        currentTransfer?.let { cancelTransfer(it) }
    }

    fun cancelAll() = pendingTransfers.values.toList().forEach { cancelTransfer(it) }

    fun close() {
        closed = true
        cancelAll()
        synchronized(checksumLock) {
            checksumCache.clear()
        }
        preparationExecutor.shutdownNow()
        uploadExecutor.shutdownNow()
        batchUploadExecutor.shutdownNow()
        checksumExecutor.shutdownNow()
        cancelExecutor.shutdown()
    }

    private fun cancelTransfer(transfer: PendingTransfer, notifyPeer: Boolean = true): Boolean = finish(transfer) {
        transfer.cancelled = true
        transfer.call?.cancel()
        if (notifyPeer) transfer.peerSessionId?.let { cancelPeer(transfer.device, it) }
        transfer.listener.onCancelled()
    }

    private fun finish(transfer: PendingTransfer, report: () -> Unit): Boolean = synchronized(transfer) {
        if (!pendingTransfers.remove(transfer.id, transfer)) return@synchronized false
        transfer.peerSessionId?.let { activeTransfers.remove(it, transfer) }
        if (currentTransfer === transfer) currentTransfer = null
        report()
        true
    }

    private fun fail(transfer: PendingTransfer, exception: Exception) = finish(transfer) {
        // Other files may still be waiting on the receiver after one upload failed.
        transfer.peerSessionId?.let { cancelPeer(transfer.device, it) }
        transfer.listener.onError(uploadErrorResource(exception)?.let { text(it) }
            ?: exception.message ?: text(R.string.upload_failed))
    }

    private fun cancelPeer(device: RemoteDevice, sessionId: String) {
        try {
            cancelExecutor.execute {
                try {
                    if (isProtocolDowngrade(device)) return@execute
                    val request = Request.Builder()
                        .url(url(device, LocalSendProtocol.CANCEL_PATH).newBuilder().addQueryParameter("sessionId", sessionId).build())
                        .post(ByteArray(0).toRequestBody())
                        .build()
                    client(device).newCall(request).execute().use { }
                } catch (_: Exception) {
                    // Local cancellation is sufficient if the peer has disconnected.
                }
            }
        } catch (_: RejectedExecutionException) {
            // The service has already shut down.
        }
    }

    private fun prepareWithPin(transfer: PendingTransfer, files: List<FileInfo>): PrepareResult {
        var pin: String? = null
        var attempt = 0
        while (true) {
            when (val result = prepare(transfer, files, pin)) {
                is PrepareResult.Success, PrepareResult.NoTransfer -> return result
                PrepareResult.PinRequired -> {
                    attempt++
                    if (attempt > MAX_PIN_ATTEMPTS) {
                        throw IllegalStateException(text(R.string.pin_too_many_attempts))
                    }
                    pin = awaitPin(transfer, attempt)
                        ?: throw IllegalStateException(text(R.string.pin_input_cancelled))
                }
            }
        }
    }

    private fun prepare(transfer: PendingTransfer, files: List<FileInfo>, pin: String?): PrepareResult {
        val prepareUrl = url(transfer.device, LocalSendProtocol.PREPARE_UPLOAD_PATH).newBuilder().apply {
            pin?.let { addQueryParameter(LocalSendProtocol.PIN_QUERY_PARAMETER, it) }
        }.build()
        val request = Request.Builder()
            .url(prepareUrl)
            .post(localSendJson.encodeToString(PrepareRequest(identity.deviceInfo(), files.associateBy { it.id })).toRequestBody(JSON))
            .build()
        // The receiver answers prepare-upload only after a person accepts or declines,
        // so this response must not use the short read timeout of data requests.
        return transfer.execute(request, readTimeoutSeconds = PREPARE_RESPONSE_TIMEOUT_SECONDS) { response ->
            if (response.code == 401) return@execute PrepareResult.PinRequired
            if (response.code == 403) throw IllegalStateException(text(R.string.send_status_rejected))
            if (response.code == 429) throw IllegalStateException(text(R.string.pin_too_many_attempts))
            if (response.code == 204) return@execute PrepareResult.NoTransfer
            if (!response.isSuccessful) throw IllegalStateException(text(R.string.upload_request_rejected, response.code))
            PrepareResult.Success(
                response.body?.let { localSendJson.decodeFromString<PrepareResponse>(it.string()) }
                    ?: throw IllegalStateException(text(R.string.upload_invalid_response))
            )
        }
    }

    private fun awaitPin(transfer: PendingTransfer, attempt: Int): String? = synchronized(pinPromptLock) {
        if (transfer.cancelled) return@synchronized null
        val latch = CountDownLatch(1)
        val enteredPin = java.util.concurrent.atomic.AtomicReference<String?>()
        transfer.report {
            transfer.listener.onPinRequired(transfer.device, attempt) { pin ->
                enteredPin.set(pin?.trim()?.takeIf { it.isNotEmpty() })
                latch.countDown()
            }
        }
        val deadline = System.currentTimeMillis() + PIN_DIALOG_TIMEOUT_MS
        while (!transfer.cancelled && System.currentTimeMillis() < deadline) {
            if (latch.await(PIN_WAIT_POLL_MS, MILLISECONDS)) break
        }
        if (transfer.cancelled) null else enteredPin.get()
    }

    private fun upload(transfer: PendingTransfer, sessionId: String, file: FileInfo, token: String, onProgress: (Long) -> Unit) {
        val uploadUrl = url(transfer.device, LocalSendProtocol.UPLOAD_PATH).newBuilder()
            .addQueryParameter("sessionId", sessionId).addQueryParameter("fileId", file.id).addQueryParameter("token", token).build()
        val body = StreamBody(
            file.fileType,
            file.size,
            source = { resolver.openInputStream(file.uri) ?: throw IllegalStateException(text(R.string.upload_cannot_read_file)) },
            progress = onProgress,
            shouldCancel = { transfer.cancelled }
        )
        val request = Request.Builder().url(uploadUrl).post(body).build()
        transfer.execute(request) { response ->
            if (!response.isSuccessful) throw IllegalStateException(text(R.string.upload_http_failed, response.code))
        }
    }

    private fun client(device: RemoteDevice): OkHttpClient = if (device.protocol == "http") httpClient else identity.tlsIdentity.createSslContext(device.fingerprint).let { context ->
        httpClient.newBuilder()
            .sslSocketFactory(context.socketFactory, identity.tlsIdentity.trustManagerFor(device.fingerprint))
            .hostnameVerifier { _, _ -> true }
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    private fun url(device: RemoteDevice, path: String): HttpUrl {
        val host = device.address.removePrefix("[").removeSuffix("]")
        val formattedHost = if (host.contains(':')) "[$host]" else host
        return "${device.protocol}://$formattedHost:${device.port}$path".toHttpUrl()
    }

    private fun readFile(uri: Uri, preview: String? = null): PreparedLocalFile {
        var name = "shared-file"
        var size = -1L
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) { name = cursor.getString(0) ?: name; size = cursor.getLong(1) }
        }
        if (size < 0) throw IllegalArgumentException(text(R.string.upload_unknown_file_size))
        val lastModified = runCatching {
            resolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_LAST_MODIFIED), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null
            }
        }.getOrNull() ?: -1L
        val info = FileInfo("", name, size, resolver.getType(uri) ?: "application/octet-stream", null, preview, uri)
        return PreparedLocalFile(info, lastModified)
    }

    private fun acquireOrComputeSha256(localFile: PreparedLocalFile, shouldCancel: () -> Boolean): String {
        val file = localFile.info
        val key = ChecksumKey(file.uri.toString(), file.size, localFile.lastModified)
        var entryToCompute: ChecksumEntry? = null
        val entry = synchronized(checksumLock) {
            val existing = checksumCache[key]
            val reusable = existing?.takeIf { it.error == null && (!closed) }
            if (reusable != null) {
                reusable.waiters.incrementAndGet()
                reusable
            } else {
                ChecksumEntry().also { created ->
                    created.waiters.incrementAndGet()
                    checksumCache[key] = created
                    entryToCompute = created
                }
            }
        }
        entryToCompute?.let { created ->
            try {
                checksumExecutor.execute {
                    try {
                        created.hash = sha256(file.uri) { closed || created.waiters.get() <= 0 }
                    } catch (exception: Exception) {
                        created.error = exception
                    } finally {
                        created.latch.countDown()
                        if (created.hash == null) {
                            synchronized(checksumLock) {
                                if (checksumCache[key] === created) checksumCache.remove(key)
                            }
                        }
                    }
                }
            } catch (rejected: RejectedExecutionException) {
                created.error = IOException(text(R.string.upload_cancelled), rejected)
                created.latch.countDown()
            }
        }
        try {
            while (!entry.latch.await(CHECKSUM_WAIT_POLL_MS, MILLISECONDS)) {
                if (shouldCancel()) throw IOException(text(R.string.upload_cancelled))
            }
            if (shouldCancel()) throw IOException(text(R.string.upload_cancelled))
            entry.error?.let { throw it }
            return entry.hash ?: throw IOException(text(R.string.upload_cancelled))
        } finally {
            val remaining = entry.waiters.decrementAndGet()
            if (localFile.lastModified < 0L && remaining == 0 && entry.latch.count == 0L && !PendingSendRepository.contains(file.uri)) {
                synchronized(checksumLock) {
                    if (checksumCache[key] === entry) checksumCache.remove(key)
                }
            }
        }
    }

    private fun sha256(uri: Uri, shouldCancel: () -> Boolean): String {
        checksumComputationCount.incrementAndGet()
        val digest = MessageDigest.getInstance("SHA-256")
        resolver.openInputStream(uri)?.use { input ->
            val buffer = ByteArray(BUFFER_SIZE)
            while (true) {
                if (shouldCancel()) throw IOException(text(R.string.upload_cancelled))
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        } ?: throw IllegalStateException(text(R.string.upload_cannot_read_file))
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    interface Listener {
        fun onStarted(fileCount: Int) = Unit
        fun onStatus(message: String)
        fun onPinRequired(device: RemoteDevice, attempt: Int, reply: (String?) -> Unit)
        fun onPreparationStarted(sessionId: String, files: List<QueueFile>)
        fun onChecksumProgress(sessionId: String, current: Int, total: Int)
        fun onAwaitingResponse(sessionId: String) = Unit
        fun onSessionPrepared(preparationSessionId: String, sessionId: String, files: List<QueueFile>)
        fun onProgress(sessionId: String, fileId: String, fileName: String, fileIndex: Int, fileCount: Int, sent: Long, total: Long, totalSent: Long, totalBytes: Long)
        fun onFileCompleted(sessionId: String, fileId: String)
        fun onCompleted(names: List<String>)
        fun onCancelled() = Unit
        fun onError(message: String)
    }

    private inner class PendingTransfer(val id: String, val device: RemoteDevice, val listener: Listener) {
        @Volatile var cancelled = false
        var peerSessionId: String? = null
        var call: Call? = null

        fun checkCancelled() {
            if (cancelled) throw IOException(text(R.string.upload_cancelled))
        }

        fun report(callback: () -> Unit) = synchronized(this) {
            checkCancelled()
            callback()
        }

        fun <T> execute(request: Request, readTimeoutSeconds: Long? = null, read: (Response) -> T): T {
            // The displayed or queued device may predate a successful HTTPS verification.
            check(!isProtocolDowngrade(device)) { text(R.string.upload_requires_https) }
            val baseClient = client(device)
            val requestClient = readTimeoutSeconds?.let {
                baseClient.newBuilder().readTimeout(it, TimeUnit.SECONDS).build()
            } ?: baseClient
            val requestCall = requestClient.newCall(request)
            synchronized(this) {
                checkCancelled()
                call = requestCall
            }
            try {
                return requestCall.execute().use(read)
            } finally {
                synchronized(this) { call = null }
            }
        }

        fun cancelFromPeer(): Boolean = cancelTransfer(this, notifyPeer = false)
    }
    private data class ChecksumKey(val uri: String, val size: Long, val lastModified: Long)
    private class ChecksumEntry {
        val latch = CountDownLatch(1)
        val waiters = AtomicInteger(0)
        @Volatile var hash: String? = null
        @Volatile var error: Exception? = null
    }
    private data class PreparedLocalFile(val info: FileInfo, val lastModified: Long)
    data class QueueFile(
        val id: String,
        val fileName: String,
        val size: Long,
        val uri: Uri? = null,
        val fileType: String? = null,
        val messageText: String? = null
    )
    @Serializable
    private data class PrepareRequest(val info: DeviceInfo, val files: Map<String, FileInfo>)
    @Serializable
    private data class PrepareResponse(val sessionId: String, val files: Map<String, String>)
    private sealed interface PrepareResult {
        data class Success(val response: PrepareResponse) : PrepareResult
        data object NoTransfer : PrepareResult
        data object PinRequired : PrepareResult
    }
    @Serializable
    private data class FileInfo(
        val id: String,
        val fileName: String,
        val size: Long,
        val fileType: String,
        val sha256: String?,
        val preview: String? = null,
        @Transient val uri: Uri = Uri.EMPTY
    )
    private fun FileInfo.toQueueFile() = QueueFile(id, fileName, size, uri, fileType, preview)
    private inner class StreamBody(private val type: String, private val length: Long, private val source: () -> java.io.InputStream, private val progress: (Long) -> Unit, private val shouldCancel: () -> Boolean) : RequestBody() {
        override fun contentType(): MediaType? = type.toMediaTypeOrNull()
        override fun contentLength(): Long = length
        override fun writeTo(sink: BufferedSink) { source().use { input -> val buffer = ByteArray(BUFFER_SIZE); var sent = 0L; while (true) { if (shouldCancel()) throw IOException(text(R.string.upload_cancelled)); val count = input.read(buffer); if (count < 0) break; sink.write(buffer, 0, count); sent += count; progress(sent) } } }
    }
    companion object {
        private val activeTransfers = ConcurrentHashMap<String, PendingTransfer>()
        fun cancel(sessionId: String): Boolean = activeTransfers[sessionId]?.cancelFromPeer() == true
        private val JSON = "application/json; charset=utf-8".toMediaType()
        private const val BUFFER_SIZE = 32 * 1024
        private const val MAX_CONCURRENT_RECIPIENT_UPLOADS = 3
        private const val MAX_CONCURRENT_CHECKSUM_WORKERS = 2
        private const val MAX_CACHED_CHECKSUMS = 64
        private const val CHECKSUM_WAIT_POLL_MS = 100L
        private const val MAX_PIN_ATTEMPTS = 3
        private const val PIN_DIALOG_TIMEOUT_MS = 120_000L
        /**
         * Longer than this app's own receiver decision window (60 s) and long enough for
         * the reference LocalSend receiver, which waits for the user without a limit.
         * The user can still cancel at any time, which cancels the pending call.
         */
        internal const val PREPARE_RESPONSE_TIMEOUT_SECONDS = 300L
        private const val PIN_WAIT_POLL_MS = 250L
    }
}
