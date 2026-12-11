package io.github.mouse233.localsendkotlin.transfer

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import io.github.mouse233.localsendkotlin.BuildConfig
import io.github.mouse233.localsendkotlin.R
import io.github.mouse233.localsendkotlin.settings.AppSettings
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/** Pure reference-tracking state for temporary send files and send-acquired URI permissions. */
internal class SendLeaseTracker {
    private val activeLeases = LinkedHashMap<String, Set<String>>()
    private val managedTempFiles = LinkedHashMap<String, String>()
    private val ownedFilePermissions = LinkedHashSet<String>()
    private val ownedTreePermissions = LinkedHashMap<String, TreeDescriptor>()

    data class TreeDescriptor(val authority: String?, val treeDocumentId: String)

    @Synchronized
    fun acquireLease(leaseId: String, uriKeys: Collection<String>) {
        if (uriKeys.isEmpty()) return
        activeLeases[leaseId] = uriKeys.toSet()
    }

    @Synchronized
    fun updateLease(leaseId: String, uriKeys: Collection<String>) {
        if (uriKeys.isEmpty()) {
            activeLeases.remove(leaseId)
        } else {
            activeLeases[leaseId] = uriKeys.toSet()
        }
    }

    @Synchronized
    fun releaseLease(leaseId: String) {
        activeLeases.remove(leaseId)
    }

    @Synchronized
    fun clearAllLeases() {
        activeLeases.clear()
    }

    @Synchronized
    fun registerTempFile(uriKey: String, filePath: String) {
        managedTempFiles[uriKey] = filePath
    }

    @Synchronized
    fun registerOwnedFilePermission(uriKey: String) {
        ownedFilePermissions += uriKey
    }

    @Synchronized
    fun registerOwnedTreePermission(treeUriKey: String, authority: String?, treeDocumentId: String) {
        ownedTreePermissions[treeUriKey] = TreeDescriptor(authority, treeDocumentId)
    }

    @Synchronized
    fun referencedKeys(pendingKeys: Set<String>): Set<String> {
        val referenced = LinkedHashSet<String>(pendingKeys)
        activeLeases.values.forEach { referenced.addAll(it) }
        return referenced
    }

    @Synchronized
    fun drainUnreferencedTempFiles(pendingKeys: Set<String>): List<String> {
        val referenced = referencedKeys(pendingKeys)
        val iterator = managedTempFiles.entries.iterator()
        val toDelete = mutableListOf<String>()
        while (iterator.hasNext()) {
            val (uriKey, path) = iterator.next()
            if (uriKey !in referenced) {
                toDelete += path
                iterator.remove()
            }
        }
        return toDelete
    }

    @Synchronized
    fun drainUnreferencedFilePermissions(
        pendingKeys: Set<String>,
        protectedKeys: Set<String> = emptySet()
    ): List<String> {
        val referenced = referencedKeys(pendingKeys)
        val iterator = ownedFilePermissions.iterator()
        val toRelease = mutableListOf<String>()
        while (iterator.hasNext()) {
            val uriKey = iterator.next()
            if (uriKey !in referenced && uriKey !in protectedKeys) {
                toRelease += uriKey
                iterator.remove()
            }
        }
        return toRelease
    }

    @Synchronized
    fun drainUnreferencedTreePermissions(
        pendingKeys: Set<String>,
        protectedKeys: Set<String> = emptySet(),
        resolveTree: (String) -> TreeDescriptor?
    ): List<String> {
        val referenced = referencedKeys(pendingKeys)
        val activeTrees = referenced.mapNotNullTo(HashSet(), resolveTree)
        val iterator = ownedTreePermissions.entries.iterator()
        val toRelease = mutableListOf<String>()
        while (iterator.hasNext()) {
            val (treeKey, descriptor) = iterator.next()
            if (treeKey !in referenced && treeKey !in protectedKeys && descriptor !in activeTrees) {
                toRelease += treeKey
                iterator.remove()
            }
        }
        return toRelease
    }
}

/**
 * Manages temporary outgoing cache files (text/clipboard) and persistable send URI grants
 * without prematurely deleting shared resources or leaking them across sessions.
 */
