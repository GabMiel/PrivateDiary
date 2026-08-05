package com.example.privatediary

import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.TimeUnit

class HabitManager(private val database: AppDatabase) {

    private val dateFormat = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())

    suspend fun recordEntryAndCalculateStreak(containsAudio: Boolean = false): StreakResult? {
        val stats = database.diaryDao().getUserStats() ?: UserStats()
        val today = dateFormat.format(Date())
        
        var newAudioCount = stats.totalAudioEntries
        if (containsAudio) {
            newAudioCount++
        }

        // Even if already recorded today, we might reach an audio milestone
        if (stats.lastEntryDate == today) {
            val (audioMilestone, updatedStats) = checkAudioMilestones(stats.copy(totalAudioEntries = newAudioCount))
            if (containsAudio) {
                database.diaryDao().insertUserStats(updatedStats)
            }
            return if (audioMilestone != null) {
                StreakResult(stats.currentStreak, stats.streakSavers, false, newAudioCount, null, audioMilestone)
            } else null
        }

        val lastDate = if (stats.lastEntryDate.isEmpty()) null else dateFormat.parse(stats.lastEntryDate)
        val todayDate = dateFormat.parse(today)!!
        
        var newStreak = stats.currentStreak
        var newSavers = stats.streakSavers
        var usedSaver = false

        if (lastDate == null) {
            newStreak = 1
        } else {
            val diffInMillis = todayDate.time - lastDate.time
            val diffInDays = TimeUnit.MILLISECONDS.toDays(diffInMillis)

            when {
                diffInDays == 1L -> {
                    newStreak++
                }
                diffInDays > 1L -> {
                    val daysMissed = (diffInDays - 1).toInt()
                    if (stats.streakSavers >= daysMissed) {
                        newSavers -= daysMissed
                        newStreak++
                        usedSaver = true
                    } else {
                        newStreak = 1
                        newSavers = 3 
                    }
                }
                diffInDays < 0L -> {
                    return null 
                }
            }
        }

        if (newStreak > 0 && newStreak % 7 == 0 && newSavers < 3) {
            newSavers++
        }

        var updatedStats = stats.copy(
            currentStreak = newStreak,
            streakSavers = newSavers,
            lastEntryDate = today,
            totalAudioEntries = newAudioCount
        )
        
        val (streakMilestone, statsAfterStreak) = checkStreakMilestones(updatedStats)
        val (audioMilestone, statsAfterAudio) = checkAudioMilestones(statsAfterStreak)
        
        database.diaryDao().insertUserStats(statsAfterAudio)
        
        return StreakResult(newStreak, newSavers, usedSaver, newAudioCount, streakMilestone, audioMilestone)
    }

    private fun checkStreakMilestones(stats: UserStats): Pair<Int?, UserStats> {
        return when {
            stats.currentStreak >= 100 && !stats.streak100Reached -> 100 to stats.copy(streak100Reached = true)
            stats.currentStreak >= 30 && !stats.streak30Reached -> 30 to stats.copy(streak30Reached = true)
            stats.currentStreak >= 7 && !stats.streak7Reached -> 7 to stats.copy(streak7Reached = true)
            else -> null to stats
        }
    }

    private fun checkAudioMilestones(stats: UserStats): Pair<Int?, UserStats> {
        return when {
            stats.totalAudioEntries >= 100 && !stats.audio100Reached -> 100 to stats.copy(audio100Reached = true)
            stats.totalAudioEntries >= 25 && !stats.audio25Reached -> 25 to stats.copy(audio25Reached = true)
            stats.totalAudioEntries >= 5 && !stats.audio5Reached -> 5 to stats.copy(audio5Reached = true)
            else -> null to stats
        }
    }

    data class StreakResult(
        val streak: Int, 
        val savers: Int, 
        val wasSaverUsed: Boolean,
        val totalAudio: Int,
        val newStreakMilestone: Int? = null,
        val newAudioMilestone: Int? = null
    )
}
