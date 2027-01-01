package io.github.mouse233.localsendkotlin.transfer

import io.github.mouse233.localsendkotlin.transfer.TransferFileActions.FolderLaunchStep
import io.github.mouse233.localsendkotlin.transfer.TransferFileActions.FolderLaunchStep.DOCUMENT
import io.github.mouse233.localsendkotlin.transfer.TransferFileActions.FolderLaunchStep.DOWNLOADS
import io.github.mouse233.localsendkotlin.transfer.TransferFileActions.FolderLaunchStep.FILE_PROVIDER
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class TransferFileActionsTest {
    private val primaryRoot = "/storage/emulated/0"

    @Test
    fun downloadsListIsOnlyAFallbackForThePrimaryDownloadsRoot() {
        assertTrue(TransferFileActions.isDownloadsRoot("primary:Download"))
        assertFalse(TransferFileActions.isDownloadsRoot("primary:Download/LocalSend Kotlin"))
        assertFalse(TransferFileActions.isDownloadsRoot("1234-5678:Download"))
    }

    @Test
    fun resolvesParentDocumentIdForNestedAndTopLevelTreeDocuments() {
        assertEquals(
            "primary:Download/Sub",
            TransferFileActions.parentDocumentId("primary:Download/Sub/photo.jpg", "primary:Download")
        )
        assertEquals(
            "primary:Download",
            TransferFileActions.parentDocumentId("primary:Download/photo.jpg", "primary:Download")
        )
        assertEquals(
            "primary:Download",
            TransferFileActions.parentDocumentId("primary:Download", "primary:Download")
        )
    }

    @Test
    fun resolvesParentDocumentIdForRemovableStorageDocuments() {
        assertEquals(
            "1234-5678:Download/LocalSend Kotlin",
            TransferFileActions.parentDocumentId("1234-5678:Download/LocalSend Kotlin/scan.pdf", "1234-5678:")
        )
        assertEquals(
            "1234-5678:",
            TransferFileActions.parentDocumentId("1234-5678:scan.pdf", "1234-5678:")
        )
        assertEquals("scan.pdf", TransferFileActions.documentFileName("1234-5678:Download/scan.pdf"))
        assertEquals("scan.pdf", TransferFileActions.documentFileName("primary:scan.pdf"))
        assertNull(TransferFileActions.documentFileName("1234-5678:"))
    }

    @Test
    fun mapsStoragePathsToStorageAccessFrameworkDocumentIds() {
        assertEquals("primary:", TransferFileActions.externalStorageDocumentId(primaryRoot, primaryRoot))
        assertEquals("primary:", TransferFileActions.externalStorageDocumentId("$primaryRoot/", primaryRoot))
        assertEquals(
            "primary:Download/LocalSend Kotlin",
            TransferFileActions.externalStorageDocumentId("$primaryRoot/Download/LocalSend Kotlin/", primaryRoot)
        )
        assertEquals("1234-5678:", TransferFileActions.externalStorageDocumentId("/storage/1234-5678", primaryRoot))
        assertEquals("1234-5678:Download", TransferFileActions.externalStorageDocumentId("/storage/1234-5678/Download", primaryRoot))
        // Views of the primary volume and private app storage are not removable volumes.
        assertNull(TransferFileActions.externalStorageDocumentId("/storage/emulated", primaryRoot))
        assertNull(TransferFileActions.externalStorageDocumentId("/storage/self/primary/Download", primaryRoot))
        assertNull(TransferFileActions.externalStorageDocumentId("/data/user/0/app/files", primaryRoot))
    }

    @Test
    fun opensTheStorageAccessFrameworkDocumentBeforeAnyFallback() {
        assertEquals(
            listOf(DOCUMENT, FILE_PROVIDER, DOWNLOADS),
            TransferFileActions.folderLaunchSteps(hasDocument = true, hasLocalDirectory = true, isDownloads = true)
        )
        assertEquals(
            listOf(DOCUMENT, DOWNLOADS),
            TransferFileActions.folderLaunchSteps(hasDocument = true, hasLocalDirectory = false, isDownloads = true)
        )
        assertEquals(
            listOf(DOCUMENT),
            TransferFileActions.folderLaunchSteps(hasDocument = true, hasLocalDirectory = false, isDownloads = false)
        )
        assertEquals(
            listOf(FILE_PROVIDER, DOWNLOADS),
            TransferFileActions.folderLaunchSteps(hasDocument = false, hasLocalDirectory = true, isDownloads = true)
        )
        assertEquals(
            listOf(DOWNLOADS),
            TransferFileActions.folderLaunchSteps(hasDocument = false, hasLocalDirectory = false, isDownloads = true)
        )
        assertTrue(TransferFileActions.folderLaunchSteps(hasDocument = false, hasLocalDirectory = false, isDownloads = false).isEmpty())
    }

    @Test
    fun describesTheFolderLocationWhenNoAppCanOpenIt() {
        assertEquals(
            "$primaryRoot/Download/LocalSend Kotlin",
            TransferFileActions.folderPathLabel(File("$primaryRoot/Download/LocalSend Kotlin"), "primary:Download", primaryRoot)
        )
        assertEquals(
            "/storage/1234-5678/Download/LocalSend Kotlin",
            TransferFileActions.folderPathLabel(null, "1234-5678:Download/LocalSend Kotlin", primaryRoot)
        )
        assertEquals("/storage/1234-5678", TransferFileActions.folderPathLabel(null, "1234-5678:", primaryRoot))
        assertEquals(primaryRoot, TransferFileActions.folderPathLabel(null, "primary:", "$primaryRoot/"))
        assertNull(TransferFileActions.folderPathLabel(null, null, primaryRoot))
    }

    @Test
    fun rejectsSyntheticPhotoPickerPathsAndUris() {
        assertTrue(
            TransferFileActions.isSyntheticPickerPath(
                "/storage/emulated/0/.transforms/synthetic/picker/0/com.android.providers.media.photopicker/media/10001.jpg"
            )
        )
        assertTrue(
            TransferFileActions.isPhotoPickerUri(
                "media",
                "/picker/0/com.android.providers.media.photopicker/media/10001"
            )
        )
        assertTrue(
            TransferFileActions.isPhotoPickerUri(
                "com.android.providers.media.photopicker",
                "/media/10001"
            )
        )
        assertFalse(
            TransferFileActions.isPhotoPickerUri(
                "com.android.externalstorage.documents",
                "/document/primary:DCIM/Camera/photo.jpg"
            )
        )
    }
}
