package io.github.mouse233.localsendkotlin.discovery

import io.github.mouse233.localsendkotlin.model.RemoteDevice

/** Keeps device snapshots and verified HTTPS identities consistent across discovery threads. */
internal class DiscoveredDevices(
    private val httpsFavoriteFingerprints: () -> Collection<String>,
    private val onChanged: (List<RemoteDevice>) -> Unit
) {
    private val lock = Any()
    private val devices = LinkedHashMap<String, RemoteDevice>()
    private val verifiedHttpsFingerprints = HashSet<String>()

    fun isEmpty(): Boolean = synchronized(lock) { devices.isEmpty() }

    fun clear() {
        synchronized(lock) {
            devices.clear()
            publish()
        }
    }

    fun register(device: RemoteDevice): Boolean = synchronized(lock) {
        if (isDowngradeLocked(device)) return false
        val key = device.fingerprint.ifBlank { "${device.address}:${device.port}" }
        devices[key] = device
        publish()
        true
    }

    fun markVerifiedHttps(fingerprint: String) {
        if (fingerprint.isBlank()) return
        val verified = ProtocolDowngradeGuard.normalize(fingerprint)
        synchronized(lock) {
            if (!verifiedHttpsFingerprints.add(verified)) return
            val removed = devices.values.removeAll { device ->
                !device.protocol.equals("https", ignoreCase = true) &&
                    ProtocolDowngradeGuard.normalize(device.fingerprint) == verified
            }
            if (removed) publish()
        }
    }

    fun isDowngrade(device: RemoteDevice): Boolean = synchronized(lock) { isDowngradeLocked(device) }

    private fun isDowngradeLocked(device: RemoteDevice): Boolean {
        if (device.protocol.equals("https", ignoreCase = true) || device.fingerprint.isBlank()) return false
        return ProtocolDowngradeGuard.normalize(device.fingerprint) in verifiedHttpsFingerprints ||
            ProtocolDowngradeGuard.isDowngrade(device.protocol, device.fingerprint, httpsFavoriteFingerprints())
    }

    private fun publish() = onChanged(devices.values.sortedBy { it.alias.lowercase() })
}
