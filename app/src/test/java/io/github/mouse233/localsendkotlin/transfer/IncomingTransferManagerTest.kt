package io.github.mouse233.localsendkotlin.transfer

import io.github.mouse233.localsendkotlin.model.DeviceInfo
import io.github.mouse233.localsendkotlin.model.ReceivedFile
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Session bookkeeping of the receiver, driven without Android storage. */
class IncomingTransferManagerTest {
    private data class FileEvent(val sessionId: String, val fileId: String, val sessionComplete: Boolean)

    private class FakeSink(private val publish: () -> Unit) : IncomingFileSink {
        val output = ByteArrayOutputStream()
        @Volatile var discarded = false
        override fun openOutput(): OutputStream = output
        override fun discard() {
            discarded = true
        }
        override val file: ReceivedFile
            get() = throw AssertionError("A cancelled test upload must not report a received file")

        override fun complete() = publish()
    }

    private var verifyChecksums = false
    private val failureEvents = CopyOnWriteArrayList<FileEvent>()
    private val now = AtomicLong(1_000L)
    private val cancelEvents = CopyOnWriteArrayList<FileEvent>()
    private val createdSinks = CopyOnWriteArrayList<FakeSink>()
    private lateinit var manager: IncomingTransferManager
    private var publishFile: () -> Unit = { error("No upload publishes a file in this test") }
    private var requestDecision: (IncomingTransferManager.PrepareUploadRequest, (IncomingReceiveOptions?) -> Unit) -> Unit =
        { request, decide -> decide(optionsFor(request)) }
    private val preparedSessions = CopyOnWriteArrayList<String>()

    @Before
    fun setUp() {
        manager = IncomingTransferManager(
            sinks = IncomingFileSinkFactory { _, _, _ -> FakeSink(publishFile).also { createdSinks += it } },
            verifyChecksums = { verifyChecksums },
            onTransferRequested = { request, decide -> requestDecision(request, decide) },
            onSessionPrepared = { id, _ -> preparedSessions += id },
            onTransferCancelRequested = { _, _, _ -> },
            onFileProgress = { _, _, _, _, _ -> },
            onFileReceiveCancelled = { sessionId, fileId, _, sessionComplete ->
                cancelEvents += FileEvent(sessionId, fileId, sessionComplete)
            },
            onFileReceiveFailed = { sessionId, fileId, _, sessionComplete ->
                failureEvents += FileEvent(sessionId, fileId, sessionComplete)
            },
            onFileReceived = { _, _, _, _, _ -> },
            clock = now::get
        )
    }

    @After
    fun tearDown() {
        manager.close()
    }

    @Test
    fun retiringListenerRefusesAnOfferAcceptedWhileRebinding() {
        var busy = false
        requestDecision = { offer, decide ->
            busy = !manager.reserveForRebind { }
            decide(optionsFor(offer))
        }
        assertNull(manager.prepare(request("a"), "192.0.2.10"))
        assertFalse(busy)
        assertTrue(preparedSessions.isEmpty())
    }

    @Test
    fun rebindCannotCancelASessionPreparedAfterTheNetworkCheckWasQueued() {
        val session = prepare("a")
        var deferred = false
        assertFalse(manager.reserveForRebind { deferred = true })
        assertTrue(deferred)
        assertTrue(cancelEvents.isEmpty())
        manager.cancel(session.sessionId)
        assertTrue(manager.reserveForRebind { error("No sessions remain") })
        assertNull(manager.prepare(request("b"), "192.0.2.10"))
    }

    @Test
    fun prepareDoesNotCreateFiles() {
        prepare("a", "b")
        assertTrue(createdSinks.isEmpty())
    }

    @Test
    fun abortedUploadFollowedByPeerCancelEndsSessionExactlyOnce() {
        // The sender aborts its upload connection first and sends /cancel afterwards.
        val prepared = prepare("a")
        assertEquals(IncomingTransferManager.WriteResult.CANCELLED, writePartial(prepared, "a"))
        manager.cancel(prepared.sessionId)

        assertEquals(listOf(FileEvent(prepared.sessionId, "a", true)), cancelEvents)
        assertTrue(createdSinks.single().discarded)
    }

    @Test
    fun peerCancelAfterOneAbortedFileEndsSessionWithTheRemainingFile() {
        val prepared = prepare("a", "b")
        writePartial(prepared, "a")
        manager.cancel(prepared.sessionId)

        assertEquals(
            listOf(
                FileEvent(prepared.sessionId, "a", false),
                FileEvent(prepared.sessionId, "b", true)
            ),
            cancelEvents
        )
        // "b" was never uploaded, so no destination was ever created for it.
        assertEquals(1, createdSinks.size)
    }

