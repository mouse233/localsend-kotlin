package io.github.mouse233.localsendkotlin.transfer

import android.net.Uri
import io.github.mouse233.localsendkotlin.model.PendingSendFile
import io.github.mouse233.localsendkotlin.model.PendingSendQueue

/**
 * Process-wide pending send queue shared across the send screen, Transfer Center,
 * and background transfer service.
 */
object PendingSendRepository {
    private val lock = Any()
    private val queue = PendingSendQueue()

    fun replace(files: List<PendingSendFile>) = synchronized(lock) {
        queue.replace(files)
    }

    fun addAll(files: List<PendingSendFile>) = synchronized(lock) {
        queue.addAll(files)
    }

    fun remove(uri: Uri): Boolean = synchronized(lock) {
        queue.remove(uri)
    }

    fun clear() = synchronized(lock) {
        queue.clear()
    }

    fun snapshot(): List<PendingSendFile> = synchronized(lock) {
        queue.snapshot()
    }

    fun uris(): List<Uri> = synchronized(lock) {
        queue.snapshot().map { it.uri }
    }

    fun uriStrings(): Set<String> = synchronized(lock) {
        queue.snapshot().mapTo(LinkedHashSet()) { it.uri.toString() }
    }

    fun contains(uri: Uri): Boolean = synchronized(lock) {
        queue.contains(uri)
    }

    fun singleMessageText(): String? = synchronized(lock) {
        val items = queue.snapshot()
        if (items.size == 1) items.first().messageText else null
    }
}
