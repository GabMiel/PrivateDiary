package com.example.privatediary

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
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
import com.google.api.client.http.javanet.NetHttpTransport
import com.google.api.client.json.gson.GsonFactory
import com.google.api.services.drive.Drive
import com.google.api.services.drive.DriveScopes
import com.google.api.services.drive.model.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.Locale
import java.util.Stack

class EditEntryActivity : AppCompatActivity() {

    private lateinit var database: AppDatabase
    private var entryId: Int = -1
    private var parentId: Int? = null
    private var originalTimestamp: Long? = null
    private var driveFileId: String? = null
    
    private lateinit var etTitle: EditText
    private lateinit var etContent: EditText
    private lateinit var tvWordCountSmall: TextView
    private lateinit var tvDateSmall: TextView
    private lateinit var tvTimeSmall: TextView
    private lateinit var appBar: AppBarLayout
    private lateinit var mainLayout: View
    
    private var saveJob: Job? = null
    private var isInitializing = true
    private var isAuthenticated = false

    private val undoStack = Stack<String>()
    private val redoStack = Stack<String>()
    private var isUndoingOrRedoing = false

    private val photoPickerLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        uri?.let {
            etContent.text.append("\n![Image]($it)\n")
            Toast.makeText(this, "Photo added", Toast.LENGTH_SHORT).show()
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

        applyTextPreferences()
        applyAppearance()
        setupAutoHideHeader()

        if (entryId != -1) {
            lifecycleScope.launch {
                database.diaryDao().getEntryById(entryId)?.let { entry ->
                    originalTimestamp = entry.timestamp
                    driveFileId = entry.driveFileId
                    etTitle.setText(entry.title)
                    etContent.setText(entry.content)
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
            updateDateDisplay(System.currentTimeMillis())
            setupAutoSave()
        }
    }

    override fun onResume() {
        super.onResume()
        val prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
        if (prefs.getBoolean("biometric_lock", false) && !isAuthenticated) {
            mainLayout.visibility = View.GONE
            showBiometricPrompt()
        } else {
            mainLayout.visibility = View.VISIBLE
        }
    }

    override fun onStop() {
        super.onStop()
        isAuthenticated = false
    }

    private fun showBiometricPrompt() {
        val executor = ContextCompat.getMainExecutor(this)
        val biometricPrompt = BiometricPrompt(this, executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    super.onAuthenticationError(errorCode, errString)
                    finish()
                }

                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    super.onAuthenticationSucceeded(result)
                    isAuthenticated = true
                    mainLayout.visibility = View.VISIBLE
                }

                override fun onAuthenticationFailed() {
                    super.onAuthenticationFailed()
                }
            })

        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle(getString(R.string.biometric_prompt_title))
            .setSubtitle(getString(R.string.biometric_prompt_subtitle))
            .setNegativeButtonText(getString(R.string.biometric_prompt_negative_button))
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
        val fontSize = prefs.getFloat("font_size", 18f)
        val fontColor = prefs.getInt("font_color", Color.WHITE)
        val lineSpacing = prefs.getFloat("line_spacing", 1.2f)
        val fontStyle = prefs.getString("font_style", "SANS_SERIF")

        etContent.setTextSize(TypedValue.COMPLEX_UNIT_SP, fontSize)
        etContent.setTextColor(fontColor)
        etContent.setLineSpacing(0f, lineSpacing)
        
        etContent.typeface = when (fontStyle) {
            "SERIF" -> Typeface.SERIF
            "MONOSPACE" -> Typeface.MONOSPACE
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
        if (type == 1 && prefs.getInt("font_color", Color.WHITE) == Color.WHITE) {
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
            updateCounts(textToRedo)
            isUndoingOrRedoing = false
        } else Toast.makeText(this, "Nothing to redo", Toast.LENGTH_SHORT).show()
    }

    private fun showStylesModal() {
        val options = arrayOf("Font Style", "Font Size", "Font Color", "Line Spacing")
        AlertDialog.Builder(this).setTitle("Styles").setItems(options) { _, which ->
            when (which) {
                0 -> showFontStylePicker()
                1 -> showFontSizePicker()
                2 -> showFontColorPicker()
                3 -> showLineSpacingPicker()
            }
        }.show()
    }

