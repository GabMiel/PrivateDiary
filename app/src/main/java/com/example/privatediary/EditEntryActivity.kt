package com.example.privatediary

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.TextWatcher
import android.text.style.ImageSpan
import android.util.TypedValue
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.graphics.toColorInt
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInAccount
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.appbar.MaterialToolbar
import com.google.api.client.googleapis.extensions.android.gms.auth.GoogleAccountCredential
import com.google.api.client.http.ByteArrayContent
import com.google.api.client.http.FileContent
import com.google.api.client.http.javanet.NetHttpTransport
import com.google.api.client.json.gson.GsonFactory
import com.google.api.services.drive.Drive
import com.google.api.services.drive.DriveScopes
import com.google.api.services.drive.model.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.Locale
import java.util.Stack
import java.util.UUID

class EditEntryActivity : AppCompatActivity() {

    private lateinit var database: AppDatabase
    private var entryId: Int = -1
    private var parentId: Int? = null
    private var lastSavedTimestamp: Long? = null
    private var driveFileId: String? = null
    private var entryColor: Int = Color.WHITE
    
    // Per-entry style overrides
    private var currentEntryFontSize: Float? = null
    private var currentEntryFontColor: Int? = null
    private var currentEntryLineSpacing: Float? = null
    private var currentEntryFontStyle: String? = null
    
    private lateinit var etTitle: EditText
    private lateinit var etContent: EditText
    private lateinit var tvWordCountSmall: TextView
    private lateinit var tvDateSmall: TextView
    private lateinit var tvTimeSmall: TextView
    private lateinit var appBar: AppBarLayout
    private lateinit var mainLayout: View
    
    private var saveJob: Job? = null
    private var isInitializing = true

    private val undoStack = Stack<String>()
    private val redoStack = Stack<String>()
    private var isUndoingOrRedoing = false