    @Test
    fun cancellingTheLastOpenFileEndsSession() {
        val prepared = prepare("a", "b")
        assertTrue(manager.cancelFile(prepared.sessionId, "a"))
        assertTrue(manager.cancelFile(prepared.sessionId, "b"))
        manager.cancel(prepared.sessionId)

        assertEquals(
            listOf(
                FileEvent(prepared.sessionId, "a", false),
                FileEvent(prepared.sessionId, "b", true)
            ),
            cancelEvents
        )
    }

    @Test
    fun idleSessionExpiresAndReportsItsEndOnce() {
        val prepared = prepare("a", "b")
        now.addAndGet(IncomingTransferManager.SESSION_IDLE_TIMEOUT_MS)
        manager.expireIdleSessions()

        assertEquals(1, cancelEvents.count { it.sessionComplete })
        assertEquals(true, cancelEvents.last().sessionComplete)
        assertTrue(createdSinks.isEmpty())
        assertEquals(IncomingTransferManager.WriteResult.REJECTED, writePartial(prepared, "a"))
    }

    @Test
    fun recentlyActiveSessionIsNotExpired() {
        prepare("a")
        now.addAndGet(IncomingTransferManager.SESSION_IDLE_TIMEOUT_MS - 1)
        manager.expireIdleSessions()
        assertTrue(cancelEvents.isEmpty())
    }

    @Test
    fun uploadArrivingAfterPeerCancelIsReportedAsCancelledOnce() {
        val prepared = prepare("a")
        manager.cancel(prepared.sessionId)
        assertEquals(IncomingTransferManager.WriteResult.CANCELLED, writePartial(prepared, "a"))
        assertEquals(IncomingTransferManager.WriteResult.REJECTED, writePartial(prepared, "a"))
    }

    @Test
    fun cancelForUnknownSessionIsNotRemembered() {
        manager.cancel("made-up-session")
        val result = manager.write("made-up-session", "a", "token", ByteArrayInputStream(ByteArray(0)), 0L, false)
        assertEquals(IncomingTransferManager.WriteResult.REJECTED, result)
        assertTrue(cancelEvents.isEmpty())
    }

    @Test
    fun cancelledSessionMarkersArePruned() {
        val prepared = prepare("a")
        manager.cancel(prepared.sessionId)
        now.addAndGet(IncomingTransferManager.SESSION_IDLE_TIMEOUT_MS)
        manager.expireIdleSessions()
        assertEquals(IncomingTransferManager.WriteResult.REJECTED, writePartial(prepared, "a"))
    }

    @Test
    fun cancellingDuringPublicationDiscardsTheFileAfterPublicationReturns() {
        val publishing = CountDownLatch(1)
        val finishPublishing = CountDownLatch(1)
        publishFile = {
            publishing.countDown()
            check(finishPublishing.await(5, TimeUnit.SECONDS))
        }
        val prepared = prepare("a")
        val worker = Executors.newSingleThreadExecutor()
        try {
            val write = worker.submit<IncomingTransferManager.WriteResult> {
                manager.write(
                    prepared.sessionId, "a", prepared.files.getValue("a"),
                    ByteArrayInputStream(ByteArray(FILE_SIZE.toInt())), FILE_SIZE, isChunked = false
                )
            }

            assertTrue(publishing.await(5, TimeUnit.SECONDS))
            assertEquals(IncomingTransferManager.WriteResult.REJECTED, writePartial(prepared, "a"))
            assertTrue(failureEvents.isEmpty())
            assertTrue(manager.cancelFile(prepared.sessionId, "a"))
            assertFalse(createdSinks.single().discarded)
            finishPublishing.countDown()

            assertEquals(IncomingTransferManager.WriteResult.CANCELLED, write.get(5, TimeUnit.SECONDS))
            assertTrue(createdSinks.single().discarded)
            assertEquals(listOf(FileEvent(prepared.sessionId, "a", true)), cancelEvents)
        } finally {
            finishPublishing.countDown()
            worker.shutdownNow()
        }
    }

    @Test
    fun closingWakesPendingPrepareAndIgnoresLateAcceptance() {
        val decisions = LinkedBlockingQueue<(IncomingReceiveOptions?) -> Unit>()
        requestDecision = { _, decide -> decisions.add(decide) }
        val request = request("a")
        val worker = Executors.newSingleThreadExecutor()
        try {
            val prepare = worker.submit<IncomingTransferManager.PrepareUploadResponse?> {
                manager.prepare(request, "192.0.2.10")
            }
            val decide = requireNotNull(decisions.poll(5, TimeUnit.SECONDS))

            manager.close()
            assertNull(prepare.get(5, TimeUnit.SECONDS))
            decide(optionsFor(request))

            assertNull(manager.prepare(request, "192.0.2.10"))
            assertTrue(decisions.isEmpty())
            assertTrue(preparedSessions.isEmpty())
        } finally {
            worker.shutdownNow()
        }
    }

