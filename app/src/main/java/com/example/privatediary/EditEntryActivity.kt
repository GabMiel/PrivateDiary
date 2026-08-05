package com.example.privatediary

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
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
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.view.ContextThemeWrapper
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.graphics.toColorInt
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.NestedScrollView
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInAccount
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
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
import java.util.Calendar
import java.util.Collections
import java.util.Date
import java.util.Locale
import java.util.Stack
import java.util.UUID

class EditEntryActivity : AppCompatActivity() {

    private lateinit var database: AppDatabase
    private lateinit var habitManager: HabitManager
    private var entryId: Int = -1
    private var parentId: Int? = null
    private var lastSavedTimestamp: Long? = null
    private var driveFileId: String? = null
    private var entryColor: Int = Color.WHITE
    
    // Dirty check: Only save if content actually changed
    private var originalTitle: String = ""
    private var originalContent: String = ""
    
    // Per-entry style overrides
    private var currentEntryFontSize: Float? = null
    private var currentEntryFontColor: Int? = null
    private var currentEntryLineSpacing: Float? = null
    private var currentEntryFontStyle: String? = null
    private var currentEntryEditorBg: Int? = null
    
    private lateinit var etTitle: EditText
    private lateinit var etContent: EditText
    private lateinit var tvWordCountSmall: TextView
    private lateinit var tvDateSmall: TextView
    private lateinit var tvTimeSmall: TextView
    private lateinit var appBar: AppBarLayout
    private lateinit var mainLayout: View
    private lateinit var scrollView: NestedScrollView
    
    // Success Sheet Views
    private lateinit var successSheet: View
    private lateinit var tvStreakCount: TextView

    private var saveJob: Job? = null
    private var isInitializing = true

    private val undoStack = Stack<String>()
    private val redoStack = Stack<String>()
    private var isUndoingOrRedoing = false

