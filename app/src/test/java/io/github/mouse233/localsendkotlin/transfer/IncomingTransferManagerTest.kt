package io.github.mouse233.localsendkotlin.transfer

import io.github.mouse233.localsendkotlin.model.DeviceInfo
import io.github.mouse233.localsendkotlin.model.ReceivedFile
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Session bookkeeping of the receiver, driven without Android storage. */
class IncomingTransferManagerTest {
    private data class CancelEvent(val sessionId: String, val fileId: String, val sessionComplete: Boolean)

    private class FakeSink : IncomingFileSink {
        val output = ByteArrayOutputStream()
        @Volatile var discarded = false
        override fun openOutput(): OutputStream = output
        override fun discard() {
            discarded = true
        }
        override fun complete(): ReceivedFile = throw AssertionError("No upload completes in these tests")
    }

    private val now = AtomicLong(1_000L)
    private val cancelEvents = CopyOnWriteArrayList<CancelEvent>()
    private val createdSinks = CopyOnWriteArrayList<FakeSink>()
    private lateinit var manager: IncomingTransferManager

    @Before
    fun setUp() {
        manager = IncomingTransferManager(
            sinks = IncomingFileSinkFactory { _, _, _ -> FakeSink().also { createdSinks += it } },
            verifyChecksums = { false },
            onTransferRequested = { request, decide ->
                decide(IncomingReceiveOptions(request.files.keys, emptyMap(), null, false))
            },
            onSessionPrepared = { _, _ -> },
            onTransferCancelRequested = { _, _, _ -> },
            onFileProgress = { _, _, _, _, _ -> },
            onFileReceiveCancelled = { sessionId, fileId, _, sessionComplete ->
                cancelEvents += CancelEvent(sessionId, fileId, sessionComplete)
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

        assertEquals(listOf(CancelEvent(prepared.sessionId, "a", true)), cancelEvents)
        assertTrue(createdSinks.single().discarded)
    }

    @Test
    fun peerCancelAfterOneAbortedFileEndsSessionWithTheRemainingFile() {
        val prepared = prepare("a", "b")
        writePartial(prepared, "a")
        manager.cancel(prepared.sessionId)

        assertEquals(
            listOf(
                CancelEvent(prepared.sessionId, "a", false),
                CancelEvent(prepared.sessionId, "b", true)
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
                CancelEvent(prepared.sessionId, "a", false),
                CancelEvent(prepared.sessionId, "b", true)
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

    private fun prepare(vararg fileIds: String): IncomingTransferManager.PrepareUploadResponse {
        val files = fileIds.associateWith {
            IncomingTransferManager.IncomingFile(it, "$it.bin", FILE_SIZE, "application/octet-stream", null)
        }
        val sender = DeviceInfo("Sender", "2.1", null, null, "SENDER-FINGERPRINT", 53317, "https")
        return requireNotNull(manager.prepare(IncomingTransferManager.PrepareUploadRequest(sender, files), "192.0.2.10"))
    }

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
