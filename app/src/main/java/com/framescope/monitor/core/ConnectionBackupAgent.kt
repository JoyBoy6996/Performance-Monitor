package com.framescope.monitor.core

import android.app.backup.BackupAgent
import android.app.backup.BackupDataInput
import android.app.backup.BackupDataOutput
import android.os.ParcelFileDescriptor
import android.app.backup.FullBackupDataOutput
import java.io.IOException

/** Drops connection fields from Auto Backup archives created before they were separated. */
class ConnectionBackupAgent : BackupAgent() {
    override fun onBackup(oldState: ParcelFileDescriptor?, data: BackupDataOutput?, newState: ParcelFileDescriptor?) = Unit

    override fun onRestore(data: BackupDataInput?, appVersionCode: Int, newState: ParcelFileDescriptor?) = Unit

    override fun onFullBackup(data: FullBackupDataOutput) {
        // Auto Backup can run after upgrade before FrameScope's Application starts.
        val portable = getSharedPreferences(AppSettings.PORTABLE_PREFS, MODE_PRIVATE)
        val local = getSharedPreferences(AppSettings.DEVICE_PREFS, MODE_PRIVATE)
        if (!AppSettings.migrateLegacyConnectionSettings(portable, local)) {
            throw IOException("Could not isolate connection credentials before backup")
        }
        super.onFullBackup(data)
    }

    override fun onRestoreFinished() {
        if (!AppSettings.removeLegacyConnectionSettings(getSharedPreferences(AppSettings.PORTABLE_PREFS, MODE_PRIVATE))) {
            throw IllegalStateException("Could not scrub legacy connection settings after restore")
        }
    }
}