    private val photoPickerLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        uri?.let {
            lifecycleScope.launch(Dispatchers.IO) {
                val localUri = saveImageToInternalStorage(it)
                if (localUri != null) {
                    launch(Dispatchers.Main) {
                        val currentText = etContent.text.toString()
                        val prefix = if (currentText.isNotEmpty() && !currentText.endsWith("\n")) "\n\n" else if (currentText.isNotEmpty()) "\n" else ""
                        etContent.text.append("${prefix}![Image]($localUri)\n\n")
                        renderImages()
                        Toast.makeText(this@EditEntryActivity, "Photo added", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private fun saveImageToInternalStorage(uri: Uri): String? {
        return try {
            val inputStream = contentResolver.openInputStream(uri) ?: return null
            val mediaDir = java.io.File(filesDir, "media").apply { if (!exists()) mkdirs() }
            val fileName = "img_${UUID.randomUUID()}.jpg"
            val file = java.io.File(mediaDir, fileName)
            FileOutputStream(file).use { outputStream ->
                inputStream.copyTo(outputStream)
            }
            file.absolutePath
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_edit_entry)

        mainLayout = findViewById(R.id.main)
        appBar = findViewById(R.id.app_bar)
        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        toolbar.setNavigationOnClickListener { finish() }

        ViewCompat.setOnApplyWindowInsetsListener(mainLayout) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, 0)
            insets
        }

        database = AppDatabase.getDatabase(this)
        entryId = intent.getIntExtra("ENTRY_ID", -1)
        parentId = intent.getIntExtra("PARENT_ID", -1).takeIf { it != -1 }

        etTitle = findViewById(R.id.et_title)
        etContent = findViewById(R.id.et_content)
        tvWordCountSmall = findViewById(R.id.tv_word_count_small)
        tvDateSmall = findViewById(R.id.tv_date_small)
        tvTimeSmall = findViewById(R.id.tv_time_small)

        findViewById<View>(R.id.content_container).setOnClickListener {
            etContent.requestFocus()
            etContent.setSelection(etContent.text.length)
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(etContent, InputMethodManager.SHOW_IMPLICIT)
        }

        applyTextPreferences()
        applyAppearance()
        setupAutoHideHeader()

        if (entryId != -1) {
            lifecycleScope.launch {
                database.diaryDao().getEntryById(entryId)?.let { entry ->
                    lastSavedTimestamp = entry.timestamp
                    driveFileId = entry.driveFileId
                    entryColor = entry.color
                    
                    currentEntryFontSize = entry.fontSize
                    currentEntryFontColor = entry.fontColor
                    currentEntryLineSpacing = entry.lineSpacing
                    currentEntryFontStyle = entry.fontStyle
                    
                    etTitle.setText(entry.title)
                    etContent.setText(entry.content)
                    applyTextPreferences()
                    etContent.post { renderImages() }
                    undoStack.push(entry.content)
                    updateCounts(entry.content)
                    updateDateDisplay(entry.timestamp)
                }
                isInitializing = false
                setupAutoSave()
            }
        } else {
            isInitializing = false
            undoStack.push("")
            updateCounts("")
            val now = System.currentTimeMillis()
            lastSavedTimestamp = now
            updateDateDisplay(now)
            setupAutoSave()
        }
    }

    private fun renderImages() {
        if (etContent.width <= 0) {
            etContent.post { renderImages() }
            return
        }

        val text = etContent.text.toString()
        val spannable = SpannableStringBuilder(text)
        val regex = "!\\[Image\\]\\((.*?)\\)".toRegex()
        
        val maxWidth = etContent.width - etContent.paddingLeft - etContent.paddingRight
        if (maxWidth <= 0) return

        regex.findAll(text).forEach { match ->
            val path = match.groups[1]?.value ?: return@forEach
            val file = java.io.File(path)
            if (file.exists()) {
                try {
                    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(path, options)
                    
                    val outWidth = options.outWidth
                    val outHeight = options.outHeight
                    
                    if (outWidth > 0 && outHeight > 0) {
                        val ratio = outHeight.toFloat() / outWidth.toFloat()
                        val targetHeight = (maxWidth * ratio).toInt()
                        
                        val sampledOptions = BitmapFactory.Options().apply {
                            inSampleSize = calculateInSampleSize(options, maxWidth, targetHeight)
                        }
                        val bitmap = BitmapFactory.decodeFile(path, sampledOptions)
                        
                        if (bitmap != null) {
                            val scaledBitmap = Bitmap.createScaledBitmap(bitmap, maxWidth, targetHeight, true)
                            val span = ImageSpan(this, scaledBitmap, ImageSpan.ALIGN_BOTTOM)
                            spannable.setSpan(span, match.range.first, match.range.last + 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                        }
                    }
                } catch (e: Exception) { e.printStackTrace() }
            }
        }
        
        val selectionStart = etContent.selectionStart
        val selectionEnd = etContent.selectionEnd
        
        isInitializing = true
        etContent.setText(spannable)
        etContent.setSelection(selectionStart.coerceAtMost(spannable.length), selectionEnd.coerceAtMost(spannable.length))
        isInitializing = false
    }

    private fun calculateInSampleSize(options: BitmapFactory.Options, reqWidth: Int, reqHeight: Int): Int {
        val (height: Int, width: Int) = options.run { outHeight to outWidth }
        var inSampleSize = 1
        if (height > reqHeight || width > reqWidth) {
            val halfHeight: Int = height / 2
            val halfWidth: Int = width / 2
            while (halfHeight / inSampleSize >= reqHeight && halfWidth / inSampleSize >= reqWidth) {
                inSampleSize *= 2
            }
        }
        return inSampleSize
    }

    override fun onResume() {
        super.onResume()
        val prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
        if (prefs.getBoolean("biometric_lock", false) && !MainActivity.isAuthenticated) {
            mainLayout.visibility = View.GONE
            showBiometricPrompt()
        } else {
            mainLayout.visibility = View.VISIBLE
        }
    }

    private fun showBiometricPrompt() {
        val executor = ContextCompat.getMainExecutor(this)
        val biometricPrompt = BiometricPrompt(this, executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    super.onAuthenticationError(errorCode, errString)
                    if (errorCode != BiometricPrompt.ERROR_NEGATIVE_BUTTON && errorCode != BiometricPrompt.ERROR_USER_CANCELED) {
                        Toast.makeText(this@EditEntryActivity, errString, Toast.LENGTH_SHORT).show()
                    }
                    finish()
                }

                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    super.onAuthenticationSucceeded(result)
                    MainActivity.isAuthenticated = true
                    mainLayout.visibility = View.VISIBLE
                }

                override fun onAuthenticationFailed() {
                    super.onAuthenticationFailed()
                }
            })

        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle(getString(R.string.biometric_prompt_title))
            .setSubtitle(getString(R.string.biometric_prompt_subtitle))
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL)
            .build()

        biometricPrompt.authenticate(promptInfo)
    }

