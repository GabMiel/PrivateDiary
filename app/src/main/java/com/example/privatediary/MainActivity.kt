package com.example.privatediary

import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.PopupMenu
import androidx.appcompat.widget.SearchView
import androidx.appcompat.widget.SwitchCompat
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInAccount
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.Scope
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.snackbar.Snackbar
import com.google.api.services.drive.Drive
import com.google.api.services.drive.DriveScopes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : androidx.appcompat.app.AppCompatActivity() {

    private lateinit var database: AppDatabase
    private lateinit var adapter: DiaryAdapter
    private lateinit var mainLayout: View
    private lateinit var toolbar: MaterialToolbar
    private lateinit var emptyState: View
    private lateinit var tvMainTitle: TextView
    private lateinit var ivDropdownArrow: ImageView
    private lateinit var layoutTitle: LinearLayout
    private lateinit var driveManager: DriveManager
    private lateinit var entryManager: EntryManager
    private var searchJob: Job? = null
    
    private var currentFolderId: Int? = null
    private val folderStack = mutableListOf<Pair<Int?, String>>() // ID to Title

    private enum class SortType { AZ, ZA, MODIFIED }
    private var currentSort = SortType.MODIFIED

    private var pendingImport = false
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

        driveManager = DriveManager(this)
        database = AppDatabase.getDatabase(this)
        entryManager = EntryManager(this, database, driveManager)

        mainLayout = findViewById(R.id.main)
        toolbar = findViewById(R.id.toolbar)
        emptyState = findViewById(R.id.empty_state)
        tvMainTitle = findViewById(R.id.tv_main_title)
        ivDropdownArrow = findViewById(R.id.iv_dropdown_arrow)
        layoutTitle = findViewById(R.id.layout_title)
        
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayShowTitleEnabled(false)

        ViewCompat.setOnApplyWindowInsetsListener(mainLayout) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.updatePadding(left = systemBars.left, right = systemBars.right, bottom = systemBars.bottom)
            toolbar.updatePadding(top = systemBars.top)
            insets
        }

        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        currentSort = SortType.entries[prefs.getInt("sort_type", SortType.MODIFIED.ordinal)]

        adapter = DiaryAdapter(
            onEntryClick = { entry ->
                if (entry.isFolder) { navigateToFolder(entry.id) }
                else { openEditActivity(entry.id) }
            },
            onMoreClick = { view, entry -> showItemMenu(view, entry) }
        )

        applyAppearance()

        val recyclerView = findViewById<RecyclerView>(R.id.recyclerView)
        recyclerView.layoutManager = LinearLayoutManager(this)
        recyclerView.adapter = adapter

        setupSwipeToDelete(recyclerView)
        
        lifecycleScope.launch {
            if (database.diaryDao().getEntryCount() == 0) addWelcomeGuide()
            observeEntries()
        }

        findViewById<FloatingActionButton>(R.id.fab_add).setOnClickListener { showAddMenu(it) }

        layoutTitle.setOnClickListener { if (folderStack.isNotEmpty()) showBreadcrumbMenu(it) }
        toolbar.setNavigationOnClickListener { onBackPressedDispatcher.onBackPressed() }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (folderStack.isNotEmpty()) {
                    val last = folderStack.removeAt(folderStack.size - 1)
                    currentFolderId = last.first
                    updateTitle()
                    observeEntries()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
    }

    private fun setupSwipeToDelete(recyclerView: RecyclerView) {
        val swipeHandler = object : ItemTouchHelper.SimpleCallback(0, ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT) {
            override fun onMove(rv: RecyclerView, vh: RecyclerView.ViewHolder, t: RecyclerView.ViewHolder): Boolean = false
            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                val position = viewHolder.adapterPosition
                if (position != RecyclerView.NO_POSITION) {
                    val entry = adapter.currentList[position]
                    deleteEntry(entry)
                }
            }
        }
        ItemTouchHelper(swipeHandler).attachToRecyclerView(recyclerView)
    }

    private fun showBreadcrumbMenu(view: View) {
        if (folderStack.isEmpty()) return
        val popup = PopupMenu(this, view)
        
        folderStack.forEachIndexed { index, pair ->
            popup.menu.add(Menu.NONE, index, index, pair.second)
        }
        
        popup.setOnMenuItemClickListener { item ->
            val targetIndex = item.itemId
            val targetId = folderStack[targetIndex].first
            val newStack = folderStack.take(targetIndex).toMutableList()
            folderStack.clear()
            folderStack.addAll(newStack)
            currentFolderId = targetId
            updateTitle()
            observeEntries()
            true
        }
        popup.show()
    }

    override fun onResume() {
        super.onResume()
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        if (prefs.getBoolean("biometric_lock", false) && !isAuthenticated) {
            mainLayout.visibility = View.GONE
            showBiometricPrompt()
        } else {
            mainLayout.visibility = View.VISIBLE
        }
        invalidateOptionsMenu()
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

                override fun onAuthenticationFailed() {}
            })

        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle(getString(R.string.biometric_prompt_title))
            .setSubtitle(getString(R.string.biometric_prompt_subtitle))
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL)
            .build()

        biometricPrompt.authenticate(promptInfo)
    }

    private fun checkBiometricAvailability(): Boolean {
        val biometricManager = BiometricManager.from(this)
        return when (biometricManager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL)) {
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
        popup.menu.add("Move to...")
        popup.menu.add("Change Color")
        popup.menu.add("Details")
        if (!entry.isFolder) popup.menu.add("Share")
        popup.menu.add("Delete")
        
        popup.setOnMenuItemClickListener { item ->
            when (item.title) {
                "Rename" -> showRenameDialog(entry)
                "Move to..." -> showMoveToFolderPicker(entry)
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
        val btnCancel: TextView = dialogView.findViewById(R.id.btn_cancel)
        val btnSet: TextView = dialogView.findViewById(R.id.btn_set)
        val btnCustomized: TextView = dialogView.findViewById(R.id.btn_customized)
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
            lifecycleScope.launch { entryManager.updateColor(entry, selectedColor) }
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
        val btnCancel: TextView = dialogView.findViewById(R.id.btn_cancel)
        val btnSet: TextView = dialogView.findViewById(R.id.btn_set)
        val btnSuggestions: TextView = dialogView.findViewById(R.id.btn_suggestions)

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
            lifecycleScope.launch { entryManager.updateColor(entry, currentColor) }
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
                if (newName.isNotEmpty()) lifecycleScope.launch { entryManager.renameEntry(entry, newName) }
            }.setNegativeButton("Cancel", null).show()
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
            entryManager.deleteEntry(entry)
            Snackbar.make(mainLayout, "${if(entry.isFolder) "Folder" else "Entry"} deleted", Snackbar.LENGTH_LONG)
                .setAction(getString(R.string.undo_label)) { lifecycleScope.launch { database.diaryDao().insertEntry(entry) } }.show()
        }
    }

    private fun showMoveToFolderPicker(entryToMove: DiaryEntry) {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_folder_picker, null)
        val rvFolders = dialogView.findViewById<RecyclerView>(R.id.rv_folders)
        val tvCurrentPath = dialogView.findViewById<TextView>(R.id.tv_current_path)
        val btnCancel = dialogView.findViewById<Button>(R.id.btn_cancel)
        val btnMove = dialogView.findViewById<Button>(R.id.btn_move)
        
        var pickerCurrentParentId: Int? = null
        val pickerFolderStack = mutableListOf<Pair<Int?, String>>()

        val dialog = AlertDialog.Builder(this).setView(dialogView).create()

        val pickerAdapter = FolderPickerAdapter { clickedFolder ->
            if (clickedFolder == null) { // Go up
                if (pickerFolderStack.isNotEmpty()) {
                    pickerFolderStack.removeAt(pickerFolderStack.size - 1)
                    pickerCurrentParentId = if (pickerFolderStack.isEmpty()) null else pickerFolderStack.last().first
                    updatePickerList(pickerCurrentParentId, rvFolders, tvCurrentPath, pickerFolderStack, entryToMove)
                }
            } else { // Go in
                pickerFolderStack.add(clickedFolder.id to clickedFolder.title)
                pickerCurrentParentId = clickedFolder.id
                updatePickerList(pickerCurrentParentId, rvFolders, tvCurrentPath, pickerFolderStack, entryToMove)
            }
        }

        rvFolders.layoutManager = LinearLayoutManager(this)
        rvFolders.adapter = pickerAdapter

        updatePickerList(pickerCurrentParentId, rvFolders, tvCurrentPath, pickerFolderStack, entryToMove)

        btnCancel.setOnClickListener { dialog.dismiss() }
        btnMove.setOnClickListener {
            lifecycleScope.launch {
                entryManager.moveEntry(entryToMove, pickerCurrentParentId)
                dialog.dismiss()
            }
        }

        dialog.show()
    }

    private fun updatePickerList(parentId: Int?, rv: RecyclerView, tvPath: TextView, stack: List<Pair<Int?, String>>, entryToMove: DiaryEntry) {
        val path = if (stack.isEmpty()) "/" else "/" + stack.joinToString("/") { it.second }
        tvPath.text = path

        lifecycleScope.launch {
            val foldersInCurrent = database.diaryDao().getFoldersByParent(parentId, entryToMove.id)
            
            val listToShow = mutableListOf<DiaryEntry>()
            if (parentId != null) {
                listToShow.add(DiaryEntry(id = -1, title = "..", content = "", isFolder = true))
            }
            listToShow.addAll(foldersInCurrent)
            (rv.adapter as FolderPickerAdapter).submitList(listToShow)
        }
    }

    private class FolderPickerAdapter(private val onFolderClick: (DiaryEntry?) -> Unit) : ListAdapter<DiaryEntry, FolderPickerAdapter.ViewHolder>(DiffCallback()) {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.item_folder_picker, parent, false)
            return ViewHolder(view)
        }
        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val item = getItem(position)
            holder.text.text = item.title
            val defaultColor = ContextCompat.getColor(holder.itemView.context, R.color.teal_picker)
            val iconColor = if (item.id < 0 || item.color == Color.WHITE || item.color == 0) defaultColor else item.color
            holder.icon.setColorFilter(iconColor)
            holder.icon.setImageResource(R.drawable.ic_folder)
            holder.itemView.setOnClickListener { if (item.id == -1) onFolderClick(null) else onFolderClick(item) }
        }
        class ViewHolder(view: View) : RecyclerView.ViewHolder(view) { 
            val text: TextView = view.findViewById(R.id.tv_folder_name)
            val icon: ImageView = view.findViewById(R.id.iv_folder_icon)
        }
    }

    private class DiffCallback : DiffUtil.ItemCallback<DiaryEntry>() {
        override fun areItemsTheSame(oldItem: DiaryEntry, newItem: DiaryEntry) = oldItem.id == newItem.id
        override fun areContentsTheSame(oldItem: DiaryEntry, newItem: DiaryEntry) = oldItem == newItem
    }

    private fun navigateToFolder(id: Int) {
        val currentTitle = if (currentFolderId == null) getString(R.string.root_folder_name) else tvMainTitle.text.toString()
        folderStack.add(currentFolderId to currentTitle)
        currentFolderId = id
        updateTitle()
        observeEntries()
    }

    private fun updateTitle() {
        if (currentFolderId == null) {
            tvMainTitle.text = getString(R.string.app_name)
            toolbar.navigationIcon = null
            ivDropdownArrow.visibility = View.GONE
            layoutTitle.isClickable = false
        } else {
            lifecycleScope.launch { 
                val entry = database.diaryDao().getEntryById(currentFolderId!!)
                tvMainTitle.text = entry?.title ?: getString(R.string.app_name)
                toolbar.navigationIcon = null
                ivDropdownArrow.visibility = View.VISIBLE
                layoutTitle.isClickable = true
                applyAppearance() // Re-apply to tint the new arrow
            }
        }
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
        val welcomeContent = """
            # Private Diary Formatting Guide

            Welcome to your private diary! This app supports basic text formatting using a simple syntax.

            ## Text Styles
            - **Bold**: Wrap your text with double asterisks. Example: `**this is bold**`
            - *Italic*: Wrap your text with single asterisks or underscores. Example: `*this is italic*` or `_this is also italic_`
            - ~~Strikethrough**: Wrap your text with double tildes. Example: `~~strikethrough~~`

            ## Lists
            - Use `-` or `*` for bullet points.
            - Use `1.` for numbered lists.

            ## Tips
            - **Appearance**: Customize your experience with three themes: **Default** (Grey), **White**, and **Black**. Access these in Settings > Appearance.
            - **Sorting**: Keep your notes organized using the **Sort** menu. Choose one option at a time (A-Z, Z-A, or Last Modified) to reorder your entries.
            - **Sync**: To import your notes from Google Drive, click the **Cloud Icon** in the top right corner.
            - **Folders**: Use **Folders** to categorize your thoughts and **Files** for your daily entries.
            - **Security**: Enable Biometric Lock in settings to keep your diary private.
        """.trimIndent()
        database.diaryDao().insertEntry(DiaryEntry(title = "📖 Welcome", content = welcomeContent, isFolder = false))
    }

    private fun showAddMenu(view: View) {
        val popup = PopupMenu(this, view)
        popup.menu.add(getString(R.string.new_folder)); popup.menu.add(getString(R.string.new_file))
        popup.setOnMenuItemClickListener {
            if (it.title == getString(R.string.new_folder)) showCreateFolderDialog() else openEditActivity(null)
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
        AlertDialog.Builder(this).setTitle(getString(R.string.new_folder)).setView(container)
            .setPositiveButton(getString(R.string.create)) { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) lifecycleScope.launch { database.diaryDao().insertEntry(DiaryEntry(title = name, content = "", isFolder = true, parentId = currentFolderId)) }
            }.setNegativeButton(getString(R.string.cancel), null).show()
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
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        menu.findItem(R.id.sort_az)?.isChecked = currentSort == SortType.AZ
        menu.findItem(R.id.sort_za)?.isChecked = currentSort == SortType.ZA
        menu.findItem(R.id.sort_modified)?.isChecked = currentSort == SortType.MODIFIED
        
        // Hide/Show Journey menu based on streak toggle
        menu.findItem(R.id.action_journey)?.isVisible = prefs.getBoolean("reminders_enabled", false)
        
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.sort_az -> { updateSort(SortType.AZ); true }
            R.id.sort_za -> { updateSort(SortType.ZA); true }
            R.id.sort_modified -> { updateSort(SortType.MODIFIED); true }
            R.id.action_sync_cloud -> { showSyncOptionsDialog(); true }
            R.id.action_settings -> { showSettingsDialog(); true }
            R.id.action_help -> { startActivity(Intent(this, FaqActivity::class.java)); true }
            R.id.action_journey -> { startActivity(Intent(this, JourneyActivity::class.java)); true }
            else -> super.onOptionsItemSelected(item)
        }
    }

    private fun showSettingsDialog() {
        val dialogView = layoutInflater.inflate(R.layout.dialog_settings, null)
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        
        val swBiometric: SwitchCompat = dialogView.findViewById(R.id.sw_biometric)
        val swAutoSync: SwitchCompat = dialogView.findViewById(R.id.sw_auto_sync)
        val swSpellChecker: SwitchCompat = dialogView.findViewById(R.id.sw_spell_checker)
        val swReminders: SwitchCompat = dialogView.findViewById(R.id.sw_reminders)
        
        swBiometric.isChecked = prefs.getBoolean("biometric_lock", false)
        swAutoSync.isChecked = prefs.getBoolean("auto_sync", false)
        swSpellChecker.isChecked = prefs.getBoolean("spell_checker", true)
        swReminders.isChecked = prefs.getBoolean("reminders_enabled", false)
        
        val dialog = android.app.Dialog(this, android.R.style.Theme_DeviceDefault_NoActionBar_Fullscreen)
        dialog.setContentView(dialogView)
        dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)

        ViewCompat.setOnApplyWindowInsetsListener(dialogView) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            dialogView.findViewById<View>(R.id.settings_toolbar).updatePadding(top = systemBars.top)
            insets
        }

        val appearanceType = prefs.getInt("appearance_type", 0)
        val (bgColor, textColor, accentColor) = when (appearanceType) {
            1 -> Triple(ContextCompat.getColor(this, R.color.background_light), Color.BLACK, ContextCompat.getColor(this, R.color.accent_blue))
            2 -> Triple(Color.BLACK, Color.WHITE, ContextCompat.getColor(this, R.color.accent_blue))
            else -> Triple(ContextCompat.getColor(this, R.color.dark_grayish), Color.WHITE, ContextCompat.getColor(this, R.color.accent_blue))
        }

        dialogView.setBackgroundColor(bgColor)
        
        fun colorAllTextViews(view: View) {
            if (view is TextView && view !is Button) {
                if (view.id != R.id.settings_general && view.id != R.id.action_sync && view.id != R.id.settings_legal_info) {
                    view.setTextColor(textColor)
                }
            }
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) colorAllTextViews(view.getChildAt(i))
            }
        }
        colorAllTextViews(dialogView)
        
        listOf(R.id.settings_general, R.id.action_sync, R.id.settings_legal_info).forEach { id ->
            dialogView.findViewById<TextView>(id)?.setTextColor(accentColor)
        }
        
        dialogView.findViewById<TextView>(R.id.tv_settings_title)?.setTextColor(textColor)
        dialogView.findViewById<ImageButton>(R.id.btn_back_settings)?.setColorFilter(textColor)
        
        dialogView.findViewById<View>(R.id.setting_appearance).setOnClickListener {
            dialog.dismiss()
            showAppearanceDialog { showSettingsDialog() }
        }
        
        dialogView.findViewById<View>(R.id.setting_biometric).setOnClickListener {
            if (checkBiometricAvailability()) {
                val newState = !swBiometric.isChecked
                swBiometric.isChecked = newState
                prefs.edit { putBoolean("biometric_lock", newState) }
                Toast.makeText(this, if (newState) "Biometric lock enabled" else "Biometric lock disabled", Toast.LENGTH_SHORT).show()
            }
        }

        dialogView.findViewById<View>(R.id.setting_spell_checker).setOnClickListener {
            val newState = !swSpellChecker.isChecked
            swSpellChecker.isChecked = newState
            prefs.edit { putBoolean("spell_checker", newState) }
            Toast.makeText(this, if (newState) "Spell checker enabled" else "Spell checker disabled", Toast.LENGTH_SHORT).show()
        }

        dialogView.findViewById<View>(R.id.setting_reminders).setOnClickListener {
            val newState = !swReminders.isChecked
            swReminders.isChecked = newState
            prefs.edit { putBoolean("reminders_enabled", newState) }
            invalidateOptionsMenu()
            Toast.makeText(this, if (newState) "Streak tracking enabled" else "Streak tracking disabled", Toast.LENGTH_SHORT).show()
        }
        
        dialogView.findViewById<View>(R.id.setting_auto_sync).setOnClickListener {
            val newState = !swAutoSync.isChecked
            swAutoSync.isChecked = newState
            prefs.edit { putBoolean("auto_sync", newState) }
            if (newState && GoogleSignIn.getLastSignedInAccount(this) == null) requestGoogleSignIn()
            Toast.makeText(this, if (newState) "Auto-sync enabled" else "Auto-sync disabled", Toast.LENGTH_SHORT).show()
        }
        
        dialogView.findViewById<View>(R.id.setting_sync_now).setOnClickListener {
            showSyncOptionsDialog()
        }
        
        dialogView.findViewById<View>(R.id.setting_terms).setOnClickListener {
            startActivity(Intent(this, TermsActivity::class.java))
        }
        
        dialogView.findViewById<View>(R.id.setting_privacy).setOnClickListener {
            startActivity(Intent(this, PrivacyPolicyActivity::class.java))
        }
        
        dialogView.findViewById<View>(R.id.setting_about).setOnClickListener {
            startActivity(Intent(this, AboutActivity::class.java))
        }
        
        dialogView.findViewById<View>(R.id.btn_back_settings).setOnClickListener {
            dialog.dismiss()
        }

        dialog.show()
    }

    private fun showAppearanceDialog(onBack: () -> Unit) {
        val dialogView = layoutInflater.inflate(R.layout.dialog_appearance, null)
        val container = dialogView.findViewById<LinearLayout>(R.id.ll_options_container)
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        
        val dialog = android.app.Dialog(this, android.R.style.Theme_DeviceDefault_NoActionBar_Fullscreen)
        dialog.setContentView(dialogView)
        dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)

        fun updateDialogAppearance() {
            val type = prefs.getInt("appearance_type", 0)
            val (bgColor, toolbarColor, textColor) = when (type) {
                1 -> Triple(ContextCompat.getColor(this, R.color.background_light), ContextCompat.getColor(this, R.color.toolbar_white), Color.BLACK)
                2 -> Triple(Color.BLACK, Color.BLACK, Color.WHITE)
                else -> Triple(ContextCompat.getColor(this, R.color.dark_grayish), ContextCompat.getColor(this, R.color.toolbar_default), Color.WHITE)
            }
            dialogView.setBackgroundColor(bgColor)
            dialogView.findViewById<TextView>(R.id.tv_appearance_title)?.setTextColor(textColor)
            dialogView.findViewById<ImageButton>(R.id.btn_back_appearance)?.setColorFilter(textColor)
            
            container.removeAllViews()
            val options = listOf(
                Triple(getString(R.string.appearance_default), R.color.dark_grayish, 0),
                Triple(getString(R.string.appearance_white), R.color.background_light, 1),
                Triple(getString(R.string.appearance_black), R.color.black, 2)
            )

            options.forEach { (name, colorRes, optType) ->
                val itemView = layoutInflater.inflate(R.layout.item_appearance, container, false)
                val tvName = itemView.findViewById<TextView>(R.id.tv_name)
                tvName.text = name
                tvName.setTextColor(textColor)
                itemView.findViewById<View>(R.id.v_color_preview).setBackgroundColor(ContextCompat.getColor(this, colorRes))
                
                val ivCheck = itemView.findViewById<ImageView>(R.id.iv_check)
                ivCheck.visibility = if (type == optType) View.VISIBLE else View.GONE
                
                itemView.setOnClickListener {
                    prefs.edit { putInt("appearance_type", optType) }
                    applyAppearance()
                    updateDialogAppearance()
                }
                container.addView(itemView)
            }
        }

        dialogView.findViewById<View>(R.id.btn_back_appearance).setOnClickListener {
            dialog.dismiss()
            onBack()
        }

        updateDialogAppearance()
        dialog.show()
    }

    private fun showSyncOptionsDialog() {
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        val folderId = prefs.getString("drive_folder_id", null)
        val options = if (folderId != null) arrayOf("Sync to current linked folder", "Choose another folder")
                      else arrayOf("Choose folder to sync")
        AlertDialog.Builder(this).setTitle(getString(R.string.action_sync)).setItems(options) { _, which ->
            if (folderId != null && which == 0) requestGoogleSignIn()
            else requestGoogleSignInForFolderPicker()
        }.show()
    }

    private fun requestGoogleSignIn() {
        pendingImport = false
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
            else if (pendingImport) lifecycleScope.launch { driveManager.importNotes(account, database, { Toast.makeText(this@MainActivity, "Import completed", Toast.LENGTH_SHORT).show() }, { Toast.makeText(this@MainActivity, "Import failed: $it", Toast.LENGTH_LONG).show() }) }
            else lifecycleScope.launch { driveManager.exportNotes(account, database, { Toast.makeText(this@MainActivity, "Sync successful", Toast.LENGTH_SHORT).show() }, { Toast.makeText(this@MainActivity, "Sync failed: $it", Toast.LENGTH_LONG).show() }) }
        }
    }

    private fun showDriveFolderPicker(account: GoogleSignInAccount) {
        lifecycleScope.launch(Dispatchers.IO) { browseDriveFolders(driveManager.getService(account), "root", "My Drive") }
    }

    private suspend fun browseDriveFolders(service: Drive, parentId: String, folderName: String) {
        driveManager.browseFolders(service, parentId, folderName) { folders ->
            lifecycleScope.launch(Dispatchers.Main) {
                val names = folders.map { it.name }.toTypedArray()
                AlertDialog.Builder(this@MainActivity).setTitle("Folder: $folderName")
                    .setItems(names) { _, i -> lifecycleScope.launch(Dispatchers.IO) { browseDriveFolders(service, folders[i].id, folders[i].name) } }
                    .setPositiveButton("Select this folder") { _, _ ->
                        getSharedPreferences("settings", MODE_PRIVATE).edit { putString("drive_folder_id", parentId) }
                        lifecycleScope.launch {
                            database.diaryDao().clearAllDriveIds()
                            driveManager.exportNotes(GoogleSignIn.getLastSignedInAccount(this@MainActivity)!!, database, { Toast.makeText(this@MainActivity, "Sync successful", Toast.LENGTH_SHORT).show() }, { Toast.makeText(this@MainActivity, "Sync failed: $it", Toast.LENGTH_LONG).show() })
                        }
                    }
                    .setNeutralButton("New Folder") { _, _ -> showCreateDriveFolderDialog(service, parentId, folderName) }
                    .setNegativeButton(getString(R.string.cancel), null).show()
            }
        }
    }

    private fun showCreateDriveFolderDialog(service: Drive, parentId: String, currentName: String) {
        val input = EditText(this)
        AlertDialog.Builder(this).setTitle("New Drive Folder").setView(input)
            .setPositiveButton(getString(R.string.create)) { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) lifecycleScope.launch(Dispatchers.IO) {
                    val folder = service.files().create(com.google.api.services.drive.model.File().apply { this.name = name; mimeType = "application/vnd.google-apps.folder"; parents = listOf(parentId) }).execute()
                    browseDriveFolders(service, folder.id, folder.name)
                }
            }.setNegativeButton("Back") { _, _ -> lifecycleScope.launch(Dispatchers.IO) { browseDriveFolders(service, parentId, currentName) } }.show()
    }

    private fun updateSort(type: SortType) {
        currentSort = type
        getSharedPreferences("settings", MODE_PRIVATE).edit { putInt("sort_type", type.ordinal) }
        observeEntries()
    }

    private fun applyAppearance() {
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        val type = prefs.getInt("appearance_type", 0)
        
        val (bgColor, toolbarColor, textColor, textSecondary) = when (type) {
            1 -> arrayOf(
                ContextCompat.getColor(this, R.color.background_light),
                ContextCompat.getColor(this, R.color.toolbar_white),
                Color.BLACK,
                Color.GRAY
            )
            2 -> arrayOf(
                ContextCompat.getColor(this, R.color.black),
                ContextCompat.getColor(this, R.color.toolbar_black),
                Color.WHITE,
                Color.LTGRAY
            )
            else -> arrayOf(
                ContextCompat.getColor(this, R.color.dark_grayish),
                ContextCompat.getColor(this, R.color.toolbar_default),
                Color.WHITE,
                ContextCompat.getColor(this, R.color.light_gray)
            )
        }

        mainLayout.setBackgroundColor(bgColor)
        toolbar.setBackgroundColor(toolbarColor)
        tvMainTitle.setTextColor(textColor)
        ivDropdownArrow.setColorFilter(textColor)
        
        toolbar.overflowIcon?.setTint(textColor)
        
        findViewById<TextView>(R.id.tv_empty_title).setTextColor(textSecondary)
        findViewById<TextView>(R.id.tv_empty_subtitle).setTextColor(textSecondary)
        
        if (folderStack.isNotEmpty()) toolbar.navigationIcon?.setTint(textColor)
        
        if (::adapter.isInitialized) {
            adapter.updateTextColor(textColor, textSecondary)
        }

        val windowInsetsController = WindowInsetsControllerCompat(window, window.decorView)
        windowInsetsController.isAppearanceLightStatusBars = (type == 1)
        windowInsetsController.isAppearanceLightNavigationBars = (type == 1)
    }
}
