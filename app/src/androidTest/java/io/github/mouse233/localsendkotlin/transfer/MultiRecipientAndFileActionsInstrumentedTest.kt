package io.github.mouse233.localsendkotlin.transfer

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.view.View
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.RootMatchers.isPlatformPopup
import androidx.test.espresso.matcher.ViewMatchers.hasDescendant
import androidx.test.espresso.matcher.ViewMatchers.hasSibling
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withParent
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.platform.app.InstrumentationRegistry
import fi.iki.elonen.NanoHTTPD
import io.github.mouse233.localsendkotlin.BuildConfig
import io.github.mouse233.localsendkotlin.MainActivity
import io.github.mouse233.localsendkotlin.R
import io.github.mouse233.localsendkotlin.SettingsActivity
import io.github.mouse233.localsendkotlin.TransferCenterActivity
import io.github.mouse233.localsendkotlin.discovery.LocalIdentity
import io.github.mouse233.localsendkotlin.model.ActiveTransferFile.Status
import io.github.mouse233.localsendkotlin.model.PendingSendFile
import io.github.mouse233.localsendkotlin.model.RemoteDevice
import io.github.mouse233.localsendkotlin.model.TransferSortOrder
import io.github.mouse233.localsendkotlin.protocol.LocalSendProtocol
import io.github.mouse233.localsendkotlin.settings.AppLocale
import io.github.mouse233.localsendkotlin.settings.AppSettings
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.hamcrest.CoreMatchers.allOf
import org.hamcrest.CoreMatchers.not
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class MultiRecipientAndFileActionsInstrumentedTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val settings get() = AppSettings(context)
    private lateinit var originalLanguage: String
    private lateinit var originalOrder: TransferSortOrder
    private var originalOpenTransferCenter = true

    @Before
    fun rememberPreferences() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            instrumentation.uiAutomation.grantRuntimePermission(
                context.packageName,
                Manifest.permission.POST_NOTIFICATIONS
            )
        }
        originalLanguage = settings.language()
        originalOrder = settings.transferSortOrder()
        originalOpenTransferCenter = settings.openTransferCenterWhenSending()
        settings.setLanguage(AppLocale.ENGLISH)
        settings.setTransferSortOrder(TransferSortOrder.NEWEST_FIRST)
        PendingSendRepository.clear()
        SendResourceStore.releaseAllLeases(context)
    }

    @After
    fun restorePreferences() {
        PendingSendRepository.clear()
        SendResourceStore.releaseAllLeases(context)
        settings.setLanguage(originalLanguage)
        settings.setTransferSortOrder(originalOrder)
        settings.setOpenTransferCenterWhenSending(originalOpenTransferCenter)
    }

    @Test
    fun multiRecipientFailureOnOneDeviceDoesNotAffectOtherRecipients() {
        val acceptingPeer = MockPeer(sessionId = "peer-a", rejectPrepare = false)
        val rejectingPeer = MockPeer(sessionId = "peer-b", rejectPrepare = true)
        val tempUri = SendResourceStore.createTempTextFile(context, "multi-recipient payload")
        val tempFile = File(SendResourceStore.tempDir(context), tempUri.lastPathSegment!!)
        PendingSendRepository.replace(listOf(PendingSendFile(tempUri, tempFile.name, tempFile.length(), "text/plain", "multi-recipient payload")))
        acceptingPeer.start()
        rejectingPeer.start()
        try {
            withService { service ->
                val deviceA = RemoteDevice("Peer A", "Desktop", "desktop", "fp-a", "127.0.0.1", acceptingPeer.listeningPort, "http", true)
                val deviceB = RemoteDevice("Peer B", "Desktop", "desktop", "fp-b", "127.0.0.1", rejectingPeer.listeningPort, "http", true)

                instrumentation.runOnMainSync {
                    service.send(listOf(tempUri), deviceA, "multi-recipient payload", concurrent = true)
                    service.send(listOf(tempUri), deviceB, "multi-recipient payload", concurrent = true)
                    PendingSendRepository.clear()
                    SendResourceStore.pruneUnused(context)
                }

                awaitStatus(service, "Peer A", Status.COMPLETED)
                awaitStatus(service, "Peer B", Status.FAILED)

                val snapshot = service.transferFilesSnapshot()
                assertEquals(Status.COMPLETED, snapshot.single { it.peerAlias == "Peer A" }.status)
                val failedB = snapshot.single { it.peerAlias == "Peer B" }
                assertEquals(Status.FAILED, failedB.status)
                assertEquals(AppLocale.text(context, R.string.send_status_rejected), failedB.errorMessage)
                // Temp file must still exist while retained by Transfer Center sessions.
                assertTrue(tempFile.exists())

                ActivityScenario.launch(TransferCenterActivity::class.java).use {
                    onView(withText("Peer A")).check(matches(isDisplayed()))
                    onView(withText("Peer B")).check(matches(isDisplayed()))
                }

                instrumentation.runOnMainSync {
                    service.clearDeviceSendStatuses()
                    service.clearFinishedTransferSessions()
                }
                awaitFileDeleted(tempFile)
            }
        } finally {
            acceptingPeer.stop()
            rejectingPeer.stop()
            tempFile.delete()
        }
    }

    @Test
    fun multipleRecipientsKeepsQueueAndShowsPerDeviceLogsInMainActivity() {
        val slowEntered = CountDownLatch(1)
        val slowRelease = CountDownLatch(1)
        val slowUploadEntered = CountDownLatch(1)
        val slowUploadRelease = CountDownLatch(1)
        val slowPeer = MockPeer(
            sessionId = "peer-slow",
            rejectPrepare = false,
            prepareEntered = slowEntered,
            prepareGate = slowRelease,
            uploadEntered = slowUploadEntered,
            uploadGate = slowUploadRelease
        )
        val acceptingPeer = MockPeer(sessionId = "peer-fast", rejectPrepare = false)
        val rejectingPeer = MockPeer(sessionId = "peer-reject", rejectPrepare = true)
        val outgoingFile = File.createTempFile("multi-ui", ".txt", context.cacheDir).apply { writeText("multi-ui payload") }
        val uri = FileProvider.getUriForFile(context, "${BuildConfig.APPLICATION_ID}.fileprovider", outgoingFile)
        slowPeer.start()
        acceptingPeer.start()
        rejectingPeer.start()
        try {
            withService { service ->
                val slowDevice = RemoteDevice("Slow Peer", "Desktop", "desktop", "fp-slow", "127.0.0.1", slowPeer.listeningPort, "http", true)
                val acceptDevice = RemoteDevice("Accept Peer", "Phone", "mobile", "fp-fast", "127.0.0.1", acceptingPeer.listeningPort, "http", true)
                val rejectDevice = RemoteDevice("Reject Peer", "Tablet", "mobile", "fp-reject", "127.0.0.1", rejectingPeer.listeningPort, "http", true)

                PendingSendRepository.replace(listOf(PendingSendFile(uri, outgoingFile.name, outgoingFile.length(), "text/plain", null)))

                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    onView(withId(R.id.pending_send_bar)).check(matches(isDisplayed()))

                    onView(withId(R.id.send_mode_button)).perform(click())
                    onView(withText(R.string.send_mode_multiple)).perform(click())

                    val devices = listOf(slowDevice, acceptDevice, rejectDevice)
                    injectDevicesAndAwait(scenario, devices, "Slow Peer")

                    var initialHeight = 0
                    scenario.onActivity { activity ->
                        val recycler = activity.findViewById<RecyclerView>(R.id.device_list)
                        initialHeight = recycler.findViewHolderForAdapterPosition(0)!!.itemView.height
                        assertTrue(initialHeight > 0)
                    }

                    // Tapping Slow Peer starts sending immediately while staying on MainActivity and keeping the queue.
                    onView(withText("Slow Peer")).perform(click())
                    assertTrue(slowEntered.await(5, TimeUnit.SECONDS))
                    onView(withId(R.id.pending_send_bar)).check(matches(isDisplayed()))
                    assertEquals(listOf(uri), PendingSendRepository.uris())
                    awaitDeviceLog("Slow Peer", AppLocale.text(context, R.string.send_status_waiting_response))

                    // Waiting state must NOT show a progress bar and must keep exact row height.
                    scenario.onActivity { activity ->
                        val row = activity.findViewById<RecyclerView>(R.id.device_list)
                            .findViewHolderForAdapterPosition(0)!!.itemView
                        assertEquals(View.GONE, row.findViewById<View>(R.id.device_transfer_progress).visibility)
                        assertEquals(initialHeight, row.height)
                    }

                    // Concurrently tap Accept Peer and Reject Peer without re-selecting files.
                    onView(withText("Accept Peer")).perform(click())
                    onView(withText("Reject Peer")).perform(click())

                    awaitStatus(service, "Accept Peer", Status.COMPLETED)
                    awaitStatus(service, "Reject Peer", Status.FAILED)

                    awaitDeviceLog("Accept Peer", AppLocale.text(context, R.string.send_status_finished))
                    awaitDeviceLog("Reject Peer", AppLocale.text(context, R.string.send_status_rejected))
                    onView(withId(R.id.pending_send_bar)).check(matches(isDisplayed()))
                    assertEquals(listOf(uri), PendingSendRepository.uris())

                    // Let Slow Peer enter SENDING and verify line 2 swaps to ProgressBar with unchanged row height.
                    slowRelease.countDown()
                    assertTrue(slowUploadEntered.await(5, TimeUnit.SECONDS))
                    awaitRowProgressVisible(scenario, 0, initialHeight)

                    // Complete Slow Peer and verify its row transitions to Finished with unchanged height.
                    slowUploadRelease.countDown()
                    awaitStatus(service, "Slow Peer", Status.COMPLETED)
                    awaitDeviceLog("Slow Peer", AppLocale.text(context, R.string.send_status_finished))
                    scenario.onActivity { activity ->
                        val row = activity.findViewById<RecyclerView>(R.id.device_list)
                            .findViewHolderForAdapterPosition(0)!!.itemView
                        assertEquals(View.GONE, row.findViewById<View>(R.id.device_transfer_progress).visibility)
                        assertEquals(initialHeight, row.height)
                    }

                    // Switch back to Single recipient preserves device statuses.
                    onView(withId(R.id.send_mode_button)).perform(click())
                    onView(withText(R.string.send_mode_single)).perform(click())
                    awaitDeviceLog("Slow Peer", AppLocale.text(context, R.string.send_status_finished))
                }

                instrumentation.runOnMainSync {
                    service.clearDeviceSendStatuses()
                    service.clearFinishedTransferSessions()
                }
            }
        } finally {
            slowRelease.countDown()
            slowUploadRelease.countDown()
            slowPeer.stop()
            acceptingPeer.stop()
            rejectingPeer.stop()
            outgoingFile.delete()
        }
    }

    @Test
    fun singleRecipientWithoutOpeningTransferCenterShowsProgressAndKeepsConcurrentDeviceLogs() {
        settings.setOpenTransferCenterWhenSending(false)
        val uploadEnteredA = CountDownLatch(1)
        val uploadReleaseA = CountDownLatch(1)
        val peerA = MockPeer(
            sessionId = "single-a",
            rejectPrepare = false,
            uploadEntered = uploadEnteredA,
            uploadGate = uploadReleaseA
        )
        val peerB = MockPeer(sessionId = "single-b", rejectPrepare = false)
        val file1 = File.createTempFile("single-1", ".txt", context.cacheDir).apply { writeText("payload-1") }
        val file2 = File.createTempFile("single-2", ".txt", context.cacheDir).apply { writeText("payload-2") }
        val uri1 = FileProvider.getUriForFile(context, "${BuildConfig.APPLICATION_ID}.fileprovider", file1)
        val uri2 = FileProvider.getUriForFile(context, "${BuildConfig.APPLICATION_ID}.fileprovider", file2)
        peerA.start()
        peerB.start()
        try {
            withService { service ->
                val deviceA = RemoteDevice("Single Peer A", "Desktop", "desktop", "fp-sa", "127.0.0.1", peerA.listeningPort, "http", true)
                val deviceB = RemoteDevice("Single Peer B", "Phone", "mobile", "fp-sb", "127.0.0.1", peerB.listeningPort, "http", true)
                PendingSendRepository.replace(listOf(PendingSendFile(uri1, file1.name, file1.length(), "text/plain", null)))

                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    injectDevicesAndAwait(scenario, listOf(deviceA, deviceB), "Single Peer A")

                    var initialHeight = 0
                    scenario.onActivity { activity ->
                        initialHeight = activity.findViewById<RecyclerView>(R.id.device_list)
                            .findViewHolderForAdapterPosition(0)!!.itemView.height
                    }

                    // Send file1 to Peer A in Single recipient mode without opening Transfer Center.
                    onView(withText("Single Peer A")).perform(click())
                    assertTrue(uploadEnteredA.await(5, TimeUnit.SECONDS))
                    assertTrue(PendingSendRepository.uris().isEmpty())
                    awaitRowProgressVisible(scenario, 0, initialHeight)

                    // Pick a different file2 and send concurrently to Peer B while Peer A is still sending.
                    scenario.moveToState(Lifecycle.State.STARTED)
                    PendingSendRepository.replace(listOf(PendingSendFile(uri2, file2.name, file2.length(), "text/plain", null)))
                    scenario.moveToState(Lifecycle.State.RESUMED)
                    onView(withText("Single Peer B")).perform(click())
                    awaitStatus(service, "Single Peer B", Status.COMPLETED)
                    awaitDeviceLog("Single Peer B", AppLocale.text(context, R.string.send_status_finished))

                    // Peer A finishes cleanly afterwards and transitions from progress bar to Finished.
                    uploadReleaseA.countDown()
                    awaitStatus(service, "Single Peer A", Status.COMPLETED)
                    awaitDeviceLog("Single Peer A", AppLocale.text(context, R.string.send_status_finished))

                    // When Peer A disappears and is rediscovered, finished status clears back to device details.
                    instrumentation.runOnMainSync {
                        service.onDevicesChanged(listOf(deviceA, deviceB))
                        service.onDevicesChanged(listOf(deviceB))
                    }
                    assertFalse(deviceA.selectionKey() in service.deviceSendStatusesSnapshot())
                    instrumentation.runOnMainSync {
                        service.onDevicesChanged(listOf(deviceA, deviceB))
                    }
                    awaitDeviceLog(
                        "Single Peer A",
                        context.getString(R.string.device_details_format, "Desktop", "127.0.0.1", peerA.listeningPort)
                    )
                }

                instrumentation.runOnMainSync {
                    service.clearDeviceSendStatuses()
                    service.clearFinishedTransferSessions()
                }
            }
        } finally {
            uploadReleaseA.countDown()
            peerA.stop()
            peerB.stop()
            file1.delete()
            file2.delete()
        }
    }

    @Test
    fun transferCenterSendAgainRequeuesCompletedFileAndOpensMainActivity() {
        val peer = MockPeer(sessionId = "peer-resend", rejectPrepare = false)
        val outgoingFile = File.createTempFile("resend", ".txt", context.cacheDir).apply { writeText("resend content") }
        val uri = FileProvider.getUriForFile(context, "${BuildConfig.APPLICATION_ID}.fileprovider", outgoingFile)
        peer.start()
        try {
            withService { service ->
                val device = RemoteDevice("Resend Peer", "Desktop", "desktop", "fp-resend", "127.0.0.1", peer.listeningPort, "http", true)
                instrumentation.runOnMainSync { service.send(listOf(uri), device) }
                awaitStatus(service, "Resend Peer", Status.COMPLETED)

                ActivityScenario.launch(TransferCenterActivity::class.java).use {
                    // Tapping the file row itself must not open the file.
                    onView(withText(outgoingFile.name)).perform(click())
                    onView(withId(R.id.active_transfer_more)).check(matches(isDisplayed())).perform(click())
                    onView(withText(R.string.open_file)).inRoot(isPlatformPopup()).check(matches(isDisplayed()))
                    onView(withText(R.string.share_file)).inRoot(isPlatformPopup()).check(matches(isDisplayed()))
                    onView(withText(R.string.send_again)).inRoot(isPlatformPopup()).perform(click())

                    onView(withId(R.id.pending_send_bar)).check(matches(isDisplayed()))
                    assertEquals(listOf(uri), PendingSendRepository.uris())
                }
                instrumentation.runOnMainSync { service.clearFinishedTransferSessions() }
            }
        } finally {
            peer.stop()
            outgoingFile.delete()
        }
    }

    @Test
    fun checkReadableHandlesMissingFileGracefully() {
        val tempFile = File.createTempFile("deleted-check", ".txt", context.cacheDir).apply { writeText("bye") }
        val uri = FileProvider.getUriForFile(context, "${BuildConfig.APPLICATION_ID}.fileprovider", tempFile)
        assertTrue(TransferFileActions.checkReadable(context, uri, tempFile.name, tempFile.length(), "text/plain") is TransferFileActions.FileAccessResult.Readable)
        assertTrue(tempFile.delete())
        assertEquals(
            TransferFileActions.FileAccessResult.NotFound,
            TransferFileActions.checkReadable(context, uri, tempFile.name, 3L, "text/plain")
        )
    }

    @Test
    fun resolveFolderTargetSupportsSendingDocumentAndDownloadsUris() {
        val extUri = Uri.parse("content://com.android.externalstorage.documents/document/primary%3ADownload%2Fsample.txt")
        val extTarget = TransferFileActions.resolveFolderTarget(context, extUri)
        assertTrue(extTarget != null && extTarget.documentUri != null && extTarget.fileDocumentUri == extUri)
        assertTrue(TransferFileActions.canShowInFolder(context, extUri))

        val rawDownloadUri = Uri.parse("content://com.android.providers.downloads.documents/document/raw%3A%2Fstorage%2Femulated%2F0%2FDownload%2Fsample.txt")
        assertTrue(TransferFileActions.canShowInFolder(context, rawDownloadUri))

        val msfDownloadUri = Uri.parse("content://com.android.providers.downloads.documents/document/msf%3A1234")
        val msfTarget = TransferFileActions.resolveFolderTarget(context, msfDownloadUri)
        assertTrue(msfTarget != null && msfTarget.isDownloads && msfTarget.fileDocumentUri == msfDownloadUri)
        assertTrue(TransferFileActions.canShowInFolder(context, msfDownloadUri))

        val tempUri = Uri.parse("content://com.android.externalstorage.documents/document/primary%3ADownload%2Fsample.txt")
        val pickerUri = Uri.parse("content://media/picker/0/com.android.providers.media.photopicker/media/10001")
        assertFalse(TransferFileActions.canShowInFolder(context, pickerUri))
        assertTrue(TransferFileActions.canShowInFolder(context, tempUri))

        val syntheticFileUri = Uri.parse("file:///storage/emulated/0/.transforms/synthetic/picker/0/com.android.providers.media.photopicker/media/10001.jpg")
        assertFalse(TransferFileActions.canShowInFolder(context, syntheticFileUri))

        // Removable storage is addressed by its volume UUID and cannot be reached as a local file.
        val sdCardDocumentUri = Uri.parse("content://com.android.externalstorage.documents/document/1234-5678%3ADownload%2Fsample.txt")
        val sdCardTarget = TransferFileActions.resolveFolderTarget(context, sdCardDocumentUri)
        assertEquals(
            "content://com.android.externalstorage.documents/document/1234-5678%3ADownload",
            sdCardTarget?.documentUri.toString()
        )
        assertEquals(null, sdCardTarget?.localDirectory)
        assertFalse(sdCardTarget?.isDownloads == true)
        assertTrue(TransferFileActions.canShowInFolder(context, sdCardDocumentUri))
        assertTrue(
            TransferFileActions.canShowInFolder(
                context,
                Uri.parse("content://com.android.externalstorage.documents/tree/1234-5678%3ADownload/document/1234-5678%3ADownload%2Fsample.txt")
            )
        )
        assertFalse(TransferFileActions.canShowInFolder(context, Uri.parse("content://com.example.other.provider/document/42")))
    }

    @Test
    fun rapidDuplicateSendToSameActiveDeviceIsRejectedAtServiceLayer() {
        val prepareEntered = CountDownLatch(1)
        val prepareGate = CountDownLatch(1)
        val slowPeer = MockPeer(
            sessionId = "dup-peer",
            rejectPrepare = false,
            prepareEntered = prepareEntered,
            prepareGate = prepareGate
        )
        val outgoingFile = File.createTempFile("dup-guard", ".txt", context.cacheDir).apply { writeText("dup payload") }
        val uri = FileProvider.getUriForFile(context, "${BuildConfig.APPLICATION_ID}.fileprovider", outgoingFile)
        slowPeer.start()
        try {
            withService { service ->
                val device = RemoteDevice("Dup Peer", "Desktop", "desktop", "fp-dup", "127.0.0.1", slowPeer.listeningPort, "http", true)
                var firstStarted = false
                var secondStarted = true
                instrumentation.runOnMainSync {
                    firstStarted = service.send(listOf(uri), device, concurrent = true, deduplicateActive = true)
                    secondStarted = service.send(listOf(uri), device, concurrent = true, deduplicateActive = true)
                }
                assertTrue(firstStarted)
                assertFalse(secondStarted)
                assertTrue(prepareEntered.await(5, TimeUnit.SECONDS))
                prepareGate.countDown()
                awaitStatus(service, "Dup Peer", Status.COMPLETED)
                assertEquals(1, slowPeer.prepareCallCount.get())
                instrumentation.runOnMainSync {
                    service.clearDeviceSendStatuses()
                    service.clearFinishedTransferSessions()
                }
            }
        } finally {
            prepareGate.countDown()
            slowPeer.stop()
            outgoingFile.delete()
        }
    }

    @Test
    fun concurrentMultiRecipientUploadsReuseSharedSha256() {
        val originalCreateChecksums = settings.createChecksums()
        settings.setCreateChecksums(true)
        val peerA = MockPeer(sessionId = "hash-a", rejectPrepare = false)
        val peerB = MockPeer(sessionId = "hash-b", rejectPrepare = false)
        val outgoingFile = File.createTempFile("shared-hash", ".bin", context.cacheDir).apply {
            writeBytes(ByteArray(128 * 1024) { index -> (index and 0xFF).toByte() })
        }
        val uri = FileProvider.getUriForFile(context, "${BuildConfig.APPLICATION_ID}.fileprovider", outgoingFile)
        val uploadClient = UploadClient(context, LocalIdentity(context))
        peerA.start()
        peerB.start()
        try {
            val deviceA = RemoteDevice("Hash Peer A", "Desktop", "desktop", "fp-ha", "127.0.0.1", peerA.listeningPort, "http", true)
            val deviceB = RemoteDevice("Hash Peer B", "Desktop", "desktop", "fp-hb", "127.0.0.1", peerB.listeningPort, "http", true)
            val done = CountDownLatch(2)
            val errors = CopyOnWriteArrayList<String>()
            fun listener() = object : UploadClient.Listener {
                override fun onStatus(message: String) = Unit
                override fun onPinRequired(device: RemoteDevice, attempt: Int, reply: (String?) -> Unit) = reply(null)
                override fun onPreparationStarted(sessionId: String, files: List<UploadClient.QueueFile>) = Unit
                override fun onChecksumProgress(sessionId: String, current: Int, total: Int) = Unit
                override fun onSessionPrepared(preparationSessionId: String, sessionId: String, files: List<UploadClient.QueueFile>) = Unit
                override fun onProgress(sessionId: String, fileId: String, fileName: String, fileIndex: Int, fileCount: Int, sent: Long, total: Long, totalSent: Long, totalBytes: Long) = Unit
                override fun onFileCompleted(sessionId: String, fileId: String) = Unit
                override fun onCompleted(names: List<String>) = done.countDown()
                override fun onCancelled() = done.countDown()
                override fun onError(message: String) {
                    errors += message
                    done.countDown()
                }
            }
            PendingSendRepository.replace(listOf(PendingSendFile(uri, outgoingFile.name, outgoingFile.length(), "application/octet-stream", null)))
            uploadClient.send(listOf(uri), deviceA, null, listener(), concurrent = true)
            uploadClient.send(listOf(uri), deviceB, null, listener(), concurrent = true)
            assertTrue(done.await(10, TimeUnit.SECONDS))
            assertTrue("Unexpected upload errors: $errors", errors.isEmpty())
            assertEquals(1, uploadClient.checksumComputationCount.get())
            assertEquals(1, peerA.capturedChecksums.size)
            assertEquals(1, peerB.capturedChecksums.size)
            assertEquals(peerA.capturedChecksums.single(), peerB.capturedChecksums.single())
            assertTrue(!peerA.capturedChecksums.single().isNullOrBlank())
        } finally {
            uploadClient.close()
            PendingSendRepository.clear()
            peerA.stop()
            peerB.stop()
            outgoingFile.delete()
            settings.setCreateChecksums(originalCreateChecksums)
        }
    }

    private fun injectDevicesAndAwait(
        scenario: ActivityScenario<MainActivity>,
        devices: List<RemoteDevice>,
        expectedText: String
    ) {
        val deadline = SystemClock.elapsedRealtime() + 5_000L
        while (SystemClock.elapsedRealtime() < deadline) {
            scenario.onActivity { it.onDevicesChanged(devices) }
            try {
                onView(withText(expectedText)).check(matches(isDisplayed()))
                return
            } catch (_: Throwable) {
                SystemClock.sleep(50L)
            }
        }
        onView(withText(expectedText)).check(matches(isDisplayed()))
    }

    private fun awaitRowProgressVisible(
        scenario: ActivityScenario<MainActivity>,
        position: Int,
        expectedHeight: Int
    ) {
        val deadline = SystemClock.elapsedRealtime() + 5_000L
        while (SystemClock.elapsedRealtime() < deadline) {
            var matched = false
            scenario.onActivity { activity ->
                val row = activity.findViewById<RecyclerView>(R.id.device_list)
                    .findViewHolderForAdapterPosition(position)?.itemView ?: return@onActivity
                val progress = row.findViewById<View>(R.id.device_transfer_progress)
                val details = row.findViewById<View>(R.id.device_details)
                if (progress.visibility == View.VISIBLE && details.visibility == View.INVISIBLE) {
                    assertEquals(expectedHeight, row.height)
                    matched = true
                }
            }
            if (matched) return
            SystemClock.sleep(25L)
        }
        error("Timed out waiting for row $position to show SENDING progress bar")
    }

    private fun awaitDeviceLog(peerAlias: String, expectedText: String) {
        val matcher = allOf(
            withId(R.id.device_details),
            withText(expectedText),
            withParent(hasSibling(hasDescendant(withText(peerAlias))))
        )
        val deadline = SystemClock.elapsedRealtime() + 5_000L
        while (SystemClock.elapsedRealtime() < deadline) {
            try {
                onView(matcher).check(matches(isDisplayed()))
                return
            } catch (_: Throwable) {
                SystemClock.sleep(50L)
            }
        }
        onView(matcher).check(matches(isDisplayed()))
    }

    private fun awaitFileDeleted(file: File) {
        // Lease release (and temp-file deletion) runs on the background history worker.
        val deadline = SystemClock.elapsedRealtime() + 10_000L
        while (SystemClock.elapsedRealtime() < deadline) {
            if (!file.exists()) return
            SystemClock.sleep(25L)
        }
        error("Timed out waiting for temp file to be deleted: $file")
    }

    private fun awaitStatus(service: TransferService, peerAlias: String, expected: Status) {
        val deadline = SystemClock.elapsedRealtime() + 10_000L
        while (SystemClock.elapsedRealtime() < deadline) {
            if (service.transferFilesSnapshot().any { it.peerAlias == peerAlias && it.status == expected }) return
            SystemClock.sleep(25L)
        }
        error("Timed out waiting for $peerAlias to reach $expected: ${service.transferFilesSnapshot()}")
    }

    private fun withService(block: (TransferService) -> Unit) {
        val connected = CountDownLatch(1)
        lateinit var service: TransferService
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                service = (binder as TransferService.LocalBinder).service()
                connected.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        ActivityScenario.launch(SettingsActivity::class.java).use {
            assertTrue(context.bindService(Intent(context, TransferService::class.java), connection, Context.BIND_AUTO_CREATE))
            try {
                assertTrue(connected.await(10, TimeUnit.SECONDS))
                block(service)
            } finally {
                context.unbindService(connection)
            }
        }
    }

    private class MockPeer(
        private val sessionId: String,
        private val rejectPrepare: Boolean,
        private val prepareEntered: CountDownLatch? = null,
        private val prepareGate: CountDownLatch? = null,
        private val uploadEntered: CountDownLatch? = null,
        private val uploadGate: CountDownLatch? = null
    ) : NanoHTTPD("127.0.0.1", 0) {
        val prepareCallCount = AtomicInteger(0)
        val capturedChecksums = CopyOnWriteArrayList<String?>()

        override fun serve(session: IHTTPSession): Response = when (session.uri) {
            LocalSendProtocol.PREPARE_UPLOAD_PATH -> {
                prepareCallCount.incrementAndGet()
                prepareEntered?.countDown()
                prepareGate?.await(10, TimeUnit.SECONDS)
                val body = mutableMapOf<String, String>()
                session.parseBody(body)
                if (rejectPrepare) {
                    newFixedLengthResponse(Response.Status.FORBIDDEN, MIME_PLAINTEXT, "Rejected")
                } else {
                    val filesObj = JSONObject(body.getValue("postData"))
                        .getJSONObject("files")
                    val fileIds = filesObj.keys().asSequence().toList()
                    fileIds.forEach { fileId ->
                        val sha = filesObj.getJSONObject(fileId).optString("sha256", null)
                        capturedChecksums += sha
                    }
                    val prepared = mapOf("sessionId" to sessionId, "files" to fileIds.associateWith { "token" })
                    newFixedLengthResponse(Response.Status.OK, "application/json", JSONObject(prepared).toString())
                }
            }
            LocalSendProtocol.UPLOAD_PATH -> {
                uploadEntered?.countDown()
                uploadGate?.await(10, TimeUnit.SECONDS)
                session.parseBody(mutableMapOf())
                newFixedLengthResponse(Response.Status.OK, MIME_PLAINTEXT, "")
            }
            else -> newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "")
        }
    }
}
