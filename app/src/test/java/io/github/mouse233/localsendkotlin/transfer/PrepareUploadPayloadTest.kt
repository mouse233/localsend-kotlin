package io.github.mouse233.localsendkotlin.transfer

import io.github.mouse233.localsendkotlin.protocol.localSendJson
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class PrepareUploadPayloadTest {

    /** Shape sent by the official LocalSend client, including the optional metadata object. */
    private val officialJson = """
        {
          "info": {
            "alias": "Nice Orange",
            "version": "2.1",
            "deviceModel": "Samsung",
            "deviceType": "mobile",
            "fingerprint": "ABCDEF0123456789",
            "port": 53317,
            "protocol": "https",
            "download": false
          },
          "files": {
            "file-1": {
              "id": "file-1",
              "fileName": "photo.jpg",
              "size": 324242,
              "fileType": "image/jpeg",
              "sha256": null,
              "preview": null,
              "metadata": { "modified": "2021-01-01T12:34:56Z", "accessed": null }
            },
            "file-2": {
              "id": "file-2",
              "fileName": "notes.pdf",
              "size": 1024,
              "fileType": "application/pdf",
              "sha256": "abc123"
            }
          }
        }
    """.trimIndent()

    @Test
    fun officialRequestIsConverted() {
        val request = parse(officialJson)!!
        assertEquals("Nice Orange", request.info.alias)
        assertEquals(listOf("file-1", "file-2"), request.files.keys.toList())
        assertEquals(
            IncomingTransferManager.IncomingFile("file-1", "photo.jpg", 324242L, "image/jpeg", null, null),
            request.files.getValue("file-1")
        )
        assertEquals("abc123", request.files.getValue("file-2").sha256)
        // Only LocalSendServer may mark the fingerprint verified, after checking TLS.
        assertFalse(request.identityVerified)
    }

    @Test
    fun textMessageKeepsItsPreview() {
        val json = mutate { files ->
            files.remove("file-2")
            files.updateFile("file-1") {
                put("fileName", JsonPrimitive("message.txt"))
                put("fileType", JsonPrimitive("text/plain"))
                put("preview", JsonPrimitive("hello"))
            }
        }
        assertEquals("hello", parse(json)!!.messageText())
    }

    @Test
    fun fileWithoutTypeIsRejected() {
        // A single file without fileType used to crash messageText() on the main thread.
        val json = mutate { files ->
            files.remove("file-2")
            files.updateFile("file-1") { remove("fileType") }
        }
        assertNull(parse(json))
    }

    @Test
    fun fileWithoutNameIsRejected() {
        assertNull(parse(mutate { it.updateFile("file-2") { remove("fileName") } }))
    }

    @Test
    fun fileWithoutSizeIsRejected() {
        assertNull(parse(mutate { it.updateFile("file-2") { remove("size") } }))
    }

    @Test
    fun negativeSizeIsRejected() {
        assertNull(parse(mutate { it.updateFile("file-2") { put("size", JsonPrimitive(-1)) } }))
    }

    @Test
    fun nullFileEntryIsRejected() {
        assertNull(parse(mutate { it["file-2"] = JsonNull }))
    }

    @Test
    fun mismatchedFileIdIsRejected() {
        assertNull(parse(mutate { it.updateFile("file-2") { put("id", JsonPrimitive("file-1")) } }))
    }

    @Test
    fun missingFileIdFallsBackToMapKey() {
        val request = parse(mutate { it.updateFile("file-2") { remove("id") } })!!
        assertEquals("file-2", request.files.getValue("file-2").id)
    }

    @Test
    fun emptyFilesAreRejected() {
        assertNull(parse(mutate { files -> files.clear() }))
    }

    @Test
    fun missingOrIncompleteSenderIsRejected() {
        val root = Json.parseToJsonElement(officialJson).jsonObject
        assertNull(parse(JsonObject(root - "info").toString()))
        assertNull(parse(JsonObject(root + ("info" to JsonObject(root.getValue("info").jsonObject - "alias"))).toString()))
    }

    private fun parse(json: String): IncomingTransferManager.PrepareUploadRequest? =
        localSendJson.decodeFromString<PrepareUploadPayload?>(json)?.toRequest()

    private fun MutableMap<String, JsonElement>.updateFile(id: String, change: MutableMap<String, JsonElement>.() -> Unit) {
        this[id] = JsonObject(getValue(id).jsonObject.toMutableMap().apply(change))
    }

    private fun mutate(change: (MutableMap<String, JsonElement>) -> Unit): String {
        val root = Json.parseToJsonElement(officialJson).jsonObject
        val files = root.getValue("files").jsonObject.toMutableMap()
        change(files)
        return JsonObject(root + ("files" to JsonObject(files))).toString()
    }
}
