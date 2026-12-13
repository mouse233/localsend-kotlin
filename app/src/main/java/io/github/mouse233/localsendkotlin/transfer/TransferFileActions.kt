package io.github.mouse233.localsendkotlin.transfer

import android.app.DownloadManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.annotation.StringRes
import androidx.core.content.FileProvider
import io.github.mouse233.localsendkotlin.BuildConfig
import io.github.mouse233.localsendkotlin.R
import io.github.mouse233.localsendkotlin.model.PendingSendFile
import java.io.File
import java.io.FileNotFoundException
import java.util.Locale

/** Shared file inspection and external/system actions for Transfer Center and Receive History. */
internal object TransferFileActions {
    private const val EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY = "com.android.externalstorage.documents"
    private const val DOWNLOADS_DOCUMENTS_AUTHORITY = "com.android.providers.downloads.documents"
    private const val MEDIA_DOCUMENTS_AUTHORITY = "com.android.providers.media.documents"

    sealed class FileAccessResult {
        data class Readable(
            val pendingFile: PendingSendFile,
            val resolvedMimeType: String
        ) : FileAccessResult()

        data object PermissionDenied : FileAccessResult()
        data object NotFound : FileAccessResult()
    }

    sealed class ActionResult {
        data object Success : ActionResult()
        data class Failure(@param:StringRes val messageRes: Int) : ActionResult()
    }

    data class FolderTarget(
        val localDirectory: File? = null,
        val documentUri: Uri? = null,
        val initialTreeUri: Uri? = null,
        val fileDocumentUri: Uri? = null,
        val isDownloads: Boolean = false
    )

    data class FolderLaunch(val target: FolderTarget, val localUri: Uri?)

