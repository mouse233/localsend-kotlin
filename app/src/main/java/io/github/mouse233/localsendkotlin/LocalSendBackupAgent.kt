package io.github.mouse233.localsendkotlin

import android.app.backup.BackupAgent
import android.app.backup.BackupDataInput
import android.app.backup.BackupDataOutput
import android.content.Context
import android.os.ParcelFileDescriptor
import android.util.Log
import io.github.mouse233.localsendkotlin.security.TlsIdentity
import io.github.mouse233.localsendkotlin.settings.AppSettings

/**
 * Exists only for [onRestoreFinished]. The manifest sets fullBackupOnly, so on Android 6+
 * data is still saved and restored by Auto Backup following backup_rules.xml and
 * data_extraction_rules.xml; the key/value callbacks below are never used there.
 *
 * The device identity must not survive a restore onto another device: two devices with
 * the same LocalSend fingerprint ignore each other as "this device". The rule files keep
 * it out of new backups, but backups made by older versions still contain it, so it is
 * removed here after every restore.
 */
class LocalSendBackupAgent : BackupAgent() {
    override fun onBackup(oldState: ParcelFileDescriptor?, data: BackupDataOutput?, newState: ParcelFileDescriptor?) = Unit

    override fun onRestore(data: BackupDataInput?, appVersionCode: Int, newState: ParcelFileDescriptor?) = Unit

    override fun onRestoreFinished() {
        try {
            discardRestoredDeviceIdentity(this)
        } catch (exception: Exception) {
            // Never fail the restore itself; at worst the old identity remains.
            Log.w(TAG, "Unable to discard the restored device identity", exception)
        }
    }

    companion object {
        internal fun discardRestoredDeviceIdentity(context: Context) {
            AppSettings(context).discardRestoredPlainHttpFingerprint()
            TlsIdentity.discardRestoredIdentity(context)
        }

        private const val TAG = "LocalSendBackupAgent"
    }
}
