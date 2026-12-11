package io.github.mouse233.localsendkotlin.discovery

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolDowngradeGuardTest {
    private val httpsFingerprint = "AB".repeat(32)

    @Test
    fun plainHttpClaimToKnownHttpsFingerprintIsADowngrade() {
        assertTrue(ProtocolDowngradeGuard.isDowngrade("http", httpsFingerprint, setOf(httpsFingerprint)))
    }

    @Test
    fun comparisonIgnoresCaseAndSurroundingWhitespace() {
        assertTrue(ProtocolDowngradeGuard.isDowngrade("HTTP", " ${httpsFingerprint.lowercase()} ", listOf(httpsFingerprint)))
    }

    @Test
    fun httpsAnnouncementsAreNeverDowngrades() {
        assertFalse(ProtocolDowngradeGuard.isDowngrade("https", httpsFingerprint, setOf(httpsFingerprint)))
    }

    @Test
    fun plainHttpPeerWithItsOwnFingerprintIsAllowed() {
        assertFalse(ProtocolDowngradeGuard.isDowngrade("http", "random-http-identity", setOf(httpsFingerprint)))
        assertFalse(ProtocolDowngradeGuard.isDowngrade("http", httpsFingerprint, emptySet()))
    }

    @Test
    fun blankFingerprintIsNotTreatedAsKnownIdentity() {
        assertFalse(ProtocolDowngradeGuard.isDowngrade("http", "  ", setOf("", "  ")))
    }
}
