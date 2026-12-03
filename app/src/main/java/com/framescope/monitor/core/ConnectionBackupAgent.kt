package com.framescope.monitor.core

import android.app.backup.BackupAgent
import android.app.backup.BackupDataInput
import android.app.backup.BackupDataOutput
import android.os.ParcelFileDescriptor

/** Drops connection fields from Auto Backup archives created before they were separated. */
class ConnectionBackupAgent : BackupAgent() {
    override fun onBackup(oldState: ParcelFileDescriptor?, data: BackupDataOutput?, newState: ParcelFileDescriptor?) = Unit

    override fun onRestore(data: BackupDataInput?, appVersionCode: Int, newState: ParcelFileDescriptor?) = Unit

    override fun onRestoreFinished() {
        AppSettings.removeLegacyConnectionSettings(getSharedPreferences(AppSettings.PORTABLE_PREFS, MODE_PRIVATE))
    }
}
