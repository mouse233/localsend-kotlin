package io.github.mouse233.localsendkotlin.transfer

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.text.format.DateFormat
import android.view.View
import android.widget.TextView
import androidx.core.content.FileProvider
import androidx.core.os.ConfigurationCompat
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.doesNotExist
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.hasDescendant
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.isEnabled
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withParent
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.platform.app.InstrumentationRegistry
import com.google.gson.Gson
import com.google.gson.JsonObject
import fi.iki.elonen.NanoHTTPD
import io.github.mouse233.localsendkotlin.BuildConfig
import io.github.mouse233.localsendkotlin.R
import io.github.mouse233.localsendkotlin.SettingsActivity
import io.github.mouse233.localsendkotlin.TransferCenterActivity
import io.github.mouse233.localsendkotlin.model.ActiveTransferFile.Status
import io.github.mouse233.localsendkotlin.model.DeviceInfo
import io.github.mouse233.localsendkotlin.model.RemoteDevice
import io.github.mouse233.localsendkotlin.model.TransferSortOrder
import io.github.mouse233.localsendkotlin.protocol.LocalSendProtocol
import io.github.mouse233.localsendkotlin.settings.AppLocale
import io.github.mouse233.localsendkotlin.settings.AppSettings
import java.io.File
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.hamcrest.CoreMatchers.allOf
import org.hamcrest.CoreMatchers.not
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class TransferCenterInstrumentedTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val settings get() = AppSettings(context)
    private lateinit var originalLanguage: String
    private lateinit var originalOrder: TransferSortOrder

    @Before
    fun rememberPreferences() {
        originalLanguage = settings.language()
        originalOrder = settings.transferSortOrder()
        settings.setLanguage(AppLocale.ENGLISH)
        settings.setTransferSortOrder(TransferSortOrder.NEWEST_FIRST)
    }

    @After
    fun restorePreferences() {
        settings.setLanguage(originalLanguage)
        settings.setTransferSortOrder(originalOrder)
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
                    assertSessionSummary(R.string.transfer_session_sending, 1, outgoingFile.length(), outgoingFile.length(), canCancel = false)
                    assertSessionSummary(R.string.transfer_session_receiving, 2, 0L, 24L, canCancel = true)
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
    fun sortPreferenceIsSharedByBothScreensInEnglishAndChinese() {
        withService { service ->
            instrumentation.runOnMainSync {
                service.onIncomingSessionPrepared("finished", receiveRequest("finished.txt"))
                service.onFileReceiveCancelled("finished", "finished.txt", "finished.txt", sessionComplete = true)
            }
            val startedAt = service.transferFilesSnapshot().single { it.sessionId == "finished" }.sessionStartedAtMillis
            for ((language, oldestFirst) in listOf(AppLocale.ENGLISH to "Oldest to newest", AppLocale.CHINESE to "最早在前")) {
                val sortTitle = if (language == AppLocale.ENGLISH) "Transfer sort order" else "传输排序方式"
                settings.setLanguage(language)
                settings.setTransferSortOrder(TransferSortOrder.NEWEST_FIRST)
                ActivityScenario.launch(TransferCenterActivity::class.java).use {
                    assertDateAboveSession(startedAt)
                    onView(withId(R.id.transfer_center_clear_history)).perform(click())
                    val message = AppLocale.text(context, R.string.transfer_clear_history_message)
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

    private fun assertSessionSummary(sessionTitle: Int, fileCount: Int, transferred: Long, total: Long, canCancel: Boolean) {
        val expected = AppLocale.text(context, R.string.transfer_session_summary, fileCount, "$transferred B", "$total B")
        onView(allOf(withId(R.id.transfer_session_summary), withParent(hasDescendant(withText(sessionTitle)))))
            .check(matches(isDisplayed()))
            .check(matches(withText(expected)))
            .check { view, missing ->
                if (missing != null) throw missing
                val summary = view as TextView
                val labels = summary.parent as View
                val title = labels.findViewById<TextView>(R.id.transfer_session_title)
                assertEquals(title.textSize, summary.textSize, 0f)
                assertEquals(false, title.typeface.isBold)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) assertEquals(400, title.typeface.weight)

                val header = labels.parent as View
                val cancel = header.findViewById<View>(R.id.transfer_session_cancel)
                assertEquals(if (canCancel) View.VISIBLE else View.GONE, cancel.visibility)
                if (canCancel) {
                    val labelCenter = (labels.top + labels.bottom) / 2f
                    val cancelCenter = (cancel.top + cancel.bottom) / 2f
                    assertEquals(labelCenter, cancelCenter, 1f)
                }
            }
    }

    private fun assertFullText(text: String) {
        onView(withText(text)).check(matches(isDisplayed())).check { view, missing ->
            if (missing != null) throw missing
            val label = view as TextView
            assertTrue("Text is truncated: $text", (0 until label.lineCount).all { label.layout.getEllipsisCount(it) == 0 })
            assertTrue("Text is clipped: $text", label.layout.height <= label.height - label.compoundPaddingTop - label.compoundPaddingBottom)
        }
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
                val list = view.parent as RecyclerView
                val header = list.findViewHolderForAdapterPosition(list.getChildAdapterPosition(view) + 1)?.itemView
                    ?: error("Missing session header")
                assertTrue(view.bottom < header.top)
                assertTrue(header.findViewById<TextView>(R.id.transfer_session_title) != null)
            }
    }

    private class WaitingUploadPeer : NanoHTTPD("127.0.0.1", 0) {
        val prepareRequested = CountDownLatch(1)
        val releasePrepare = CountDownLatch(1)

        override fun serve(session: IHTTPSession): Response = when (session.uri) {
            LocalSendProtocol.PREPARE_UPLOAD_PATH -> {
                val body = mutableMapOf<String, String>()
                session.parseBody(body)
                val gson = Gson()
                val fileIds = gson.fromJson(body.getValue("postData"), JsonObject::class.java).getAsJsonObject("files").keySet()
                prepareRequested.countDown()
                if (!releasePrepare.await(10, TimeUnit.SECONDS)) {
                    newFixedLengthResponse(Response.Status.INTERNAL_ERROR, MIME_PLAINTEXT, "Preparation timed out")
                } else {
                    val prepared = mapOf("sessionId" to "test-upload", "files" to fileIds.associateWith { "token" })
                    newFixedLengthResponse(Response.Status.OK, "application/json", gson.toJson(prepared))
                }
            }
            LocalSendProtocol.UPLOAD_PATH -> {
                session.parseBody(mutableMapOf())
                newFixedLengthResponse(Response.Status.OK, MIME_PLAINTEXT, "")
            }
            else -> newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "")
        }
    }
}