    private val photoPickerLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        uri?.let {
            lifecycleScope.launch(Dispatchers.IO) {
                val localUri = saveFileToInternalStorage(it, "img", "jpg")
                if (localUri != null) {
                    launch(Dispatchers.Main) {
                        insertMediaBlock("![Image|Large]($localUri)")
                        Toast.makeText(this@EditEntryActivity, getString(R.string.photo_added), Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private val audioPickerLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        uri?.let {
            lifecycleScope.launch(Dispatchers.IO) {
                val localUri = saveFileToInternalStorage(it, "aud", "mp3")
                if (localUri != null) {
                    launch(Dispatchers.Main) {
                        insertMediaBlock("![Audio]($localUri)")
                        Toast.makeText(this@EditEntryActivity, getString(R.string.audio_added), Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private fun insertMediaBlock(markdown: String) {
        val editable = etContent.text
        val selectionStart = etContent.selectionStart
        
        // Ensure block is on its own line
        val prefix = if (selectionStart > 0 && editable[selectionStart - 1] != '\n') "\n" else ""
        val insertion = "${prefix}${markdown}\n"
        
        editable.insert(selectionStart, insertion)
        renderMedia()
        
        etContent.requestFocus()
        etContent.setSelection(selectionStart + insertion.length)
        
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        imm.showSoftInput(etContent, InputMethodManager.SHOW_IMPLICIT)
        
        scrollToCaret(true)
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

    private fun saveFileToInternalStorage(uri: Uri, prefix: String, extension: String): String? {
        return try {
            val inputStream = contentResolver.openInputStream(uri) ?: return null
            val mediaDir = java.io.File(filesDir, "media").apply { if (!exists()) mkdirs() }
            val fileName = "${prefix}_${UUID.randomUUID()}.$extension"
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
        supportActionBar?.setDisplayShowTitleEnabled(false)
        toolbar.setNavigationOnClickListener { finish() }

        successSheet = findViewById(R.id.success_sheet_container)
        tvStreakCount = findViewById(R.id.tv_streak_count)

        ViewCompat.setOnApplyWindowInsetsListener(mainLayout) { _, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            mainLayout.setPadding(systemBars.left, systemBars.top, systemBars.right, 0)
            val bottomInset = if (ime.bottom > 0) ime.bottom else systemBars.bottom
            scrollView.setPadding(0, 0, 0, bottomInset)
            insets
        }

        database = AppDatabase.getDatabase(this)
        habitManager = HabitManager(database)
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
            val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(etContent, InputMethodManager.SHOW_IMPLICIT)
        }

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
                        val markdown = etContent.text.substring(start, end)
                        if (markdown.startsWith("![Audio]")) showAudioOptionsDialog(start, end)
                        else showImageOptionsDialog(start, end)
                        handled = true
                    }
                }
            }
            if (!handled && event.action == MotionEvent.ACTION_UP) v.performClick()
            handled
        }

        etContent.viewTreeObserver.addOnGlobalLayoutListener {
            val r = Rect()
            mainLayout.getWindowVisibleDisplayFrame(r)
            val screenHeight = mainLayout.rootView.height
            val keypadHeight = screenHeight - r.bottom
            if (keypadHeight > screenHeight * 0.15) {
                // Keyboard is visible: show header
                appBar.setExpanded(true, true)
                scrollToCaret(false)
            } else {
                // Keyboard is hidden: ensure header is shown
                appBar.setExpanded(true, true)
            }
        }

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
                    originalTitle = entry.title
                    originalContent = entry.content
                    etTitle.setText(entry.title)
                    etContent.setText(entry.content)
                    applyAppearance()
                    applyTextPreferences()
                    etContent.post { renderMedia() }
                    undoStack.push(entry.content)
                    updateCounts(entry.content)
                    updateDateDisplay(entry.timestamp)
                }
                isInitializing = false
                setupAutoSave()
            }
        } else {
            isInitializing = false
            applyAppearance()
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
        val options = arrayOf(getString(R.string.photo_small), getString(R.string.photo_medium), getString(R.string.photo_large), getString(R.string.photo_delete))
        AlertDialog.Builder(this).setTitle(R.string.photo_options).setItems(options) { _, which ->
            when (which) {
                0 -> updateImageSize(path, "Small", start, end)
                1 -> updateImageSize(path, "Medium", start, end)
                2 -> updateImageSize(path, "Large", start, end)
                3 -> deleteMedia(start, end)
            }
        }.show()
    }

    private fun showAudioOptionsDialog(start: Int, end: Int) {
        val options = arrayOf(getString(R.string.audio_delete))
        AlertDialog.Builder(this).setTitle(R.string.audio_options).setItems(options) { _, which ->
            if (which == 0) deleteMedia(start, end)
        }.show()
    }

    private fun updateImageSize(path: String, newSize: String, start: Int, end: Int) {
        val text = etContent.text
        if (text is Editable) {
            val newMarkdown = "![Image|$newSize]($path)"
            text.replace(start, end, newMarkdown)
            renderMedia()
            scheduleSave()
        }
    }

    private fun deleteMedia(start: Int, end: Int) {
        val text = etContent.text
        if (text is Editable) {
            var rangeStart = start
            var rangeEnd = end
            if (rangeStart > 0 && text[rangeStart - 1] == '\n') rangeStart--
            if (rangeEnd < text.length && text[rangeEnd] == '\n') rangeEnd++
            text.delete(rangeStart, rangeEnd)
            renderMedia()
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

    private fun renderMedia() {
        if (etContent.width <= 0) { etContent.post { renderMedia() }; return }
        val text = etContent.text.toString()
        val spannable = SpannableStringBuilder(text)
        val maxWidth = etContent.width - etContent.paddingLeft - etContent.paddingRight
        val displayHeight = resources.displayMetrics.heightPixels
        val maxHeight = (displayHeight * 0.6f).toInt()
        if (maxWidth <= 0) return
        "!\\[Image(?:\\|(Small|Medium|Large))?\\]\\((.*?)\\)".toRegex().findAll(text).forEach { match ->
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
                        val ratioF = outHeight.toFloat() / outWidth.toFloat()
                        var targetWidth = when(sizeStr) {
                            "Small" -> (maxWidth * 0.35f).toInt()
                            "Medium" -> (maxWidth * 0.65f).toInt()
                            else -> maxWidth
                        }
                        var targetHeight = (targetWidth * ratioF).toInt()
                        if (targetHeight > maxHeight) { targetHeight = maxHeight; targetWidth = (targetHeight / ratioF).toInt() }
                        val sampledOptions = BitmapFactory.Options().apply { inSampleSize = calculateInSampleSize(options, targetWidth, targetHeight) }
                        val bitmap = BitmapFactory.decodeFile(path, sampledOptions)
                        if (bitmap != null) {
                            val scaledBitmap = Bitmap.createScaledBitmap(bitmap, targetWidth, targetHeight, true)
                            val span = ImageSpan(this, scaledBitmap, ImageSpan.ALIGN_BOTTOM)
                            val start = match.range.first
                            val end = match.range.last + 1
                            spannable.setSpan(span, start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                            spannable.setSpan(AlignmentSpan.Standard(Layout.Alignment.ALIGN_CENTER), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                        }
                    }
                } catch (e: Exception) { e.printStackTrace() }
            }
        }
        "!\\[Audio\\]\\((.*?)\\)".toRegex().findAll(text).forEach { match ->
            val path = match.groups[1]?.value ?: return@forEach
            if (java.io.File(path).exists()) {
                val audioSpan = createAudioPlaceholderSpan(maxWidth)
                val start = match.range.first
                val end = match.range.last + 1
                spannable.setSpan(audioSpan, start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                spannable.setSpan(AlignmentSpan.Standard(Layout.Alignment.ALIGN_CENTER), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        val selectionStart = etContent.selectionStart
        val selectionEnd = etContent.selectionEnd
        isInitializing = true
        etContent.setText(spannable)
        try { etContent.setSelection(selectionStart.coerceAtMost(spannable.length), selectionEnd.coerceAtMost(spannable.length)) }
        catch (e: Exception) { etContent.setSelection(spannable.length) }
        isInitializing = false
    }

    private fun createAudioPlaceholderSpan(width: Int): ImageSpan {
        val height = (TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 64f, resources.displayMetrics)).toInt()
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = Color.parseColor("#333333")
        canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), 16f, 16f, paint)
        paint.color = Color.WHITE
        paint.textSize = 40f
        val text = "🎵 Audio Recording"
        val textBounds = Rect()
        paint.getTextBounds(text, 0, text.length, textBounds)
        canvas.drawText(text, (width - textBounds.width()) / 2f, (height + textBounds.height()) / 2f, paint)
        return ImageSpan(this, bitmap, ImageSpan.ALIGN_BOTTOM)
    }

    private fun calculateInSampleSize(options: BitmapFactory.Options, reqWidth: Int, reqHeight: Int): Int {
        val (height: Int, width: Int) = options.run { outHeight to outWidth }
        var inSampleSize = 1
        if (height > reqHeight || width > reqWidth) {
            val halfHeight: Int = height / 2
            val halfWidth: Int = width / 2
            while (halfHeight / inSampleSize >= reqHeight && halfWidth / inSampleSize >= reqWidth) inSampleSize *= 2
        }
        return inSampleSize
    }

    override fun onResume() {
        super.onResume()
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        if (prefs.getBoolean("biometric_lock", false) && !MainActivity.isAuthenticated) {
            mainLayout.visibility = View.GONE
            showBiometricPrompt()
        } else mainLayout.visibility = View.VISIBLE
        applyTextPreferences()
    }

    private fun showBiometricPrompt() {
        val executor = ContextCompat.getMainExecutor(this)
        val biometricPrompt = BiometricPrompt(this, executor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                super.onAuthenticationError(errorCode, errString)
                if (errorCode != BiometricPrompt.ERROR_NEGATIVE_BUTTON && errorCode != BiometricPrompt.ERROR_USER_CANCELED) Toast.makeText(this@EditEntryActivity, errString, Toast.LENGTH_SHORT).show()
                finish()
            }
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                super.onAuthenticationSucceeded(result)
                MainActivity.isAuthenticated = true
                mainLayout.visibility = View.VISIBLE
            }
        })
        val promptInfo = BiometricPrompt.PromptInfo.Builder().setTitle(getString(R.string.biometric_prompt_title)).setSubtitle(getString(R.string.biometric_prompt_subtitle)).setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL).build()
        biometricPrompt.authenticate(promptInfo)
    }

    private fun applyTextPreferences() {
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        val fontSize = currentEntryFontSize ?: prefs.getFloat("font_size", 18f)
        val fontColor = currentEntryFontColor ?: prefs.getInt("font_color", Color.WHITE)
        val lineSpacing = currentEntryLineSpacing ?: prefs.getFloat("line_spacing", 1.2f)
        val fontStyle = currentEntryFontStyle ?: prefs.getString("font_style", "SANS_SERIF")
        val spellCheckEnabled = prefs.getBoolean("spell_checker", true)
        etContent.setTextSize(TypedValue.COMPLEX_UNIT_SP, fontSize)
        etContent.setTextColor(fontColor)
        etContent.setLineSpacing(0f, lineSpacing)
        val baseInputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        etContent.inputType = if (spellCheckEnabled) baseInputType or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT else baseInputType or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        etContent.typeface = when (fontStyle) {
            "SERIF" -> Typeface.SERIF
            "MONOSPACE" -> Typeface.MONOSPACE
            "CASUAL" -> Typeface.create("casual", Typeface.NORMAL)
            "CURSIVE" -> Typeface.create("cursive", Typeface.NORMAL)
            "CONDENSED" -> Typeface.create("sans-serif-condensed", Typeface.NORMAL)
            "LIGHT" -> Typeface.create("sans-serif-light", Typeface.NORMAL)
            "MEDIUM" -> Typeface.create("sans-serif-medium", Typeface.NORMAL)
            else -> Typeface.SANS_SERIF
        }
    }

    private fun applyAppearance() {
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        val type = prefs.getInt("appearance_type", 0)
        
        // Handle per-entry background override (Midnight theme)
        if (currentEntryEditorBg != null) {
            mainLayout.setBackgroundColor(currentEntryEditorBg!!)
            appBar.setBackgroundColor(currentEntryEditorBg!!)
            etTitle.setTextColor(if (currentEntryFontColor == Color.WHITE) Color.WHITE else currentEntryFontColor ?: Color.WHITE)
        } else {
            val (bgColor, toolbarColor, textColor) = when (type) {
                1 -> Triple(R.color.background_light, R.color.toolbar_white, Color.BLACK)
                2 -> Triple(R.color.black, R.color.toolbar_black, Color.WHITE)
                else -> Triple(R.color.background_deep, R.color.toolbar_black, Color.WHITE)
            }
            mainLayout.setBackgroundColor(ContextCompat.getColor(this, bgColor))
            appBar.setBackgroundColor(ContextCompat.getColor(this, toolbarColor))
            etTitle.setTextColor(textColor)
        }

        val sheetBg = successSheet.background as? GradientDrawable
        if (sheetBg != null) {
            when (type) {
                1 -> sheetBg.setColor(Color.parseColor("#E6F0F0F0"))
                2 -> sheetBg.setColor(Color.parseColor("#E61A1A1A"))
                else -> sheetBg.setColor(Color.parseColor("#E62C2C2E"))
            }
        }
        tvStreakCount.setTextColor(if (type == 1) Color.BLACK else Color.WHITE)
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.edit_menu, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        val redoItem = menu.findItem(R.id.action_redo)
        redoItem?.isVisible = true
        redoItem?.isEnabled = redoStack.isNotEmpty()

        val undoItem = menu.findItem(R.id.action_undo)
        undoItem?.isEnabled = undoStack.size > 1

        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.action_undo -> { performUndo(); true }
            R.id.action_redo -> { performRedo(); true }
            R.id.action_prompts -> { showPromptsDialog(); true }
            R.id.action_styles -> { showStylesModal(); true }
            R.id.action_word_count -> { showWordCountModal(); true }
            R.id.action_add_photo -> { photoPickerLauncher.launch("image/*"); true }
            R.id.action_add_audio -> { audioPickerLauncher.launch("audio/*"); true }
            R.id.action_share_entry -> { shareEntry(); true }
            else -> super.onOptionsItemSelected(item)
        }
    }

    private fun showPromptsDialog() {
        val dialogView = layoutInflater.inflate(R.layout.dialog_prompts, null)
        val cgTags = dialogView.findViewById<ChipGroup>(R.id.cg_prompt_tags)
        val rvPrompts = dialogView.findViewById<RecyclerView>(R.id.rv_prompts)
        val btnCancel = dialogView.findViewById<Button>(R.id.btn_cancel)
        val btnAdd = dialogView.findViewById<Button>(R.id.btn_add_selected)
        val allPrompts = mutableListOf<Prompt>()
        val dailyTags = listOf(getString(R.string.prompt_tag_daily)); (1..10).forEach { allPrompts.add(Prompt(getString(resources.getIdentifier("prompt_d$it", "string", packageName)), dailyTags)) }
        val gratitudeTags = listOf(getString(R.string.prompt_tag_gratitude)); (1..10).forEach { allPrompts.add(Prompt(getString(resources.getIdentifier("prompt_g$it", "string", packageName)), gratitudeTags)) }
        val growthTags = listOf(getString(R.string.prompt_tag_growth)); (1..10).forEach { allPrompts.add(Prompt(getString(resources.getIdentifier("prompt_gr$it", "string", packageName)), growthTags)) }
        val creativeTags = listOf(getString(R.string.prompt_tag_creative)); (1..10).forEach { allPrompts.add(Prompt(getString(resources.getIdentifier("prompt_c$it", "string", packageName)), creativeTags)) }
        val devTags = listOf(getString(R.string.prompt_tag_dev)); (1..10).forEach { allPrompts.add(Prompt(getString(resources.getIdentifier("prompt_dev$it", "string", packageName)), devTags)) }
        val adapter = PromptsAdapter()
        rvPrompts.layoutManager = LinearLayoutManager(this); rvPrompts.adapter = adapter
        adapter.submitList(allPrompts)
        cgTags.setOnCheckedStateChangeListener { _, checkedIds ->
            val checkedId = checkedIds.firstOrNull()
            if (checkedId == R.id.chip_add_tag) { showAddTagDialog(cgTags); cgTags.check(R.id.chip_all); return@setOnCheckedStateChangeListener }
            val tag = when (checkedId) {
                R.id.chip_daily -> getString(R.string.prompt_tag_daily); R.id.chip_gratitude -> getString(R.string.prompt_tag_gratitude)
                R.id.chip_growth -> getString(R.string.prompt_tag_growth); R.id.chip_creative -> getString(R.string.prompt_tag_creative)
                R.id.chip_dev -> getString(R.string.prompt_tag_dev); else -> cgTags.findViewById<Chip>(checkedId ?: -1)?.text?.toString()
            }
            if (tag == null || tag == "All") adapter.submitList(allPrompts) else adapter.submitList(allPrompts.filter { it.tags.contains(tag) })
        }
        val dialog = AlertDialog.Builder(this).setView(dialogView).create()
        btnCancel.setOnClickListener { dialog.dismiss() }
        btnAdd.setOnClickListener {
            val selected = adapter.getSelectedPrompts()
            if (selected.isNotEmpty()) {
                val currentText = etContent.text.toString()
                val prefix = if (currentText.isNotEmpty()) "\n\n" else ""
                etContent.text.append("$prefix${selected.joinToString("\n\n")}\n")
                etContent.setSelection(etContent.text.length); renderMedia(); updateCounts(etContent.text.toString()); scheduleSave()
            }
            dialog.dismiss()
        }
        dialog.show()
    }

    private fun showAddTagDialog(cgTags: ChipGroup) {
        val input = EditText(this).apply { hint = getString(R.string.new_tag_hint) }
        val container = FrameLayout(this).apply { val params = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT); params.setMargins(48, 24, 48, 24); input.layoutParams = params; addView(input) }
        AlertDialog.Builder(this).setTitle(R.string.add_tag).setView(container).setPositiveButton(R.string.create) { _, _ ->
            val tagName = input.text.toString().trim()
            if (tagName.isNotEmpty()) {
                val context = ContextThemeWrapper(this, com.google.android.material.R.style.Widget_MaterialComponents_Chip_Choice)
                val newChip = Chip(context).apply { text = tagName; isCheckable = true; setChipBackgroundColorResource(R.color.fab_bg_gray); setTextColor(Color.WHITE) }
                cgTags.addView(newChip, cgTags.indexOfChild(cgTags.findViewById(R.id.chip_add_tag)))
            }
        }.setNegativeButton(R.string.cancel, null).show()
    }

    data class Prompt(val text: String, val tags: List<String>, var isSelected: Boolean = false)
    private inner class PromptsAdapter : ListAdapter<Prompt, PromptsAdapter.ViewHolder>(PromptDiffCallback()) {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder = ViewHolder(LayoutInflater.from(parent.context).inflate(R.layout.item_prompt, parent, false))
        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val prompt = getItem(position); holder.tvPrompt.text = prompt.text; holder.cbPrompt.setOnCheckedChangeListener(null); holder.cbPrompt.isChecked = prompt.isSelected
            holder.itemView.setOnClickListener { prompt.isSelected = !prompt.isSelected; holder.cbPrompt.isChecked = prompt.isSelected }
            holder.cbPrompt.setOnCheckedChangeListener { _, isChecked -> prompt.isSelected = isChecked }
        }
        fun getSelectedPrompts() = currentList.filter { it.isSelected }.map { it.text }
        inner class ViewHolder(view: View) : RecyclerView.ViewHolder(view) { val cbPrompt: CheckBox = view.findViewById(R.id.cb_prompt); val tvPrompt: TextView = view.findViewById(R.id.tv_prompt_text) }
    }
    private class PromptDiffCallback : DiffUtil.ItemCallback<Prompt>() { override fun areItemsTheSame(oldItem: Prompt, newItem: Prompt) = oldItem.text == newItem.text; override fun areContentsTheSame(oldItem: Prompt, newItem: Prompt) = oldItem == newItem }

