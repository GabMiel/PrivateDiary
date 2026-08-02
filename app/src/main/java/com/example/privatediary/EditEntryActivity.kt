package com.example.privatediary

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.Layout
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.TextWatcher
import android.text.style.AlignmentSpan
import android.text.style.ImageSpan
import android.util.TypedValue
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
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
import androidx.core.widget.NestedScrollView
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
    private lateinit var scrollView: NestedScrollView
    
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
                        val editable = etContent.text
                        val selectionStart = etContent.selectionStart
                        
                        // Copying Google Docs: Ensure image is on its own block line.
                        // We use \n to keep it tight.
                        val prefix = if (selectionStart > 0 && editable[selectionStart - 1] != '\n') "\n" else ""
                        
                        // Default to Large block. A trailing space ' ' ensures the caret stays small on the new line.
                        val imageMarkdown = "![Image|Large]($localUri)"
                        val insertion = "${prefix}${imageMarkdown}\n "
                        
                        editable.insert(selectionStart, insertion)
                        renderImages()
                        
                        // Position caret on the new line below the image (Google Docs style)
                        etContent.requestFocus()
                        etContent.setSelection(selectionStart + insertion.length)
                        
                        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                        imm.showSoftInput(etContent, InputMethodManager.SHOW_IMPLICIT)
                        
                        // Center the focus: scroll so the caret line is in the middle of the screen
                        scrollToCaret(true)

                        Toast.makeText(this@EditEntryActivity, getString(R.string.photo_added), Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private fun scrollToCaret(smooth: Boolean = true) {
        etContent.post {
            val layout = etContent.layout
            if (layout != null) {
                val offset = etContent.selectionStart
                val line = layout.getLineForOffset(offset)
                val lineTop = layout.getLineTop(line)
                val lineBottom = layout.getLineBottom(line)
                
                val cursorYInEditText = (lineTop + lineBottom) / 2
                val cursorYInScrollView = cursorYInEditText + etContent.top
                
                val targetScrollY = cursorYInScrollView - (scrollView.height / 2)
                if (smooth) {
                    scrollView.smoothScrollTo(0, targetScrollY.coerceAtLeast(0))
                } else {
                    scrollView.scrollTo(0, targetScrollY.coerceAtLeast(0))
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
        scrollView = findViewById(R.id.nested_scroll_view)
        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        toolbar.setNavigationOnClickListener { finish() }

        ViewCompat.setOnApplyWindowInsetsListener(mainLayout) { _, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            
            // Padding for the root container (left/top/right)
            mainLayout.setPadding(systemBars.left, systemBars.top, systemBars.right, 0)
            
            // Apply bottom padding directly to the ScrollView for better IME handling
            val bottomInset = if (ime.bottom > 0) ime.bottom else systemBars.bottom
            scrollView.setPadding(0, 0, 0, bottomInset)
            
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

        // Tap to Edit: Open options when image is tapped
        etContent.setOnTouchListener { v, event ->
            var handled = false
            if (event.action == MotionEvent.ACTION_UP) {
                val x = event.x.toInt() - etContent.totalPaddingLeft + etContent.scrollX
                val y = event.y.toInt() - etContent.totalPaddingTop + etContent.scrollY
                
                val layout = etContent.layout
                if (layout != null) {
                    val line = layout.getLineForVertical(y)
                    val offset = layout.getOffsetForHorizontal(line, x.toFloat())
                    
                    val spans = etContent.text.getSpans(offset, offset, ImageSpan::class.java)
                    if (spans.isNotEmpty()) {
                        val start = etContent.text.getSpanStart(spans[0])
                        val end = etContent.text.getSpanEnd(spans[0])
                        showImageOptionsDialog(start, end)
                        handled = true
                    }
                }
            }
            if (!handled && event.action == MotionEvent.ACTION_UP) {
                v.performClick()
            }
            handled
        }

        // Ensure cursor remains visible when keyboard pops up or content changes
        etContent.viewTreeObserver.addOnGlobalLayoutListener {
            val r = Rect()
            mainLayout.getWindowVisibleDisplayFrame(r)
            val screenHeight = mainLayout.rootView.height
            val keypadHeight = screenHeight - r.bottom
            if (keypadHeight > screenHeight * 0.15) { // Keyboard is likely visible
                scrollToCaret(false)
            }
        }

        applyAppearance()
        setupAutoHideHeader()
        setupContextualMenu()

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
            applyTextPreferences()
            undoStack.push("")
            updateCounts("")
            val now = System.currentTimeMillis()
            lastSavedTimestamp = now
            updateDateDisplay(now)
            setupAutoSave()
        }
    }

    private fun showImageOptionsDialog(start: Int, end: Int) {
        val text = etContent.text.toString()
        if (start < 0 || end > text.length) return
        val markdown = text.substring(start, end)
        val regex = "!\\[Image(?:\\|(Small|Medium|Large))?\\]\\((.*?)\\)".toRegex()
        val match = regex.find(markdown) ?: return
        val path = match.groups[2]?.value ?: ""

        val options = arrayOf(
            getString(R.string.photo_small),
            getString(R.string.photo_medium),
            getString(R.string.photo_large),
            getString(R.string.photo_delete)
        )
        AlertDialog.Builder(this)
            .setTitle(R.string.photo_options)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> updateImageSize(path, "Small", start, end)
                    1 -> updateImageSize(path, "Medium", start, end)
                    2 -> updateImageSize(path, "Large", start, end)
                    3 -> deleteImage(start, end)
                }
            }
            .show()
    }

    private fun updateImageSize(path: String, newSize: String, start: Int, end: Int) {
        val text = etContent.text
        if (text is Editable) {
            val newMarkdown = "![Image|$newSize]($path)"
            text.replace(start, end, newMarkdown)
            renderImages()
            scheduleSave()
        }
    }

    private fun deleteImage(start: Int, end: Int) {
        val text = etContent.text
        if (text is Editable) {
            var rangeStart = start
            var rangeEnd = end
            if (rangeStart > 0 && text[rangeStart - 1] == '\n') rangeStart--
            if (rangeEnd < text.length && text[rangeEnd] == '\n') rangeEnd++
            text.delete(rangeStart, rangeEnd)
            renderImages()
            scheduleSave()
        }
    }

    private fun setupContextualMenu() {
        etContent.customSelectionActionModeCallback = object : ActionMode.Callback {
            override fun onCreateActionMode(mode: ActionMode?, menu: Menu?): Boolean {
                menu?.add(Menu.NONE, 100, Menu.NONE, getString(R.string.action_style))
                return true
            }

            override fun onPrepareActionMode(mode: ActionMode?, menu: Menu?): Boolean = false

            override fun onActionItemClicked(mode: ActionMode?, item: MenuItem?): Boolean {
                if (item?.itemId == 100) {
                    showStylesModal()
                    mode?.finish()
                    return true
                }
                return false
            }

            override fun onDestroyActionMode(mode: ActionMode?) {}
        }
    }

    private fun renderImages() {
        if (etContent.width <= 0) {
            etContent.post { renderImages() }
            return
        }

        val text = etContent.text.toString()
        val spannable = SpannableStringBuilder(text)
        val regex = "!\\[Image(?:\\|(Small|Medium|Large))?\\]\\((.*?)\\)".toRegex()
        
        val maxWidth = etContent.width - etContent.paddingLeft - etContent.paddingRight
        val displayHeight = resources.displayMetrics.heightPixels
        val maxHeight = (displayHeight * 0.6f).toInt() // Max 60% of screen height to ensure caret is visible
        
        if (maxWidth <= 0) return

        regex.findAll(text).forEach { match ->
            val sizeStr = match.groups[1]?.value ?: "Large"
            val path = match.groups[2]?.value ?: return@forEach
            val file = java.io.File(path)
            if (file.exists()) {
                try {
                    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(path, options)
                    
                    val outWidth = options.outWidth
                    val outHeight = options.outHeight
                    
                    if (outWidth > 0 && outHeight > 0) {
                        val ratio = outHeight.toFloat() / outWidth.toFloat()
                        
                        var targetWidth = when(sizeStr) {
                            "Small" -> (maxWidth * 0.35f).toInt()
                            "Medium" -> (maxWidth * 0.65f).toInt()
                            else -> maxWidth
                        }
                        var targetHeight = (targetWidth * ratio).toInt()
                        
                        // Handle Portrait photos: limit height so they don't dominate the viewport
                        if (targetHeight > maxHeight) {
                            targetHeight = maxHeight
                            targetWidth = (targetHeight / ratio).toInt()
                        }
                        
                        val sampledOptions = BitmapFactory.Options().apply {
                            inSampleSize = calculateInSampleSize(options, targetWidth, targetHeight)
                        }
                        val bitmap = BitmapFactory.decodeFile(path, sampledOptions)
                        
                        if (bitmap != null) {
                            val scaledBitmap = Bitmap.createScaledBitmap(bitmap, targetWidth, targetHeight, true)
                            // ALIGN_BOTTOM aligns the image with the text baseline (keeps caret small if on same line)
                            val span = ImageSpan(this, scaledBitmap, ImageSpan.ALIGN_BOTTOM)
                            val start = match.range.first
                            val end = match.range.last + 1
                            
                            spannable.setSpan(span, start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                            
                            // Align center for the block-based feel
                            spannable.setSpan(AlignmentSpan.Standard(Layout.Alignment.ALIGN_CENTER), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                        }
                    }
                } catch (e: Exception) { e.printStackTrace() }
            }
        }
        
        val selectionStart = etContent.selectionStart
        val selectionEnd = etContent.selectionEnd
        
        isInitializing = true
        etContent.setText(spannable)
        try {
            etContent.setSelection(selectionStart.coerceAtMost(spannable.length), selectionEnd.coerceAtMost(spannable.length))
        } catch (e: Exception) {
            etContent.setSelection(spannable.length)
        }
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
        applyTextPreferences()
    }

    private fun hideKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        currentFocus?.let {
            imm.hideSoftInputFromWindow(it.windowToken, 0)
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
        val spellCheckEnabled = prefs.getBoolean("spell_checker", true)

        etContent.setTextSize(TypedValue.COMPLEX_UNIT_SP, fontSize)
        etContent.setTextColor(fontColor)
        etContent.setLineSpacing(0f, lineSpacing)
        
        // Handle Spell Checker / Auto Correct Toggle
        val baseInputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        etContent.inputType = if (spellCheckEnabled) {
            baseInputType or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
        } else {
            baseInputType or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }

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

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        menu.findItem(R.id.action_redo)?.isVisible = redoStack.isNotEmpty()
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.action_undo -> { performUndo(); true }
            R.id.action_redo -> { performRedo(); true }
            R.id.action_templates -> { showTemplatesDialog(); true }
            R.id.action_styles -> { showStylesModal(); true }
            R.id.action_word_count -> { showWordCountModal(); true }
            R.id.action_add_photo -> { photoPickerLauncher.launch("image/*"); true }
            R.id.action_share_entry -> { shareEntry(); true }
            else -> super.onOptionsItemSelected(item)
        }
    }

    private fun showTemplatesDialog() {
        val templates = arrayOf(
            getString(R.string.template_1),
            getString(R.string.template_2),
            getString(R.string.template_3),
            getString(R.string.template_4),
            getString(R.string.template_5)
        )
        
        AlertDialog.Builder(this)
            .setTitle(R.string.select_template)
            .setItems(templates) { _, which ->
                val templateText = templates[which]
                val currentText = etContent.text.toString()
                val prefix = if (currentText.isNotEmpty()) "\n\n" else ""
                etContent.text.append("$prefix$templateText\n")
                etContent.setSelection(etContent.text.length)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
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
            invalidateOptionsMenu()
        } else Toast.makeText(this, getString(R.string.nothing_to_undo), Toast.LENGTH_SHORT).show()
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
            invalidateOptionsMenu()
        } else Toast.makeText(this, getString(R.string.nothing_to_redo), Toast.LENGTH_SHORT).show()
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
                btnToggle.text = getString(R.string.btn_suggestions)
                dialogView.findViewById<GridLayout>(R.id.gl_color_presets).visibility = View.GONE
            } else {
                layoutCustom.visibility = View.GONE
                btnToggle.text = getString(R.string.btn_customize)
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
        
        val minStr = if (minutes == 1) getString(R.string.unit_minute) else getString(R.string.unit_minutes)
        val secStr = if (seconds == 1) getString(R.string.unit_second) else getString(R.string.unit_seconds)
        
        val readingTimeStr = when {
            minutes > 0 && seconds > 0 -> "$minutes $minStr $seconds $secStr"
            minutes > 0 -> "$minutes $minStr"
            else -> "$seconds $secStr"
        }

        val stats = getString(R.string.stat_words_label, words) +
                    getString(R.string.stat_chars_no_spaces_label, charsWithoutSpaces) +
                    getString(R.string.stat_chars_with_spaces_label, charsWithSpaces) +
                    getString(R.string.stat_reading_time_label, readingTimeStr)
        
        AlertDialog.Builder(this)
            .setTitle(R.string.statistics_title)
            .setMessage(stats)
            .setPositiveButton(R.string.ok, null)
            .show()
    }

    private fun shareEntry() {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, etTitle.text.toString())
            putExtra(Intent.EXTRA_TEXT, "${etTitle.text}\n\n${etContent.text}")
        }
        startActivity(Intent.createChooser(intent, getString(R.string.share_via)))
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
                            if (redoStack.isNotEmpty()) {
                                redoStack.clear()
                                invalidateOptionsMenu()
                            }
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
        tvWordCountSmall.text = getString(R.string.label_word_count, words)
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
        // Prevention: Never save if metadata is still loading
        if (isInitializing && entryId != -1) return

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
        "!\\[Image(?:\\|(?:Small|Medium|Large))?\\]\\((.*?)\\)".toRegex().findAll(content).forEach { match ->
            val localPath = match.groups[2]?.value ?: return@forEach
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
        lifecycleScope.launch { 
            // Skip save in onPause if still initializing to prevent color reset
            if (!isInitializing || entryId == -1) {
                saveEntry(updateTimestamp = true) 
            }
        }
    }
}
