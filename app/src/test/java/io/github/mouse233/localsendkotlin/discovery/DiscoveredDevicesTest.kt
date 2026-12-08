package io.github.mouse233.localsendkotlin.discovery

import io.github.mouse233.localsendkotlin.model.RemoteDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoveredDevicesTest {
    private val fingerprint = "AB".repeat(32)
    private var published = emptyList<RemoteDevice>()
    private val verified = VerifiedHttpsFingerprints()
    private val devices = DiscoveredDevices(verified, httpsFavoriteFingerprints = { emptyList() }) { published = it }

    @Test
    fun verifyingHttpsRemovesPreviouslyPublishedHttpClaimsAndRejectsStaleSelections() {
        val http = device("http", " ${fingerprint.lowercase()} ")
        val unrelatedHttp = device("http", "unrelated")
        assertTrue(devices.register(http))
        assertTrue(devices.register(unrelatedHttp))

        devices.markVerifiedHttps(fingerprint)

        assertEquals(listOf(unrelatedHttp), published)
        assertTrue(devices.isDowngrade(http))
        assertFalse(devices.register(http))
        assertTrue(devices.register(device("https", fingerprint)))
        assertEquals(setOf(unrelatedHttp, device("https", fingerprint)), published.toSet())

        devices.clear()
        assertFalse(devices.register(http))
        assertTrue(published.isEmpty())
    }

    @Test
    fun unverifiedHttpsAnnouncementDoesNotBlockAnHttpPeer() {
        assertTrue(devices.register(device("https", fingerprint)))
        assertTrue(devices.register(device("http", fingerprint)))
        assertEquals(listOf(device("http", fingerprint)), published)
    }

    @Test
    fun aReplacementDiscoveryKeepsVerifiedIdentitiesAndStartsWithAnEmptyList() {
        val http = device("http", fingerprint)
        devices.markVerifiedHttps(fingerprint)
        assertTrue(devices.register(device("https", fingerprint)))

        val replacement = DiscoveredDevices(verified, httpsFavoriteFingerprints = { emptyList() }) {}
        assertTrue(replacement.isEmpty())
        assertTrue(replacement.isDowngrade(http))
        assertFalse(replacement.register(http))
    }

    private fun device(protocol: String, fingerprint: String) =
        RemoteDevice("Peer", null, null, fingerprint, "192.0.2.10", 53317, protocol, false)
}
