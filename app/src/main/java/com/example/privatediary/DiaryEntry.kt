package com.example.privatediary

import android.graphics.Color
import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "diary_entries")
data class DiaryEntry(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val title: String,
    val content: String,
    val isFolder: Boolean = false,
    val parentId: Int? = null, // To support folder structure
    val timestamp: Long = System.currentTimeMillis(),
    val color: Int = Color.WHITE, // Default color
    val driveFileId: String? = null // To track the file on Google Drive for syncing
)
