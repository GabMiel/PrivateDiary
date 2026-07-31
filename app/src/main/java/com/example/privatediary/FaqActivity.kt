package com.example.privatediary

import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.appbar.MaterialToolbar

class FaqActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_faq)

        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        toolbar.setNavigationOnClickListener { finish() }

        applyAppearance()
    }

    private fun applyAppearance() {
        val prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
        val type = prefs.getInt("appearance_type", 0)
        
        val (bgColor, toolbarColor, textColor) = when (type) {
            1 -> arrayOf(R.color.background_light, R.color.toolbar_white, Color.BLACK)
            2 -> arrayOf(R.color.black, R.color.toolbar_black, Color.WHITE)
            else -> arrayOf(R.color.background_deep, R.color.toolbar_black, Color.WHITE)
        }

        findViewById<View>(R.id.main).setBackgroundColor(ContextCompat.getColor(this, bgColor as Int))
        findViewById<MaterialToolbar>(R.id.toolbar).setBackgroundColor(ContextCompat.getColor(this, toolbarColor as Int))
        
        val colorInt = if (textColor is Int) textColor else Color.WHITE
        
        val root = findViewById<View>(R.id.main)
        if (root is ViewGroup) {
            setTextColorsRecursive(root, colorInt)
        }
    }

    private fun setTextColorsRecursive(view: View, color: Int) {
        if (view is TextView) {
            view.setTextColor(color)
        } else if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                setTextColorsRecursive(view.getChildAt(i), color)
            }
        }
    }
}
