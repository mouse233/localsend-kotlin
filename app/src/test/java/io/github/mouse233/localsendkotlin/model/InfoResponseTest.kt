package io.github.mouse233.localsendkotlin.model

import io.github.mouse233.localsendkotlin.protocol.localSendJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class InfoResponseTest {
    private val device = DeviceInfo(
        alias = "小米 LocalSend",
        version = "2.0",
        deviceModel = "Xiaomi",
        deviceType = "mobile",
        fingerprint = "ABCDEF0123456789",
        port = 53317,
        protocol = "https",
        download = false,
        announce = true
    )

    @Test
    fun responseContainsProtocolFieldsWithoutAnnouncementOrEndpointFields() {
        val json = json(device)
        assertEquals(setOf("alias", "version", "deviceModel", "deviceType", "fingerprint", "download"), json.keys)
        assertEquals(device.alias, json.getValue("alias").jsonPrimitive.content)
        assertEquals(device.version, json.getValue("version").jsonPrimitive.content)
        assertEquals(device.deviceModel, json.getValue("deviceModel").jsonPrimitive.content)
        assertEquals(device.deviceType, json.getValue("deviceType").jsonPrimitive.content)
        assertEquals(device.fingerprint, json.getValue("fingerprint").jsonPrimitive.content)
        assertFalse(json.getValue("download").jsonPrimitive.boolean)
    }

    @Test
    fun httpResponsePreservesRandomIdentityAndOptionalDeviceDetails() {
        val json = json(device.copy(protocol = "http", fingerprint = "random-http-identity", deviceModel = null, deviceType = null))
        assertEquals("random-http-identity", json.getValue("fingerprint").jsonPrimitive.content)
        assertFalse(json.containsKey("deviceModel"))
        assertFalse(json.containsKey("deviceType"))
    }

    private fun json(device: DeviceInfo): JsonObject =
        localSendJson.encodeToJsonElement(InfoResponse.from(device)).jsonObject
}