    private fun showFontStylePicker() {
        val styles = arrayOf("Sans Serif", "Serif", "Monospace")
        val values = arrayOf("SANS_SERIF", "SERIF", "MONOSPACE")
        AlertDialog.Builder(this).setTitle("Font Style").setItems(styles) { _, i ->
            getSharedPreferences("settings", Context.MODE_PRIVATE).edit { putString("font_style", values[i]) }
            applyTextPreferences()
        }.show()
    }

    private fun showFontSizePicker() {
        val sizes = arrayOf("Small", "Normal", "Large", "Huge")
        val values = floatArrayOf(14f, 18f, 24f, 32f)
        AlertDialog.Builder(this).setTitle("Font Size").setItems(sizes) { _, i ->
            etContent.setTextSize(TypedValue.COMPLEX_UNIT_SP, values[i])
            getSharedPreferences("settings", Context.MODE_PRIVATE).edit { putFloat("font_size", values[i]) }
        }.show()
    }

    private fun showFontColorPicker() {
        val names = arrayOf("White", "Light Gray", "Yellowish", "Soft Blue")
        val colors = intArrayOf(Color.WHITE, Color.LTGRAY, "#FFF9C4".toColorInt(), "#BBDEFB".toColorInt())
        AlertDialog.Builder(this).setTitle("Font Color").setItems(names) { _, i ->
            etContent.setTextColor(colors[i])
            getSharedPreferences("settings", Context.MODE_PRIVATE).edit { putInt("font_color", colors[i]) }
        }.show()
    }

    private fun showLineSpacingPicker() {
        val names = arrayOf("Tight", "Normal", "Relaxed")
        val values = floatArrayOf(1.0f, 1.2f, 1.6f)
        AlertDialog.Builder(this).setTitle("Line Spacing").setItems(names) { _, i ->
            etContent.setLineSpacing(0f, values[i])
            getSharedPreferences("settings", Context.MODE_PRIVATE).edit { putFloat("line_spacing", values[i]) }
        }.show()
    }

    private fun showWordCountModal() {
        val text = etContent.text.toString()
        val words = if (text.isBlank()) 0 else text.trim().split("\\s+".toRegex()).size
        val charsWithSpaces = text.length
        val charsNoSpaces = text.replace("\\s".toRegex(), "").length
        val readingTime = if (words == 0) 0 else Math.max(1, words / 200)
        val stats = "Words: $words\nCharacters (no spaces): $charsNoSpaces\nCharacters (with spaces): $charsWithSpaces\nEst. Reading Time: $readingTime min"
        AlertDialog.Builder(this).setTitle("Statistics").setMessage(stats).setPositiveButton("OK", null).show()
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

    private suspend fun saveEntry() {
        val title = etTitle.text.toString().trim()
        val content = etContent.text.toString().trim()
        if (title.isEmpty() && content.isEmpty() && entryId == -1) return
        val entry = DiaryEntry(
            id = if (entryId != -1) entryId else 0,
            title = title, content = content, isFolder = false,
            parentId = parentId, timestamp = originalTimestamp ?: System.currentTimeMillis(),
            driveFileId = driveFileId
        )
        val id = database.diaryDao().insertEntry(entry)
        if (entryId == -1) entryId = id.toInt()
        val prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
        if (prefs.getBoolean("auto_sync", false)) syncToDrive(entry.copy(id = entryId))
    }

    private fun syncToDrive(entry: DiaryEntry) {
        val account = GoogleSignIn.getLastSignedInAccount(this) ?: return
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val service = getDriveService(account)
                val prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
                var parentDriveId = prefs.getString("drive_folder_id", null)
                if (entry.parentId != null) {
                    val parentEntry = database.diaryDao().getEntryById(entry.parentId)
                    if (parentEntry?.driveFileId != null) parentDriveId = parentEntry.driveFileId
                }
                if (parentDriveId == null) return@launch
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

    private fun getDriveService(account: GoogleSignInAccount): Drive {
        val credential = GoogleAccountCredential.usingOAuth2(this, Collections.singleton(DriveScopes.DRIVE_FILE)).apply { selectedAccount = account.account }
        return Drive.Builder(NetHttpTransport(), GsonFactory.getDefaultInstance(), credential).setApplicationName("Private Diary").build()
    }

    override fun onPause() {
        super.onPause()
        saveJob?.cancel()
        lifecycleScope.launch { saveEntry() }
    }
}
