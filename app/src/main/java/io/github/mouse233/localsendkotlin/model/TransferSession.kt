package io.github.mouse233.localsendkotlin.model

/** A stable group of files belonging to one incoming or outgoing session. */
data class TransferSession(
    val sessionId: String,
    val direction: ActiveTransferFile.Direction,
    val startedAtMillis: Long,
    val files: List<ActiveTransferFile>,
    val peerAlias: String? = files.firstNotNullOfOrNull { it.peerAlias },
    val errorMessage: String? = files.firstNotNullOfOrNull { it.errorMessage }
)

enum class TransferSortOrder { NEWEST_FIRST, OLDEST_FIRST }

fun groupTransferSessions(files: List<ActiveTransferFile>, sortOrder: TransferSortOrder): List<TransferSession> {
    data class GroupKey(val direction: ActiveTransferFile.Direction, val sessionId: String)
    val groups = LinkedHashMap<GroupKey, MutableList<ActiveTransferFile>>()
    files.forEach { file ->
        groups.getOrPut(GroupKey(file.direction, file.sessionId)) { mutableListOf() }.add(file)
    }
    val chronological = groups.entries.sortedBy { it.value.first().sessionSequence }
    val ordered = if (sortOrder == TransferSortOrder.NEWEST_FIRST) chronological.asReversed() else chronological
    return ordered.map { (key, groupedFiles) ->
        TransferSession(
            sessionId = key.sessionId,
            direction = key.direction,
            startedAtMillis = groupedFiles.first().sessionStartedAtMillis,
            files = groupedFiles.toList(),
            peerAlias = groupedFiles.firstNotNullOfOrNull { it.peerAlias },
            errorMessage = groupedFiles.firstNotNullOfOrNull { it.errorMessage }
        )
    }
}

fun TransferSession.isCancelled(): Boolean =
    files.any { it.status == ActiveTransferFile.Status.CANCELLED } && files.isFinishedTransferSession()

internal fun Collection<ActiveTransferFile>.isFinishedTransferSession(): Boolean =
    isNotEmpty() && none(ActiveTransferFile::isActive)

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