    fun checkReadable(
        context: Context,
        uri: Uri,
        fallbackName: String,
        fallbackSize: Long,
        fallbackMimeType: String?,
        messageText: String? = null
    ): FileAccessResult {
        val resolver = context.contentResolver
        try {
            val descriptor = resolver.openFileDescriptor(uri, "r")
            if (descriptor != null) {
                descriptor.use { }
            } else {
                resolver.openInputStream(uri)?.use { } ?: return FileAccessResult.NotFound
            }
        } catch (_: SecurityException) {
            return FileAccessResult.PermissionDenied
        } catch (_: FileNotFoundException) {
            return FileAccessResult.NotFound
        } catch (_: UnsupportedOperationException) {
            try {
                resolver.openInputStream(uri)?.use { } ?: return FileAccessResult.NotFound
            } catch (_: SecurityException) {
                return FileAccessResult.PermissionDenied
            } catch (_: Exception) {
                return FileAccessResult.NotFound
            }
        } catch (_: Exception) {
            return FileAccessResult.NotFound
        }

        var name = fallbackName
        var size = fallbackSize
        try {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val queriedName = if (!cursor.isNull(0)) cursor.getString(0) else null
                    val queriedSize = if (!cursor.isNull(1)) cursor.getLong(1) else -1L
                    if (!queriedName.isNullOrBlank()) name = queriedName
                    if (queriedSize >= 0L) size = queriedSize
                }
            }
        } catch (_: SecurityException) {
            return FileAccessResult.PermissionDenied
        } catch (_: Exception) {
            // Retain fallback metadata if provider omits OpenableColumns.
        }

        val resolvedMime = resolveMimeType(context, uri, name, fallbackMimeType)
        return FileAccessResult.Readable(
            pendingFile = PendingSendFile(uri, name, size, resolvedMime, messageText),
            resolvedMimeType = resolvedMime
        )
    }

    fun resolveMimeType(
        context: Context,
        uri: Uri,
        displayName: String,
        hintMimeType: String?
    ): String {
        val hint = hintMimeType?.trim()?.takeIf { it.isNotBlank() && !it.equals("application/octet-stream", ignoreCase = true) }
        if (hint != null) return hint
        val fromResolver = runCatching { context.contentResolver.getType(uri) }.getOrNull()
            ?.trim()
            ?.takeIf { it.isNotBlank() && !it.equals("application/octet-stream", ignoreCase = true) }
        if (fromResolver != null) return fromResolver
        val extension = displayName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val fromExtension = if (extension.isNotBlank() && extension != displayName.lowercase(Locale.ROOT)) {
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
        } else null
        return fromExtension ?: hintMimeType?.takeIf { it.isNotBlank() } ?: "application/octet-stream"
    }

    fun openFile(
        context: Context,
        uri: Uri,
        displayName: String,
        hintMimeType: String?
    ): ActionResult {
        val access = checkReadable(context, uri, displayName, -1L, hintMimeType)
        if (access is FileAccessResult.PermissionDenied) return ActionResult.Failure(R.string.file_access_permission_lost)
        if (access is FileAccessResult.NotFound) return ActionResult.Failure(R.string.file_no_longer_exists)
        val mimeType = (access as FileAccessResult.Readable).resolvedMimeType
        return launchOpen(context, uri, mimeType)
    }

    fun launchOpen(context: Context, uri: Uri, mimeType: String): ActionResult =
        tryOpenWithMime(context, uri, mimeType)
            ?: if (mimeType.equals("application/octet-stream", ignoreCase = true)) {
                tryOpenWithMime(context, uri, "*/*") ?: ActionResult.Failure(R.string.open_file_failed)
            } else {
                ActionResult.Failure(R.string.open_file_failed)
            }

    private fun tryOpenWithMime(context: Context, uri: Uri, mimeType: String): ActionResult? {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return try {
            context.startActivity(intent)
            ActionResult.Success
        } catch (_: SecurityException) {
            ActionResult.Failure(R.string.file_access_permission_lost)
        } catch (_: Exception) {
            null
        }
    }

    fun shareFile(
        context: Context,
        uri: Uri,
        displayName: String,
        hintMimeType: String?
    ): ActionResult {
        val access = checkReadable(context, uri, displayName, -1L, hintMimeType)
        if (access is FileAccessResult.PermissionDenied) return ActionResult.Failure(R.string.file_access_permission_lost)
        if (access is FileAccessResult.NotFound) return ActionResult.Failure(R.string.file_no_longer_exists)
        val readable = access as FileAccessResult.Readable
        return launchShare(context, uri, readable.pendingFile.displayName, readable.resolvedMimeType)
    }

    fun launchShare(context: Context, uri: Uri, displayName: String, mimeType: String): ActionResult {
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri(displayName, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return try {
            context.startActivity(Intent.createChooser(shareIntent, context.getString(R.string.share_file)))
            ActionResult.Success
        } catch (_: SecurityException) {
            ActionResult.Failure(R.string.file_access_permission_lost)
        } catch (_: Exception) {
            ActionResult.Failure(R.string.share_file_failed)
        }
    }

    /**
     * Cheap check for list rows and menus, called during view binding. It only inspects the URI;
     * ContentResolver queries stay in [resolveFolderTarget], which runs when the user taps.
     */
    fun canShowInFolder(context: Context, uri: Uri): Boolean {
        if (SendResourceStore.isAppCacheUri(uri)) return false
        val authority = uri.authority.orEmpty()
        val path = uri.path.orEmpty()
        if (isPhotoPickerUri(authority, path)) return false
        return when {
            uri.scheme == "file" -> !isCachePath(context, path)
            authority == "${BuildConfig.APPLICATION_ID}.fileprovider" -> path.startsWith("/external-path/")
            authority == MediaStore.AUTHORITY -> true
            uri.scheme == "content" && isTreeUriCompat(uri) -> hasDocumentSegment(uri)
            authority == EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY ->
                hasDocumentSegment(uri) && DocumentsContract.isDocumentUri(context, uri)
            authority == MEDIA_DOCUMENTS_AUTHORITY || authority == DOWNLOADS_DOCUMENTS_AUTHORITY ->
                hasDocumentSegment(uri) && DocumentsContract.isDocumentUri(context, uri)
            else -> false
        }
    }

    private fun isCachePath(context: Context, path: String): Boolean {
        val cachePath = context.cacheDir.absolutePath.trimEnd('/')
        return path.trimEnd('/') == cachePath || path.startsWith("$cachePath/")
    }

    private fun hasDocumentSegment(uri: Uri): Boolean = uri.pathSegments.contains("document")

    fun showInFolder(
        context: Context,
        uri: Uri,
        displayName: String,
        hintMimeType: String?
    ): ActionResult {
        val access = checkReadable(context, uri, displayName, -1L, hintMimeType)
        if (access is FileAccessResult.PermissionDenied) return ActionResult.Failure(R.string.file_access_permission_lost)
        if (access is FileAccessResult.NotFound) return ActionResult.Failure(R.string.file_no_longer_exists)
        val target = resolveFolderTarget(context, uri) ?: return ActionResult.Failure(R.string.open_directory_failed)
        return openFolderTarget(context, prepareFolderLaunch(context, target))
    }

    @Suppress("DEPRECATION")
    fun resolveFolderTarget(context: Context, uri: Uri): FolderTarget? {
        if (SendResourceStore.isAppCacheUri(uri)) return null
        val authority = uri.authority.orEmpty()
        if (isPhotoPickerUri(authority, uri.path)) return null
        if (uri.scheme == "file") {
            val path = uri.path?.takeIf { it.isNotBlank() } ?: return null
            if (isCachePath(context, path)) return null
            return resolveLocalPathToFolderTarget(path)
        }
        if (authority == "${BuildConfig.APPLICATION_ID}.fileprovider") {
            val path = uri.path.orEmpty()
            if (path.startsWith("/external-path/")) {
                val relPath = path.removePrefix("/external-path/").trimStart('/')
                val parentRel = relPath.substringBeforeLast('/', "")
                val fileName = relPath.substringAfterLast('/', "").takeIf { it.isNotEmpty() }
                return externalStorageTarget(parentRel, fileName)
            }
            return null
        }

        if (authority == MediaStore.AUTHORITY) {
            resolveMediaUriToFolderTarget(context, uri)?.let { return it }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val docUri = runCatching { MediaStore.getDocumentUri(context, uri) }.getOrNull()
                if (docUri != null && docUri != uri) {
                    resolveFolderTarget(context, docUri)?.let { return it }
                }
            }
            return null
        }

        if (isTreeUriCompat(uri)) {
            return runCatching {
                val treeId = DocumentsContract.getTreeDocumentId(uri)
                val docId = DocumentsContract.getDocumentId(uri)
                val parentDocId = parentDocumentId(docId, treeId)
                val fileDocUri = DocumentsContract.buildDocumentUriUsingTree(uri, docId)
                val treeDocUri = DocumentsContract.buildDocumentUriUsingTree(uri, parentDocId)
                if (authority == EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY && parentDocId.startsWith("primary:")) {
                    externalStorageTarget(
                        parentDocId.removePrefix("primary:").trim('/'),
                        documentFileName(docId),
                        explicitFileDocUri = fileDocUri
                    ).copy(documentUri = treeDocUri)
                } else {
                    FolderTarget(documentUri = treeDocUri, initialTreeUri = fileDocUri, fileDocumentUri = fileDocUri)
                }
            }.getOrNull()
        }

        if (DocumentsContract.isDocumentUri(context, uri)) {
            return runCatching {
                val docId = DocumentsContract.getDocumentId(uri)
                when {
                    authority == EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY && docId.startsWith("primary:") -> {
                        val rel = docId.removePrefix("primary:").trim('/')
                        val parentRel = rel.substringBeforeLast('/', "")
                        val fileName = rel.substringAfterLast('/', "").takeIf { it.isNotEmpty() }
                        externalStorageTarget(parentRel, fileName, explicitFileDocUri = uri)
                    }
                    authority == EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY && docId.contains(':') -> {
                        // A folder outside the primary volume, such as an SD card ("1234-5678:Download").
                        storageVolumeTarget(
                            authority,
                            parentDocumentId(docId, rootDocumentId(docId)),
                            documentFileName(docId),
                            explicitFileDocUri = uri
                        )
                    }
                    authority == MEDIA_DOCUMENTS_AUTHORITY -> {
                        resolveMediaDocumentUri(context, uri, docId)
                    }
                    authority == DOWNLOADS_DOCUMENTS_AUTHORITY -> {
                        resolveDownloadsDocumentUri(context, uri, docId)
                    }
                    else -> null
                }
            }.getOrNull()
        }

        return null
    }

    private fun resolveMediaDocumentUri(context: Context, uri: Uri, docId: String): FolderTarget? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val mediaUri = runCatching { MediaStore.getMediaUri(context, uri) }.getOrNull()
            if (mediaUri != null) {
                resolveMediaUriToFolderTarget(context, mediaUri, explicitFileDocUri = uri)?.let { return it }
            }
        }
        val type = docId.substringBefore(':', "")
        val id = docId.substringAfter(':', "").takeIf { it.isNotBlank() } ?: return null
        val tableUri = when (type) {
            "image" -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            "video" -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            "audio" -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            else -> MediaStore.Files.getContentUri("external")
        }
        return queryMediaStoreTarget(
            context = context,
            queryUri = tableUri,
            selection = "${MediaStore.MediaColumns._ID} = ?",
            selectionArgs = arrayOf(id),
            explicitFileDocUri = uri
        )
    }

    private fun resolveDownloadsDocumentUri(context: Context, uri: Uri, docId: String): FolderTarget {
        if (docId.startsWith("raw:")) {
            val rawPath = docId.removePrefix("raw:")
            resolveLocalPathToFolderTarget(rawPath)?.let { target ->
                return target.copy(fileDocumentUri = uri)
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val mediaUri = runCatching { MediaStore.getMediaUri(context, uri) }.getOrNull()
            if (mediaUri != null) {
                resolveMediaUriToFolderTarget(context, mediaUri, explicitFileDocUri = uri)?.let { target ->
                    return target
                }
            }
        }
        val numericId = docId.removePrefix("msf:").takeIf { it.all(Char::isDigit) && it.isNotEmpty() }
        if (numericId != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            queryMediaStoreTarget(
                context = context,
                queryUri = MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                selection = "${MediaStore.MediaColumns._ID} = ?",
                selectionArgs = arrayOf(numericId),
                explicitFileDocUri = uri
            )?.let { return it }
        }
        val downloadsDirDocUri = DocumentsContract.buildDocumentUri(
            EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY,
            "primary:Download"
        )
        return FolderTarget(
            documentUri = downloadsDirDocUri,
            initialTreeUri = uri,
            fileDocumentUri = uri,
            isDownloads = true
        )
    }

    private fun resolveMediaUriToFolderTarget(
        context: Context,
        mediaUri: Uri,
        explicitFileDocUri: Uri? = null
    ): FolderTarget? = queryMediaStoreTarget(
        context = context,
        queryUri = mediaUri,
        selection = null,
        selectionArgs = null,
        explicitFileDocUri = explicitFileDocUri
    )

    @Suppress("DEPRECATION")
    private fun queryMediaStoreTarget(
        context: Context,
        queryUri: Uri,
        selection: String?,
        selectionArgs: Array<String>?,
        explicitFileDocUri: Uri?
    ): FolderTarget? {
        val projection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            arrayOf(
                MediaStore.MediaColumns.RELATIVE_PATH,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.DATA,
                MediaStore.MediaColumns.VOLUME_NAME
            )
        } else {
            arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.DATA)
        }
        return runCatching {
            context.contentResolver.query(queryUri, projection, selection, selectionArgs, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val relIdx = cursor.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
                    val nameIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                    val volumeIdx = cursor.getColumnIndex(MediaStore.MediaColumns.VOLUME_NAME)
                    val relPath = if (relIdx >= 0 && !cursor.isNull(relIdx)) cursor.getString(relIdx) else null
                    val displayName = if (nameIdx >= 0 && !cursor.isNull(nameIdx)) cursor.getString(nameIdx) else null
                    val volume = if (volumeIdx >= 0 && !cursor.isNull(volumeIdx)) cursor.getString(volumeIdx) else null
                    if (!relPath.isNullOrBlank() && !isSyntheticPickerPath(relPath)) {
                        if (volume == MediaStore.VOLUME_EXTERNAL_PRIMARY) {
                            return@use externalStorageTarget(relPath.trim('/'), displayName, explicitFileDocUri)
                        }
                        val storageManager = context.getSystemService(Context.STORAGE_SERVICE) as? StorageManager
                        val volumeId = storageManager?.storageVolumes?.firstNotNullOfOrNull { storageVolume ->
                            storageVolume.uuid?.takeIf { it.equals(volume, ignoreCase = true) }
                        }
                        if (volumeId != null) {
                            // RELATIVE_PATH is relative to the file's volume, e.g. an SD card,
                            // not to the primary storage that "primary:" document IDs describe.
                            return@use storageVolumeTarget(
                                authority = EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY,
                                directoryDocumentId = "$volumeId:${relPath.trim('/')}",
                                fileName = displayName,
                                explicitFileDocUri = explicitFileDocUri
                            )
                        }
                    }
                }
                val dataIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DATA)
                val dataPath = if (dataIdx >= 0 && !cursor.isNull(dataIdx)) cursor.getString(dataIdx) else null
                dataPath?.takeUnless(::isSyntheticPickerPath)?.let { path ->
                    resolveLocalPathToFolderTarget(path)?.let { target ->
                        if (explicitFileDocUri != null) target.copy(fileDocumentUri = explicitFileDocUri) else target
                    }
                }
            }
        }.getOrNull()
    }

    @Suppress("DEPRECATION")
    private fun resolveLocalPathToFolderTarget(path: String): FolderTarget? {
        if (isSyntheticPickerPath(path)) return null
        val file = File(path)
        val parent = file.parentFile ?: return null
        val parentDocumentId = externalStorageDocumentId(parent.absolutePath, Environment.getExternalStorageDirectory().absolutePath)
            ?: return FolderTarget(localDirectory = parent)
        return storageVolumeTarget(
            authority = EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY,
            directoryDocumentId = parentDocumentId,
            fileName = file.name.takeIf { it.isNotEmpty() },
            localDirectory = if (parentDocumentId.startsWith("primary:")) parent else null
        )
    }

    /**
     * Storage Access Framework document ID of the directory at [path]: "primary:…" under
     * [primaryRoot], "<volume UUID>:…" on removable storage mounted at /storage/<UUID>, or null
     * when no storage volume exposes that path.
     */
    internal fun externalStorageDocumentId(path: String, primaryRoot: String): String? {
        val directory = path.trimEnd('/')
        val root = primaryRoot.trimEnd('/')
        fun documentId(volume: String, base: String): String {
            val relative = directory.removePrefix(base).trim('/')
            return if (relative.isEmpty()) "$volume:" else "$volume:$relative"
        }
        return when {
            directory == root || directory.startsWith("$root/") -> documentId("primary", root)
            directory.startsWith("/storage/") -> {
                val volume = directory.removePrefix("/storage/").substringBefore('/')
                // /storage/emulated and /storage/self are other views of the primary volume.
                if (volume.isEmpty() || volume == "emulated" || volume == "self") null else documentId(volume, "/storage/$volume")
            }
            else -> null
        }
    }

    /** File name part of a Storage Access Framework document ID such as "primary:Download/a.txt". */
    internal fun documentFileName(docId: String): String? =
        docId.substringAfter(':').substringAfterLast('/').takeIf { it.isNotEmpty() }

    private fun rootDocumentId(docId: String): String = "${docId.substringBefore(':', "")}:"

    internal fun isSyntheticPickerPath(path: String?): Boolean {
        if (path.isNullOrBlank()) return false
        return "/.transforms/" in path || "/com.android.providers.media.photopicker/" in path
    }

    internal fun isPhotoPickerUri(authority: String?, path: String?): Boolean {
        if (authority == "com.android.providers.media.photopicker") return true
        if (authority == MediaStore.AUTHORITY && path != null && path.startsWith("/picker")) return true
        return isSyntheticPickerPath(path)
    }

    @Suppress("DEPRECATION")
    private fun externalStorageTarget(
        relativeDirectory: String,
        fileName: String? = null,
        explicitFileDocUri: Uri? = null
    ): FolderTarget {
        val cleanRel = relativeDirectory.trim('/')
        val root = Environment.getExternalStorageDirectory()
        return storageVolumeTarget(
            authority = EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY,
            directoryDocumentId = if (cleanRel.isEmpty()) "primary:" else "primary:$cleanRel",
            fileName = fileName,
            explicitFileDocUri = explicitFileDocUri,
            localDirectory = if (cleanRel.isEmpty()) root else File(root, cleanRel)
        )
    }

    /**
     * A folder addressed by a Storage Access Framework document ID ("primary:Download" or
     * "1234-5678:Download" on an SD card). [localDirectory] is only set where the app can reach
     * the folder as a file, i.e. on the primary volume.
     */
    private fun storageVolumeTarget(
        authority: String,
        directoryDocumentId: String,
        fileName: String?,
        explicitFileDocUri: Uri? = null,
        localDirectory: File? = null
    ): FolderTarget {
        val documentUri = DocumentsContract.buildDocumentUri(authority, directoryDocumentId)
        val resolvedFileDocUri = explicitFileDocUri ?: fileName?.takeIf { it.isNotEmpty() }?.let { name ->
            val separator = if (directoryDocumentId.endsWith(':')) "" else "/"
            DocumentsContract.buildDocumentUri(authority, "$directoryDocumentId$separator$name")
        }
        val relativePath = directoryDocumentId.substringAfter(':', "").trim('/')
        return FolderTarget(
            localDirectory = localDirectory,
            documentUri = documentUri,
            initialTreeUri = resolvedFileDocUri ?: documentUri,
            fileDocumentUri = resolvedFileDocUri,
            isDownloads = directoryDocumentId.startsWith("primary:") &&
                (relativePath == "Download" || relativePath.startsWith("Download/"))
        )
    }

    internal fun parentDocumentId(docId: String, treeId: String): String {
        val prefix = docId.substringBefore(':', "")
        val path = docId.substringAfter(':', "")
        if ('/' in path) {
            val parentPath = path.substringBeforeLast('/')
            return if (prefix.isNotEmpty() || docId.contains(':')) "$prefix:$parentPath" else parentPath
        }
        return treeId
    }

    private fun isTreeUriCompat(uri: Uri): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
        DocumentsContract.isTreeUri(uri)
    } else {
        uri.pathSegments.firstOrNull() == "tree"
    }

    /** The ways [openFolderTarget] can show a folder, in the order they are attempted. */
    internal enum class FolderLaunchStep { DOCUMENT, FILE_PROVIDER, DOWNLOADS }

    internal fun folderLaunchSequence(target: FolderTarget): List<FolderLaunchStep> = folderLaunchSteps(
        hasDocument = target.documentUri != null,
        hasLocalDirectory = target.localDirectory != null,
        isDownloads = target.isDownloads
    )

    internal fun folderLaunchSteps(
        hasDocument: Boolean,
        hasLocalDirectory: Boolean,
        isDownloads: Boolean
    ): List<FolderLaunchStep> = buildList {
        // 1. The Storage Access Framework document: the system Files app and file managers that
        //    read document IDs open exactly this folder.
        if (hasDocument) add(FolderLaunchStep.DOCUMENT)
        // 2. The app's own content URI, for file managers that resolve content URIs instead.
        if (hasLocalDirectory) add(FolderLaunchStep.FILE_PROVIDER)
        // 3. The system Downloads view.
        if (isDownloads) add(FolderLaunchStep.DOWNLOADS)
    }

    /** Call on a worker because FileProvider canonicalizes the local path. */
    fun prepareFolderLaunch(context: Context, target: FolderTarget): FolderLaunch =
        FolderLaunch(target, target.localDirectory?.let { fileProviderDirectoryUri(context, it) })

    fun openFolderTarget(context: Context, launch: FolderLaunch): ActionResult {
        val target = launch.target
        val initialTarget = target.fileDocumentUri ?: target.initialTreeUri ?: target.documentUri
        // Candidates are built one at a time: a later one is only needed when the previous launch failed.
        val candidates = folderLaunchSequence(target).asSequence().mapNotNull { step ->
            when (step) {
                FolderLaunchStep.DOCUMENT -> target.documentUri?.let { documentFolderIntent(it, initialTarget) }
                FolderLaunchStep.FILE_PROVIDER -> launch.localUri?.let(::fileProviderFolderIntent)
                FolderLaunchStep.DOWNLOADS -> Intent(DownloadManager.ACTION_VIEW_DOWNLOADS)
            }
        }
        for (intent in candidates) {
            if (runCatching { context.startActivity(intent) }.isSuccess) return ActionResult.Success
        }
        // No app on the device can browse this folder. Give the user its location instead of
        // opening a folder picker, which looks like it does something but leads nowhere.
        val path = folderPathLabel(target, Environment.getExternalStorageDirectory().absolutePath)
        val copied = path != null && copyToClipboard(context, target.localDirectory?.name, path)
        return ActionResult.Failure(if (copied) R.string.open_directory_path_copied else R.string.open_directory_failed)
    }

    private fun documentFolderIntent(documentUri: Uri, initialTarget: Uri?): Intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(documentUri, DocumentsContract.Document.MIME_TYPE_DIR)
        addCategory(Intent.CATEGORY_DEFAULT)
        // Files can reuse the last directory when its existing task receives the same URI.
        // Start a fresh browse view without replacing that task or adding a Recents entry.
        addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
        // Only documents inside a tree granted to this app can be passed on; the system rejects
        // the grant flag for any other documents-provider URI. The system Files app needs no grant.
        if (isTreeUriCompat(documentUri)) addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && initialTarget != null) {
            putExtra(DocumentsContract.EXTRA_INITIAL_URI, initialTarget)
        }
    }

    private fun fileProviderFolderIntent(uri: Uri): Intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, "*/*")
        addCategory(Intent.CATEGORY_DEFAULT)
        addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    /** Human-readable location of the folder, used when no app on the device can browse it. */
    internal fun folderPathLabel(target: FolderTarget, primaryRoot: String): String? = folderPathLabel(
        localDirectory = target.localDirectory,
        documentId = target.documentUri?.takeIf { it.authority == EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY }
            ?.let { uri -> runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull() },
        primaryRoot = primaryRoot
    )

    /** [documentId] is a Storage Access Framework document ID, or null when the folder has none. */
    internal fun folderPathLabel(localDirectory: File?, documentId: String?, primaryRoot: String): String? {
        localDirectory?.let { return it.absolutePath }
        val volume = documentId?.substringBefore(':', "")?.takeIf { it.isNotEmpty() } ?: return null
        val relativePath = documentId.substringAfter(':', "").trim('/')
        val root = if (volume == "primary") primaryRoot.trimEnd('/') else "/storage/$volume"
        return if (relativePath.isEmpty()) root else "$root/$relativePath"
    }

    private fun copyToClipboard(context: Context, label: String?, text: String): Boolean {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
        return runCatching { clipboard.setPrimaryClip(ClipData.newPlainText(label ?: "LocalSend", text)) }.isSuccess
    }

    private fun fileProviderDirectoryUri(context: Context, directory: File): Uri? = try {
        FileProvider.getUriForFile(context, "${BuildConfig.APPLICATION_ID}.fileprovider", directory)
    } catch (_: Exception) {
        null
    }
}
