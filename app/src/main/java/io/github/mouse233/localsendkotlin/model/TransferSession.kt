package io.github.mouse233.localsendkotlin.model

/** A stable group of files belonging to one incoming or outgoing session. */
data class TransferSession(
    val sessionId: String,
    val direction: ActiveTransferFile.Direction,
    val startedAtMillis: Long,
    val files: List<ActiveTransferFile>,
    val peerAlias: String? = files.firstNotNullOfOrNull { it.peerAlias },
    val errorMessage: String? = files.firstNotNullOfOrNull { it.errorMessage }
) {
    val sequence: Long get() = files.first().sessionSequence
}

enum class TransferSortOrder { NEWEST_FIRST, OLDEST_FIRST }

fun groupTransferSessions(files: List<ActiveTransferFile>, sortOrder: TransferSortOrder): List<TransferSession> {
    // Restored sessions have negative sequences. Live sessions share a positive local
    // sequence across directions, even when a peer reuses an existing protocol id.
    val chronological = files.groupBy { it.sessionSequence }.values.sortedBy { it.first().sessionSequence }
    val ordered = if (sortOrder == TransferSortOrder.NEWEST_FIRST) chronological.asReversed() else chronological
    return ordered.map { groupedFiles ->
        val first = groupedFiles.first()
        TransferSession(
            sessionId = first.sessionId,
            direction = first.direction,
            startedAtMillis = first.sessionStartedAtMillis,
            files = groupedFiles,
            peerAlias = groupedFiles.firstNotNullOfOrNull { it.peerAlias },
            errorMessage = groupedFiles.firstNotNullOfOrNull { it.errorMessage }
        )
    }
}

fun TransferSession.isCancelled(): Boolean =
    files.any { it.status == ActiveTransferFile.Status.CANCELLED } && files.isFinishedTransferSession()

internal fun Collection<ActiveTransferFile>.isFinishedTransferSession(): Boolean =
    isNotEmpty() && none(ActiveTransferFile::isActive)

/** Removes one whole, finished session by id. The caller synchronizes access to [sessions]. */
internal fun <Queue : Map<String, ActiveTransferFile>> removeFinishedTransferSession(
    sessions: MutableMap<String, Queue>,
    sessionId: String,
    sequence: Long,
    sessionsInProgress: Set<String> = emptySet()
): Boolean {
    if (sessionId in sessionsInProgress) return false
    val files = sessions[sessionId] ?: return false
    if (files.values.firstOrNull()?.sessionSequence != sequence || !files.values.isFinishedTransferSession()) return false
    sessions.remove(sessionId)
    return true
}

/** Removes only whole, finished sessions. The caller synchronizes access to [sessions]. */
internal fun <Queue : Map<String, ActiveTransferFile>> removeFinishedTransferSessions(
    sessions: MutableMap<String, Queue>,
    sessionsInProgress: Set<String> = emptySet(),
    shouldRemove: (Collection<ActiveTransferFile>) -> Boolean = { true }
): Set<String> {
    val finished = sessions.filter { (sessionId, files) ->
        sessionId !in sessionsInProgress && files.values.isFinishedTransferSession() && shouldRemove(files.values)
    }.keys
    sessions.keys.removeAll(finished)
    return finished
}
