package io.github.mouse233.localsendkotlin.model

import io.github.mouse233.localsendkotlin.model.ActiveTransferFile.Direction
import io.github.mouse233.localsendkotlin.model.ActiveTransferFile.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TransferSessionTest {
    private val startedAtMillis = 1_700_000_000_000L

    @Test
    fun sortsMixedSessionsByStartSequenceRegardlessOfSnapshotOrder() {
        val first = ActiveTransferFile("send-a", "a", "a.txt", 4L, 4L, Status.COMPLETED, 1, startedAtMillis + 2, Direction.OUTGOING)
        val receive = ActiveTransferFile("receive-b", "b", "b.txt", 1L, 2L, Status.TRANSFERRING, 2, startedAtMillis + 1)
        val sameReceive = ActiveTransferFile("receive-b", "c", "c.txt", 0L, 3L, Status.WAITING, 2, startedAtMillis + 1)
        val last = ActiveTransferFile("send-c", "d", "d.txt", 0L, 4L, Status.WAITING, 3, startedAtMillis, Direction.OUTGOING)

        val live = listOf(first, receive, sameReceive, last)
        val restored = listOf(receive, sameReceive, first, last)

        for (snapshot in listOf(live, restored)) {
            val newestFirst = groupTransferSessions(snapshot, TransferSortOrder.NEWEST_FIRST)
            val oldestFirst = groupTransferSessions(snapshot, TransferSortOrder.OLDEST_FIRST)
            assertEquals(listOf("send-c", "receive-b", "send-a"), newestFirst.map { it.sessionId })
            assertEquals(listOf(startedAtMillis, startedAtMillis + 1, startedAtMillis + 2), newestFirst.map { it.startedAtMillis })
            assertEquals(newestFirst.reversed(), oldestFirst)
            assertEquals(listOf("b.txt", "c.txt"), newestFirst[1].files.map { it.fileName })
        }
    }

    @Test
    fun identicalProtocolIdsKeepRestoredAndLiveSessionsSeparate() {
        val restored = ActiveTransferFile("history:1", "a", "old", 1, 1, Status.COMPLETED, Long.MIN_VALUE, startedAtMillis)
        val live = restored.copy(fileName = "new", sessionSequence = 1)
        val sent = live.copy(direction = Direction.OUTGOING, sessionSequence = 2)
        val sessions = groupTransferSessions(listOf(restored, live, sent), TransferSortOrder.NEWEST_FIRST)
        assertEquals(listOf(sent, live, restored), sessions.map { it.files.single() })
    }

    @Test
    fun clearingOnlyRemovesWholeFinishedSessions() {
        fun file(session: String, id: String, status: Status) = ActiveTransferFile(session, id, id, 0, 1, status, 1, startedAtMillis)
        val mixed = mapOf(
            "done" to file("mixed", "done", Status.COMPLETED),
            "waiting" to file("mixed", "waiting", Status.WAITING),
            "sending" to file("mixed", "sending", Status.TRANSFERRING)
        )
        val sessions = linkedMapOf(
            "success" to mapOf("a" to file("success", "a", Status.COMPLETED)),
            "failed" to mapOf("b" to file("failed", "b", Status.FAILED)),
            "cancelled" to mapOf("c" to file("cancelled", "c", Status.CANCELLED)),
            "finalizing" to mapOf("d" to file("finalizing", "d", Status.COMPLETED)),
            "mixed" to mixed
        )

        assertEquals(setOf("success", "failed", "cancelled"), removeFinishedTransferSessions(sessions, setOf("finalizing")))
        assertEquals(setOf("finalizing", "mixed"), sessions.keys)
        assertEquals(mixed, sessions["mixed"])
        assertEquals(setOf("finalizing"), removeFinishedTransferSessions(sessions))
        assertTrue(removeFinishedTransferSessions(sessions).isEmpty())
    }

    @Test
    fun removingOneSessionLeavesActiveAndOtherFinishedSessionsUntouched() {
        fun file(session: String, id: String, status: Status) = ActiveTransferFile(session, id, id, 0, 1, status, 1, startedAtMillis)
        val sessions = linkedMapOf(
            "success" to mapOf("a" to file("success", "a", Status.COMPLETED)),
            "failed" to mapOf("b" to file("failed", "b", Status.FAILED)),
            "active" to mapOf("c" to file("active", "c", Status.TRANSFERRING)),
            "finalizing" to mapOf("d" to file("finalizing", "d", Status.COMPLETED))
        )

        assertEquals(false, removeFinishedTransferSession(sessions, "success", 2L))
        assertEquals(true, removeFinishedTransferSession(sessions, "success", 1L))
        assertEquals(false, removeFinishedTransferSession(sessions, "active", 1L))
        assertEquals(false, removeFinishedTransferSession(sessions, "finalizing", 1L, setOf("finalizing")))
        assertEquals(false, removeFinishedTransferSession(sessions, "missing", 1L))
        assertEquals(setOf("failed", "active", "finalizing"), sessions.keys)
        assertEquals(true, removeFinishedTransferSession(sessions, "failed", 1L))
        assertEquals(setOf("active", "finalizing"), sessions.keys)
    }

    @Test
    fun marksSessionCancelledOnlyWhenNoFilesAreStillActive() {
        val cancelled = TransferSession(
            "session",
            ActiveTransferFile.Direction.INCOMING,
            startedAtMillis,
            listOf(
                ActiveTransferFile("session", "a", "a.txt", 2L, 2L, Status.CANCELLED, 1, startedAtMillis),
                ActiveTransferFile("session", "b", "b.txt", 0L, 3L, Status.COMPLETED, 1, startedAtMillis)
            )
        )
        val stillActive = cancelled.copy(files = cancelled.files + ActiveTransferFile(
            "session", "c", "c.txt", 0L, 4L, Status.WAITING, 1, startedAtMillis
        ))

        assertEquals(true, cancelled.isCancelled())
        assertEquals(false, stillActive.isCancelled())
    }

    @Test
    fun finalizingOneOutgoingSessionDoesNotChangeOlderHistory() {
        val oldSession = linkedMapOf(
            "old-file" to ActiveTransferFile(
                "old", "old-file", "old.txt", 1L, 2L,
                Status.FAILED, 1, startedAtMillis,
                ActiveTransferFile.Direction.OUTGOING
            )
        )
        val currentSession = linkedMapOf(
            "current-file" to ActiveTransferFile(
                "current", "current-file", "current.txt", 0L, 4L,
                Status.TRANSFERRING, 2, startedAtMillis,
                ActiveTransferFile.Direction.OUTGOING
            )
        )
        val queues = linkedMapOf("old" to oldSession, "current" to currentSession)

        val updated = finalizeOutgoingSessions(
            queues,
            setOf("current"),
            ActiveTransferFile.Status.COMPLETED
        )

        assertEquals(1, updated.size)
        assertEquals(ActiveTransferFile.Status.FAILED, queues["old"]!!["old-file"]!!.status)
        assertEquals(ActiveTransferFile.Status.COMPLETED, queues["current"]!!["current-file"]!!.status)
        assertEquals(4L, queues["current"]!!["current-file"]!!.receivedBytes)
        assertEquals(2L, updated.single().sessionSequence)
        assertEquals(startedAtMillis, updated.single().sessionStartedAtMillis)
    }

    @Test
    fun finalizingSessionKeepsAlreadyTerminalFilesUntouched() {
        val queues = linkedMapOf(
            "current" to linkedMapOf(
                "done" to ActiveTransferFile(
                    "current", "done", "done.txt", 3L, 3L,
                    Status.COMPLETED, 1, startedAtMillis,
                    ActiveTransferFile.Direction.OUTGOING
                ),
                "cancelled" to ActiveTransferFile(
                    "current", "cancelled", "cancelled.txt", 1L, 5L,
                    Status.CANCELLED, 1, startedAtMillis,
                    ActiveTransferFile.Direction.OUTGOING
                )
            )
        )

        val updated = finalizeOutgoingSessions(
            queues,
            setOf("current"),
            ActiveTransferFile.Status.FAILED
        )

        assertTrue(updated.isEmpty())
        assertEquals(ActiveTransferFile.Status.COMPLETED, queues["current"]!!["done"]!!.status)
        assertEquals(ActiveTransferFile.Status.CANCELLED, queues["current"]!!["cancelled"]!!.status)
    }

    @Test
    fun groupsSessionsWithPeerAliasAndErrorMessageIndependently() {
        val deviceAFile = ActiveTransferFile(
            "session-a", "f1", "report.pdf", 0L, 100L, Status.FAILED,
            1L, startedAtMillis, Direction.OUTGOING, peerAlias = "Device A", errorMessage = "Rejected"
        )
        val deviceBFile = ActiveTransferFile(
            "session-b", "f2", "report.pdf", 100L, 100L, Status.COMPLETED,
            2L, startedAtMillis + 5, Direction.OUTGOING, peerAlias = "Device B"
        )

        val sessions = groupTransferSessions(listOf(deviceAFile, deviceBFile), TransferSortOrder.NEWEST_FIRST)

        assertEquals(2, sessions.size)
        assertEquals("Device B", sessions[0].peerAlias)
        assertEquals(null, sessions[0].errorMessage)
        assertEquals("Device A", sessions[1].peerAlias)
        assertEquals("Rejected", sessions[1].errorMessage)
    }
}
