package io.github.mouse233.localsendkotlin.discovery

import java.util.Locale

/**
 * Multicast announcements and plain-HTTP registrations are unauthenticated, so anyone on
 * the network can claim any fingerprint. A fingerprint that has been seen over HTTPS is
 * the hash of that peer's certificate; a genuine LocalSend peer in HTTP mode advertises a
 * different, random fingerprint. A plain-HTTP claim to an HTTPS fingerprint therefore can
 * only be an impersonation that would make this app send files unencrypted and unpinned.
 */
internal object ProtocolDowngradeGuard {
    fun normalize(fingerprint: String): String = fingerprint.trim().uppercase(Locale.ROOT)

    fun isDowngrade(protocol: String, fingerprint: String, knownHttpsFingerprints: Collection<String>): Boolean {
        if (protocol.equals(HTTPS, ignoreCase = true) || fingerprint.isBlank()) return false
        val candidate = normalize(fingerprint)
        return knownHttpsFingerprints.any { normalize(it) == candidate }
    }

    private const val HTTPS = "https"
}
