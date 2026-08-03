package com.example.privatediary

import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.TimeUnit

class HabitManager(private val database: AppDatabase) {

    private val dateFormat = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())

    suspend fun recordEntryAndCalculateStreak(containsAudio: Boolean = false): StreakResult? {
        val stats = database.diaryDao().getUserStats() ?: UserStats()
        val today = dateFormat.format(Date())
        
        // Even if already recorded today, we might still want to increment audio count 
        // if this specific new entry has audio. However, we only trigger this logic 
        // on the FIRST save of a NEW entry. 
        
        var newAudioCount = stats.totalAudioEntries
        if (containsAudio) {
            newAudioCount++
        }

        // 1. Already recorded a streak-eligible entry today? skip streak logic but update audio count
        if (stats.lastEntryDate == today) {
            if (containsAudio) {
                database.diaryDao().insertUserStats(stats.copy(totalAudioEntries = newAudioCount))
            }
            return null
        }

        val lastDate = if (stats.lastEntryDate.isEmpty()) null else dateFormat.parse(stats.lastEntryDate)
        val todayDate = dateFormat.parse(today)!!
        
        var newStreak = stats.currentStreak
        var newSavers = stats.streakSavers
        var usedSaver = false

        if (lastDate == null) {
            // First entry ever
            newStreak = 1
        } else {
            val diffInMillis = todayDate.time - lastDate.time
            val diffInDays = TimeUnit.MILLISECONDS.toDays(diffInMillis)

            when {
                diffInDays == 1L -> {
                    // 2. Consecutive day
                    newStreak++
                }
                diffInDays > 1L -> {
                    // 3. Gap detected - check savers
                    val daysMissed = (diffInDays - 1).toInt()
                    if (stats.streakSavers >= daysMissed) {
                        newSavers -= daysMissed
                        newStreak++
                        usedSaver = true
                    } else {
                        // Lost streak
                        newStreak = 1
                        newSavers = 3 
                    }
                }
                diffInDays < 0L -> {
                    // System clock was moved backwards. We don't advance the streak,
                    // but we don't break it either. We just wait for the real time to catch up.
                    return null 
                }
            }
        }

        // 4. Replenish logic: Every 7 days of active streak, get a saver back
        if (newStreak > 0 && newStreak % 7 == 0 && newSavers < 3) {
            newSavers++
        }

        val updatedStats = stats.copy(
            currentStreak = newStreak,
            streakSavers = newSavers,
            lastEntryDate = today,
            totalAudioEntries = newAudioCount
        )
        
        database.diaryDao().insertUserStats(updatedStats)
        
        return StreakResult(newStreak, newSavers, usedSaver, newAudioCount)
    }

    data class StreakResult(
        val streak: Int, 
        val savers: Int, 
        val wasSaverUsed: Boolean,
        val totalAudio: Int
    )
}
