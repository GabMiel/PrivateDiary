package com.example.privatediary

import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.appbar.MaterialToolbar

class TermsActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_terms)

        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        toolbar.setNavigationOnClickListener { finish() }

        applyAppearance()
    }

    private fun applyAppearance() {
        val prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
        val type = prefs.getInt("appearance_type", 0)
        
        val (bgColorRes, toolbarColorRes, textColor, dateColor) = when (type) {
            1 -> arrayOf(R.color.background_light, R.color.toolbar_white, Color.BLACK, Color.DKGRAY)
            2 -> arrayOf(R.color.black, R.color.toolbar_black, Color.WHITE, Color.GRAY)
            else -> arrayOf(R.color.background_deep, R.color.toolbar_black, Color.WHITE, Color.LTGRAY)
        }

        findViewById<View>(R.id.main).setBackgroundColor(ContextCompat.getColor(this, bgColorRes as Int))
        findViewById<MaterialToolbar>(R.id.toolbar).setBackgroundColor(ContextCompat.getColor(this, toolbarColorRes as Int))
        
        findViewById<TextView>(R.id.tv_effective_date).setTextColor(dateColor as Int)
        findViewById<TextView>(R.id.tv_policy_body).setTextColor(textColor as Int)
        findViewById<TextView>(R.id.tv_contact_info).setTextColor(textColor as Int)
    }
}
