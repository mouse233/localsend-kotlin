package io.github.mouse233.localsendkotlin.transfer

import androidx.core.content.FileProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.google.gson.Gson
import com.google.gson.JsonParser
import fi.iki.elonen.NanoHTTPD
import io.github.mouse233.localsendkotlin.discovery.LocalIdentity
import io.github.mouse233.localsendkotlin.model.RemoteDevice
import io.github.mouse233.localsendkotlin.protocol.LocalSendProtocol
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UploadFailureInstrumentedTest {
    @Test
    fun rejectedUploadReportsFailureAndCancelsThePreparedSession() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val localFile = File.createTempFile("send-failure", ".txt", context.cacheDir).apply { writeText("sample") }
        val file = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", localFile)
        val errors = CountDownLatch(1)
        val cancelled = LinkedBlockingQueue<String>()
        val uploadClient = UploadClient(context, LocalIdentity(context))
        val gson = Gson()
        val server = object : NanoHTTPD("127.0.0.1", 0) {
            override fun serve(session: IHTTPSession): Response = when (session.uri) {
                LocalSendProtocol.PREPARE_UPLOAD_PATH -> {
                    val requestBody = mutableMapOf<String, String>()
                    session.parseBody(requestBody)
                    val files = JsonParser.parseString(requestBody.getValue("postData")).asJsonObject.getAsJsonObject("files")
                    val fileId = files.entrySet().single().key
                    val response = mapOf("sessionId" to "test-session", "files" to mapOf(fileId to "test-token"))
                    newFixedLengthResponse(Response.Status.OK, "application/json", gson.toJson(response))
                }
                LocalSendProtocol.UPLOAD_PATH -> {
                    val length = session.headers.getValue("content-length").toInt()
                    repeat(length) { check(session.inputStream.read() >= 0) }
                    newFixedLengthResponse(Response.Status.FORBIDDEN, MIME_PLAINTEXT, "")
                }
                LocalSendProtocol.CANCEL_PATH -> {
                    cancelled.add(session.parameters.getValue("sessionId").single())
                    newFixedLengthResponse(Response.Status.OK, MIME_PLAINTEXT, "")
                }
                else -> newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "")
            }
        }
        try {
            server.start(NanoHTTPD.SOCKET_READ_TIMEOUT, true)
            val device = RemoteDevice("Receiver", null, null, "receiver", "127.0.0.1", server.listeningPort, "http", false)
            uploadClient.send(file, device, object : UploadClient.Listener {
                override fun onStatus(message: String) = Unit
                override fun onPinRequired(device: RemoteDevice, attempt: Int, reply: (String?) -> Unit) = reply(null)
                override fun onPreparationStarted(sessionId: String, files: List<UploadClient.QueueFile>) = Unit
                override fun onChecksumProgress(sessionId: String, current: Int, total: Int) = Unit
                override fun onSessionPrepared(preparationSessionId: String, sessionId: String, files: List<UploadClient.QueueFile>) = Unit
                override fun onProgress(sessionId: String, fileId: String, fileName: String, fileIndex: Int, fileCount: Int,
                    sent: Long, total: Long, totalSent: Long, totalBytes: Long) = Unit
                override fun onFileCompleted(sessionId: String, fileId: String) = Unit
                override fun onCompleted(names: List<String>) = Unit
                override fun onError(message: String) { errors.countDown() }
            })
            assertTrue(errors.await(10, TimeUnit.SECONDS))
            assertEquals("test-session", cancelled.poll(10, TimeUnit.SECONDS))
        } finally {
            uploadClient.close()
            server.stop()
            localFile.delete()
        }
    }
}
