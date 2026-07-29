package com.example.privatediary

import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.appbar.MaterialToolbar

class PrivacyPolicyActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_privacy_policy)

        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        toolbar.setNavigationOnClickListener { finish() }

        applyAppearance()
    }

    private fun applyAppearance() {
        val prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
        val type = prefs.getInt("appearance_type", 0)
        
        val (bgColor, toolbarColor, textColor, dateColor) = when (type) {
            1 -> arrayOf(R.color.background_light, R.color.toolbar_white, Color.BLACK, Color.GRAY)
            2 -> arrayOf(R.color.black, R.color.toolbar_black, Color.WHITE, Color.DKGRAY)
            else -> arrayOf(R.color.background_deep, R.color.toolbar_black, Color.WHITE, Color.GRAY)
        }

        findViewById<View>(R.id.main).setBackgroundColor(ContextCompat.getColor(this, bgColor as Int))
        findViewById<MaterialToolbar>(R.id.toolbar).setBackgroundColor(ContextCompat.getColor(this, toolbarColor as Int))
        
        val colorInt = textColor as Int
        val dateInt = dateColor as Int
        
        findViewById<TextView>(R.id.tv_effective_date).setTextColor(dateInt)
        
        val sectionViews = listOf(
            R.id.tv_section_1_title, R.id.tv_section_1_body,
            R.id.tv_section_2_title, R.id.tv_section_2_body,
            R.id.tv_section_3_title, R.id.tv_section_3_body,
            R.id.tv_contact_info, R.id.tv_developer
        )
        
        sectionViews.forEach { id ->
            findViewById<TextView>(id).setTextColor(colorInt)
        }
        
        findViewById<TextView>(R.id.tv_email).setTextColor(ContextCompat.getColor(this, if (type == 1) R.color.coding_purple_dark else R.color.coding_purple))
    }
}
