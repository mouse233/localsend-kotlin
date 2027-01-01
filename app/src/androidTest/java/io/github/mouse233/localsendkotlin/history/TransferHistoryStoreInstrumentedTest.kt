package io.github.mouse233.localsendkotlin.history

import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import io.github.mouse233.localsendkotlin.model.ActiveTransferFile
import io.github.mouse233.localsendkotlin.model.ActiveTransferFile.Direction.INCOMING
import io.github.mouse233.localsendkotlin.model.ActiveTransferFile.Direction.OUTGOING
import io.github.mouse233.localsendkotlin.model.ActiveTransferFile.Status.CANCELLED
import io.github.mouse233.localsendkotlin.model.ActiveTransferFile.Status.COMPLETED
import io.github.mouse233.localsendkotlin.model.ActiveTransferFile.Status.FAILED
import io.github.mouse233.localsendkotlin.model.ActiveTransferFile.Status.TRANSFERRING
import io.github.mouse233.localsendkotlin.model.TransferSortOrder
import io.github.mouse233.localsendkotlin.model.groupTransferSessions
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class TransferHistoryStoreInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val testDatabase = "transfer-history-instrumented-test.db"

    @Before
    @After
    fun deleteTestDatabase() {
        context.deleteDatabase(testDatabase)
    }

    @Test
    fun restoresFinishedSessionsInStartOrderAndSkipsActiveFiles() {
        val received = ActiveTransferFile(
            "incoming", "pdf", "Scan.pdf", 12, 12, COMPLETED, 2, 1_000,
            INCOMING, Uri.parse("content://media/external/downloads/1"), "application/pdf", "Scanner"
        )
        val sent = received.copy(
            sessionId = "outgoing", fileId = "part-one", status = FAILED, sessionSequence = 1,
            direction = OUTGOING, errorMessage = "Connection lost"
        )
        withStore { store ->
            store.add(listOf(received), finishedAt = 1_200)
            store.add(listOf(sent, sent.copy(fileId = "part-two", status = CANCELLED)), finishedAt = 1_400)
            store.add(listOf(received.copy(status = TRANSFERRING)), finishedAt = 1_300)
        }

        withStore { store ->
            val sessions = groupTransferSessions(store.list(0), TransferSortOrder.NEWEST_FIRST)
            assertEquals(listOf(INCOMING, OUTGOING), sessions.map { it.direction })
            val restored = sessions.first().files.single()
            assertEquals(received.copy(
                sessionId = restored.sessionId, sessionSequence = restored.sessionSequence, finishedAtMillis = 1_200
            ), restored)
            assertEquals(listOf(FAILED, CANCELLED), sessions.last().files.map { it.status })
            assertEquals(sent.errorMessage, sessions.last().errorMessage)
        }
    }

    @Test
    fun expiresWholeSessionsAtTheCutoffAndClearsTheRestAcrossReopen() {
        val file = ActiveTransferFile("transfer", "a", "a.txt", 1, 1, COMPLETED, 1, 1_000)
        withStore { store ->
            store.add(listOf(file, file.copy(fileId = "b")), finishedAt = 1_500)
            store.add(listOf(file.copy(fileId = "c")), finishedAt = 1_501)
            assertEquals(listOf("c"), store.list(1_500).map { it.fileId })
            store.deleteExpired(1_500)
        }

        withStore { store ->
            assertEquals(listOf("c"), store.list(0).map { it.fileId })
            store.clear()
        }
        assertFalse(context.getDatabasePath(testDatabase).exists())
        withStore { store ->
            store.clear()
            assertFalse(context.getDatabasePath(testDatabase).exists())
            assertTrue(store.list(0).isEmpty())
        }
    }

    @Test
    fun restoresLargeBatchesAndBothNeighboringSessions() {
        val file = ActiveTransferFile("batch", "a", "a.pdf", 1, 1, COMPLETED, 1, 1_000)
        val batch = List(6_000) { index ->
            file.copy(fileId = index.toString(), fileName = "scan-$index-" + "文".repeat(110) + ".pdf")
        }
        withStore { store ->
            store.add(listOf(file.copy(fileId = "before")), finishedAt = 1_100)
            store.add(batch, finishedAt = 1_200)
            store.add(listOf(file.copy(fileId = "after")), finishedAt = 1_300)
        }
        withStore { store ->
            val records = store.list(0)
            assertEquals(batch.size + 2, records.size)
            assertEquals("before", records.first().fileId)
            assertEquals("after", records.last().fileId)
            assertEquals(batch.map { it.fileName }, records.drop(1).dropLast(1).map { it.fileName })
        }
    }

    private fun withStore(block: (TransferHistoryStore) -> Unit) {
        val store = TransferHistoryStore(context, testDatabase)
        try {
            block(store)
        } finally {
            store.close()
        }
    }
}
