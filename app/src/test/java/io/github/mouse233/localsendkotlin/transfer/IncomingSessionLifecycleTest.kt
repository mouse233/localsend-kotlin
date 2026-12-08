package io.github.mouse233.localsendkotlin.transfer

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IncomingSessionLifecycleTest {
    private val timeout = IncomingTransferManager.SESSION_IDLE_TIMEOUT_MS

    @Test
    fun idleSessionExpiresAfterTimeout() {
        assertTrue(IncomingTransferManager.isIdleExpired(1_000L, 1_000L + timeout, anyFileWriting = false, timeoutMillis = timeout))
    }

    @Test
    fun recentlyActiveSessionIsKept() {
        assertFalse(IncomingTransferManager.isIdleExpired(1_000L, 1_000L + timeout - 1, anyFileWriting = false, timeoutMillis = timeout))
    }

    @Test
    fun sessionWithAnUploadInProgressNeverExpires() {
        assertFalse(IncomingTransferManager.isIdleExpired(0L, 10 * timeout, anyFileWriting = true, timeoutMillis = timeout))
    }

    @Test
    fun senderWaitsLongerForPrepareResponseThanReceiverWaitsForTheUser() {
        // Regression: the sender used a 30 s read timeout while the receiver waited up to 60 s,
        // so accepting after 30 s failed on the sender and left an orphaned session behind.
        assertTrue(UploadClient.PREPARE_RESPONSE_TIMEOUT_SECONDS > IncomingTransferManager.DECISION_TIMEOUT_SECONDS)
    }
}
