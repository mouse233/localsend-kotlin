package io.github.mouse233.localsendkotlin.transfer

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.content.res.Resources
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.text.format.DateFormat
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.FileProvider
import androidx.core.os.ConfigurationCompat
import androidx.core.view.children
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.UiController
import androidx.test.espresso.ViewAction
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.doesNotExist
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.hasDescendant
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.isEnabled
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withParent
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import fi.iki.elonen.NanoHTTPD
import io.github.mouse233.localsendkotlin.BuildConfig
import io.github.mouse233.localsendkotlin.MainActivity
import io.github.mouse233.localsendkotlin.R
import io.github.mouse233.localsendkotlin.ReceiveHistoryActivity
import io.github.mouse233.localsendkotlin.SettingsActivity
import io.github.mouse233.localsendkotlin.TransferCenterActivity
import io.github.mouse233.localsendkotlin.history.ReceiveHistoryStore
import io.github.mouse233.localsendkotlin.model.ActiveTransferFile
import io.github.mouse233.localsendkotlin.model.ReceivedFile
import io.github.mouse233.localsendkotlin.model.ActiveTransferFile.Status
import io.github.mouse233.localsendkotlin.model.DeviceInfo
import io.github.mouse233.localsendkotlin.model.RemoteDevice
import io.github.mouse233.localsendkotlin.model.TransferSortOrder
import io.github.mouse233.localsendkotlin.protocol.LocalSendProtocol
import io.github.mouse233.localsendkotlin.settings.AppLocale
import io.github.mouse233.localsendkotlin.settings.AppSettings
import io.github.mouse233.localsendkotlin.settings.TransferHistoryRetention
import io.github.mouse233.localsendkotlin.ui.ActiveTransferAdapter
import java.io.File
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.hamcrest.CoreMatchers.allOf
import org.hamcrest.CoreMatchers.not
import org.hamcrest.Matcher
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

class TransferCenterInstrumentedTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val settings get() = AppSettings(context)
    private lateinit var originalLanguage: String
    private lateinit var originalOrder: TransferSortOrder
    private lateinit var originalRetention: TransferHistoryRetention

    @Before
    fun rememberPreferences() {
        originalLanguage = settings.language()
        originalOrder = settings.transferSortOrder()
        originalRetention = settings.transferHistoryRetention()
        settings.setTransferHistoryRetention(TransferHistoryRetention.SERVICE_ONLY)
        settings.setLanguage(AppLocale.ENGLISH)
        settings.setTransferSortOrder(TransferSortOrder.NEWEST_FIRST)
    }

    @After
    fun restorePreferences() {
        settings.setLanguage(originalLanguage)
        settings.setTransferSortOrder(originalOrder)
        settings.setTransferHistoryRetention(originalRetention)
    }

    @Test
    fun receiveStaysAheadOfEarlierSendAfterPreparationAndRebinding() {
        val peer = WaitingUploadPeer()
        val outgoingFile = File.createTempFile("outbound", ".txt", context.cacheDir).apply { writeText("transfer test") }
        val uri = FileProvider.getUriForFile(context, "${BuildConfig.APPLICATION_ID}.fileprovider", outgoingFile)
        peer.start()
        try {
            withService { service ->
                ActivityScenario.launch(TransferCenterActivity::class.java).use {
                    val device = RemoteDevice("Test peer", "Test", "desktop", "", "127.0.0.1", peer.listeningPort, "http", true)
                    instrumentation.runOnMainSync { service.send(listOf(uri), device) }
                    assertTrue("Sender did not start preparation", peer.prepareRequested.await(10, TimeUnit.SECONDS))
                    val startedAt = service.transferFilesSnapshot().single { it.fileName == outgoingFile.name }.sessionStartedAtMillis
                    instrumentation.runOnMainSync {
                        service.onIncomingSessionPrepared("receive", receiveRequest("part-a.txt", "part-b.txt"))
                        service.onFileReceiveCancelled("receive", "part-a.txt", "part-a.txt", sessionComplete = false)
                    }
                    peer.releasePrepare.countDown()
                    awaitCompletedSend(service)
                    assertEquals(
                        startedAt,
                        service.transferFilesSnapshot().single { it.sessionId == "test-upload" }.sessionStartedAtMillis
                    )
                    assertTrue(fileTop("part-a.txt") < fileTop(outgoingFile.name))
                }

                ActivityScenario.launch(TransferCenterActivity::class.java).use {
                    assertTrue(fileTop("part-a.txt") < fileTop(outgoingFile.name))
                    val finishedHeaderHeight = assertSessionSummary(
                        R.string.transfer_session_sending, 1, outgoingFile.length(), outgoingFile.length(), canCancel = false
                    )
                    val activeHeaderHeight = assertSessionSummary(
                        R.string.transfer_session_receiving, 2, 0L, 24L, canCancel = true
                    )
                    assertEquals(finishedHeaderHeight, activeHeaderHeight)
                    onView(withId(R.id.transfer_center_clear_history)).perform(click())
                    onView(withId(android.R.id.button2)).perform(click())
                    onView(withText(outgoingFile.name)).check(matches(isDisplayed()))
                    onView(withId(R.id.transfer_center_clear_history)).perform(click())
                    onView(withId(android.R.id.button1)).perform(click())
                    onView(withText(outgoingFile.name)).check(doesNotExist())
                    onView(withText("part-a.txt")).check(matches(isDisplayed()))
                    onView(withText("part-b.txt")).check(matches(isDisplayed()))
                    onView(withId(R.id.transfer_center_clear_history)).check(matches(not(isEnabled())))
                }

                ActivityScenario.launch(TransferCenterActivity::class.java).use {
                    onView(withText(outgoingFile.name)).check(doesNotExist())
                    onView(withText("part-b.txt")).check(matches(isDisplayed()))
                    instrumentation.runOnMainSync {
                        service.onFileReceiveProgress("receive", "part-b.txt", "part-b.txt", 6, 12)
                    }
                    val active = service.transferFilesSnapshot().single { it.fileId == "part-b.txt" }
                    assertEquals(Status.TRANSFERRING, active.status)
                    assertEquals(6L, active.receivedBytes)
                    instrumentation.runOnMainSync {
                        service.onFileReceiveCancelled("receive", "part-b.txt", "part-b.txt", sessionComplete = true)
                    }
                    onView(withId(R.id.transfer_center_clear_history)).check(matches(isEnabled()))
                }
            }
        } finally {
            peer.releasePrepare.countDown()
            peer.stop()
            outgoingFile.delete()
        }
    }

    @Test
    fun serviceRestartRestoresFinishedSessionsAndClearingKeepsLaterCompletions() {
        settings.setTransferHistoryRetention(TransferHistoryRetention.ONE_WEEK)
        context.stopService(Intent(context, TransferService::class.java))
        instrumentation.waitForIdleSync()
        withService { service ->
            instrumentation.runOnMainSync {
                service.onIncomingSessionPrepared("finished-before-restart", receiveRequest("persisted.txt"))
                service.onFileReceiveCancelled("finished-before-restart", "persisted.txt", "persisted.txt", sessionComplete = true)
                service.onIncomingSessionPrepared("active-before-restart", receiveRequest("unfinished.txt"))
            }
        }

        withService(clearHistory = false) { service ->
            assertEquals(Status.CANCELLED, awaitHistoryFile(service, "persisted.txt").status)
            assertFalse(service.transferFilesSnapshot().any { it.fileName == "unfinished.txt" })
            instrumentation.runOnMainSync {
                service.clearFinishedTransferSessions()
                service.onIncomingSessionPrepared("finished-after-clear", receiveRequest("new.txt"))
                service.onFileReceiveFailed("finished-after-clear", "new.txt", "new.txt", sessionComplete = true)
            }
        }

        withService(clearHistory = false) { service ->
            assertEquals(Status.FAILED, awaitHistoryFile(service, "new.txt").status)
            assertFalse(service.transferFilesSnapshot().any { it.fileName == "persisted.txt" })
            instrumentation.runOnMainSync { service.clearFinishedTransferSessions() }
        }
    }

    @Test
    fun persistenceRequiresOptInAndTurningItOffRemovesSavedHistory() {
        context.stopService(Intent(context, TransferService::class.java))
        instrumentation.waitForIdleSync()
        withService { service ->
            finishCancelledTransfer(service, "memory-only.txt")
            assertEquals(Status.CANCELLED, service.transferFilesSnapshot().single().status)
        }

        settings.setTransferHistoryRetention(TransferHistoryRetention.ONE_HOUR)
        withService(clearHistory = false) { service ->
            finishCancelledTransfer(service, "saved.txt")
        }

        withService(clearHistory = false) { service ->
            assertEquals(Status.CANCELLED, awaitHistoryFile(service, "saved.txt").status)
            assertFalse(service.transferFilesSnapshot().any { it.fileName == "memory-only.txt" })
            finishCancelledTransfer(service, "current.txt")
            instrumentation.runOnMainSync {
                settings.setTransferHistoryRetention(TransferHistoryRetention.SERVICE_ONLY)
                service.refreshTransferHistory()
            }
            assertEquals(listOf("current.txt"), service.transferFilesSnapshot().map { it.fileName })
            val database = context.getDatabasePath("transfer-history.db")
            val deadline = SystemClock.elapsedRealtime() + 5_000L
            while (database.exists() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(25)
            assertFalse("Transfer history database still exists after disabling persistence", database.exists())
        }
    }

    @Test
    fun disablingHistoryInSettingsWhileStoppedClearsRecordsBeforeReenabling() {
        context.stopService(Intent(context, TransferService::class.java))
        instrumentation.waitForIdleSync()
        settings.setTransferHistoryRetention(TransferHistoryRetention.ONE_HOUR)
        withService { service -> finishCancelledTransfer(service, "private.txt") }
        instrumentation.waitForIdleSync()
        assertFalse(TransferServiceState.isRunning())

        ActivityScenario.launch(SettingsActivity::class.java).use {
            onView(withId(R.id.transfer_history_retention_row)).perform(scrollTo(), click())
            onView(withText(R.string.transfer_history_service_only)).inRoot(isDialog()).perform(click())
            onView(withId(R.id.transfer_history_retention_row)).perform(click())
            onView(withText(R.string.transfer_history_one_hour)).inRoot(isDialog()).perform(click())
        }
        assertFalse(TransferServiceState.isRunning())
        withService(clearHistory = false) { service ->
            finishCancelledTransfer(service, "new.txt")
        }
        withService(clearHistory = false) { service ->
            awaitHistoryFile(service, "new.txt")
            assertFalse(service.transferFilesSnapshot().any { it.fileName == "private.txt" })
        }
    }

    @Test
    fun removingOnePersistedSessionKeepsTheOtherAfterRestart() {
        settings.setTransferHistoryRetention(TransferHistoryRetention.FOREVER)
        context.stopService(Intent(context, TransferService::class.java))
        instrumentation.waitForIdleSync()
        withService(clearHistory = false) { service ->
            finishCancelledTransfer(service, "keep.txt")
            finishCancelledTransfer(service, "remove.txt")
            val selected = service.transferFilesSnapshot().single { it.fileName == "remove.txt" }
            instrumentation.runOnMainSync { service.removeFinishedTransferSession(selected) }
            awaitRemoved(service, "remove.txt")
            assertTrue(service.transferFilesSnapshot().any { it.fileName == "keep.txt" })
        }

        withService(clearHistory = false) { service ->
            awaitHistoryFile(service, "keep.txt")
            assertFalse(service.transferFilesSnapshot().any { it.fileName == "remove.txt" })
        }
    }

    @Test
    fun reusedSessionIdCannotRemoveARestoredSessionOrSuppressTheNextArchive() {
        settings.setTransferHistoryRetention(TransferHistoryRetention.FOREVER)
        context.stopService(Intent(context, TransferService::class.java))
        instrumentation.waitForIdleSync()
        withService { service -> finishCancelledTransfer(service, "original.txt") }
        withService(clearHistory = false) { service ->
            val restored = awaitHistoryFile(service, "original.txt")
            val id = restored.sessionId
            instrumentation.runOnMainSync {
                service.onIncomingSessionPrepared(id, receiveRequest("remove.txt"))
                service.onFileReceiveCancelled(id, "remove.txt", "remove.txt", sessionComplete = true)
                val selected = service.transferFilesSnapshot().single { it.fileName == "remove.txt" }
                service.removeFinishedTransferSession(selected)
            }
            awaitRemoved(service, "remove.txt")
            assertEquals(listOf(restored), service.transferFilesSnapshot())
            instrumentation.runOnMainSync {
                service.onIncomingSessionPrepared(id, receiveRequest("new.txt"))
                service.onFileReceiveCancelled(id, "new.txt", "new.txt", sessionComplete = true)
            }
        }
        withService(clearHistory = false) { service ->
            awaitHistoryFile(service, "original.txt")
            awaitHistoryFile(service, "new.txt")
            assertFalse(service.transferFilesSnapshot().any { it.fileName == "remove.txt" })
        }
    }

    @Test
    fun failedDeleteKeepsTheSessionAvailableForRetry() {
        settings.setTransferHistoryRetention(TransferHistoryRetention.FOREVER)
        context.stopService(Intent(context, TransferService::class.java))
        instrumentation.waitForIdleSync()
        withService { service -> finishCancelledTransfer(service, "retry.txt") }
        withService(clearHistory = false) { service ->
            val selected = awaitHistoryFile(service, "retry.txt")
            val database = context.getDatabasePath("transfer-history.db")
            SQLiteDatabase.openDatabase(database.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
                db.execSQL("CREATE TRIGGER reject_removal BEFORE DELETE ON sessions BEGIN SELECT RAISE(ABORT, 'test'); END")
                try {
                    instrumentation.runOnMainSync { service.removeFinishedTransferSession(selected) }
                    // The next archive is a FIFO barrier for the failed delete.
                    finishCancelledTransfer(service, "barrier.txt")
                    val deadline = SystemClock.elapsedRealtime() + 5_000L
                    while (DatabaseUtils.queryNumEntries(db, "sessions") < 2 && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(25)
                    assertEquals(2L, DatabaseUtils.queryNumEntries(db, "sessions"))
                    instrumentation.waitForIdleSync()
                    assertTrue(selected in service.transferFilesSnapshot())
                } finally {
                    db.execSQL("DROP TRIGGER reject_removal")
                }
            }
            instrumentation.runOnMainSync { service.removeFinishedTransferSession(selected) }
            awaitRemoved(service, "retry.txt")
        }
        withService(clearHistory = false) { service ->
            awaitHistoryFile(service, "barrier.txt")
            assertFalse(service.transferFilesSnapshot().any { it.fileName == "retry.txt" })
        }
    }

    @Test
    fun historyAndTransferCenterRemainIndependentAfterSingleAndBulkRemoval() {
        val saveHistory = settings.saveReceiveHistory()
        val files = List(2) { File.createTempFile("isolation-", ".txt", context.cacheDir).apply { writeText("test") } }
        val names = files.map { it.name }
        val entries = files.map { file ->
            ReceivedFile(file.name, FileProvider.getUriForFile(context, "${BuildConfig.APPLICATION_ID}.fileprovider", file), "text/plain", file.length())
        }
        settings.setSaveReceiveHistory(true)
        settings.setTransferHistoryRetention(TransferHistoryRetention.FOREVER)
        context.stopService(Intent(context, TransferService::class.java))
        instrumentation.waitForIdleSync()
        try {
            withService { service ->
                service.onIncomingSessionPrepared("batch", receiveRequest(*names.toTypedArray()))
                entries.forEachIndexed { index, entry ->
                    service.onFileReceived("batch", entry.displayName, entry, index == entries.lastIndex, "Test peer")
                }
            }
            ReceiveHistoryStore(context).use { store ->
                fun received() = store.list().filter { it.displayName in names }.map { it.displayName }.toSet()
                assertEquals(names.toSet(), received())
                ActivityScenario.launch(ReceiveHistoryActivity::class.java).use {
                    val deadline = SystemClock.elapsedRealtime() + 5_000L
                    while (SystemClock.elapsedRealtime() < deadline) {
                        var ready = false
                        it.onActivity { activity ->
                            ready = activity.findViewById<RecyclerView>(R.id.receive_history_list).adapter!!.itemCount > 0
                        }
                        if (ready) break
                        SystemClock.sleep(25)
                    }
                    onView(allOf(withId(R.id.history_more_button), withParent(hasDescendant(withText(names.last()))))).perform(click())
                    onView(withText(R.string.delete_history_item)).perform(click())
                    val deletedBy = SystemClock.elapsedRealtime() + 5_000L
                    while (names.last() in received() && SystemClock.elapsedRealtime() < deletedBy) SystemClock.sleep(25)
                    assertEquals(setOf(names.first()), received())
                }
                withService(clearHistory = false) { service ->
                    awaitHistoryFile(service, names.first())
                    assertEquals(names.toSet(), service.transferFilesSnapshot().map { it.fileName }.toSet())
                    ActivityScenario.launch(TransferCenterActivity::class.java).use {
                        onView(withId(R.id.transfer_session_more)).perform(click())
                        onView(withText(AppLocale.text(context, R.string.remove_session))).perform(click())
                        onView(withId(android.R.id.button1)).perform(clickAfterLayout())
                        awaitRemoved(service, names.first())
                        assertTrue(service.transferFilesSnapshot().isEmpty())
                    }
                    assertEquals(setOf(names.first()), received())
                    finishCancelledTransfer(service, "keep.txt")
                }
                withService(clearHistory = false) { service ->
                    awaitHistoryFile(service, "keep.txt")
                    assertEquals(listOf("keep.txt"), service.transferFilesSnapshot().map { it.fileName })
                    instrumentation.runOnMainSync { service.clearFinishedTransferSessions() }
                }
                assertEquals(setOf(names.first()), received())
                assertTrue(files.all { it.readText() == "test" })
            }
        } finally {
            settings.setSaveReceiveHistory(saveHistory)
            ReceiveHistoryStore(context).use { store ->
                store.list().filter { it.displayName in names }.forEach { store.delete(it.id) }
            }
            files.forEach { it.delete() }
        }
    }

    @Test
    fun sessionRemovalDialogFitsInBothLanguagesAndCanBeCancelled() {
        withService { service ->
            finishCancelledTransfer(service, "confirm.txt")
            for (language in listOf(AppLocale.ENGLISH, AppLocale.CHINESE)) {
                settings.setLanguage(language)
                ActivityScenario.launch(TransferCenterActivity::class.java).use {
                    onView(withId(R.id.transfer_session_more)).perform(click())
                    onView(withText(AppLocale.text(context, R.string.remove_session))).perform(click())
                    assertFullText(AppLocale.text(context, R.string.remove_session_title))
                    assertFullText(AppLocale.text(context, R.string.remove_session_message))
                    assertFullText(AppLocale.text(context, R.string.remove_session))
                    onView(withId(android.R.id.button2)).perform(clickAfterLayout())
                    onView(withText("confirm.txt")).check(matches(isDisplayed()))
                }
            }
        }
    }

    @Test
    fun staleRemovalCannotAffectAReplacementOrAnActiveSession() {
        withService { service ->
            finishCancelledTransfer(service, "old.txt")
            val original = service.transferFilesSnapshot().single()
            instrumentation.runOnMainSync {
                service.onIncomingSessionPrepared(original.sessionId, receiveRequest("latest.txt"))
                service.removeFinishedTransferSession(service.transferFilesSnapshot().single())
                service.onFileReceiveCancelled(original.sessionId, "latest.txt", "latest.txt", sessionComplete = true)
                service.removeFinishedTransferSession(original)
            }
            assertEquals("latest.txt", service.transferFilesSnapshot().single().fileName)
        }
    }

    private fun awaitRemoved(service: TransferService, name: String) {
        val deadline = SystemClock.elapsedRealtime() + 5_000L
        while (SystemClock.elapsedRealtime() < deadline) {
            if (service.transferFilesSnapshot().none { it.fileName == name }) return
            SystemClock.sleep(25)
        }
        error("Session containing $name was not removed")
    }

    @Test
    fun defaultRetentionSummaryFitsInBothLanguages() {
        for (language in listOf(AppLocale.ENGLISH, AppLocale.CHINESE)) {
            settings.setLanguage(language)
            ActivityScenario.launch(SettingsActivity::class.java).use {
                onView(withId(R.id.transfer_history_retention_row)).perform(scrollTo())
                assertFullText(AppLocale.text(context, R.string.transfer_history_retention))
                assertFullText(AppLocale.text(context, R.string.transfer_history_default_summary))
            }
        }
    }

    private fun finishCancelledTransfer(service: TransferService, name: String) {
        instrumentation.runOnMainSync {
            service.onIncomingSessionPrepared(name, receiveRequest(name))
            service.onFileReceiveCancelled(name, name, name, sessionComplete = true)
        }
    }

    private fun awaitHistoryFile(service: TransferService, name: String): ActiveTransferFile {
        val deadline = SystemClock.elapsedRealtime() + 5_000L
        while (SystemClock.elapsedRealtime() < deadline) {
            service.transferFilesSnapshot().firstOrNull { it.fileName == name }?.let { return it }
            SystemClock.sleep(25)
        }
        error("Transfer history did not restore $name")
    }

    @Test
    fun newSendAppearsWhilePeerWaitsAndStartsWhenFirstSendIsCancelled() = withTwoWaitingUploads { service, first, second ->
        cancelOutgoingCard(first)
        awaitFileStatus(service, first.file.name, Status.CANCELLED)
        assertTrue("Next request did not start after cancellation", second.peer.prepareRequested.await(5, TimeUnit.SECONDS))
        onView(allOf(withId(R.id.active_transfer_progress_label), withText(R.string.transfer_cancelled)))
            .check(matches(isDisplayed()))

        // Even if the first receiver later accepts, the cancelled sender must not upload.
        first.peer.releasePrepare.countDown()
        second.peer.releasePrepare.countDown()
        awaitFileStatus(service, second.file.name, Status.COMPLETED)
        assertEquals(1L, first.peer.uploadRequested.count)
        assertEquals(0L, second.peer.uploadRequested.count)
    }

    @Test
    fun cancellingQueuedSendLeavesTheEarlierRequestRunning() = withTwoWaitingUploads { service, first, second ->
        cancelOutgoingCard(second)
        awaitFileStatus(service, second.file.name, Status.CANCELLED)
        assertEquals(Status.WAITING, service.transferFilesSnapshot().single { it.fileName == first.file.name }.status)
        first.peer.releasePrepare.countDown()
        awaitFileStatus(service, first.file.name, Status.COMPLETED)
        assertFalse("Cancelled queued request reached its peer", second.peer.prepareRequested.await(1, TimeUnit.SECONDS))
        assertEquals(0L, first.peer.uploadRequested.count)
    }

    @Test
    fun receivingOptionsReturnToTheSamePendingRequest() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            assumeTrue(context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)
        } else if (Build.VERSION.SDK_INT in Build.VERSION_CODES.M..Build.VERSION_CODES.P) {
            assumeTrue(context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED)
        }
        val request = receiveRequest("first.txt", "second.txt")
        val decisions = mutableListOf<IncomingReceiveOptions?>()
        val rejected = CountDownLatch(1)
        val serviceWasRunning = TransferServiceState.isRunning()
        fun dialogView(id: Int) = onView(withId(id)).inRoot(isDialog())
        fun clickDialogView(id: Int) = dialogView(id).perform(clickAfterLayout())
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { it.onIncomingTransferRequest(request) { options -> decisions += options } }
                dialogView(android.R.id.button1).check(matches(isDisplayed()))
                dialogView(android.R.id.button2).check(matches(isDisplayed()))
                onView(allOf(withId(android.R.id.button3), isDisplayed())).inRoot(isDialog()).check(doesNotExist())
                dialogView(R.id.incoming_options_settings).check(matches(not(isDisplayed())))
                dialogView(R.id.incoming_options_verify).check(matches(not(isDisplayed())))
                clickDialogView(R.id.incoming_options_toggle)
                clickDialogView(R.id.incoming_options_settings)
                onView(allOf(withId(R.id.receive_settings_file_check), withParent(hasDescendant(withText("second.txt")))))
                    .perform(click())
                onView(withId(R.id.receive_settings_back_button)).perform(click())

                clickDialogView(R.id.incoming_options_verify)
                onView(withId(R.id.verification_back_button)).perform(click())
                scenario.onActivity { assertTrue(decisions.isEmpty()) }
                clickDialogView(R.id.incoming_options_toggle)
                dialogView(R.id.incoming_options_settings).check(matches(not(isDisplayed())))
                clickDialogView(android.R.id.button1)
                closeTransferCenter()
                onView(withId(R.id.select_file_fab)).check(matches(isDisplayed()))
                scenario.onActivity {
                    assertEquals(1, decisions.size)
                    assertEquals(setOf("first.txt"), decisions.single()?.selectedFileIds)
                    it.onIncomingTransferRequest(request) { options ->
                        decisions += options
                        rejected.countDown()
                    }
                }
                dialogView(android.R.id.button2).check(matches(isDisplayed()))
                clickDialogView(android.R.id.button2)
                if (!rejected.await(1, TimeUnit.SECONDS)) {
                    // Espresso's touch injection can be swallowed by a freshly shown dialog
                    // window on some devices; invoke the button handler directly instead.
                    dialogView(android.R.id.button2).perform(clickButtonDirectly())
                }
                assertTrue("Reject did not resolve the pending request", rejected.await(5, TimeUnit.SECONDS))
                scenario.onActivity {
                    assertEquals(2, decisions.size)
                    assertEquals(null, decisions.last())
                }
            }
        } finally {
            if (!serviceWasRunning) context.stopService(Intent(context, TransferService::class.java))
        }
    }

    private fun clickButtonDirectly(): ViewAction = object : ViewAction {
        override fun getConstraints(): Matcher<android.view.View> = isEnabled()

        override fun getDescription(): String = "Click the button handler directly"

        override fun perform(controller: UiController, view: android.view.View) {
            if (!view.performClick()) {
                error("Button did not handle the click: $view")
            }
            controller.loopMainThreadUntilIdle()
        }
    }

    private fun clickAfterLayout(): ViewAction = object : ViewAction {
        private val tap = click()

        override fun getConstraints(): Matcher<View> = isEnabled()

        override fun getDescription(): String = "Click the dialog control after layout"

        override fun perform(controller: UiController, view: View) {
            // On some devices (e.g. Xiaomi Android 17) a dialog that just expanded its
            // settings section needs layout to settle before the shown controls accept taps;
            // scroll the target into view in case the expanded dialog outgrows the screen.
            scrollTo().perform(controller, view)
            fun isReady() = !view.isLayoutRequested && view.width > 0 && view.height > 0 && tap.constraints.matches(view)
            val deadline = SystemClock.elapsedRealtime() + 10_000L
            while (!isReady() && SystemClock.elapsedRealtime() < deadline) {
                controller.loopMainThreadForAtLeast(16)
            }
            assertTrue("Dialog control did not become ready: $view", isReady())
            try {
                tap.perform(controller, view)
            } catch (_: Throwable) {
                if (!view.performClick()) {
                    error("Dialog control did not handle the click: $view")
                }
                controller.loopMainThreadUntilIdle()
            }
        }
    }

    private fun closeTransferCenter() {
        val closed = CountDownLatch(1)
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        val callback = ActivityLifecycleCallback { activity, stage ->
            if (activity is TransferCenterActivity && stage == Stage.DESTROYED) closed.countDown()
        }
        instrumentation.runOnMainSync { monitor.addLifecycleCallback(callback) }
        try {
            onView(withId(R.id.transfer_center_back_button)).perform(click())
            assertTrue("Transfer center did not finish closing", closed.await(5, TimeUnit.SECONDS))
        } finally {
            instrumentation.runOnMainSync { monitor.removeLifecycleCallback(callback) }
        }
    }

    @Test
    fun fileResultReplacesByteCountsInTheSameLabel() {
        ActivityScenario.launch(TransferCenterActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val list = activity.findViewById<RecyclerView>(R.id.transfer_center_list)
                val adapter = ActiveTransferAdapter(onCancelFile = { _, _ -> }, onCancelSession = {})
                val file = ActiveTransferFile(
                    "test-session", "test-file", "sample.txt", 1L, 2L, Status.TRANSFERRING,
                    1L, 1L, ActiveTransferFile.Direction.OUTGOING
                )
                adapter.submitFiles(listOf(file), TransferSortOrder.NEWEST_FIRST)
                val position = adapter.itemCount - 1
                val holder = adapter.onCreateViewHolder(list, adapter.getItemViewType(position))
                val title = holder.itemView.findViewById<TextView>(R.id.active_transfer_name)
                val detail = holder.itemView.findViewById<TextView>(R.id.active_transfer_progress_label)
                assertEquals(2, (title.parent as ViewGroup).children.filterIsInstance<TextView>().count())
                assertTextSize(title, 15f)
                assertFalse(title.typeface.isBold)
                assertTextSize(detail, 13f)

                val cases = listOf(
                    file to "1 B / 2 B",
                    file.copy(receivedBytes = 2L, status = Status.COMPLETED) to "Sent",
                    file.copy(status = Status.FAILED) to "Failed",
                    file.copy(status = Status.CANCELLED) to "Cancelled",
                    file.copy(receivedBytes = 2L, status = Status.COMPLETED, direction = ActiveTransferFile.Direction.INCOMING) to "Completed"
                )
                for ((state, expected) in cases) {
                    adapter.submitFiles(listOf(state), TransferSortOrder.NEWEST_FIRST)
                    adapter.onBindViewHolder(holder, position)
                    assertEquals(expected, detail.text.toString())
                }
            }
        }
    }

    @Test
    fun sortPreferenceIsSharedByBothScreensInEnglishAndChinese() {
        withService { service ->
            instrumentation.runOnMainSync {
                service.onIncomingSessionPrepared("finished", receiveRequest("finished.txt"))
                service.onFileReceiveCancelled("finished", "finished.txt", "finished.txt", sessionComplete = true)
            }
            val startedAt = service.transferFilesSnapshot().single { it.sessionId == "finished" }.sessionStartedAtMillis
            for ((language, oldestFirst) in listOf(AppLocale.ENGLISH to "Oldest to newest", AppLocale.CHINESE to "最早在前")) {
                val sortTitle = if (language == AppLocale.ENGLISH) "Sort order" else "排序方式"
                settings.setLanguage(language)
                settings.setTransferSortOrder(TransferSortOrder.NEWEST_FIRST)
                ActivityScenario.launch(TransferCenterActivity::class.java).use {
                    assertDateAboveSession(startedAt)
                    onView(withId(R.id.transfer_center_clear_history)).perform(click())
                    val message = AppLocale.text(context, R.string.transfer_clear_history_message)
                    assertFullText(AppLocale.text(context, R.string.transfer_clear_history_title))
                    assertFullText(message)
                    assertFullText(AppLocale.text(context, R.string.transfer_clear_history))
                    onView(withId(android.R.id.button2)).perform(click())
                    onView(withId(R.id.transfer_center_sort)).perform(click())
                    assertFullText(sortTitle)
                    if (language == AppLocale.ENGLISH) assertFullText("Newest to oldest")
                    assertFullText(oldestFirst)
                    onView(withText(oldestFirst)).perform(click())
                }
                ActivityScenario.launch(SettingsActivity::class.java).use {
                    onView(withId(R.id.transfer_sort_order_row)).perform(scrollTo())
                    assertFullText(sortTitle)
                    onView(withId(R.id.transfer_sort_order_value)).check(matches(withText(oldestFirst)))
                    assertFullText(oldestFirst)
                    onView(withId(R.id.transfer_sort_order_row)).perform(click())
                    val newestFirst = AppLocale.text(context, R.string.transfer_sort_newest_first)
                    assertFullText(newestFirst)
                    onView(withText(newestFirst)).perform(click())
                    onView(withId(R.id.transfer_sort_order_value)).check(matches(withText(newestFirst)))
                }
                assertEquals(TransferSortOrder.NEWEST_FIRST, settings.transferSortOrder())
            }
        }
    }

    private fun withService(clearHistory: Boolean = true, block: (TransferService) -> Unit) {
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
                // Earlier tests can leave finished sessions in the running foreground service.
                if (clearHistory) instrumentation.runOnMainSync { service.clearFinishedTransferSessions() }
                block(service)
            } finally {
                context.unbindService(connection)
            }
        }
    }

    private class WaitingUpload(val file: File, val uri: Uri, val peer: WaitingUploadPeer) {
        fun send(service: TransferService) {
            val device = RemoteDevice("Test peer", "Test", "desktop", "", "127.0.0.1", peer.listeningPort, "http", true)
            service.send(uri, device)
        }
    }

    private fun withTwoWaitingUploads(test: (TransferService, WaitingUpload, WaitingUpload) -> Unit) {
        fun upload(prefix: String, contents: String): WaitingUpload {
            val file = File.createTempFile(prefix, ".txt", context.cacheDir).apply { writeText(contents) }
            val uri = FileProvider.getUriForFile(context, "${BuildConfig.APPLICATION_ID}.fileprovider", file)
            return WaitingUpload(file, uri, WaitingUploadPeer(file.name))
        }
        val first = upload("first-send", "first file")
        val second = upload("second-send", "second queued file")
        try {
            first.peer.start()
            second.peer.start()
            withService { service ->
                instrumentation.runOnMainSync { first.send(service) }
                assertTrue("First peer did not receive the request", first.peer.prepareRequested.await(5, TimeUnit.SECONDS))
                ActivityScenario.launch(TransferCenterActivity::class.java).use {
                    onView(withText(first.file.name)).check(matches(isDisplayed()))
                }
                // Queue another send with the transfer center closed, then open it again.
                instrumentation.runOnMainSync { second.send(service) }
                awaitFileStatus(service, second.file.name, Status.WAITING)
                ActivityScenario.launch(TransferCenterActivity::class.java).use {
                    onView(withText(second.file.name)).check(matches(isDisplayed()))
                    onView(withText(first.file.name)).check(matches(isDisplayed()))
                    assertEquals("Second request must wait its turn", 1L, second.peer.prepareRequested.count)
                    test(service, first, second)
                }
            }
        } finally {
            for (upload in listOf(first, second)) {
                upload.peer.releasePrepare.countDown()
                upload.peer.stop()
                upload.file.delete()
            }
        }
    }

    private fun cancelOutgoingCard(upload: WaitingUpload) {
        val summary = AppLocale.text(context, R.string.transfer_session_summary, 1, "0 B", "${upload.file.length()} B")
        onView(allOf(withId(R.id.transfer_session_cancel), withParent(hasDescendant(withText(summary)))))
            .perform(click())
        onView(withId(android.R.id.button1)).perform(click())
    }

    private fun awaitFileStatus(service: TransferService, name: String, status: Status) {
        val deadline = SystemClock.elapsedRealtime() + 5_000L
        while (SystemClock.elapsedRealtime() < deadline) {
            if (service.transferFilesSnapshot().any { it.fileName == name && it.status == status }) return
            SystemClock.sleep(25L)
        }
        error("Expected $name to reach $status: ${service.transferFilesSnapshot()}")
    }

    private fun receiveRequest(vararg fileNames: String): IncomingTransferManager.PrepareUploadRequest {
        val info = DeviceInfo("Test peer", "2.0", "Desktop", "desktop", "fingerprint", 53317, "http")
        val files = fileNames.associateWith { name ->
            IncomingTransferManager.IncomingFile(name, name, 12L, "application/octet-stream", sha256 = null)
        }
        return IncomingTransferManager.PrepareUploadRequest(info, files)
    }

    private fun awaitCompletedSend(service: TransferService) {
        val deadline = SystemClock.elapsedRealtime() + 10_000L
        while (SystemClock.elapsedRealtime() < deadline) {
            if (service.transferFilesSnapshot().any { it.sessionId == "test-upload" && it.status == Status.COMPLETED }) return
            SystemClock.sleep(25L)
        }
        error("Upload did not complete: ${service.transferFilesSnapshot()}")
    }

    private fun fileTop(name: String): Int {
        val location = IntArray(2)
        onView(withText(name)).check { view, missing ->
            if (missing != null) throw missing
            view.getLocationOnScreen(location)
        }
        return location[1]
    }

    private fun assertSessionSummary(sessionTitle: Int, fileCount: Int, transferred: Long, total: Long, canCancel: Boolean): Int {
        val expected = AppLocale.text(context, R.string.transfer_session_summary, fileCount, "$transferred B", "$total B")
        var height = 0
        onView(allOf(withId(R.id.transfer_session_summary), withParent(hasDescendant(withText(sessionTitle)))))
            .check(matches(isDisplayed()))
            .check(matches(withText(expected)))
            .check { view, missing ->
                if (missing != null) throw missing
                val summary = view as TextView
                val labels = summary.parent as View
                val title = labels.findViewById<TextView>(R.id.transfer_session_title)
                assertTextSize(title, 15f)
                assertTextSize(summary, 13f)
                assertFalse(title.typeface.isBold)

                val header = labels.parent as View
                val cancel = header.findViewById<View>(R.id.transfer_session_cancel)
                val buttonHeight = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 48f, header.resources.displayMetrics)
                val summaryMargin = (summary.layoutParams as ViewGroup.MarginLayoutParams).topMargin
                val textHeight = title.height + summary.height + summaryMargin + labels.paddingTop + labels.paddingBottom
                assertEquals(maxOf(textHeight.toFloat(), buttonHeight), header.height.toFloat(), 1f)
                assertEquals(if (canCancel) View.VISIBLE else View.GONE, cancel.visibility)
                if (canCancel) {
                    assertEquals(buttonHeight, cancel.height.toFloat(), 1f)
                    val labelCenter = (labels.top + labels.bottom) / 2f
                    val cancelCenter = (cancel.top + cancel.bottom) / 2f
                    assertEquals(labelCenter, cancelCenter, 1f)
                }
                height = header.height
            }
        return height
    }

    private fun assertFullText(text: String) {
        onView(withText(text)).check(matches(isDisplayed())).check { view, missing ->
            if (missing != null) throw missing
            val label = view as TextView
            assertTrue("Text is truncated: $text", (0 until label.lineCount).all { label.layout.getEllipsisCount(it) == 0 })
            assertTrue("Text is clipped: $text", label.layout.height <= label.height - label.compoundPaddingTop - label.compoundPaddingBottom)
        }
    }

    private fun assertTextSize(view: TextView, sizeSp: Float) {
        val pixels = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sizeSp, view.resources.displayMetrics)
        assertEquals(pixels, view.textSize, 1f)
    }

    private fun assertDateAboveSession(timestamp: Long) {
        val systemLocale = ConfigurationCompat.getLocales(Resources.getSystem().configuration)[0] ?: Locale.getDefault()
        val systemContext = context.createConfigurationContext(Configuration().apply { setLocale(systemLocale) })
        val date = Date(timestamp)
        val expected = DateFormat.getDateFormat(systemContext).format(date) + " " + DateFormat.getTimeFormat(systemContext).format(date)
        onView(withId(R.id.transfer_session_date))
            .check(matches(isDisplayed()))
            .check(matches(withText(expected)))
            .check { view, missing ->
                if (missing != null) throw missing
                assertTextSize(view as TextView, 13f)
                val list = view.parent as RecyclerView
                val header = list.findViewHolderForAdapterPosition(list.getChildAdapterPosition(view) + 1)?.itemView
                    ?: error("Missing session header")
                assertTrue(view.bottom < header.top)
                assertTrue(header.findViewById<TextView>(R.id.transfer_session_title) != null)
            }
    }

    private class WaitingUploadPeer(private val sessionId: String = "test-upload") : NanoHTTPD("127.0.0.1", 0) {
        val prepareRequested = CountDownLatch(1)
        val releasePrepare = CountDownLatch(1)
        val uploadRequested = CountDownLatch(1)

        override fun serve(session: IHTTPSession): Response = when (session.uri) {
            LocalSendProtocol.PREPARE_UPLOAD_PATH -> {
                val body = mutableMapOf<String, String>()
                session.parseBody(body)
                val fileIds = JSONObject(body.getValue("postData")).getJSONObject("files").keys().asSequence().toList()
                prepareRequested.countDown()
                if (!releasePrepare.await(10, TimeUnit.SECONDS)) {
                    newFixedLengthResponse(Response.Status.INTERNAL_ERROR, MIME_PLAINTEXT, "Preparation timed out")
                } else {
                    val prepared = mapOf("sessionId" to sessionId, "files" to fileIds.associateWith { "token" })
                    newFixedLengthResponse(Response.Status.OK, "application/json", JSONObject(prepared).toString())
                }
            }
            LocalSendProtocol.UPLOAD_PATH -> {
                uploadRequested.countDown()
                session.parseBody(mutableMapOf())
                newFixedLengthResponse(Response.Status.OK, MIME_PLAINTEXT, "")
            }
            else -> newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "")
        }
    }
}
