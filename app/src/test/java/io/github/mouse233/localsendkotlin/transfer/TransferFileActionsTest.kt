package io.github.mouse233.localsendkotlin.transfer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TransferFileActionsTest {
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