    private fun performUndo() {
        if (undoStack.size > 1) {
            isUndoingOrRedoing = true; val currentText = undoStack.pop(); redoStack.push(currentText); val previousText = undoStack.peek()
            etContent.setText(previousText); etContent.setSelection(previousText.length); renderMedia(); updateCounts(previousText); isUndoingOrRedoing = false; invalidateOptionsMenu()
        } else Toast.makeText(this, getString(R.string.nothing_to_undo), Toast.LENGTH_SHORT).show()
    }

    private fun performRedo() {
        if (redoStack.isNotEmpty()) {
            isUndoingOrRedoing = true; val textToRedo = redoStack.pop(); undoStack.push(textToRedo); etContent.setText(textToRedo)
            etContent.setSelection(textToRedo.length); renderMedia(); updateCounts(textToRedo); isUndoingOrRedoing = false; invalidateOptionsMenu()
        } else Toast.makeText(this, getString(R.string.nothing_to_redo), Toast.LENGTH_SHORT).show()
    }

    private fun showStylesModal() {
        val dialogView = layoutInflater.inflate(R.layout.dialog_styles, null)
        val dialog = AlertDialog.Builder(this).setView(dialogView).create()
        val tvPreview = dialogView.findViewById<TextView>(R.id.tv_preview)
        val previewContainer = dialogView.findViewById<FrameLayout>(R.id.preview_container)
        val sbFontSize = dialogView.findViewById<SeekBar>(R.id.sb_font_size)
        val sbLineSpacing = dialogView.findViewById<SeekBar>(R.id.sb_line_spacing)
        val cbApplyAll = dialogView.findViewById<CheckBox>(R.id.cb_apply_all)
        val chipMidnight = dialogView.findViewById<Chip>(R.id.chip_theme_midnight)
        val chipDefault = dialogView.findViewById<Chip>(R.id.chip_theme_default)

        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        var currentFontSize = currentEntryFontSize ?: prefs.getFloat("font_size", 18f)
        var currentFontColor = currentEntryFontColor ?: prefs.getInt("font_color", Color.WHITE)
        var currentLineSpacing = currentEntryLineSpacing ?: prefs.getFloat("line_spacing", 1.2f)
        var currentFontStyle = currentEntryFontStyle ?: prefs.getString("font_style", "SANS_SERIF")
        var currentEditorBg = currentEntryEditorBg

        lifecycleScope.launch {
            val stats = database.diaryDao().getUserStats() ?: UserStats()
            if (stats.streak30Reached) {
                withContext(Dispatchers.Main) {
                    chipMidnight.visibility = View.VISIBLE
                    if (currentEditorBg == ContextCompat.getColor(this@EditEntryActivity, R.color.midnight_bg)) {
                        chipMidnight.isChecked = true
                    } else chipDefault.isChecked = true
                }
            }
        }

        val hsv = FloatArray(3); Color.colorToHSV(currentFontColor, hsv)
        fun updateGradients() {
            val radius = 8f; dialogView.findViewById<View>(R.id.v_hue_bg).background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(Color.RED, Color.YELLOW, Color.GREEN, Color.CYAN, Color.BLUE, Color.MAGENTA, Color.RED)).apply { cornerRadius = radius }
            dialogView.findViewById<View>(R.id.v_saturation_bg).background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(Color.WHITE, Color.HSVToColor(floatArrayOf(hsv[0], 1f, 1f)))).apply { cornerRadius = radius }
            dialogView.findViewById<View>(R.id.v_value_bg).background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(Color.BLACK, Color.HSVToColor(floatArrayOf(hsv[0], 1f, 1f)))).apply { cornerRadius = radius }
        }
        fun updatePreview() {
            tvPreview.setTextSize(TypedValue.COMPLEX_UNIT_SP, currentFontSize); tvPreview.setTextColor(currentFontColor); tvPreview.setLineSpacing(0f, currentLineSpacing)
            tvPreview.typeface = when (currentFontStyle) {
                "SERIF" -> Typeface.SERIF; "MONOSPACE" -> Typeface.MONOSPACE; "CASUAL" -> Typeface.create("casual", Typeface.NORMAL); "CURSIVE" -> Typeface.create("cursive", Typeface.NORMAL)
                "CONDENSED" -> Typeface.create("sans-serif-condensed", Typeface.NORMAL); "LIGHT" -> Typeface.create("sans-serif-light", Typeface.NORMAL); "MEDIUM" -> Typeface.create("sans-serif-medium", Typeface.NORMAL)
                else -> Typeface.SANS_SERIF
            }
            if (currentEditorBg != null) previewContainer.setBackgroundColor(currentEditorBg!!)
            else previewContainer.setBackgroundColor(Color.parseColor("#2C2C2E"))
            updateGradients()
        }
        val fontButtons = mapOf(R.id.rb_sans to "SANS_SERIF", R.id.rb_serif to "SERIF", R.id.rb_mono to "MONOSPACE", R.id.rb_casual to "CASUAL", R.id.rb_cursive to "CURSIVE", R.id.rb_condensed to "CONDENSED", R.id.rb_light to "LIGHT", R.id.rb_medium to "MEDIUM", R.id.rb_black to "BLACK")
        fontButtons.keys.forEach { rbId -> val rb = dialogView.findViewById<RadioButton>(rbId); rb.isChecked = fontButtons[rbId] == currentFontStyle; rb.setOnClickListener { fontButtons.keys.forEach { id -> dialogView.findViewById<RadioButton>(id).isChecked = (id == rbId) }; currentFontStyle = fontButtons[rbId]!!; updatePreview() } }
        sbFontSize.max = 20; sbFontSize.progress = ((currentFontSize - 10) / 2).toInt().coerceIn(0, 20)
        sbFontSize.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener { override fun onProgressChanged(s: SeekBar?, p: Int, f: Boolean) { currentFontSize = (10 + (p * 2)).toFloat(); updatePreview() }; override fun onStartTrackingTouch(s: SeekBar?) {}; override fun onStopTrackingTouch(s: SeekBar?) {} })
        sbLineSpacing.max = 4; sbLineSpacing.progress = ((currentLineSpacing - 1.0f) / 0.25f).toInt().coerceIn(0, 4)
        sbLineSpacing.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener { override fun onProgressChanged(s: SeekBar?, p: Int, f: Boolean) { currentLineSpacing = 1.0f + (p * 0.25f); updatePreview() }; override fun onStartTrackingTouch(s: SeekBar?) {}; override fun onStopTrackingTouch(s: SeekBar?) {} })
        val colorIds = listOf(R.id.color_1 to "#FF0000", R.id.color_2 to "#FF4500", R.id.color_3 to "#FFA500", R.id.color_4 to "#FFFF00", R.id.color_5 to "#ADFF2F", R.id.color_6 to "#00FF00", R.id.color_7 to "#008000", R.id.color_8 to "#008080", R.id.color_9 to "#00FFFF", R.id.color_10 to "#00BFFF", R.id.color_11 to "#0000FF", R.id.color_12 to "#4B0082", R.id.color_13 to "#800080", R.id.color_14 to "#FF00FF", R.id.color_15 to "#FFC0CB", R.id.color_16 to "#795548", R.id.color_17 to "#000000", R.id.color_18 to "#FFFFFF")
        colorIds.forEach { (viewId, colorHex) -> dialogView.findViewById<View>(viewId).setOnClickListener { currentFontColor = colorHex.toColorInt(); Color.colorToHSV(currentFontColor, hsv); updatePreview() } }
        val btnToggle = dialogView.findViewById<TextView>(R.id.btn_toggle_custom); val layoutCustom = dialogView.findViewById<LinearLayout>(R.id.layout_custom_color)
        btnToggle.setOnClickListener { if (layoutCustom.visibility == View.GONE) { layoutCustom.visibility = View.VISIBLE; btnToggle.text = getString(R.string.btn_suggestions); dialogView.findViewById<GridLayout>(R.id.gl_color_presets).visibility = View.GONE } else { layoutCustom.visibility = View.GONE; btnToggle.text = getString(R.string.btn_customize); dialogView.findViewById<GridLayout>(R.id.gl_color_presets).visibility = View.VISIBLE } }
        val sbHue = dialogView.findViewById<SeekBar>(R.id.sb_hue); val sbSat = dialogView.findViewById<SeekBar>(R.id.sb_saturation); val sbVal = dialogView.findViewById<SeekBar>(R.id.sb_value); sbHue.progress = hsv[0].toInt(); sbSat.progress = (hsv[1] * 100).toInt(); sbVal.progress = (hsv[2] * 100).toInt()
        val hsvListener = object : SeekBar.OnSeekBarChangeListener { override fun onProgressChanged(s: SeekBar?, p: Int, f: Boolean) { if (f) { when (s?.id) { R.id.sb_hue -> hsv[0] = p.toFloat(); R.id.sb_saturation -> hsv[1] = p / 100f; R.id.sb_value -> hsv[2] = p / 100f }; currentFontColor = Color.HSVToColor(hsv); updatePreview() } }; override fun onStartTrackingTouch(s: SeekBar?) {}; override fun onStopTrackingTouch(s: SeekBar?) {} }
        sbHue.setOnSeekBarChangeListener(hsvListener); sbSat.setOnSeekBarChangeListener(hsvListener); sbVal.setOnSeekBarChangeListener(hsvListener)

        chipMidnight.setOnClickListener {
            currentEditorBg = ContextCompat.getColor(this, R.color.midnight_bg)
            currentFontColor = ContextCompat.getColor(this, R.color.midnight_text)
            Color.colorToHSV(currentFontColor, hsv)
            updatePreview()
        }
        chipDefault.setOnClickListener {
            currentEditorBg = null
            currentFontColor = Color.WHITE
            Color.colorToHSV(currentFontColor, hsv)
            updatePreview()
        }

        updatePreview()
        dialogView.findViewById<Button>(R.id.btn_cancel).setOnClickListener { dialog.dismiss() }
        dialogView.findViewById<Button>(R.id.btn_apply).setOnClickListener {
            if (cbApplyAll.isChecked) prefs.edit { putFloat("font_size", currentFontSize); putInt("font_color", currentFontColor); putFloat("line_spacing", currentLineSpacing); putString("font_style", currentFontStyle) }
            currentEntryFontSize = currentFontSize; currentEntryFontColor = currentFontColor; currentEntryLineSpacing = currentLineSpacing; currentEntryFontStyle = currentFontStyle; currentEntryEditorBg = currentEditorBg
            applyTextPreferences(); applyAppearance(); scheduleSave(); dialog.dismiss()
        }
        dialog.show()
    }

    private fun showWordCountModal() {
        val cleanText = etContent.text.toString().replace("!\\[Image(?:\\|(Small|Medium|Large))?\\]\\((.*?)\\)".toRegex(), "").replace("!\\[Audio\\]\\((.*?)\\)".toRegex(), "")
        val words = if (cleanText.isBlank()) 0 else cleanText.trim().split("\\s+".toRegex()).size
        var totalSeconds = (words * 60) / 200; if (words > 0 && totalSeconds < 15) totalSeconds = 15
        val roundedTotalSeconds = ((totalSeconds + 7) / 15) * 15; val minutes = roundedTotalSeconds / 60; val seconds = roundedTotalSeconds % 60
        val minStr = if (minutes == 1) getString(R.string.unit_minute) else getString(R.string.unit_minutes); val secStr = if (seconds == 1) getString(R.string.unit_second) else getString(R.string.unit_seconds)
        val readingTimeStr = when { minutes > 0 && seconds > 0 -> "$minutes $minStr $seconds $secStr"; minutes > 0 -> "$minutes $minStr"; else -> "$seconds $secStr" }
        val stats = getString(R.string.stat_words_label, words) + getString(R.string.stat_chars_no_spaces_label, cleanText.replace("\\s".toRegex(), "").length) + getString(R.string.stat_chars_with_spaces_label, cleanText.length) + getString(R.string.stat_reading_time_label, readingTimeStr)
        AlertDialog.Builder(this).setTitle(R.string.statistics_title).setMessage(stats).setPositiveButton(R.string.ok, null).show()
    }

    private fun shareEntry() {
        val intent = Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_SUBJECT, etTitle.text.toString()); putExtra(Intent.EXTRA_TEXT, "${etTitle.text}\n\n${etContent.text}") }
        startActivity(Intent.createChooser(intent, getString(R.string.share_via)))
    }

    private fun setupAutoSave() {
        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (!isInitializing) {
                    if (s === etContent.text) {
                        val text = s.toString(); updateCounts(text)
                        if (!isUndoingOrRedoing && (undoStack.isEmpty() || undoStack.peek() != text)) { undoStack.push(text); if (redoStack.isNotEmpty()) { redoStack.clear(); invalidateOptionsMenu() } }
                    }
                    scheduleSave()
                }
            }
        }
        etTitle.addTextChangedListener(watcher); etContent.addTextChangedListener(watcher)
    }

    private fun updateCounts(text: String) {
        val cleanText = text.replace("!\\[Image(?:\\|(Small|Medium|Large))?\\]\\((.*?)\\)".toRegex(), "").replace("!\\[Audio\\]\\((.*?)\\)".toRegex(), "")
        tvWordCountSmall.text = getString(R.string.label_word_count, if (cleanText.isBlank()) 0 else cleanText.trim().split("\\s+".toRegex()).size)
    }

    private fun updateDateDisplay(timestamp: Long) {
        val date = Date(timestamp); tvDateSmall.text = SimpleDateFormat("MMM dd, yyyy", Locale.getDefault()).format(date); tvTimeSmall.text = SimpleDateFormat("h:mm a", Locale.getDefault()).format(date)
    }

    private fun scheduleSave() { saveJob?.cancel(); saveJob = lifecycleScope.launch { delay(2000); saveEntry() } }

    private suspend fun saveEntry(updateTimestamp: Boolean = false) {
        if (isInitializing && entryId != -1) return
        val title = etTitle.text.toString().trim(); val content = etContent.text.toString().trim()
        val isNewEntry = entryId == -1; val hasChanged = title != originalTitle || content != originalContent
        if (title.isEmpty() && content.isEmpty() && isNewEntry) return
        if (!hasChanged && !updateTimestamp) return
        val timestampToSave = if (updateTimestamp) System.currentTimeMillis() else (lastSavedTimestamp ?: System.currentTimeMillis())
        val entry = DiaryEntry(id = if (!isNewEntry) entryId else 0, title = title, content = content, isFolder = false, parentId = parentId, timestamp = timestampToSave, color = entryColor, driveFileId = driveFileId, fontSize = currentEntryFontSize, fontColor = currentEntryFontColor, lineSpacing = currentEntryLineSpacing, fontStyle = currentEntryFontStyle)
        val id = database.diaryDao().insertEntry(entry)
        if (isNewEntry && content.isNotEmpty()) {
            val containsAudio = content.contains("![Audio]")
            val result = habitManager.recordEntryAndCalculateStreak(containsAudio)
            if (result != null) {
                withContext(Dispatchers.Main) {
                    val prefs = getSharedPreferences("settings", MODE_PRIVATE)
                    if (prefs.getBoolean("reminders_enabled", false)) showSuccessSheet(result.streak)
                    if (result.newStreakMilestone != null) showMilestoneCelebration("Streak: ${result.newStreakMilestone} Days!")
                    if (result.newAudioMilestone != null) showMilestoneCelebration("Audio: ${result.newAudioMilestone} Recordings!")
                    if (result.newStreakMilestone == 30) Toast.makeText(this@EditEntryActivity, getString(R.string.midnight_theme_unlocked), Toast.LENGTH_LONG).show()
                }
            }
        }
        if (isNewEntry) { entryId = id.toInt(); originalTitle = title; originalContent = content }
        lastSavedTimestamp = timestampToSave
        if (updateTimestamp) withContext(Dispatchers.Main) { updateDateDisplay(timestampToSave) }
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        if (prefs.getBoolean("auto_sync", false)) syncToDrive(entry.copy(id = entryId))
    }

    private fun showMilestoneCelebration(milestone: String) {
        AlertDialog.Builder(this)
            .setTitle(R.string.milestone_reached)
            .setMessage("You've reached a new milestone: $milestone")
            .setPositiveButton(R.string.ok, null)
            .show()
    }

    private fun showSuccessSheet(streak: Int) {
        tvStreakCount.text = if (streak == 1) "Streak: 1 Day" else "Streak: $streak Days"
        val dayOfWeek = Calendar.getInstance().get(Calendar.DAY_OF_WEEK)
        val dayIds = arrayOf(R.id.day_su, R.id.day_m, R.id.day_t, R.id.day_w, R.id.day_th, R.id.day_f, R.id.day_s)
        val todayId = dayIds[dayOfWeek - 1]
        dayIds.forEach { id -> val tv = findViewById<TextView>(id); if (id == todayId) { tv.setBackgroundResource(R.drawable.bg_day_active); tv.setTextColor(Color.WHITE) } else { tv.setBackgroundResource(R.drawable.bg_day_inactive); tv.setTextColor(Color.parseColor("#88FFFFFF")) } }
        successSheet.visibility = View.VISIBLE; successSheet.translationY = 500f
        successSheet.animate().translationY(0f).setDuration(500).setListener(null).withEndAction { lifecycleScope.launch { delay(3000); successSheet.animate().translationY(500f).setDuration(500).setListener(object : AnimatorListenerAdapter() { override fun onAnimationEnd(animation: Animator) { successSheet.visibility = View.GONE } }) } }
    }

    private fun syncToDrive(entry: DiaryEntry) {
        val account = GoogleSignIn.getLastSignedInAccount(this) ?: return
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val service = getDriveService(account); val prefs = getSharedPreferences("settings", MODE_PRIVATE); val rootId = prefs.getString("drive_folder_id", null) ?: return@launch
                var parentDriveId = rootId; if (entry.parentId != null) { val parentEntry = database.diaryDao().getEntryById(entry.parentId); if (parentEntry?.driveFileId != null) parentDriveId = parentEntry.driveFileId }
                val mediaFolderId = getOrCreateMediaFolder(service, rootId); syncImagesInContent(service, entry.content, mediaFolderId); syncAudioInContent(service, entry.content, mediaFolderId)
                val content = ByteArrayContent.fromString("text/plain", entry.content); var currentDriveId = entry.driveFileId
                if (currentDriveId != null) service.files().update(currentDriveId, null, content).execute()
                else { val fileMetadata = File().apply { name = "${entry.title}.txt"; parents = listOf(parentDriveId) }; val newFile = service.files().create(fileMetadata, content).setFields("id").execute(); currentDriveId = newFile.id; driveFileId = currentDriveId; database.diaryDao().insertEntry(entry.copy(driveFileId = currentDriveId)) }
            } catch (e: Exception) { e.printStackTrace() }
        }
    }

    private fun getOrCreateMediaFolder(service: Drive, rootId: String): String {
        val q = "name = '.media' and '$rootId' in parents and mimeType = 'application/vnd.google-apps.folder' and trashed = false"
        val existing = service.files().list().setQ(q).setFields("files(id)").execute().files
        return if (existing.isNotEmpty()) existing[0].id else { val folderMetadata = File().apply { name = ".media"; mimeType = "application/vnd.google-apps.folder"; parents = listOf(rootId) }; service.files().create(folderMetadata).setFields("id").execute().id }
    }

    private fun syncImagesInContent(service: Drive, content: String, mediaFolderId: String) {
        "!\\[Image(?:\\|(?:Small|Medium|Large))?\\]\\((.*?)\\)".toRegex().findAll(content).forEach { match ->
            val localPath = match.groups[1]?.value ?: return@forEach; val file = java.io.File(localPath)
            if (file.exists()) { val q = "name = '${file.name}' and '$mediaFolderId' in parents and trashed = false"; if (service.files().list().setQ(q).setFields("files(id)").execute().files.isEmpty()) { val metadata = File().apply { name = file.name; parents = listOf(mediaFolderId) }; service.files().create(metadata, FileContent("image/jpeg", file)).execute() } }
        }
    }

    private fun syncAudioInContent(service: Drive, content: String, mediaFolderId: String) {
        "!\\[Audio\\]\\((.*?)\\)".toRegex().findAll(content).forEach { match ->
            val localPath = match.groups[1]?.value ?: return@forEach; val file = java.io.File(localPath)
            if (file.exists()) { val q = "name = '${file.name}' and '$mediaFolderId' in parents and trashed = false"; if (service.files().list().setQ(q).setFields("files(id)").execute().files.isEmpty()) { val metadata = File().apply { name = file.name; parents = listOf(mediaFolderId) }; service.files().create(metadata, FileContent("audio/mpeg", file)).execute() } }
        }
    }

    private fun getDriveService(account: GoogleSignInAccount): Drive { val credential = GoogleAccountCredential.usingOAuth2(this, Collections.singleton(DriveScopes.DRIVE_FILE)).apply { selectedAccount = account.account }; return Drive.Builder(NetHttpTransport(), GsonFactory.getDefaultInstance(), credential).setApplicationName("Private Diary").build() }

    override fun onPause() { super.onPause(); saveJob?.cancel(); lifecycleScope.launch { if (!isInitializing || entryId == -1) saveEntry(updateTimestamp = true) } }
}
