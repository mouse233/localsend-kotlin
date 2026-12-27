package io.github.mouse233.localsendkotlin.model

import kotlinx.serialization.Serializable

/** Validate incomplete network input before it reaches the transfer manager or UI. */
@Serializable
data class DeviceInfoPayload(
    val alias: String?,
    val version: String?,
    val deviceModel: String?,
    val deviceType: String?,
    val fingerprint: String?,
    val port: Int?,
    val protocol: String?,
    val download: Boolean?,
    val announce: Boolean?
) {
    /** Returns null when a field required by the LocalSend v2 protocol is missing. */
    fun toDeviceInfo(): DeviceInfo? {
        return DeviceInfo(
            alias = alias ?: return null,
            version = version ?: return null,
            deviceModel = deviceModel,
            deviceType = deviceType,
            fingerprint = fingerprint ?: return null,
            port = port ?: return null,
            protocol = protocol ?: return null,
            download = download ?: false,
            announce = announce
        )
    }
}
