package com.example.privatediary

import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.graphics.toColorInt
import androidx.lifecycle.lifecycleScope
import com.google.android.material.appbar.MaterialToolbar
import kotlinx.coroutines.launch

class JourneyActivity : AppCompatActivity() {

    private lateinit var database: AppDatabase

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_journey)

        database = AppDatabase.getDatabase(this)

        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        toolbar.setNavigationOnClickListener { finish() }

        applyAppearance()
        loadJournalingStats()
    }

    private fun loadJournalingStats() {
        val tvStreak = findViewById<TextView>(R.id.tv_streak_display)
        val tvSavers = findViewById<TextView>(R.id.tv_savers_display)
        val tvAudioStats = findViewById<TextView>(R.id.tv_audio_stats_display)

        lifecycleScope.launch {
            val stats = database.diaryDao().getUserStats() ?: UserStats()
            tvStreak.text = getString(R.string.current_streak) + ": " + getString(R.string.streak_count, stats.currentStreak)
            tvSavers.text = getString(R.string.safety_nets) + ": " + getString(R.string.safety_nets_count, stats.streakSavers)
            tvAudioStats.text = getString(R.string.audio_recordings_label, stats.totalAudioEntries)

            val accentColor = ContextCompat.getColor(this@JourneyActivity, R.color.coding_purple)
            val lockedColor = "#66FFFFFF".toColorInt()

            updateMilestone(R.id.milestone_s7, stats.streak7Reached, accentColor, lockedColor)
            updateMilestone(R.id.milestone_s30, stats.streak30Reached, accentColor, lockedColor)
            updateMilestone(R.id.milestone_s100, stats.streak100Reached, accentColor, lockedColor)
            updateMilestone(R.id.milestone_a5, stats.audio5Reached, accentColor, lockedColor)
            updateMilestone(R.id.milestone_a25, stats.audio25Reached, accentColor, lockedColor)
            updateMilestone(R.id.milestone_a100, stats.audio100Reached, accentColor, lockedColor)
        }
    }

    private fun updateMilestone(viewId: Int, reached: Boolean, activeColor: Int, lockedColor: Int) {
        val tv = findViewById<TextView>(viewId)
        tv.setTextColor(if (reached) activeColor else lockedColor)
        val status = if (reached) getString(R.string.unlocked_milestone) else getString(R.string.locked_milestone)
        val baseText = tv.text.toString().split(" (")[0]
        tv.text = "$baseText ($status)"
    }

    private fun applyAppearance() {
        val prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
        val type = prefs.getInt("appearance_type", 0)
        val bgColorRes = when (type) {
            1 -> R.color.background_light
            2 -> R.color.black
            else -> R.color.background_deep
        }
        val toolbarColorRes = when (type) {
            1 -> R.color.toolbar_white
            2 -> R.color.toolbar_black
            else -> R.color.toolbar_black
        }
        val textColor = if (type == 1) Color.BLACK else Color.WHITE

        findViewById<View>(R.id.main).setBackgroundColor(ContextCompat.getColor(this, bgColorRes))
        findViewById<MaterialToolbar>(R.id.toolbar).setBackgroundColor(ContextCompat.getColor(this, toolbarColorRes))
        
        findViewById<TextView>(R.id.tv_journey_title).setTextColor(textColor)
        findViewById<TextView>(R.id.tv_streak_display).setTextColor(textColor)
        findViewById<TextView>(R.id.tv_savers_display).setTextColor(textColor)
        findViewById<TextView>(R.id.tv_audio_stats_display).setTextColor(textColor)
        
        window.statusBarColor = ContextCompat.getColor(this, toolbarColorRes)
        if (type == 1) {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        }
    }
}
