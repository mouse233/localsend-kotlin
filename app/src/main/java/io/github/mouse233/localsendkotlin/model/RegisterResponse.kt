package io.github.mouse233.localsendkotlin.model

import kotlinx.serialization.Serializable

/** The protocol deliberately omits port and protocol from a register response. */
@Serializable
data class RegisterResponse(
    val alias: String?,
    val version: String?,
    val deviceModel: String?,
    val deviceType: String?,
    val fingerprint: String?,
    val download: Boolean = false
)
