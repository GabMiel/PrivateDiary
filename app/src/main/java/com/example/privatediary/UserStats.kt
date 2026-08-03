package com.example.privatediary

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "user_stats")
data class UserStats(
    @PrimaryKey val id: Int = 1,
    val currentStreak: Int = 0,
    val streakSavers: Int = 3,
    val lastEntryDate: String = "", // "yyyy-MM-dd"
    val remindersEnabled: Boolean = false,
    val achievementsEnabled: Boolean = false,
    val lastReplenishDate: String = "", // "yyyy-MM-dd"
    val totalAudioEntries: Int = 0 // Track progress for "Voice Journaler" achievement
)
