package io.github.mouse233.localsendkotlin.model

/** Live per-device transfer status displayed on the Send screen in Multiple recipients mode. */
data class DeviceSendStatus(
    val sessionId: String?,
    val state: State,
    val message: String,
    val progressPercent: Int? = null
) {
    enum class State(val isActive: Boolean) {
        PREPARING(true),
        WAITING(true),
        SENDING(true),
        COMPLETED(false),
        FAILED(false),
        CANCELLED(false)
    }
}