object SendResourceStore {
    private const val TEMP_DIR_NAME = "send_temp"
    private const val STALE_TEMP_AGE_MS = 12L * 60L * 60L * 1000L
    // Serializes pending queue snapshots, lease checks, permission grants, and cleanup actions
    // so concurrent folder scans or selections cannot be pruned mid-operation.
    private val resourceLock = Any()
    private val tracker = SendLeaseTracker()

    fun tempDir(context: Context): File = File(context.applicationContext.cacheDir, TEMP_DIR_NAME).apply { mkdirs() }

    fun createTempTextFile(context: Context, text: String, leaseId: String? = null): Uri {
        val appContext = context.applicationContext
        val file = File(tempDir(appContext), "message_${UUID.randomUUID()}.txt")
        file.writeText(text, Charsets.UTF_8)
        val uri = FileProvider.getUriForFile(appContext, "${BuildConfig.APPLICATION_ID}.fileprovider", file)
        synchronized(resourceLock) {
            tracker.registerTempFile(uri.toString(), file.absolutePath)
            leaseId?.let { tracker.acquireLease(it, listOf(uri.toString())) }
        }
        return uri
    }

    fun copyToTempCache(context: Context, sourceUri: Uri, prefix: String, leaseId: String? = null): Uri {
        val appContext = context.applicationContext
        val resolver = appContext.contentResolver
        var name = sourceUri.lastPathSegment?.substringAfterLast('/').orEmpty()
        resolver.query(sourceUri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) name = cursor.getString(0).orEmpty()
        }
        val safeName = File(name.ifBlank { "$prefix.bin" }).name
        val file = File(tempDir(appContext), "${prefix}_${UUID.randomUUID()}_$safeName")
        resolver.openInputStream(sourceUri)?.use { input ->
            FileOutputStream(file).use { output -> input.copyTo(output) }
        } ?: throw IllegalStateException(appContext.getString(R.string.upload_cannot_read_file))
        val uri = FileProvider.getUriForFile(appContext, "${BuildConfig.APPLICATION_ID}.fileprovider", file)
        synchronized(resourceLock) {
            tracker.registerTempFile(uri.toString(), file.absolutePath)
            leaseId?.let { tracker.acquireLease(it, listOf(uri.toString())) }
        }
        return uri
    }

    fun registerRestoredTempUris(context: Context, uris: List<Uri>) {
        val tempRoot = File(context.applicationContext.cacheDir, TEMP_DIR_NAME)
        val authority = "${BuildConfig.APPLICATION_ID}.fileprovider"
        synchronized(resourceLock) {
            uris.forEach { uri ->
                if (uri.authority == authority && uri.path?.startsWith("/cache/$TEMP_DIR_NAME/") == true) {
                    val fileName = uri.lastPathSegment ?: return@forEach
                    val file = File(tempRoot, fileName)
                    if (file.exists()) tracker.registerTempFile(uri.toString(), file.absolutePath)
                }
            }
        }
    }

    fun isAppCacheUri(uri: Uri): Boolean =
        uri.authority == "${BuildConfig.APPLICATION_ID}.fileprovider" &&
            uri.path?.startsWith("/cache/") == true

    fun persistReadPermissions(context: Context, uris: List<Uri>, leaseId: String? = null) {
        synchronized(resourceLock) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
                val appContext = context.applicationContext
                val resolver = appContext.contentResolver
                val existing = runCatching {
                    resolver.persistedUriPermissions.filter { it.isReadPermission }.mapTo(HashSet()) { it.uri }
                }.getOrDefault(emptySet())
                val protectedReceiveDir = AppSettings(appContext).receiveDirectoryUri()
                uris.forEach { uri ->
                    if (uri == protectedReceiveDir) return@forEach
                    val alreadyHeld = uri in existing
                    try {
                        resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        if (!alreadyHeld) tracker.registerOwnedFilePermission(uri.toString())
                    } catch (_: Exception) {
                        // Non-persistable URIs (e.g. Photo Picker, ACTION_GET_CONTENT, or FileProvider) are fine.
                    }
                }
            }
            leaseId?.let { tracker.acquireLease(it, uris.map { uri -> uri.toString() }) }
        }
    }

    fun persistTreePermission(context: Context, treeUri: Uri, leaseId: String? = null) {
        synchronized(resourceLock) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                val appContext = context.applicationContext
                val resolver = appContext.contentResolver
                val protectedReceiveDir = AppSettings(appContext).receiveDirectoryUri()
                val alreadyHeld = runCatching {
                    resolver.persistedUriPermissions.any { it.uri == treeUri && it.isReadPermission }
                }.getOrDefault(false)
                try {
                    resolver.takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    if (!alreadyHeld && treeUri != protectedReceiveDir) {
                        val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
                        tracker.registerOwnedTreePermission(treeUri.toString(), treeUri.authority, treeDocId)
                    }
                } catch (_: Exception) {
                }
            }
            leaseId?.let { tracker.acquireLease(it, listOf(treeUri.toString())) }
        }
    }

    fun acquireLease(leaseId: String, uris: List<Uri>) {
        synchronized(resourceLock) {
            tracker.acquireLease(leaseId, uris.map { it.toString() })
        }
    }

    fun updateLease(leaseId: String, uris: List<Uri>) {
        synchronized(resourceLock) {
            tracker.updateLease(leaseId, uris.map { it.toString() })
        }
    }

    fun releaseLease(context: Context, leaseId: String) {
        synchronized(resourceLock) {
            tracker.releaseLease(leaseId)
            pruneUnusedLocked(context)
        }
    }

    fun releaseAllLeases(context: Context) {
        synchronized(resourceLock) {
            tracker.clearAllLeases()
            pruneUnusedLocked(context)
        }
    }

    fun pruneUnused(context: Context) {
        synchronized(resourceLock) {
            pruneUnusedLocked(context)
        }
    }

    private fun pruneUnusedLocked(context: Context) {
        val appContext = context.applicationContext
        val pendingKeys = PendingSendRepository.uriStrings()
        tracker.drainUnreferencedTempFiles(pendingKeys).forEach { path ->
            runCatching { File(path).delete() }
        }
        val resolver = appContext.contentResolver
        val protectedReceiveDir = AppSettings(appContext).receiveDirectoryUri()?.toString()
        val protected = protectedReceiveDir?.let { setOf(it) } ?: emptySet()
        tracker.drainUnreferencedFilePermissions(pendingKeys, protected).forEach { uriKey ->
            runCatching {
                resolver.releasePersistableUriPermission(Uri.parse(uriKey), Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        tracker.drainUnreferencedTreePermissions(pendingKeys, protected) { uriKey ->
            runCatching {
                val uri = Uri.parse(uriKey)
                val isTree = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    DocumentsContract.isTreeUri(uri)
                } else {
                    uri.pathSegments.firstOrNull() == "tree"
                }
                if (isTree) {
                    SendLeaseTracker.TreeDescriptor(uri.authority, DocumentsContract.getTreeDocumentId(uri))
                } else null
            }.getOrNull()
        }.forEach { treeKey ->
            runCatching {
                resolver.releasePersistableUriPermission(Uri.parse(treeKey), Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
    }

    fun sweepStaleTempFiles(context: Context, maxAgeMs: Long = STALE_TEMP_AGE_MS) {
        val appContext = context.applicationContext
        val dir = File(appContext.cacheDir, TEMP_DIR_NAME)
        if (!dir.isDirectory) return
        val cutoff = System.currentTimeMillis() - maxAgeMs
        synchronized(resourceLock) {
            val referenced = tracker.referencedKeys(PendingSendRepository.uriStrings())
            dir.listFiles()?.forEach { file ->
                if (!file.isFile) return@forEach
                val uriKey = runCatching {
                    FileProvider.getUriForFile(appContext, "${BuildConfig.APPLICATION_ID}.fileprovider", file).toString()
                }.getOrNull()
                if (uriKey !in referenced && file.lastModified() < cutoff) {
                    runCatching { file.delete() }
                }
            }
        }
    }
}
