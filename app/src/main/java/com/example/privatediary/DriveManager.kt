package com.example.privatediary

import android.content.Context
import androidx.core.content.edit
import com.google.android.gms.auth.api.signin.GoogleSignInAccount
import com.google.api.client.googleapis.extensions.android.gms.auth.GoogleAccountCredential
import com.google.api.client.http.ByteArrayContent
import com.google.api.client.http.FileContent
import com.google.api.client.http.javanet.NetHttpTransport
import com.google.api.client.json.gson.GsonFactory
import com.google.api.services.drive.Drive
import com.google.api.services.drive.DriveScopes
import com.google.api.services.drive.model.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.FileOutputStream
import java.util.Collections

class DriveManager(private val context: Context) {

    private fun getDriveService(account: GoogleSignInAccount): Drive {
        val credential = GoogleAccountCredential.usingOAuth2(
            context, Collections.singleton(DriveScopes.DRIVE_FILE)
        ).apply { selectedAccount = account.account }
        return Drive.Builder(NetHttpTransport(), GsonFactory.getDefaultInstance(), credential)
            .setApplicationName("Private Diary")
            .build()
    }

    suspend fun exportNotes(account: GoogleSignInAccount, database: AppDatabase, onSyncComplete: () -> Unit, onError: (String) -> Unit) {
        withContext(Dispatchers.IO) {
            try {
                val service = getDriveService(account)
                val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
                var rootId = prefs.getString("drive_folder_id", null) ?: run {
                    val id = service.files().list().setQ("name = 'Private Diary' and mimeType = 'application/vnd.google-apps.folder' and trashed = false").execute().files.firstOrNull()?.id
                        ?: service.files().create(File().apply { name = "Private Diary"; mimeType = "application/vnd.google-apps.folder" }).setFields("id").execute().id
                    prefs.edit { putString("drive_folder_id", id) }
                    id
                }

                val mediaFolderId = getOrCreateMediaFolder(service, rootId)
                val allEntries = database.diaryDao().getAllEntriesList()
                val folderMap = mutableMapOf<Int?, String>().apply { put(null, rootId) }

                allEntries.sortedByDescending { it.isFolder }.forEach { entry ->
                    val parentDriveId = folderMap[entry.parentId] ?: rootId
                    var driveId = entry.driveFileId ?: service.files().list().setQ("name = '${entry.title}${if (entry.isFolder) "" else ".txt"}' and '$parentDriveId' in parents and trashed = false").execute().files.firstOrNull()?.id
                    if (entry.isFolder) {
                        if (driveId == null) driveId = service.files().create(File().apply { name = entry.title; mimeType = "application/vnd.google-apps.folder"; parents = listOf(parentDriveId) }).setFields("id").execute().id
                        folderMap[entry.id] = driveId!!
                    } else {
                        syncImagesInContent(service, entry.content, mediaFolderId)
                        val content = ByteArrayContent.fromString("text/plain", entry.content)
                        if (driveId == null) driveId = service.files().create(File().apply { name = "${entry.title}.txt"; parents = listOf(parentDriveId) }, content).setFields("id").execute().id
                        else service.files().update(driveId, null, content).execute()
                    }
                    if (driveId != entry.driveFileId) database.diaryDao().insertEntry(entry.copy(driveFileId = driveId))
                }
                withContext(Dispatchers.Main) { onSyncComplete() }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { onError(e.message ?: "Unknown error") }
            }
        }
    }

    suspend fun importNotes(account: GoogleSignInAccount, database: AppDatabase, onComplete: () -> Unit, onError: (String) -> Unit) {
        withContext(Dispatchers.IO) {
            try {
                val service = getDriveService(account)
                val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
                val rootId = prefs.getString("drive_folder_id", null) 
                    ?: service.files().list().setQ("name = 'Private Diary' and mimeType = 'application/vnd.google-apps.folder' and trashed = false").execute().files.firstOrNull()?.id 
                    ?: "root"
                val mediaFolderId = getOrCreateMediaFolder(service, rootId)
                importFolderRecursive(service, rootId, null, mediaFolderId, database)
                withContext(Dispatchers.Main) { onComplete() }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { onError(e.message ?: "Unknown error") }
            }
        }
    }

