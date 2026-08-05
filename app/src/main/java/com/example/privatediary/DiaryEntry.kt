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
    val parentId: Int? = null,
    val timestamp: Long = System.currentTimeMillis(),
    val color: Int = Color.WHITE,
    val driveFileId: String? = null,
    // Per-entry styles
    val fontSize: Float? = null,
    val fontColor: Int? = null,
    val lineSpacing: Float? = null,
    val fontStyle: String? = null,
    val editorBg: Int? = null
)
