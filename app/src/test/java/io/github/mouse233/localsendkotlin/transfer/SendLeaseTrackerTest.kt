package io.github.mouse233.localsendkotlin.transfer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SendLeaseTrackerTest {
    @Test
    fun tempFileIsRetainedUntilAllSessionsAndPendingQueueReleaseIt() {
        val tracker = SendLeaseTracker()
        val uri = "content://app.fileprovider/cache/send_temp/msg.txt"
        val path = "/cache/send_temp/msg.txt"
        tracker.registerTempFile(uri, path)
        tracker.acquireLease("session-a", listOf(uri))
        tracker.acquireLease("session-b", listOf(uri))

        // Still held by session-a, session-b, and pending queue.
        assertTrue(tracker.drainUnreferencedTempFiles(setOf(uri)).isEmpty())

        // Session A releases and pending queue clears; session B still needs the file.
        tracker.releaseLease("session-a")
        assertTrue(tracker.drainUnreferencedTempFiles(emptySet()).isEmpty())

        // Re-added to pending queue (Send again) before session B is cleared.
        tracker.releaseLease("session-b")
        assertTrue(tracker.drainUnreferencedTempFiles(setOf(uri)).isEmpty())

        // Pending queue cleared with no active leases -> safe to delete.
        assertEquals(listOf(path), tracker.drainUnreferencedTempFiles(emptySet()))
        // Drained once; subsequent sweep does not emit it again.
        assertTrue(tracker.drainUnreferencedTempFiles(emptySet()).isEmpty())
    }

    @Test
    fun treeAndProtectedPermissionsAreOnlyReleasedWhenUnreferenced() {
        val tracker = SendLeaseTracker()
        val receiveTree = "content://com.android.externalstorage.documents/tree/primary%3AReceive"
        val sendTree = "content://com.android.externalstorage.documents/tree/primary%3ASend"
        val childUri = "content://com.android.externalstorage.documents/tree/primary%3ASend/document/primary%3ASend%2Fa.txt"
        val sendFile = "content://com.android.externalstorage.documents/document/primary%3ADoc.pdf"

        tracker.registerOwnedTreePermission(sendTree, "com.android.externalstorage.documents", "primary:Send")
        tracker.registerOwnedTreePermission(receiveTree, "com.android.externalstorage.documents", "primary:Receive")
        tracker.registerOwnedFilePermission(sendFile)
        tracker.acquireLease("lease-1", listOf(childUri, sendFile))

        val resolveTree: (String) -> SendLeaseTracker.TreeDescriptor? = { key ->
            when (key) {
                childUri, sendTree -> SendLeaseTracker.TreeDescriptor("com.android.externalstorage.documents", "primary:Send")
                else -> null
            }
        }

        // Held by lease-1.
        assertTrue(tracker.drainUnreferencedFilePermissions(emptySet(), setOf(receiveTree)).isEmpty())
        assertTrue(tracker.drainUnreferencedTreePermissions(emptySet(), setOf(receiveTree), resolveTree).isEmpty())

        // Lease released; protected receiveTree must never be drained.
        tracker.releaseLease("lease-1")
        assertEquals(listOf(sendFile), tracker.drainUnreferencedFilePermissions(emptySet(), setOf(receiveTree)))
        assertEquals(listOf(sendTree), tracker.drainUnreferencedTreePermissions(emptySet(), setOf(receiveTree), resolveTree))
    }

    @Test
    fun scanLeaseProtectsTreePermissionUntilScanResultsEnterPendingQueue() {
        val tracker = SendLeaseTracker()
        val sendTree = "content://com.android.externalstorage.documents/tree/primary%3AScanDir"
        val childUri = "content://com.android.externalstorage.documents/tree/primary%3AScanDir/document/primary%3AScanDir%2Fitem.png"
        val resolveTree: (String) -> SendLeaseTracker.TreeDescriptor? = { key ->
            when (key) {
                sendTree, childUri -> SendLeaseTracker.TreeDescriptor("com.android.externalstorage.documents", "primary:ScanDir")
                else -> null
            }
        }
        tracker.registerOwnedTreePermission(sendTree, "com.android.externalstorage.documents", "primary:ScanDir")
        tracker.acquireLease("folder-scan-1", listOf(sendTree))

        // Even while PendingSendRepository is still empty during scanning, another prune must not drop sendTree.
        assertTrue(tracker.drainUnreferencedTreePermissions(emptySet(), emptySet(), resolveTree).isEmpty())

        // Once childUri enters pending queue and scan lease releases, parent tree remains protected.
        tracker.releaseLease("folder-scan-1")
        assertTrue(tracker.drainUnreferencedTreePermissions(setOf(childUri), emptySet(), resolveTree).isEmpty())

        // Only after pending queue clears can sendTree be released.
        assertEquals(listOf(sendTree), tracker.drainUnreferencedTreePermissions(emptySet(), emptySet(), resolveTree))
    }
}
