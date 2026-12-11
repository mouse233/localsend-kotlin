package io.github.mouse233.localsendkotlin.transfer

import android.app.DownloadManager
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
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

    fun canShowInFolder(context: Context, uri: Uri): Boolean {
        if (SendResourceStore.isAppCacheUri(uri)) return false
        return resolveFolderTarget(context, uri) != null
    }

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
        return openFolderTarget(context, target)
    }

    @Suppress("DEPRECATION")
    fun resolveFolderTarget(context: Context, uri: Uri): FolderTarget? {
        if (SendResourceStore.isAppCacheUri(uri)) return null
        val authority = uri.authority.orEmpty()
        if (isPhotoPickerUri(authority, uri.path)) return null
        if (uri.scheme == "file") {
            val path = uri.path?.takeIf { it.isNotBlank() } ?: return null
            val cachePath = context.cacheDir.absolutePath.trimEnd('/')
            if (path == cachePath || path.startsWith("$cachePath/")) return null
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
                if (authority == EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY && parentDocId.startsWith("primary:")) {
                    val fileName = docId.substringAfterLast('/', "").substringAfterLast(':', "").takeIf { it.isNotEmpty() }
                    externalStorageTarget(
                        parentDocId.removePrefix("primary:").trim('/'),
                        fileName,
                        explicitFileDocUri = DocumentsContract.buildDocumentUri(EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY, docId)
                    )
                } else {
                    val treeDocUri = DocumentsContract.buildDocumentUriUsingTree(uri, parentDocId)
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
                return target.copy(fileDocumentUri = uri, isDownloads = true)
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val mediaUri = runCatching { MediaStore.getMediaUri(context, uri) }.getOrNull()
            if (mediaUri != null) {
                resolveMediaUriToFolderTarget(context, mediaUri, explicitFileDocUri = uri)?.let { target ->
                    return target.copy(isDownloads = true)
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
            )?.let { target -> return target.copy(isDownloads = true) }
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
            arrayOf(MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.DATA)
        } else {
            arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.DATA)
        }
        return runCatching {
            context.contentResolver.query(queryUri, projection, selection, selectionArgs, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val relIdx = cursor.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
                    val nameIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                    val relPath = if (relIdx >= 0 && !cursor.isNull(relIdx)) cursor.getString(relIdx) else null
                    val displayName = if (nameIdx >= 0 && !cursor.isNull(nameIdx)) cursor.getString(nameIdx) else null
                    if (!relPath.isNullOrBlank() && !isSyntheticPickerPath(relPath)) {
                        return@use externalStorageTarget(relPath.trim('/'), displayName, explicitFileDocUri)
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
        val rootPath = Environment.getExternalStorageDirectory().absolutePath.trimEnd('/')
        return when {
            parent.absolutePath == rootPath -> externalStorageTarget("", file.name)
            parent.absolutePath.startsWith("$rootPath/") -> {
                val rel = parent.absolutePath.removePrefix("$rootPath/").trim('/')
                externalStorageTarget(rel, file.name)
            }
            else -> FolderTarget(localDirectory = parent)
        }
    }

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
        val dir = if (cleanRel.isEmpty()) root else File(root, cleanRel)
        val docId = if (cleanRel.isEmpty()) "primary:" else "primary:$cleanRel"
        val docUri = DocumentsContract.buildDocumentUri(EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY, docId)
        val resolvedFileDocUri = explicitFileDocUri ?: fileName?.takeIf { it.isNotEmpty() }?.let { name ->
            val fileRel = if (cleanRel.isEmpty()) name else "$cleanRel/$name"
            DocumentsContract.buildDocumentUri(EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY, "primary:$fileRel")
        }
        val isDownloads = cleanRel == "Download" || cleanRel.startsWith("Download/")
        return FolderTarget(
            localDirectory = dir,
            documentUri = docUri,
            initialTreeUri = resolvedFileDocUri ?: docUri,
            fileDocumentUri = resolvedFileDocUri,
            isDownloads = isDownloads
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

    fun openFolderTarget(context: Context, target: FolderTarget): ActionResult {
        val initialTarget = target.fileDocumentUri ?: target.initialTreeUri ?: target.documentUri
        val localUri = target.localDirectory?.let { fileProviderDirectoryUri(context, it) }
        val candidates = buildList {
            if (localUri != null) {
                add(Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(localUri, "*/*")
                    addCategory(Intent.CATEGORY_DEFAULT)
                    addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                })
            }
            if (target.documentUri != null) {
                add(Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(target.documentUri, DocumentsContract.Document.MIME_TYPE_DIR)
                    addCategory(Intent.CATEGORY_DEFAULT)
                    addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && initialTarget != null) {
                        putExtra(DocumentsContract.EXTRA_INITIAL_URI, initialTarget)
                    }
                })
            }
            if (target.isDownloads) {
                add(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS))
            }
            add(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && initialTarget != null) {
                    putExtra(DocumentsContract.EXTRA_INITIAL_URI, initialTarget)
                }
            })
        }
        for (intent in candidates) {
            val launched = runCatching { context.startActivity(intent) }.isSuccess
            if (launched) return ActionResult.Success
        }
        return ActionResult.Failure(R.string.open_directory_failed)
    }

    private fun fileProviderDirectoryUri(context: Context, directory: File): Uri? = try {
        if (!directory.exists()) directory.mkdirs()
        FileProvider.getUriForFile(context, "${BuildConfig.APPLICATION_ID}.fileprovider", directory)
    } catch (_: Exception) {
        null
    }
}
