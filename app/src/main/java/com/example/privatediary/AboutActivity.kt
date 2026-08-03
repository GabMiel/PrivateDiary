package com.example.privatediary

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.launch

class AboutActivity : AppCompatActivity() {

    private lateinit var database: AppDatabase

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_about)

        database = AppDatabase.getDatabase(this)

        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        toolbar.setNavigationOnClickListener { finish() }

        findViewById<MaterialButton>(R.id.btn_privacy_policy).setOnClickListener {
            startActivity(Intent(this, PrivacyPolicyActivity::class.java))
        }

        findViewById<MaterialButton>(R.id.btn_terms).setOnClickListener {
            startActivity(Intent(this, TermsActivity::class.java))
        }

        // Set version
        try {
            val pInfo = packageManager.getPackageInfo(packageName, 0)
            findViewById<TextView>(R.id.tv_version).text = getString(R.string.about_version_label, pInfo.versionName)
        } catch (e: Exception) {
            findViewById<TextView>(R.id.tv_version).visibility = View.GONE
        }

        applyAppearance()
        loadJournalingStats()
    }

    private fun loadJournalingStats() {
        val prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
        val remindersEnabled = prefs.getBoolean("reminders_enabled", false)
        
        val tvStreakLabel = findViewById<TextView>(R.id.tv_streak_label)
        val tvStreak = findViewById<TextView>(R.id.tv_streak_display)
        val tvSavers = findViewById<TextView>(R.id.tv_savers_display)
        val tvAudioStats = findViewById<TextView>(R.id.tv_audio_stats_display)

        if (!remindersEnabled) {
            tvStreakLabel.visibility = View.GONE
            tvStreak.visibility = View.GONE
            tvSavers.visibility = View.GONE
            tvAudioStats.visibility = View.GONE
            return
        }

        lifecycleScope.launch {
            val stats = database.diaryDao().getUserStats() ?: UserStats()
            tvStreak.text = getString(R.string.current_streak) + ": " + getString(R.string.streak_count, stats.currentStreak)
            tvSavers.text = getString(R.string.safety_nets) + ": " + getString(R.string.safety_nets_count, stats.streakSavers)
            tvAudioStats.text = getString(R.string.audio_recordings_label, stats.totalAudioEntries)
        }
    }

    private fun applyAppearance() {
        val prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
        val type = prefs.getInt("appearance_type", 0)
        val (bgColor, toolbarColor, textColor, purpleColor) = when (type) {
            1 -> arrayOf(R.color.background_light, R.color.toolbar_white, Color.BLACK, R.color.coding_purple_dark)
            2 -> arrayOf(R.color.black, R.color.toolbar_black, Color.WHITE, R.color.coding_purple)
            else -> arrayOf(R.color.background_deep, R.color.toolbar_black, Color.WHITE, R.color.coding_purple)
        }

        findViewById<View>(R.id.main).setBackgroundColor(ContextCompat.getColor(this, bgColor as Int))
        findViewById<MaterialToolbar>(R.id.toolbar).setBackgroundColor(ContextCompat.getColor(this, toolbarColor as Int))
        
        val colorInt = if (textColor is Int) textColor else Color.WHITE
        val purpleInt = ContextCompat.getColor(this, purpleColor as Int)
        
        findViewById<TextView>(R.id.tv_about_title).setTextColor(colorInt)
        findViewById<TextView>(R.id.tv_intro_label).setTextColor(purpleInt)
        findViewById<TextView>(R.id.tv_intro_content).setTextColor(colorInt)
        findViewById<TextView>(R.id.tv_features_label).setTextColor(purpleInt)
        findViewById<TextView>(R.id.tv_features_content).setTextColor(colorInt)
        findViewById<TextView>(R.id.tv_streak_label).setTextColor(purpleInt)
        findViewById<TextView>(R.id.tv_enhancements_label).setTextColor(purpleInt)
        findViewById<TextView>(R.id.tv_enhancements_content).setTextColor(colorInt)
        findViewById<TextView>(R.id.tv_contact_label).setTextColor(purpleInt)
        findViewById<TextView>(R.id.tv_contact_content).setTextColor(colorInt)
        findViewById<TextView>(R.id.tv_email).setTextColor(purpleInt)
        findViewById<TextView>(R.id.tv_developer).setTextColor(colorInt)
        
        // Match status bar
        window.statusBarColor = ContextCompat.getColor(this, toolbarColor as Int)
        if (type == 1) {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        }
    }
}
