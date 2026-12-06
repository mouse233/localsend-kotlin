package io.github.mouse233.localsendkotlin.model

/** State for one file inside a transfer session. */
data class ActiveTransferFile(
    val sessionId: String,
    val fileId: String,
    val fileName: String,
    val receivedBytes: Long,
    val totalBytes: Long,
    val status: Status,
    val sessionSequence: Long,
    val sessionStartedAtMillis: Long,
    val direction: Direction = Direction.INCOMING
) {
    val isActive: Boolean get() = status == Status.WAITING || status == Status.TRANSFERRING

    enum class Status { WAITING, TRANSFERRING, COMPLETED, CANCELLED, FAILED }
    enum class Direction { INCOMING, OUTGOING }
}
