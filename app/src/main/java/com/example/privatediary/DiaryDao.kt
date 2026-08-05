package com.example.privatediary

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface DiaryDao {
    @Query("SELECT * FROM diary_entries WHERE parentId IS :parentId ORDER BY isFolder DESC, title COLLATE NOCASE ASC")
    fun getEntriesInFolderSortAZ(parentId: Int?): Flow<List<DiaryEntry>>

    @Query("SELECT * FROM diary_entries WHERE parentId IS :parentId ORDER BY isFolder DESC, title COLLATE NOCASE DESC")
    fun getEntriesInFolderSortZA(parentId: Int?): Flow<List<DiaryEntry>>

    @Query("SELECT * FROM diary_entries WHERE parentId IS :parentId ORDER BY isFolder DESC, timestamp DESC")
    fun getEntriesInFolderSortModified(parentId: Int?): Flow<List<DiaryEntry>>

    @Query("SELECT * FROM diary_entries WHERE (title LIKE '%' || :query || '%' OR content LIKE '%' || :query || '%') ORDER BY isFolder DESC, title COLLATE NOCASE ASC")
    fun searchEntries(query: String): Flow<List<DiaryEntry>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEntry(entry: DiaryEntry): Long

    @Query("DELETE FROM diary_entries WHERE id = :entryId")
    suspend fun deleteEntry(entryId: Int)
    
    @Query("SELECT COUNT(*) FROM diary_entries")
    suspend fun getEntryCount(): Int

    @Query("SELECT * FROM diary_entries WHERE id = :id")
    suspend fun getEntryById(id: Int): DiaryEntry?

    @Query("SELECT * FROM diary_entries WHERE isFolder = 1")
    fun getAllFolders(): Flow<List<DiaryEntry>>

    @Query("SELECT * FROM diary_entries WHERE isFolder = 1 AND parentId IS :parentId AND id != :excludedId ORDER BY title COLLATE NOCASE ASC")
    suspend fun getFoldersByParent(parentId: Int?, excludedId: Int): List<DiaryEntry>

    @Query("SELECT * FROM diary_entries")
    suspend fun getAllEntriesList(): List<DiaryEntry>

    @Query("UPDATE diary_entries SET driveFileId = NULL")
    suspend fun clearAllDriveIds()

    // User Stats
    @Query("SELECT * FROM user_stats WHERE id = 1")
    suspend fun getUserStats(): UserStats?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertUserStats(stats: UserStats)
}