    private suspend fun importFolderRecursive(service: Drive, driveId: String, localParentId: Int?, mediaFolderId: String, database: AppDatabase) {
        service.files().list().setQ("'$driveId' in parents and trashed = false").setFields("files(id, name, mimeType)").execute().files?.forEach { file ->
            if (file.mimeType == "application/vnd.google-apps.folder") {
                if (file.name == ".media") return@forEach
                val localId = database.diaryDao().getAllEntriesList().find { it.driveFileId == file.id }?.id 
                    ?: database.diaryDao().insertEntry(DiaryEntry(title = file.name, content = "", isFolder = true, parentId = localParentId, driveFileId = file.id)).toInt()
                importFolderRecursive(service, file.id, localId, mediaFolderId, database)
            } else if (file.mimeType == "text/plain" || file.name.endsWith(".txt")) {
                val content = service.files().get(file.id).executeMediaAsInputStream().bufferedReader().use { it.readText() }
                downloadImagesInContent(service, content, mediaFolderId)
                val title = file.name.removeSuffix(".txt")
                val existing = database.diaryDao().getAllEntriesList().find { it.driveFileId == file.id }
                if (existing != null) database.diaryDao().insertEntry(existing.copy(title = title, content = content, parentId = localParentId))
                else database.diaryDao().insertEntry(DiaryEntry(title = title, content = content, isFolder = false, parentId = localParentId, driveFileId = file.id))
            }
        }
    }

    private fun getOrCreateMediaFolder(service: Drive, rootId: String): String {
        val q = "name = '.media' and '$rootId' in parents and mimeType = 'application/vnd.google-apps.folder' and trashed = false"
        val existing = service.files().list().setQ(q).setFields("files(id)").execute().files
        return if (existing.isNotEmpty()) existing[0].id
        else {
            val folderMetadata = File().apply { name = ".media"; mimeType = "application/vnd.google-apps.folder"; parents = listOf(rootId) }
            service.files().create(folderMetadata).setFields("id").execute().id
        }
    }

    private fun syncImagesInContent(service: Drive, content: String, mediaFolderId: String) {
        "!\\[Image\\]\\((.*?)\\)".toRegex().findAll(content).forEach { match ->
            val localPath = match.groups[1]?.value ?: return@forEach
            val file = java.io.File(localPath)
            if (file.exists()) {
                val q = "name = '${file.name}' and '$mediaFolderId' in parents and trashed = false"
                if (service.files().list().setQ(q).setFields("files(id)").execute().files.isEmpty()) {
                    val metadata = File().apply { name = file.name; parents = listOf(mediaFolderId) }
                    service.files().create(metadata, FileContent("image/jpeg", file)).execute()
                }
            }
        }
    }

    private fun downloadImagesInContent(service: Drive, content: String, mediaFolderId: String) {
        "!\\[Image\\]\\((.*?)\\)".toRegex().findAll(content).forEach { match ->
            val localPath = match.groups[1]?.value ?: return@forEach
            val file = java.io.File(localPath)
            if (!file.exists()) {
                val q = "name = '${file.name}' and '$mediaFolderId' in parents and trashed = false"
                service.files().list().setQ(q).setFields("files(id)").execute().files.firstOrNull()?.let { driveFile ->
                    file.parentFile?.mkdirs()
                    FileOutputStream(file).use { service.files().get(driveFile.id).executeMediaAndDownloadTo(it) }
                }
            }
        }
    }

    suspend fun browseFolders(service: Drive, parentId: String, folderName: String, onFoldersLoaded: (List<File>) -> Unit) {
        val folders = withContext(Dispatchers.IO) {
            service.files().list()
                .setQ("'$parentId' in parents and mimeType = 'application/vnd.google-apps.folder' and trashed = false")
                .setFields("files(id, name)").execute().files ?: emptyList()
        }
        onFoldersLoaded(folders)
    }
    
    fun getService(account: GoogleSignInAccount) = getDriveService(account)
}
