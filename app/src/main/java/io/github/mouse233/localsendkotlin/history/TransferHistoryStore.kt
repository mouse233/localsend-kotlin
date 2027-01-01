package io.github.mouse233.localsendkotlin.history

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import io.github.mouse233.localsendkotlin.model.ActiveTransferFile
import io.github.mouse233.localsendkotlin.model.isFinishedTransferSession
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Each finished session is saved atomically. Calls are serialized on the history worker. */
internal class TransferHistoryStore(
    context: Context,
    private val databaseName: String = "transfer-history.db"
) : SQLiteOpenHelper(context.applicationContext, databaseName, null, 1) {
    private val appContext = context.applicationContext

    // The service loads once, then queues inserts and deletes on the same worker.
    // Peer-provided session ids never identify database rows.
    private data class Row(val id: Long, val finishedAt: Long)
    private val rowsBySequence = mutableMapOf<Long, Row>()

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE sessions (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                direction TEXT NOT NULL,
                started_at INTEGER NOT NULL,
                start_order INTEGER NOT NULL,
                finished_at INTEGER NOT NULL,
                files TEXT NOT NULL
            )"""
        )
        db.execSQL("CREATE INDEX sessions_expiration ON sessions(finished_at)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun add(files: List<ActiveTransferFile>, finishedAt: Long) {
        if (!files.isFinishedTransferSession()) return
        val session = files.first()
        val entries = JSONArray()
        files.forEach { file ->
            entries.put(JSONObject().apply {
                put("id", file.fileId)
                put("name", file.fileName)
                put("received", file.receivedBytes)
                put("total", file.totalBytes)
                put("status", file.status.name)
                put("uri", file.uri?.toString())
                put("mime", file.mimeType)
                put("peer", file.peerAlias)
                put("message", file.messageText)
                put("error", file.errorMessage)
            })
        }
        val id = writableDatabase.insertOrThrow("sessions", null, ContentValues().apply {
            put("direction", session.direction.name)
            put("started_at", session.sessionStartedAtMillis)
            put("start_order", session.sessionSequence)
            put("finished_at", finishedAt)
            put("files", entries.toString())
        })
        rowsBySequence[session.sessionSequence] = Row(id, finishedAt)
    }

    // Keep large batches out of CursorWindow. A scalar statement reads one session
    // directly from SQLite, including records written with the original schema.
    fun list(cutoff: Long): List<ActiveTransferFile> {
        val db = readableDatabase
        return db.compileStatement("SELECT files FROM sessions WHERE id = ?").use { filesById ->
            db.query(
                "sessions", arrayOf(
                    "id", "direction", "started_at", "finished_at",
                    "CASE WHEN length(CAST(files AS BLOB)) <= 262144 THEN files END"
                ),
                "finished_at > ?", arrayOf(cutoff.toString()), null, null,
                "started_at ASC, start_order ASC, id ASC"
            ).use { cursor ->
                buildList {
                    var sequence = Long.MIN_VALUE
                    while (cursor.moveToNext()) {
                        val entries = cursor.getString(4) ?: run {
                            filesById.bindLong(1, cursor.getLong(0))
                            filesById.simpleQueryForString()
                        }
                        val files = try {
                            decodeSession(
                                id = cursor.getLong(0),
                                direction = ActiveTransferFile.Direction.valueOf(cursor.getString(1)),
                                startedAt = cursor.getLong(2),
                                finishedAt = cursor.getLong(3),
                                sequence = sequence++,
                                entries = JSONArray(entries)
                            )
                        } catch (_: JSONException) {
                            continue
                        } catch (_: IllegalArgumentException) {
                            continue
                        }
                        if (files.isFinishedTransferSession()) {
                            rowsBySequence[files.first().sessionSequence] = Row(cursor.getLong(0), cursor.getLong(3))
                            addAll(files)
                        }
                    }
                }
            }
        }
    }

    private fun decodeSession(
        id: Long,
        direction: ActiveTransferFile.Direction,
        startedAt: Long,
        finishedAt: Long,
        sequence: Long,
        entries: JSONArray
    ): List<ActiveTransferFile> = List(entries.length()) { index ->
        val entry = entries.getJSONObject(index)
        ActiveTransferFile(
            sessionId = "history:$id",
            fileId = entry.getString("id"),
            fileName = entry.getString("name"),
            receivedBytes = entry.getLong("received"),
            totalBytes = entry.getLong("total"),
            status = ActiveTransferFile.Status.valueOf(entry.getString("status")),
            sessionSequence = sequence,
            sessionStartedAtMillis = startedAt,
            direction = direction,
            uri = entry.optionalString("uri")?.let(Uri::parse),
            mimeType = entry.optionalString("mime"),
            peerAlias = entry.optionalString("peer"),
            messageText = entry.optionalString("message"),
            errorMessage = entry.optionalString("error"),
            finishedAtMillis = finishedAt
        )
    }

    private fun JSONObject.optionalString(key: String): String? =
        if (isNull(key)) null else getString(key)

    fun deleteExpired(cutoff: Long) {
        writableDatabase.delete("sessions", "finished_at <= ?", arrayOf(cutoff.toString()))
        rowsBySequence.values.removeAll { it.finishedAt <= cutoff }
    }

    fun deleteSession(sequence: Long) {
        val row = rowsBySequence[sequence] ?: return
        check(writableDatabase.delete("sessions", "id = ?", arrayOf(row.id.toString())) == 1) {
            "Could not remove the transfer session"
        }
        rowsBySequence.remove(sequence)
    }

    fun clear() {
        close()
        check(!appContext.getDatabasePath(databaseName).exists() || appContext.deleteDatabase(databaseName)) {
            "Could not delete the transfer history database"
        }
        rowsBySequence.clear()
    }
}
