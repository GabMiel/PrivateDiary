package com.example.privatediary

import android.content.Context
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.api.services.drive.model.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class EntryManager(private val context: Context, private val database: AppDatabase, private val driveManager: DriveManager) {

    suspend fun renameEntry(entry: DiaryEntry, newName: String) {
        val updated = entry.copy(title = newName)
        database.diaryDao().insertEntry(updated)
        val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        if (prefs.getBoolean("auto_sync", false) && updated.driveFileId != null) {
            renameOnDrive(updated)
        }
    }

    private suspend fun renameOnDrive(entry: DiaryEntry) {
        val account = GoogleSignIn.getLastSignedInAccount(context) ?: return
        withContext(Dispatchers.IO) {
            try {
                val service = driveManager.getService(account)
                val metadata = File().apply { name = "${entry.title}${if (entry.isFolder) "" else ".txt"}" }
                service.files().update(entry.driveFileId, metadata).execute()
            } catch (e: Exception) { e.printStackTrace() }
        }
    }

    suspend fun deleteEntry(entry: DiaryEntry) {
        database.diaryDao().deleteEntry(entry.id)
        val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        if (prefs.getBoolean("auto_sync", false) && entry.driveFileId != null) {
            deleteFromDrive(entry.driveFileId)
        }
    }

    private suspend fun deleteFromDrive(driveFileId: String) {
        val account = GoogleSignIn.getLastSignedInAccount(context) ?: return
        withContext(Dispatchers.IO) {
            try {
                val service = driveManager.getService(account)
                service.files().delete(driveFileId).execute()
            } catch (e: Exception) { e.printStackTrace() }
        }
    }

    suspend fun moveEntry(entry: DiaryEntry, newParentId: Int?) {
        val updated = entry.copy(parentId = newParentId)
        database.diaryDao().insertEntry(updated)
        val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        if (prefs.getBoolean("auto_sync", false) && updated.driveFileId != null) {
            moveOnDrive(updated)
        }
    }

    private suspend fun moveOnDrive(entry: DiaryEntry) {
        val account = GoogleSignIn.getLastSignedInAccount(context) ?: return
        withContext(Dispatchers.IO) {
            try {
                val service = driveManager.getService(account)
                val file = service.files().get(entry.driveFileId).setFields("parents").execute()
                val previousParents = file.parents?.joinToString(",")
                val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
                val rootId = prefs.getString("drive_folder_id", null)
                val newParentDriveId = if (entry.parentId == null) rootId else database.diaryDao().getEntryById(entry.parentId)?.driveFileId
                if (newParentDriveId != null && previousParents != null) {
                    service.files().update(entry.driveFileId, null)
                        .setAddParents(newParentDriveId).setRemoveParents(previousParents).execute()
                }
            } catch (e: Exception) { e.printStackTrace() }
        }
    }

    suspend fun updateColor(entry: DiaryEntry, color: Int) {
        database.diaryDao().insertEntry(entry.copy(color = color))
    }
}
