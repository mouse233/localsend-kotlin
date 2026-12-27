package io.github.mouse233.localsendkotlin.model

import io.github.mouse233.localsendkotlin.protocol.localSendJson
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class DeviceInfoPayloadTest {
    private val completeJson = """
        {
          "alias": "Nice Orange",
          "version": "2.1",
          "deviceModel": "Samsung",
          "deviceType": "mobile",
          "fingerprint": "ABCDEF0123456789",
          "port": 53317,
          "protocol": "https",
          "download": true,
          "announce": true
        }
    """.trimIndent()

    @Test
    fun discoveryPreservesFalseFlagsAndOmitsAbsentDetails() {
        val device = parse(completeJson)!!.copy(download = false, deviceModel = null, announce = null)
        val message = localSendJson.encodeToJsonElement(device).jsonObject
        assertEquals(setOf("alias", "version", "deviceType", "fingerprint", "port", "protocol", "download"), message.keys)
        assertEquals(JsonPrimitive(false), message["download"])
        assertEquals(device, parse(JsonObject(message + ("extension" to JsonPrimitive(true))).toString()))
    }

    @Test
    fun completeDeviceJsonIsConverted() {
        assertEquals(
            DeviceInfo(
                alias = "Nice Orange",
                version = "2.1",
                deviceModel = "Samsung",
                deviceType = "mobile",
                fingerprint = "ABCDEF0123456789",
                port = 53317,
                protocol = "https",
                download = true,
                announce = true
            ),
            parse(completeJson)
        )
    }

    @Test
    fun missingRequiredFieldIsRejected() {
        listOf("alias", "version", "fingerprint", "port", "protocol").forEach { field ->
            assertNull("missing $field must be rejected", parse(without(field)))
        }
    }

    @Test
    fun explicitNullRequiredFieldIsRejected() {
        val json = JsonObject(Json.parseToJsonElement(completeJson).jsonObject + ("alias" to JsonNull))
        assertNull(parse(json.toString()))
    }

    @Test
    fun optionalFieldsMayBeOmitted() {
        val device = parse(without("deviceModel", "deviceType", "download", "announce"))!!
        assertNull(device.deviceModel)
        assertNull(device.deviceType)
        assertNull(device.announce)
        assertFalse(device.download)
    }

    private fun parse(json: String): DeviceInfo? =
        localSendJson.decodeFromString<DeviceInfoPayload?>(json)?.toDeviceInfo()

    private fun without(vararg fields: String): String =
        JsonObject(Json.parseToJsonElement(completeJson).jsonObject - fields.toSet()).toString()
}