    @Test
    fun closingAfterAcceptancePreventsSessionRegistration() {
        val selectingFiles = CountDownLatch(1)
        val finishSelection = CountDownLatch(1)
        requestDecision = { request, decide ->
            val selectedIds = object : Set<String> by request.files.keys {
                override fun contains(element: String): Boolean {
                    selectingFiles.countDown()
                    check(finishSelection.await(5, TimeUnit.SECONDS))
                    return element in request.files
                }
            }
            decide(optionsFor(request).copy(selectedFileIds = selectedIds))
        }
        val worker = Executors.newSingleThreadExecutor()
        try {
            val result = worker.submit<IncomingTransferManager.PrepareUploadResponse?> {
                manager.prepare(request("a"), "192.0.2.10")
            }
            assertTrue(selectingFiles.await(5, TimeUnit.SECONDS))

            manager.close()
            finishSelection.countDown()

            assertNull(result.get(5, TimeUnit.SECONDS))
            assertTrue(preparedSessions.isEmpty())
        } finally {
            finishSelection.countDown()
            worker.shutdownNow()
        }
    }

    @Test
    fun checksumMismatchFailsTheLastFileAndEndsTheSessionImmediately() {
        verifyChecksums = true
        val request = request("a")
        val file = request.files.getValue("a").copy(sha256 = "00".repeat(32))
        val prepared = requireNotNull(manager.prepare(request.copy(files = mapOf("a" to file)), "192.0.2.10"))
        val result = manager.write(
            prepared.sessionId, "a", prepared.files.getValue("a"),
            ByteArrayInputStream(ByteArray(FILE_SIZE.toInt())), FILE_SIZE, isChunked = false
        )

        assertEquals(IncomingTransferManager.WriteResult.REJECTED, result)
        assertTrue(createdSinks.single().discarded)
        assertEquals(listOf(FileEvent(prepared.sessionId, "a", true)), failureEvents)
        manager.cancel(prepared.sessionId)
        assertTrue(cancelEvents.isEmpty())
    }

    @Test
    fun wrongLengthOnlyFailsTheFileWhenTheTokenIsValid() {
        val prepared = prepare("a", "b")
        assertEquals(IncomingTransferManager.WriteResult.REJECTED, manager.write(
            prepared.sessionId, "a", "invalid-token",
            ByteArrayInputStream(ByteArray(0)), 0L, isChunked = false
        ))
        assertTrue(failureEvents.isEmpty())

        assertEquals(IncomingTransferManager.WriteResult.REJECTED, manager.write(
            prepared.sessionId, "a", prepared.files.getValue("a"),
            ByteArrayInputStream(ByteArray(0)), 0L, isChunked = false
        ))
        assertEquals(listOf(FileEvent(prepared.sessionId, "a", false)), failureEvents)
        assertTrue(createdSinks.isEmpty())

        manager.cancel(prepared.sessionId)
        assertEquals(listOf(FileEvent(prepared.sessionId, "b", true)), cancelEvents)
    }

    private fun prepare(vararg fileIds: String): IncomingTransferManager.PrepareUploadResponse =
        requireNotNull(manager.prepare(request(*fileIds), "192.0.2.10"))

    private fun request(vararg fileIds: String): IncomingTransferManager.PrepareUploadRequest {
        val files = fileIds.associateWith {
            IncomingTransferManager.IncomingFile(it, "$it.bin", FILE_SIZE, "application/octet-stream", null)
        }
        val sender = DeviceInfo("Sender", "2.1", null, null, "SENDER-FINGERPRINT", 53317, "https")
        return IncomingTransferManager.PrepareUploadRequest(sender, files)
    }

    private fun optionsFor(request: IncomingTransferManager.PrepareUploadRequest) =
        IncomingReceiveOptions(request.files.keys, emptyMap(), null, false)

    /** An upload whose body ends before the declared size, as when the sender aborts it. */
    private fun writePartial(prepared: IncomingTransferManager.PrepareUploadResponse, fileId: String) =
        manager.write(
            prepared.sessionId,
            fileId,
            prepared.files[fileId] ?: "unknown-token",
            ByteArrayInputStream(ByteArray(3)),
            FILE_SIZE,
            isChunked = false
        )

    private companion object {
        const val FILE_SIZE = 10L
    }
}
