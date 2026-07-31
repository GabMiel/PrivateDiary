package com.example.privatediary

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.PopupMenu
import androidx.appcompat.widget.SearchView
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInAccount
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.Scope
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.snackbar.Snackbar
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
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var database: AppDatabase
    private lateinit var adapter: DiaryAdapter
    private lateinit var mainLayout: View
    private lateinit var toolbar: MaterialToolbar
    private lateinit var emptyState: View
    private lateinit var tvMainTitle: TextView
    private var searchJob: Job? = null
    
    private var currentFolderId: Int? = null
    private val folderStack = mutableListOf<Int?>()

    private enum class SortType { AZ, ZA, MODIFIED }
    private var currentSort = SortType.MODIFIED

    private var pendingImport = true
    private var pendingFolderPicker = false

    companion object {
        var isAuthenticated = false
    }

    private val signInLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            handleSignInResult(result.data)
        } else {
            Toast.makeText(this, "Sign-in failed", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_main)

        mainLayout = findViewById(R.id.main)
        toolbar = findViewById(R.id.toolbar)
        emptyState = findViewById(R.id.empty_state)
        tvMainTitle = findViewById(R.id.tv_main_title)
        
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayShowTitleEnabled(false)

        ViewCompat.setOnApplyWindowInsetsListener(mainLayout) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.updatePadding(left = systemBars.left, right = systemBars.right, bottom = systemBars.bottom)
            toolbar.updatePadding(top = systemBars.top)
            insets
        }

        val prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
        currentSort = SortType.values()[prefs.getInt("sort_type", SortType.MODIFIED.ordinal)]

        applyAppearance()

        database = AppDatabase.getDatabase(this)
        
        adapter = DiaryAdapter(
            onEntryClick = { entry ->
                if (entry.isFolder) { navigateToFolder(entry.id, entry.title) }
                else { openEditActivity(entry.id) }
            },
            onMoreClick = { view, entry -> showItemMenu(view, entry) }
        )

        val recyclerView = findViewById<RecyclerView>(R.id.recyclerView)
        recyclerView.layoutManager = LinearLayoutManager(this)
        recyclerView.adapter = adapter

        setupSwipeToDelete(recyclerView)
        
        lifecycleScope.launch {
            if (database.diaryDao().getEntryCount() == 0) addWelcomeGuide()
            observeEntries()
        }

        findViewById<FloatingActionButton>(R.id.fab_add).setOnClickListener { showAddMenu(it) }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (folderStack.isNotEmpty()) {
                    currentFolderId = folderStack.removeAt(folderStack.size - 1)
                    updateTitle()
                    observeEntries()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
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

    private fun showBiometricPrompt() {
        val executor = ContextCompat.getMainExecutor(this)
        val biometricPrompt = BiometricPrompt(this, executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    super.onAuthenticationError(errorCode, errString)
                    if (errorCode != BiometricPrompt.ERROR_NEGATIVE_BUTTON && errorCode != BiometricPrompt.ERROR_USER_CANCELED) {
                        Toast.makeText(this@MainActivity, errString, Toast.LENGTH_SHORT).show()
                    }
                    finishAffinity()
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
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL)
            .build()

        biometricPrompt.authenticate(promptInfo)
    }

    private fun checkBiometricAvailability(): Boolean {
        val biometricManager = BiometricManager.from(this)
        return when (biometricManager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL)) {
            BiometricManager.BIOMETRIC_SUCCESS -> true
            BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE -> {
                Toast.makeText(this, R.string.biometric_error_no_hardware, Toast.LENGTH_SHORT).show()
                false
            }
            BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE -> {
                Toast.makeText(this, R.string.biometric_error_hw_unavailable, Toast.LENGTH_SHORT).show()
                false
            }
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> {
                Toast.makeText(this, R.string.biometric_error_none_enrolled, Toast.LENGTH_SHORT).show()
                false
            }
            else -> false
        }
    }

    private fun showItemMenu(view: View, entry: DiaryEntry) {
        val popup = PopupMenu(this, view)
        popup.menu.add("Rename")
        popup.menu.add("Move to Folder")
        popup.menu.add("Change Color")
        popup.menu.add("Details")
        if (!entry.isFolder) popup.menu.add("Share")
        popup.menu.add("Delete")
        
        popup.setOnMenuItemClickListener { item ->
            when (item.title) {
                "Rename" -> showRenameDialog(entry)
                "Move to Folder" -> showMoveToFolderDialog(entry)
                "Change Color" -> showColorPickerDialog(entry)
                "Details" -> showEntryDetailsDialog(entry)
                "Share" -> shareEntry(entry)
                "Delete" -> deleteEntry(entry)
            }
            true
        }
        popup.show()
    }

    private fun showColorPickerDialog(entry: DiaryEntry) {
        val dialogView = layoutInflater.inflate(R.layout.dialog_color_presets, null)
        val preview: View = dialogView.findViewById(R.id.v_color_preview)
        val btnCancel: View = dialogView.findViewById(R.id.btn_cancel)
        val btnSet: View = dialogView.findViewById(R.id.btn_set)
        val btnCustomized: View = dialogView.findViewById(R.id.btn_customized)
        val glPresets: GridLayout = dialogView.findViewById(R.id.gl_presets)

        var selectedColor = entry.color
        preview.setBackgroundColor(selectedColor)

        for (i in 0 until glPresets.childCount) {
            val frame = glPresets.getChildAt(i) as? ViewGroup
            frame?.setOnClickListener {
                val colorView = frame.getChildAt(0)
                selectedColor = (colorView.background as ColorDrawable).color
                preview.setBackgroundColor(selectedColor)
            }
        }

        val dialog = AlertDialog.Builder(this).setView(dialogView).create()

        btnCustomized.setOnClickListener {
            dialog.dismiss()
            showCustomColorDialog(entry)
        }

        btnCancel.setOnClickListener { dialog.dismiss() }
        btnSet.setOnClickListener {
            lifecycleScope.launch { database.diaryDao().insertEntry(entry.copy(color = selectedColor)) }
            dialog.dismiss()
        }
        dialog.show()
    }

    private fun showCustomColorDialog(entry: DiaryEntry) {
        val dialogView = layoutInflater.inflate(R.layout.dialog_color_customization, null)
        val preview: View = dialogView.findViewById(R.id.v_color_preview)
        val sbHue: SeekBar = dialogView.findViewById(R.id.sb_hue)
        val sbSaturation: SeekBar = dialogView.findViewById(R.id.sb_saturation)
        val sbValue: SeekBar = dialogView.findViewById(R.id.sb_value)
        val vHueBg: View = dialogView.findViewById(R.id.v_hue_bg)
        val vSatBg: View = dialogView.findViewById(R.id.v_saturation_bg)
        val vValBg: View = dialogView.findViewById(R.id.v_value_bg)
        val btnCancel: View = dialogView.findViewById(R.id.btn_cancel)
        val btnSet: View = dialogView.findViewById(R.id.btn_set)
        val btnSuggestions: View = dialogView.findViewById(R.id.btn_suggestions)

        var currentColor = entry.color
        val hsv = FloatArray(3)
        Color.colorToHSV(currentColor, hsv)

        fun updateGradients() {
            val radius = 12f
            val hueColors = intArrayOf(Color.RED, Color.YELLOW, Color.GREEN, Color.CYAN, Color.BLUE, Color.MAGENTA, Color.RED)
            vHueBg.background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, hueColors).apply { cornerRadius = radius }
            
            val satColors = intArrayOf(Color.WHITE, Color.HSVToColor(floatArrayOf(hsv[0], 1f, 1f)))
            vSatBg.background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, satColors).apply { cornerRadius = radius }
            
            val valColors = intArrayOf(Color.BLACK, Color.HSVToColor(floatArrayOf(hsv[0], 1f, 1f)))
            vValBg.background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, valColors).apply { cornerRadius = radius }
        }

        fun updateUI() {
            currentColor = Color.HSVToColor(hsv)
            preview.setBackgroundColor(currentColor)
            updateGradients()
        }

        sbHue.progress = hsv[0].toInt()
        sbSaturation.progress = (hsv[1] * 100).toInt()
        sbValue.progress = (hsv[2] * 100).toInt()
        vHueBg.post { updateUI() }

        val listener = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                if (fromUser) {
                    when (s?.id) {
                        R.id.sb_hue -> hsv[0] = p.toFloat()
                        R.id.sb_saturation -> hsv[1] = p / 100f
                        R.id.sb_value -> hsv[2] = p / 100f
                    }
                    updateUI()
                }
            }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        }
        sbHue.setOnSeekBarChangeListener(listener)
        sbSaturation.setOnSeekBarChangeListener(listener)
        sbValue.setOnSeekBarChangeListener(listener)

        val dialog = AlertDialog.Builder(this).setView(dialogView).create()
        btnSuggestions.setOnClickListener { dialog.dismiss(); showColorPickerDialog(entry) }
        btnCancel.setOnClickListener { dialog.dismiss() }
        btnSet.setOnClickListener {
            lifecycleScope.launch { database.diaryDao().insertEntry(entry.copy(color = currentColor)) }
            dialog.dismiss()
        }
        dialog.show()
    }

    private fun showRenameDialog(entry: DiaryEntry) {
        val input = EditText(this)
        input.setText(entry.title)
        input.setSelection(entry.title.length)
        val container = FrameLayout(this)
        val lp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.setMargins(48, 24, 48, 24)
        input.layoutParams = lp
        container.addView(input)

        AlertDialog.Builder(this).setTitle("Rename").setView(container)
            .setPositiveButton("Rename") { _, _ ->
                val newName = input.text.toString().trim()
                if (newName.isNotEmpty()) lifecycleScope.launch { 
                    val updated = entry.copy(title = newName)
                    database.diaryDao().insertEntry(updated)
                    val prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
                    if (prefs.getBoolean("auto_sync", false) && entry.driveFileId != null) {
                        renameOnDrive(updated)
                    }
                }
            }.setNegativeButton("Cancel", null).show()
    }

    private fun renameOnDrive(entry: DiaryEntry) {
        val account = GoogleSignIn.getLastSignedInAccount(this) ?: return
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val service = getDriveService(account)
                val metadata = File().apply { name = "${entry.title}${if (entry.isFolder) "" else ".txt"}" }
                service.files().update(entry.driveFileId, metadata).execute()
            } catch (e: Exception) { e.printStackTrace() }
        }
    }

    private fun showEntryDetailsDialog(entry: DiaryEntry) {
        val dateStr = SimpleDateFormat("MMM dd, yyyy HH:mm:ss", Locale.getDefault()).format(Date(entry.timestamp))
        val stats = if (entry.isFolder) "Type: Folder\nCreated: $dateStr"
        else "Type: File\nWords: ${if(entry.content.isBlank()) 0 else entry.content.trim().split("\\s+".toRegex()).size}\nLast Modified: $dateStr"
        AlertDialog.Builder(this).setTitle("Details").setMessage(stats).setPositiveButton("Close", null).show()
    }

    private fun shareEntry(entry: DiaryEntry) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, entry.title)
            putExtra(Intent.EXTRA_TEXT, "${entry.title}\n\n${entry.content}")
        }
        startActivity(Intent.createChooser(intent, "Share via"))
    }

    private fun deleteEntry(entry: DiaryEntry) {
        lifecycleScope.launch {
            database.diaryDao().deleteEntry(entry.id)
            val prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
            if (prefs.getBoolean("auto_sync", false) && entry.driveFileId != null) {
                deleteFromDrive(entry.driveFileId)
            }
            Snackbar.make(mainLayout, "${if(entry.isFolder) "Folder" else "Entry"} deleted", Snackbar.LENGTH_LONG)
                .setAction("UNDO") { lifecycleScope.launch { database.diaryDao().insertEntry(entry) } }.show()
        }
    }

    private fun deleteFromDrive(driveFileId: String) {
        val account = GoogleSignIn.getLastSignedInAccount(this) ?: return
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val service = getDriveService(account)
                service.files().delete(driveFileId).execute()
            } catch (e: Exception) { e.printStackTrace() }
        }
    }

    private fun showMoveToFolderDialog(entry: DiaryEntry) {
        lifecycleScope.launch {
            val folders = database.diaryDao().getAllFolders().first().filter { it.id != entry.id }
            val names = mutableListOf("Main Directory").apply { addAll(folders.map { it.title }) }
            AlertDialog.Builder(this@MainActivity).setTitle("Move to Folder").setItems(names.toTypedArray()) { _, i ->
                val newParentId = if (i == 0) null else folders[i-1].id
                lifecycleScope.launch {
                    val updatedEntry = entry.copy(parentId = newParentId)
                    database.diaryDao().insertEntry(updatedEntry)
                    val prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
                    if (prefs.getBoolean("auto_sync", false) && entry.driveFileId != null) {
                        moveOnDrive(updatedEntry)
                    }
                }
            }.show()
        }
    }

    private fun moveOnDrive(entry: DiaryEntry) {
        val account = GoogleSignIn.getLastSignedInAccount(this) ?: return
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val service = getDriveService(account)
                val file = service.files().get(entry.driveFileId).setFields("parents").execute()
                val previousParents = file.parents?.joinToString(",")
                val prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
                val rootId = prefs.getString("drive_folder_id", null)
                var newParentDriveId = if (entry.parentId == null) rootId else database.diaryDao().getEntryById(entry.parentId!!)?.driveFileId
                if (newParentDriveId != null && previousParents != null) {
                    service.files().update(entry.driveFileId, null)
                        .setAddParents(newParentDriveId).setRemoveParents(previousParents).execute()
                }
            } catch (e: Exception) { e.printStackTrace() }
        }
    }

    private fun setupSwipeToDelete(rv: RecyclerView) {
        ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(0, ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT) {
            override fun onMove(r: RecyclerView, v: RecyclerView.ViewHolder, t: RecyclerView.ViewHolder) = false
            override fun onSwiped(vh: RecyclerView.ViewHolder, d: Int) {
                val entry = adapter.currentList[vh.adapterPosition]
                deleteEntry(entry)
            }
        }).attachToRecyclerView(rv)
    }

    private fun navigateToFolder(id: Int, title: String) {
        folderStack.add(currentFolderId)
        currentFolderId = id
        updateTitle()
        observeEntries()
    }

    private fun updateTitle() {
        if (currentFolderId == null) tvMainTitle.text = getString(R.string.app_name)
        else lifecycleScope.launch { tvMainTitle.text = database.diaryDao().getEntryById(currentFolderId!!)?.title ?: getString(R.string.app_name) }
    }

    private fun openEditActivity(id: Int?) {
        val intent = Intent(this, EditEntryActivity::class.java).apply {
            putExtra("ENTRY_ID", id ?: -1)
            currentFolderId?.let { putExtra("PARENT_ID", it) }
        }
        startActivity(intent)
    }

    private fun observeEntries(query: String = "") {
        searchJob?.cancel()
        searchJob = lifecycleScope.launch {
            val flow = if (query.isEmpty()) {
                when (currentSort) {
                    SortType.AZ -> database.diaryDao().getEntriesInFolderSortAZ(currentFolderId)
                    SortType.ZA -> database.diaryDao().getEntriesInFolderSortZA(currentFolderId)
                    SortType.MODIFIED -> database.diaryDao().getEntriesInFolderSortModified(currentFolderId)
                }
            } else database.diaryDao().searchEntries(query)
            flow.collectLatest { entries ->
                emptyState.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE
                adapter.submitList(entries)
            }
        }
    }

    private suspend fun addWelcomeGuide() {
        database.diaryDao().insertEntry(DiaryEntry(title = "📖 Welcome", content = "Start writing your private thoughts here!", isFolder = false))
    }

    private fun showAddMenu(view: View) {
        val popup = PopupMenu(this, view)
        popup.menu.add("New Folder"); popup.menu.add("New File")
        popup.setOnMenuItemClickListener {
            if (it.title == "New Folder") showCreateFolderDialog() else openEditActivity(null)
            true
        }
        popup.show()
    }

    private fun showCreateFolderDialog() {
        val input = EditText(this)
        val container = FrameLayout(this)
        val lp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.setMargins(48, 24, 48, 24)
        input.layoutParams = lp
        container.addView(input)
        AlertDialog.Builder(this).setTitle("New Folder").setView(container)
            .setPositiveButton("Create") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) lifecycleScope.launch { database.diaryDao().insertEntry(DiaryEntry(title = name, content = "", isFolder = true, parentId = currentFolderId)) }
            }.setNegativeButton("Cancel", null).show()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.main_menu, menu)
        (menu.findItem(R.id.action_search).actionView as SearchView).apply {
            queryHint = "Search..."
            setOnQueryTextListener(object : SearchView.OnQueryTextListener {
                override fun onQueryTextSubmit(q: String?) = false
                override fun onQueryTextChange(q: String?): Boolean { observeEntries(q ?: ""); return true }
            })
        }
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        val prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
        
        menu.findItem(R.id.action_auto_sync)?.isChecked = prefs.getBoolean("auto_sync", false)
        menu.findItem(R.id.action_biometric_lock)?.isChecked = prefs.getBoolean("biometric_lock", false)

        menu.findItem(R.id.sort_az)?.isChecked = currentSort == SortType.AZ
        menu.findItem(R.id.sort_za)?.isChecked = currentSort == SortType.ZA
        menu.findItem(R.id.sort_modified)?.isChecked = currentSort == SortType.MODIFIED
        
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.sort_az -> { updateSort(SortType.AZ); true }
            R.id.sort_za -> { updateSort(SortType.ZA); true }
            R.id.sort_modified -> { updateSort(SortType.MODIFIED); true }
            R.id.action_appearance -> { showAppearanceDialog(); true }
            R.id.action_auto_sync -> { 
                val prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
                val newState = !item.isChecked
                item.isChecked = newState
                prefs.edit().putBoolean("auto_sync", newState).apply()
                if (newState && GoogleSignIn.getLastSignedInAccount(this) == null) requestGoogleSignIn(isImport = false)
                Toast.makeText(this, if (newState) "Auto-sync enabled" else "Auto-sync disabled", Toast.LENGTH_SHORT).show()
                true 
            }
            R.id.action_sync -> { showSyncOptionsDialog(); true }
            R.id.action_biometric_lock -> {
                val prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
                if (checkBiometricAvailability()) {
                    val newState = !item.isChecked
                    item.isChecked = newState
                    prefs.edit().putBoolean("biometric_lock", newState).apply()
                    Toast.makeText(this, if (newState) "Biometric lock enabled" else "Biometric lock disabled", Toast.LENGTH_SHORT).show()
                }
                true
            }
            R.id.action_terms -> { startActivity(Intent(this, TermsActivity::class.java)); true }
            R.id.action_privacy -> { startActivity(Intent(this, PrivacyPolicyActivity::class.java)); true }
            R.id.action_help -> { startActivity(Intent(this, FaqActivity::class.java)); true }
            R.id.action_about -> { startActivity(Intent(this, AboutActivity::class.java)); true }
            else -> super.onOptionsItemSelected(item)
        }
    }

    private fun showSyncOptionsDialog() {
        val prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
        val folderId = prefs.getString("drive_folder_id", null)
        val options = if (folderId != null) arrayOf("Sync to current linked folder", "Choose another folder")
                      else arrayOf("Choose folder to sync")
        AlertDialog.Builder(this).setTitle("Sync to Drive").setItems(options) { _, which ->
            if (folderId != null && which == 0) requestGoogleSignIn(isImport = false)
            else requestGoogleSignInForFolderPicker()
        }.show()
    }

    private fun requestGoogleSignIn(isImport: Boolean) {
        pendingImport = isImport
        pendingFolderPicker = false
        val gso = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestEmail().requestScopes(Scope(DriveScopes.DRIVE_FILE)).build()
        signInLauncher.launch(GoogleSignIn.getClient(this, gso).signInIntent)
    }

    private fun requestGoogleSignInForFolderPicker() {
        pendingFolderPicker = true
        val gso = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestEmail().requestScopes(Scope(DriveScopes.DRIVE_FILE), Scope(DriveScopes.DRIVE_METADATA_READONLY)).build()
        signInLauncher.launch(GoogleSignIn.getClient(this, gso).signInIntent)
    }

    private fun handleSignInResult(data: Intent?) {
        GoogleSignIn.getSignedInAccountFromIntent(data).addOnSuccessListener { account ->
            if (pendingFolderPicker) showDriveFolderPicker(account)
            else if (pendingImport) importNotesFromDrive(account)
            else exportNotesToDrive(account)
        }
    }

    private fun showDriveFolderPicker(account: GoogleSignInAccount) {
        lifecycleScope.launch(Dispatchers.IO) { browseDriveFolders(getDriveService(account), "root", "My Drive") }
    }

    private suspend fun browseDriveFolders(service: Drive, parentId: String, folderName: String) {
        val folders = service.files().list()
            .setQ("'$parentId' in parents and mimeType = 'application/vnd.google-apps.folder' and trashed = false")
            .setFields("files(id, name)").execute().files ?: emptyList()
        withContext(Dispatchers.Main) {
            val names = folders.map { it.name }.toTypedArray()
            AlertDialog.Builder(this@MainActivity).setTitle("Folder: $folderName")
                .setItems(names) { _, i -> lifecycleScope.launch(Dispatchers.IO) { browseDriveFolders(service, folders[i].id, folders[i].name) } }
                .setPositiveButton("Select this folder") { _, _ ->
                    getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putString("drive_folder_id", parentId).apply()
                    lifecycleScope.launch {
                        database.diaryDao().clearAllDriveIds()
                        exportNotesToDrive(GoogleSignIn.getLastSignedInAccount(this@MainActivity)!!)
                    }
                }
                .setNeutralButton("New Folder") { _, _ -> showCreateDriveFolderDialog(service, parentId, folderName) }
                .setNegativeButton("Cancel", null).show()
        }
    }

    private fun showCreateDriveFolderDialog(service: Drive, parentId: String, currentName: String) {
        val input = EditText(this)
        AlertDialog.Builder(this).setTitle("New Drive Folder").setView(input)
            .setPositiveButton("Create") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) lifecycleScope.launch(Dispatchers.IO) {
                    val folder = service.files().create(File().apply { this.name = name; mimeType = "application/vnd.google-apps.folder"; parents = listOf(parentId) }).execute()
                    browseDriveFolders(service, folder.id, folder.name)
                }
            }.setNegativeButton("Back") { _, _ -> lifecycleScope.launch(Dispatchers.IO) { browseDriveFolders(service, parentId, currentName) } }.show()
    }

    private fun updateSort(type: SortType) {
        currentSort = type
        getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putInt("sort_type", type.ordinal).apply()
        observeEntries()
    }

    private fun showAppearanceDialog() {
        val dialogView = layoutInflater.inflate(R.layout.dialog_appearance, null)
        val container = dialogView.findViewById<LinearLayout>(R.id.ll_options_container)
        val prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
        val currentType = prefs.getInt("appearance_type", 0)

        val options = listOf(
            Triple(getString(R.string.appearance_default), R.color.dark_grayish, 0),
            Triple(getString(R.string.appearance_white), R.color.background_light, 1),
            Triple(getString(R.string.appearance_black), R.color.black, 2)
        )

        val dialog = AlertDialog.Builder(this).setView(dialogView).create()

        options.forEach { (name, colorRes, type) ->
            val itemView = layoutInflater.inflate(R.layout.item_appearance, container, false)
            itemView.findViewById<TextView>(R.id.tv_name).text = name
            itemView.findViewById<View>(R.id.v_color_preview).setBackgroundColor(ContextCompat.getColor(this, colorRes))
            
            val ivCheck = itemView.findViewById<ImageView>(R.id.iv_check)
            ivCheck.visibility = if (currentType == type) View.VISIBLE else View.GONE
            
            itemView.setOnClickListener {
                prefs.edit().putInt("appearance_type", type).apply()
                applyAppearance()
                dialog.dismiss()
            }
            container.addView(itemView)
        }
        dialog.show()
    }

    private fun applyAppearance() {
        val prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
        val type = prefs.getInt("appearance_type", 0)
        
        val (bgColor, toolbarColor, textColor, textSecondary) = when (type) {
            1 -> arrayOf(R.color.background_light, R.color.toolbar_white, Color.BLACK, Color.GRAY)
            2 -> arrayOf(R.color.black, R.color.toolbar_black, Color.WHITE, Color.DKGRAY)
            else -> arrayOf(R.color.dark_grayish, R.color.toolbar_default, Color.WHITE, R.color.light_gray)
        }

        mainLayout.setBackgroundColor(ContextCompat.getColor(this, bgColor as Int))
        toolbar.setBackgroundColor(ContextCompat.getColor(this, toolbarColor as Int))
        tvMainTitle.setTextColor(textColor as Int)
        
        toolbar.overflowIcon?.setTint(textColor)
        
        findViewById<TextView>(R.id.tv_empty_title).setTextColor(textSecondary as Int)
        findViewById<TextView>(R.id.tv_empty_subtitle).setTextColor(textSecondary)
    }

    private fun getDriveService(account: GoogleSignInAccount): Drive {
        val credential = GoogleAccountCredential.usingOAuth2(this, Collections.singleton(DriveScopes.DRIVE_FILE)).apply { selectedAccount = account.account }
        return Drive.Builder(NetHttpTransport(), GsonFactory.getDefaultInstance(), credential).setApplicationName("Private Diary").build()
    }

    private fun exportNotesToDrive(account: GoogleSignInAccount) {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val service = getDriveService(account)
                val prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
                var rootId = prefs.getString("drive_folder_id", null) ?: run {
                    val id = service.files().list().setQ("name = 'Private Diary' and mimeType = 'application/vnd.google-apps.folder' and trashed = false").execute().files.firstOrNull()?.id
                        ?: service.files().create(File().apply { name = "Private Diary"; mimeType = "application/vnd.google-apps.folder" }).setFields("id").execute().id
                    prefs.edit().putString("drive_folder_id", id).apply()
                    id
                }
                
                val mediaFolderId = getOrCreateMediaFolder(service, rootId)
                val allEntries = database.diaryDao().getAllEntriesList()
                val folderMap = mutableMapOf<Int?, String>().apply { put(null, rootId!!) }
                
                allEntries.sortedByDescending { it.isFolder }.forEach { entry ->
                    val parentDriveId = folderMap[entry.parentId] ?: rootId
                    var driveId = entry.driveFileId ?: service.files().list().setQ("name = '${entry.title}${if (entry.isFolder) "" else ".txt"}' and '$parentDriveId' in parents and trashed = false").execute().files.firstOrNull()?.id
                    if (entry.isFolder) {
                        if (driveId == null) driveId = service.files().create(File().apply { name = entry.title; mimeType = "application/vnd.google-apps.folder"; parents = listOf(parentDriveId) }).setFields("id").execute().id
                        folderMap[entry.id] = driveId!!
                    } else {
                        syncImagesInContent(service, entry.content, mediaFolderId)
                        val content = ByteArrayContent.fromString("text/plain", entry.content)
                        if (driveId == null) driveId = service.files().create(File().apply { name = "${entry.title}.txt"; parents = listOf(parentDriveId) }, content).setFields("id").execute().id
                        else service.files().update(driveId, null, content).execute()
                    }
                    if (driveId != entry.driveFileId) database.diaryDao().insertEntry(entry.copy(driveFileId = driveId))
                }
                withContext(Dispatchers.Main) { Toast.makeText(this@MainActivity, "Sync successful", Toast.LENGTH_SHORT).show() }
            } catch (e: Exception) { withContext(Dispatchers.Main) { Toast.makeText(this@MainActivity, "Sync failed: ${e.message}", Toast.LENGTH_LONG).show() } }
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

    private fun importNotesFromDrive(account: GoogleSignInAccount) {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val service = getDriveService(account)
                val prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
                val rootId = prefs.getString("drive_folder_id", null) ?: service.files().list().setQ("name = 'Private Diary' and mimeType = 'application/vnd.google-apps.folder' and trashed = false").execute().files.firstOrNull()?.id ?: "root"
                val mediaFolderId = getOrCreateMediaFolder(service, rootId)
                importFolderRecursive(service, rootId, null, mediaFolderId)
                withContext(Dispatchers.Main) { Toast.makeText(this@MainActivity, "Import completed", Toast.LENGTH_SHORT).show() }
            } catch (e: Exception) { withContext(Dispatchers.Main) { Toast.makeText(this@MainActivity, "Import failed: ${e.message}", Toast.LENGTH_LONG).show() } }
        }
    }

    private suspend fun importFolderRecursive(service: Drive, driveId: String, localParentId: Int?, mediaFolderId: String) {
        service.files().list().setQ("'$driveId' in parents and trashed = false").setFields("files(id, name, mimeType)").execute().files?.forEach { file ->
            if (file.mimeType == "application/vnd.google-apps.folder") {
                if (file.name == ".media") return@forEach
                val localId = database.diaryDao().getAllEntriesList().find { it.driveFileId == file.id }?.id ?: database.diaryDao().insertEntry(DiaryEntry(title = file.name, content = "", isFolder = true, parentId = localParentId, driveFileId = file.id)).toInt()
                importFolderRecursive(service, file.id, localId, mediaFolderId)
            } else if (file.mimeType == "text/plain" || file.name.endsWith(".txt")) {
                val content = service.files().get(file.id).executeMediaAsInputStream().bufferedReader().use { it.readText() }
                downloadImagesInContent(service, content, mediaFolderId)
                val title = file.name.removeSuffix(".txt")
                val existing = database.diaryDao().getAllEntriesList().find { it.driveFileId == file.id }
                if (existing != null) database.diaryDao().insertEntry(existing.copy(title = title, content = content, parentId = localParentId))
                else database.diaryDao().insertEntry(DiaryEntry(title = title, content = content, isFolder = false, parentId = localParentId, driveFileId = file.id))
            }
        }
    }

    private fun downloadImagesInContent(service: Drive, content: String, mediaFolderId: String) {
        "!\\[Image\\]\\((.*?)\\)".toRegex().findAll(content).forEach { match ->
            val localPath = match.groups[1]?.value ?: return@forEach
            val file = java.io.File(localPath)
            if (!file.exists()) {
                val q = "name = '${file.name}' and '$mediaFolderId' in parents and trashed = false"
                service.files().list().setQ(q).setFields("files(id)").execute().files.firstOrNull()?.let { driveFile ->
                    file.parentFile?.mkdirs()
                    FileOutputStream(file).use { service.files().get(driveFile.id).executeMediaAndDownloadTo(it) }
                }
            }
        }
    }
}
