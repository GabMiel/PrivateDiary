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
    val totalAudioEntries: Int = 0, // Track progress for "Voice Journaler" achievement
    
    // Milestones reached flags (to trigger one-time celebration)
    val streak7Reached: Boolean = false,
    val streak30Reached: Boolean = false,
    val streak100Reached: Boolean = false,
    val audio5Reached: Boolean = false,
    val audio25Reached: Boolean = false,
    val audio100Reached: Boolean = false
)
