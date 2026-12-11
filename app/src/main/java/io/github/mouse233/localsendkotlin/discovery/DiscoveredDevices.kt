package io.github.mouse233.localsendkotlin.discovery

import io.github.mouse233.localsendkotlin.model.RemoteDevice

/** Retains verified identities through discovery and service restarts in this process. */
internal class VerifiedHttpsFingerprints {
    private val fingerprints = HashSet<String>()

    @Synchronized fun add(normalized: String) {
        fingerprints.add(normalized)
    }

    fun isDowngrade(device: RemoteDevice, httpsFavoriteFingerprints: () -> Collection<String>): Boolean {
        if (device.protocol.equals("https", ignoreCase = true) || device.fingerprint.isBlank()) return false
        val verified = synchronized(this) { ProtocolDowngradeGuard.normalize(device.fingerprint) in fingerprints }
        return verified || ProtocolDowngradeGuard.isDowngrade(device.protocol, device.fingerprint, httpsFavoriteFingerprints())
    }
}

/** Keeps device snapshots and verified HTTPS identities consistent across discovery threads. */
internal class DiscoveredDevices(
    private val verifiedHttpsFingerprints: VerifiedHttpsFingerprints,
    private val httpsFavoriteFingerprints: () -> Collection<String>,
    private val onChanged: (List<RemoteDevice>) -> Unit
) {
    private val lock = Any()
    private val devices = LinkedHashMap<String, RemoteDevice>()

    fun isEmpty(): Boolean = synchronized(lock) { devices.isEmpty() }

    fun clear() {
        synchronized(lock) {
            devices.clear()
            publish()
        }
    }

    fun register(device: RemoteDevice): Boolean = synchronized(lock) {
        if (isDowngrade(device)) return false
        val key = device.fingerprint.ifBlank { "${device.address}:${device.port}" }
        devices[key] = device
        publish()
        true
    }

    fun markVerifiedHttps(fingerprint: String) {
        if (fingerprint.isBlank()) return
        val verified = ProtocolDowngradeGuard.normalize(fingerprint)
        synchronized(lock) {
            verifiedHttpsFingerprints.add(verified)
            val removed = devices.values.removeAll { device ->
                !device.protocol.equals("https", ignoreCase = true) &&
                    ProtocolDowngradeGuard.normalize(device.fingerprint) == verified
            }
            if (removed) publish()
        }
    }

    fun isDowngrade(device: RemoteDevice): Boolean =
        verifiedHttpsFingerprints.isDowngrade(device, httpsFavoriteFingerprints)

    private fun publish() = onChanged(devices.values.sortedBy { it.alias.lowercase() })
}