    private fun setupAutoHideHeader() {
        etContent.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) appBar.setExpanded(false, true)
            else appBar.setExpanded(true, true)
        }
    }

    private fun applyTextPreferences() {
        val prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
        val fontSize = currentEntryFontSize ?: prefs.getFloat("font_size", 18f)
        val fontColor = currentEntryFontColor ?: prefs.getInt("font_color", Color.WHITE)
        val lineSpacing = currentEntryLineSpacing ?: prefs.getFloat("line_spacing", 1.2f)
        val fontStyle = currentEntryFontStyle ?: prefs.getString("font_style", "SANS_SERIF")

        etContent.setTextSize(TypedValue.COMPLEX_UNIT_SP, fontSize)
        etContent.setTextColor(fontColor)
        etContent.setLineSpacing(0f, lineSpacing)
        
        etContent.typeface = when (fontStyle) {
            "SERIF" -> Typeface.SERIF
            "MONOSPACE" -> Typeface.MONOSPACE
            "CASUAL" -> Typeface.create("casual", Typeface.NORMAL)
            "CURSIVE" -> Typeface.create("cursive", Typeface.NORMAL)
            "CONDENSED" -> Typeface.create("sans-serif-condensed", Typeface.NORMAL)
            "LIGHT" -> Typeface.create("sans-serif-light", Typeface.NORMAL)
            "MEDIUM" -> Typeface.create("sans-serif-medium", Typeface.NORMAL)
            "BLACK" -> Typeface.create("sans-serif-black", Typeface.NORMAL)
            else -> Typeface.SANS_SERIF
        }
    }

    private fun applyAppearance() {
        val prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
        val type = prefs.getInt("appearance_type", 0)
        val (bgColor, toolbarColor, textColor) = when (type) {
            1 -> Triple(R.color.background_light, R.color.toolbar_white, Color.BLACK)
            2 -> Triple(R.color.black, R.color.toolbar_black, Color.WHITE)
            else -> Triple(R.color.dark_grayish, R.color.toolbar_default, Color.WHITE)
        }
        mainLayout.setBackgroundColor(ContextCompat.getColor(this, bgColor))
        appBar.setBackgroundColor(ContextCompat.getColor(this, toolbarColor))
        etTitle.setTextColor(textColor)
        if (type == 1 && (currentEntryFontColor ?: prefs.getInt("font_color", Color.WHITE)) == Color.WHITE) {
            etContent.setTextColor(Color.BLACK)
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.edit_menu, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.action_undo -> { performUndo(); true }
            R.id.action_redo -> { performRedo(); true }
            R.id.action_styles -> { showStylesModal(); true }
            R.id.action_word_count -> { showWordCountModal(); true }
            R.id.action_add_photo -> { photoPickerLauncher.launch("image/*"); true }
            R.id.action_share_entry -> { shareEntry(); true }
            else -> super.onOptionsItemSelected(item)
        }
    }

    private fun performUndo() {
        if (undoStack.size > 1) {
            isUndoingOrRedoing = true
            val currentText = undoStack.pop()
            redoStack.push(currentText)
            val previousText = undoStack.peek()
            etContent.setText(previousText)
            etContent.setSelection(previousText.length)
            renderImages()
            updateCounts(previousText)
            isUndoingOrRedoing = false
        } else Toast.makeText(this, "Nothing to undo", Toast.LENGTH_SHORT).show()
    }

    private fun performRedo() {
        if (redoStack.isNotEmpty()) {
            isUndoingOrRedoing = true
            val textToRedo = redoStack.pop()
            undoStack.push(textToRedo)
            etContent.setText(textToRedo)
            etContent.setSelection(textToRedo.length)
            renderImages()
            updateCounts(textToRedo)
            isUndoingOrRedoing = false
        } else Toast.makeText(this, "Nothing to redo", Toast.LENGTH_SHORT).show()
    }

    private fun showStylesModal() {
        val dialogView = layoutInflater.inflate(R.layout.dialog_styles, null)
        val dialog = AlertDialog.Builder(this).setView(dialogView).create()

        val tvPreview = dialogView.findViewById<TextView>(R.id.tv_preview)
        val sbFontSize = dialogView.findViewById<SeekBar>(R.id.sb_font_size)
        val sbLineSpacing = dialogView.findViewById<SeekBar>(R.id.sb_line_spacing)
        val cbApplyAll = dialogView.findViewById<CheckBox>(R.id.cb_apply_all)
        
        val prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
        var currentFontSize = currentEntryFontSize ?: prefs.getFloat("font_size", 18f)
        var currentFontColor = currentEntryFontColor ?: prefs.getInt("font_color", Color.WHITE)
        var currentLineSpacing = currentEntryLineSpacing ?: prefs.getFloat("line_spacing", 1.2f)
        var currentFontStyle = currentEntryFontStyle ?: prefs.getString("font_style", "SANS_SERIF")

        val hsv = FloatArray(3)
        Color.colorToHSV(currentFontColor, hsv)

        fun updateGradients() {
            val vHueBg = dialogView.findViewById<View>(R.id.v_hue_bg)
            val vSatBg = dialogView.findViewById<View>(R.id.v_saturation_bg)
            val vValBg = dialogView.findViewById<View>(R.id.v_value_bg)
            
            val radius = 8f
            vHueBg.background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, 
                intArrayOf(Color.RED, Color.YELLOW, Color.GREEN, Color.CYAN, Color.BLUE, Color.MAGENTA, Color.RED)).apply { cornerRadius = radius }
            vSatBg.background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, 
                intArrayOf(Color.WHITE, Color.HSVToColor(floatArrayOf(hsv[0], 1f, 1f)))).apply { cornerRadius = radius }
            vValBg.background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, 
                intArrayOf(Color.BLACK, Color.HSVToColor(floatArrayOf(hsv[0], 1f, 1f)))).apply { cornerRadius = radius }
        }

        fun updatePreview() {
            tvPreview.setTextSize(TypedValue.COMPLEX_UNIT_SP, currentFontSize)
            tvPreview.setTextColor(currentFontColor)
            tvPreview.setLineSpacing(0f, currentLineSpacing)
            tvPreview.typeface = when (currentFontStyle) {
                "SERIF" -> Typeface.SERIF
                "MONOSPACE" -> Typeface.MONOSPACE
                "CASUAL" -> Typeface.create("casual", Typeface.NORMAL)
                "CURSIVE" -> Typeface.create("cursive", Typeface.NORMAL)
                "CONDENSED" -> Typeface.create("sans-serif-condensed", Typeface.NORMAL)
                "LIGHT" -> Typeface.create("sans-serif-light", Typeface.NORMAL)
                "MEDIUM" -> Typeface.create("sans-serif-medium", Typeface.NORMAL)
                "BLACK" -> Typeface.create("sans-serif-black", Typeface.NORMAL)
                else -> Typeface.SANS_SERIF
            }
            sbFontSize.thumbTintList = android.content.res.ColorStateList.valueOf(currentFontColor)
            sbLineSpacing.thumbTintList = android.content.res.ColorStateList.valueOf(currentFontColor)
            updateGradients()
        }

        val fontButtons = mapOf(
            R.id.rb_sans to "SANS_SERIF",
            R.id.rb_serif to "SERIF",
            R.id.rb_mono to "MONOSPACE",
            R.id.rb_casual to "CASUAL",
            R.id.rb_cursive to "CURSIVE",
            R.id.rb_condensed to "CONDENSED",
            R.id.rb_light to "LIGHT",
            R.id.rb_medium to "MEDIUM",
            R.id.rb_black to "BLACK"
        )

        fontButtons.keys.forEach { rbId ->
            val rb = dialogView.findViewById<RadioButton>(rbId)
            rb.isChecked = fontButtons[rbId] == currentFontStyle
            rb.setOnClickListener {
                fontButtons.keys.forEach { id -> dialogView.findViewById<RadioButton>(id).isChecked = (id == rbId) }
                currentFontStyle = fontButtons[rbId]!!
                updatePreview()
            }
        }

        sbFontSize.max = 20
        sbFontSize.progress = ((currentFontSize - 10) / 2).toInt().coerceIn(0, 20)
        sbFontSize.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, f: Boolean) { 
                currentFontSize = (10 + (p * 2)).toFloat()
                updatePreview() 
            }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })

        sbLineSpacing.max = 4
        sbLineSpacing.progress = ((currentLineSpacing - 1.0f) / 0.25f).toInt().coerceIn(0, 4)
        sbLineSpacing.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, f: Boolean) { 
                currentLineSpacing = 1.0f + (p * 0.25f)
                updatePreview() 
            }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })

        val colorIds = listOf(
            R.id.color_1 to "#FF0000", R.id.color_2 to "#FF4500", R.id.color_3 to "#FFA500",
            R.id.color_4 to "#FFFF00", R.id.color_5 to "#ADFF2F", R.id.color_6 to "#00FF00",
            R.id.color_7 to "#008000", R.id.color_8 to "#008080", R.id.color_9 to "#00FFFF",
            R.id.color_10 to "#00BFFF", R.id.color_11 to "#0000FF", R.id.color_12 to "#4B0082",
            R.id.color_13 to "#800080", R.id.color_14 to "#FF00FF", R.id.color_15 to "#FFC0CB",
            R.id.color_16 to "#795548", R.id.color_17 to "#000000", R.id.color_18 to "#FFFFFF"
        )
        colorIds.forEach { (viewId, colorHex) ->
            dialogView.findViewById<View>(viewId).setOnClickListener {
                currentFontColor = colorHex.toColorInt()
                Color.colorToHSV(currentFontColor, hsv)
                updatePreview()
            }
        }

        val btnToggle = dialogView.findViewById<TextView>(R.id.btn_toggle_custom)
        val layoutCustom = dialogView.findViewById<LinearLayout>(R.id.layout_custom_color)
        btnToggle.setOnClickListener {
            if (layoutCustom.visibility == View.GONE) {
                layoutCustom.visibility = View.VISIBLE
                btnToggle.text = "SUGGESTIONS"
                dialogView.findViewById<GridLayout>(R.id.gl_color_presets).visibility = View.GONE
            } else {
                layoutCustom.visibility = View.GONE
                btnToggle.text = "CUSTOMIZE"
                dialogView.findViewById<GridLayout>(R.id.gl_color_presets).visibility = View.VISIBLE
            }
        }

        val sbHue = dialogView.findViewById<SeekBar>(R.id.sb_hue)
        val sbSat = dialogView.findViewById<SeekBar>(R.id.sb_saturation)
        val sbVal = dialogView.findViewById<SeekBar>(R.id.sb_value)
        sbHue.progress = hsv[0].toInt(); sbSat.progress = (hsv[1] * 100).toInt(); sbVal.progress = (hsv[2] * 100).toInt()
        
        val hsvListener = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, f: Boolean) {
                if (f) {
                    when (s?.id) {
                        R.id.sb_hue -> hsv[0] = p.toFloat()
                        R.id.sb_saturation -> hsv[1] = p / 100f
                        R.id.sb_value -> hsv[2] = p / 100f
                    }
                    currentFontColor = Color.HSVToColor(hsv)
                    updatePreview()
                }
            }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        }
        sbHue.setOnSeekBarChangeListener(hsvListener); sbSat.setOnSeekBarChangeListener(hsvListener); sbVal.setOnSeekBarChangeListener(hsvListener)

        updatePreview()

        dialogView.findViewById<Button>(R.id.btn_cancel).setOnClickListener { dialog.dismiss() }
        dialogView.findViewById<Button>(R.id.btn_apply).setOnClickListener {
            if (cbApplyAll.isChecked) {
                prefs.edit {
                    putFloat("font_size", currentFontSize)
                    putInt("font_color", currentFontColor)
                    putFloat("line_spacing", currentLineSpacing)
                    putString("font_style", currentFontStyle)
                }
            }
            currentEntryFontSize = currentFontSize
            currentEntryFontColor = currentFontColor
            currentEntryLineSpacing = currentLineSpacing
            currentEntryFontStyle = currentFontStyle
            applyTextPreferences()
            scheduleSave()
            dialog.dismiss()
        }
        dialog.show()
    }

    private fun showWordCountModal() {
        val text = etContent.text.toString()
        val words = if (text.isBlank()) 0 else text.trim().split("\\s+".toRegex()).size
        val charsWithSpaces = text.length
        val charsWithoutSpaces = text.replace("\\s".toRegex(), "").length
        
        var totalSeconds = (words * 60) / 200
        if (words > 0 && totalSeconds < 15) totalSeconds = 15
        val roundedTotalSeconds = ((totalSeconds + 7) / 15) * 15
        val minutes = roundedTotalSeconds / 60
        val seconds = roundedTotalSeconds % 60
        
        val minStr = if (minutes == 1) "minute" else "minutes"
        val secStr = if (seconds == 1) "second" else "seconds"
        
        val readingTimeStr = when {
            minutes > 0 && seconds > 0 -> "$minutes $minStr $seconds $secStr"
            minutes > 0 -> "$minutes $minStr"
            else -> "$seconds $secStr"
        }

        val stats = "words:\n$words\n\n" +
                    "characters (without spaces):\n$charsWithoutSpaces\n\n" +
                    "characters (with spaces):\n$charsWithSpaces\n\n" +
                    "Estimated Reading Time:\n$readingTimeStr"
        
        AlertDialog.Builder(this)
            .setTitle("STATISTICS")
            .setMessage(stats)
            .setPositiveButton("OK", null)
            .show()
    }

    private fun shareEntry() {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, etTitle.text.toString())
            putExtra(Intent.EXTRA_TEXT, "${etTitle.text}\n\n${etContent.text}")
        }
        startActivity(Intent.createChooser(intent, "Share via"))
    }

    private fun setupAutoSave() {
        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (!isInitializing) {
                    if (s === etContent.text) {
                        val text = s.toString()
                        updateCounts(text)
                        if (!isUndoingOrRedoing && (undoStack.isEmpty() || undoStack.peek() != text)) {
                            undoStack.push(text)
                            redoStack.clear()
                        }
                    }
                    scheduleSave()
                }
            }
        }
        etTitle.addTextChangedListener(watcher)
        etContent.addTextChangedListener(watcher)
    }

    private fun updateCounts(text: String) {
        val words = if (text.isBlank()) 0 else text.trim().split("\\s+".toRegex()).size
        tvWordCountSmall.text = "$words words"
    }

    private fun updateDateDisplay(timestamp: Long) {
        val date = Date(timestamp)
        tvDateSmall.text = SimpleDateFormat("MMM dd, yyyy", Locale.getDefault()).format(date)
        tvTimeSmall.text = SimpleDateFormat("h:mm a", Locale.getDefault()).format(date)
    }

    private fun scheduleSave() {
        saveJob?.cancel()
        saveJob = lifecycleScope.launch { delay(2000); saveEntry() }
    }

    private suspend fun saveEntry(updateTimestamp: Boolean = false) {
        val title = etTitle.text.toString().trim()
        val content = etContent.text.toString().trim()
        if (title.isEmpty() && content.isEmpty() && entryId == -1) return
        
        val timestampToSave = if (updateTimestamp) System.currentTimeMillis() else (lastSavedTimestamp ?: System.currentTimeMillis())
        
        val entry = DiaryEntry(
            id = if (entryId != -1) entryId else 0,
            title = title, content = content, isFolder = false,
            parentId = parentId, timestamp = timestampToSave,
            color = entryColor,
            driveFileId = driveFileId,
            fontSize = currentEntryFontSize,
            fontColor = currentEntryFontColor,
            lineSpacing = currentEntryLineSpacing,
            fontStyle = currentEntryFontStyle
        )
        val id = database.diaryDao().insertEntry(entry)
        if (entryId == -1) entryId = id.toInt()
        lastSavedTimestamp = timestampToSave
        
        if (updateTimestamp) {
            withContext(Dispatchers.Main) {
                updateDateDisplay(timestampToSave)
            }
        }
        
        val prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
        if (prefs.getBoolean("auto_sync", false)) syncToDrive(entry.copy(id = entryId))
    }

    private fun syncToDrive(entry: DiaryEntry) {
        val account = GoogleSignIn.getLastSignedInAccount(this) ?: return
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val service = getDriveService(account)
                val prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
                val rootId = prefs.getString("drive_folder_id", null) ?: return@launch
                var parentDriveId = rootId
                if (entry.parentId != null) {
                    val parentEntry = database.diaryDao().getEntryById(entry.parentId)
                    if (parentEntry?.driveFileId != null) parentDriveId = parentEntry.driveFileId
                }
                val mediaFolderId = getOrCreateMediaFolder(service, rootId)
                syncImagesInContent(service, entry.content, mediaFolderId)
                val content = ByteArrayContent.fromString("text/plain", entry.content)
                var currentDriveId = entry.driveFileId
                if (currentDriveId != null) service.files().update(currentDriveId, null, content).execute()
                else {
                    val fileMetadata = File().apply { name = "${entry.title}.txt"; parents = listOf(parentDriveId) }
                    val newFile = service.files().create(fileMetadata, content).setFields("id").execute()
                    currentDriveId = newFile.id
                    driveFileId = currentDriveId
                    database.diaryDao().insertEntry(entry.copy(driveFileId = currentDriveId))
                }
            } catch (e: Exception) { e.printStackTrace() }
        }
    }

    private fun getOrCreateMediaFolder(service: Drive, rootId: String): String {
        val q = "name = '.media' and '$rootId' in parents and mimeType = 'application/vnd.google-apps.folder' and trashed = false"
        val existing = service.files().list().setQ(q).setFields("files(id)").execute().files
        return if (existing.isNotEmpty()) existing[0].id
        else {
            val folderMetadata = File().apply { name = ".media"; mimeType = "application/vnd.google-apps.folder"; parents = listOf(rootId) }
            service.files().create(folderMetadata).setFields("id").execute().id
        }
    }

    private fun syncImagesInContent(service: Drive, content: String, mediaFolderId: String) {
        "!\\[Image\\]\\((.*?)\\)".toRegex().findAll(content).forEach { match ->
            val localPath = match.groups[1]?.value ?: return@forEach
            val file = java.io.File(localPath)
            if (file.exists()) {
                val q = "name = '${file.name}' and '$mediaFolderId' in parents and trashed = false"
                if (service.files().list().setQ(q).setFields("files(id)").execute().files.isEmpty()) {
                    val metadata = File().apply { name = file.name; parents = listOf(mediaFolderId) }
                    service.files().create(metadata, FileContent("image/jpeg", file)).execute()
                }
            }
        }
    }

    private fun getDriveService(account: GoogleSignInAccount): Drive {
        val credential = GoogleAccountCredential.usingOAuth2(this, Collections.singleton(DriveScopes.DRIVE_FILE)).apply { selectedAccount = account.account }
        return Drive.Builder(NetHttpTransport(), GsonFactory.getDefaultInstance(), credential).setApplicationName("Private Diary").build()
    }

    override fun onPause() {
        super.onPause()
        saveJob?.cancel()
        lifecycleScope.launch { saveEntry(updateTimestamp = true) }
    }
}
