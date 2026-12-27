package ca.pkay.rcloneexplorer.Activities

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.MenuItem
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import ca.pkay.rcloneexplorer.util.ExposedChoice
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.PopupMenu
import androidx.appcompat.widget.Toolbar
import androidx.fragment.app.Fragment
import ca.pkay.rcloneexplorer.Database.DatabaseHandler
import ca.pkay.rcloneexplorer.FilePicker
import ca.pkay.rcloneexplorer.Fragments.FolderSelectorCallback
import ca.pkay.rcloneexplorer.Fragments.RemoteFolderPickerFragment
import ca.pkay.rcloneexplorer.Items.Filter
import ca.pkay.rcloneexplorer.Items.RemoteItem
import ca.pkay.rcloneexplorer.Items.SyncDirectionObject
import ca.pkay.rcloneexplorer.Items.Task
import ca.pkay.rcloneexplorer.R
import ca.pkay.rcloneexplorer.Rclone
import ca.pkay.rcloneexplorer.SpinnerAdapters.FilterSpinnerAdapter
import ca.pkay.rcloneexplorer.util.ActivityHelper
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import com.google.android.material.materialswitch.MaterialSwitch
import java.io.UnsupportedEncodingException
import java.net.URLDecoder

class TaskActivity : AppCompatActivity(), FolderSelectorCallback{


    private lateinit var rcloneInstance: Rclone
    private lateinit var dbHandler: DatabaseHandler

    private lateinit var syncDescription: TextView
    private lateinit var remotePath: EditText
    private lateinit var localPath: EditText
    private lateinit var remoteDropdown: ExposedChoice
    private lateinit var syncDirection: ExposedChoice
    private lateinit var transfersDropdown: ExposedChoice
    private lateinit var fab: ExtendedFloatingActionButton

    // Destination remote for cloud-to-cloud directions.
    private lateinit var remotePath2: EditText
    private lateinit var remoteDropdown2: ExposedChoice
    private lateinit var taskLocalCard: View
    private lateinit var taskRemote2Card: View

    private lateinit var switchWifi: MaterialSwitch
    private lateinit var switchMD5sum: MaterialSwitch


    private lateinit var filterDropdown: ExposedChoice
    private lateinit var createNewFilterButton: Button
    private lateinit var switchDeleteExcluded: MaterialSwitch


    private lateinit var onFailDropdown: ExposedChoice
    private lateinit var onSuccessDropdown: ExposedChoice


    private lateinit var filterOptionsButton: ImageButton


    private var existingTask: Task? = null
    // Tracks which remote field the RemoteFolderPickerFragment is choosing a path for.
    private var pickingDestinationRemote = false
    private var filterItems: List<Filter> = emptyList()
    private val selectedFilter get() = filterItems.getOrNull(filterDropdown.selectedItemPosition - 1)
    private var lostFilter = false



    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            REQUEST_CODE_FP_LOCAL -> {
                if (data != null) {
                    localPath.setText(data.getStringExtra(FilePicker.FILE_PICKER_RESULT))
                }
                localPath.clearFocus()
            }
            REQUEST_CODE_FP_REMOTE -> if (data != null) {
                var path = data.data.toString()
                try {
                    path = URLDecoder.decode(path, "UTF-8")
                } catch (e: UnsupportedEncodingException) {
                }

                // Todo: check if this provider is still valid; search other occurences
                Log.e("TaskActivity provider", "recieved path: $path")
                val provider = "content://io.github.x0b.rcx.vcp/tree/rclone/remotes/"
                if (path.startsWith(provider)) {
                    val parts = path.substring(provider.length).split(":", limit = 2)
                    val index = remoteItems.indexOfFirst { it.remote.name == parts[0] }
                    if (index >= 0 && parts.size == 2) {
                        remoteDropdown.selectPosition(index)
                        remotePath.setText(parts[1])
                    }
                } else {
                    Toast.makeText(this, "This Remote is not a RCX-Remote.", Toast.LENGTH_SHORT).show()
                }
            }
            REQUEST_CODE_FILTER -> if (data != null) {
                val filterId = data.getLongExtra(FilterActivity.SAVED_FILTER_ID_EXTRA, -1)
                if(filterId >= 0) {
                    prepareFilterDropdown(filterId)
                }
            }
        }
        fab.visibility = View.VISIBLE
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        ActivityHelper.applyTheme(this)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_task)
        val toolbar = findViewById<Toolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        val actionBar = supportActionBar
        actionBar?.setDisplayHomeAsUpEnabled(true)

        remotePath = findViewById(R.id.task_remote_path_textfield)
        localPath = findViewById(R.id.task_local_path_textfield)
        remoteDropdown = findViewById(R.id.task_remote_spinner)
        remotePath2 = findViewById(R.id.task_remote_path_textfield2)
        remoteDropdown2 = findViewById(R.id.task_remote_spinner2)
        taskLocalCard = findViewById(R.id.task_local_card)
        taskRemote2Card = findViewById(R.id.task_remote2_card)
        syncDirection = findViewById(R.id.task_direction_spinner)
        syncDescription = findViewById(R.id.descriptionSyncDirection)
        transfersDropdown = findViewById(R.id.task_transfers_spinner)
        filterDropdown = findViewById(R.id.task_filter_spinner)
        switchDeleteExcluded = findViewById(R.id.task_exclude_delete_toggle)
        onFailDropdown = findViewById(R.id.task_onFail_spinner)
        onSuccessDropdown = findViewById(R.id.task_onSuccess_spinner)
        fab = findViewById(R.id.saveButton)
        supportFragmentManager.addOnBackStackChangedListener {
            fab.visibility = if (supportFragmentManager.backStackEntryCount == 0) View.VISIBLE else View.GONE
        }
        switchWifi = findViewById(R.id.task_wifionly)
        switchMD5sum = findViewById(R.id.task_md5sum)

        rcloneInstance = Rclone(this)
        dbHandler = DatabaseHandler(this)
        val extras = intent.extras
        val taskId: Long
        if (extras != null) {
            taskId = extras.getLong(ID_EXTRA)
            if (taskId != 0L) {
                existingTask = dbHandler.getTask(taskId)
                if (existingTask == null) {
                    Toast.makeText(
                        this,
                        this.resources.getString(R.string.taskactivity_task_not_found),
                        Toast.LENGTH_SHORT).show()
                    finish()
                    return
                }
                setTitle(R.string.title_edit_task)
            }
        }
        fab.setOnClickListener {
            val task = getTaskValues(existingTask?.id ?: 0L) ?: return@setOnClickListener
            if (SyncDirectionObject.isMove(task.direction)) {
                val previousFilter = existingTask?.filterId ?: 0L
                val filterRemoved = (previousFilter != 0L || lostFilter) && task.filterId == null
                confirmMove(this, task, true, { saveTask(task) }, filterRemoved)
            } else {
                saveTask(task)
            }
        }

        filterOptionsButton = findViewById(R.id.task_edit_filter_options_button)
        filterOptionsButton.setOnClickListener {
            showFilterMenu(filterOptionsButton, selectedFilter)
        }
        createNewFilterButton = findViewById(R.id.task_edit_filter_add_button)
        createNewFilterButton.setOnClickListener {
            openFilterActivity()
        }

        findViewById<TextView>(R.id.task_title_textfield).text = existingTask?.title
        switchWifi.isChecked = existingTask?.wifionly ?: false
        switchMD5sum.isChecked = existingTask?.md5sum ?: false
        switchDeleteExcluded.isChecked = existingTask?.deleteExcluded ?: false
        prepareSyncDirectionDropdown()
        prepareTransfersDropdown()
        prepareLocal()
        prepareRemote(remoteDropdown, remotePath, false, existingTask?.remoteId, existingTask?.remotePath)
        prepareRemote(remoteDropdown2, remotePath2, true, existingTask?.remoteId2, existingTask?.remotePath2)
        prepareFilterDropdown(existingTask?.filterId)
        prepareFollowup(onFailDropdown, existingTask?.onFailFollowup)
        prepareFollowup(onSuccessDropdown, existingTask?.onSuccessFollowup)
        fab.visibility = if (supportFragmentManager.backStackEntryCount == 0) View.VISIBLE else View.GONE
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(STATE_PICKING_DESTINATION_REMOTE, pickingDestinationRemote)
        outState.putString("sourceRemote", selectedRemote(remoteDropdown)?.name)
        outState.putString("destinationRemote", selectedRemote(remoteDropdown2)?.name)
        outState.putLong("selectedFilter", selectedFilter?.id ?: -1)
        outState.putBoolean("lostFilter", lostFilter)
        outState.putLong("onFail", followupId(onFailDropdown))
        outState.putLong("onSuccess", followupId(onSuccessDropdown))
        super.onSaveInstanceState(outState)
    }

    override fun onRestoreInstanceState(savedInstanceState: Bundle) {
        pickingDestinationRemote = savedInstanceState.getBoolean(STATE_PICKING_DESTINATION_REMOTE)
        super.onRestoreInstanceState(savedInstanceState)
        if (isFinishing) return
        // Menu positions can change while the activity is being recreated.
        restoreRemote(remoteDropdown, remotePath, savedInstanceState.getString("sourceRemote"))
        restoreRemote(remoteDropdown2, remotePath2, savedInstanceState.getString("destinationRemote"))
        val filterId = savedInstanceState.getLong("selectedFilter", -1)
        filterDropdown.selectPosition(filterItems.indexOfFirst { it.id == filterId } + 1)
        lostFilter = savedInstanceState.getBoolean("lostFilter") || (filterId > 0 && selectedFilter == null)
        selectFollowup(onFailDropdown, savedInstanceState.getLong("onFail", -1))
        selectFollowup(onSuccessDropdown, savedInstanceState.getLong("onSuccess", -1))
        val direction = SyncDirectionObject.directionForSpinnerPosition(syncDirection.selectedItemPosition)
        updateSpinnerDescription(direction)
        updateRemoteFieldVisibility(direction)
    }

    private class RemoteChoice(val remote: RemoteItem) {
        override fun toString(): String = remote.displayName
    }

    private val remoteItems: List<RemoteChoice> by lazy {
        RemoteItem.prepareDisplay(this, rcloneInstance.remotes).map { RemoteChoice(it) }
    }

    private fun selectedRemote(spinner: ExposedChoice): RemoteItem? =
        (spinner.selectedItem as? RemoteChoice)?.remote

    private val taskListWithNone by lazy {
        listOf(TaskNameIdPair(-1, "None")) + dbHandler.allTasks.filter { it.id != existingTask?.id }.map { TaskNameIdPair(it.id, it.title) }
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    override fun onDestroy() {
        if (::dbHandler.isInitialized) {
            dbHandler.close()
        }
        super.onDestroy()
    }

    private fun saveTask(task: Task) {
        if (existingTask == null) {
            dbHandler.createTask(task)
        } else {
            dbHandler.updateTask(task)
        }
        finish()
    }

    private fun getTaskValues(id: Long): Task? {
        val taskToPopulate = Task(id)
        taskToPopulate.title = findViewById<EditText>(R.id.task_title_textfield).text.toString()
        val source = selectedRemote(remoteDropdown)
        if (source == null) {
            Toast.makeText(this, R.string.task_data_validation_error_no_remote_path, Toast.LENGTH_SHORT).show()
            return null
        }
        taskToPopulate.remoteId = source.name
        taskToPopulate.remoteType = source.type
        val direction = SyncDirectionObject.directionForSpinnerPosition(syncDirection.selectedItemPosition)
        taskToPopulate.remotePath = remotePath.text.toString()
        taskToPopulate.localPath = localPath.text.toString()
        taskToPopulate.direction = direction

        // Destination remote is only meaningful for cloud-to-cloud directions.
        val isCloudToCloud = SyncDirectionObject.isRemoteToRemote(direction)
        if (isCloudToCloud) {
            val destination = selectedRemote(remoteDropdown2)
            if (destination == null) {
                Toast.makeText(this, R.string.task_data_validation_error_no_remote_path, Toast.LENGTH_SHORT).show()
                return null
            }
            taskToPopulate.remoteId2 = destination.name
            taskToPopulate.remoteType2 = destination.type
            taskToPopulate.remotePath2 = remotePath2.text.toString()
        }

        taskToPopulate.wifionly = switchWifi.isChecked
        taskToPopulate.md5sum = switchMD5sum.isChecked
        taskToPopulate.deleteExcluded = !SyncDirectionObject.isMove(direction) && switchDeleteExcluded.isChecked
        taskToPopulate.filterId = selectedFilter?.id
        taskToPopulate.onFailFollowup = followupId(onFailDropdown)
        taskToPopulate.onSuccessFollowup = followupId(onSuccessDropdown)
        if (taskToPopulate.hasFollowupCycle(dbHandler.allTasks)) {
            Toast.makeText(this, R.string.task_followup_cycle, Toast.LENGTH_LONG).show()
            return null
        }
        val transfersValue = resources.getStringArray(R.array.task_transfers_values)
            .getOrNull(transfersDropdown.selectedItemPosition)?.toIntOrNull() ?: -1
        taskToPopulate.transfers = if (transfersValue <= 0) null else transfersValue

        // Verify if data is completed
        if (!isCloudToCloud && localPath.text.toString() == "") {
            Toast.makeText(
                this.applicationContext,
                getString(R.string.task_data_validation_error_no_local_path),
                Toast.LENGTH_SHORT).show()
            return null
        }
        if (remotePath.text.toString() == "") {
            Toast.makeText(
                this.applicationContext,
                getString(R.string.task_data_validation_error_no_remote_path),
                Toast.LENGTH_SHORT).show()
            return null
        }
        if (isCloudToCloud) {
            if (taskToPopulate.remoteId2.isEmpty() || remotePath2.text.toString() == "") {
                Toast.makeText(
                    this.applicationContext,
                    getString(R.string.task_data_validation_error_no_remote_path),
                    Toast.LENGTH_SHORT).show()
                return null
            }
            if (taskToPopulate.remoteId2 == taskToPopulate.remoteId
                && taskToPopulate.remotePath2 == taskToPopulate.remotePath) {
                Toast.makeText(
                    this.applicationContext,
                    getString(R.string.task_data_validation_error_same_remote),
                    Toast.LENGTH_SHORT).show()
                return null
            }
        }
        if (SyncDirectionObject.isMove(direction)) {
            val filterId = taskToPopulate.filterId
            val rules = filterId?.let { dbHandler.getFilter(it)?.getFilters() }.orEmpty()
            if (filterId != null && !Filter.safeForMove(rules)) {
                val message = if (rules.isEmpty()) R.string.task_move_filter_missing else R.string.task_move_filter_unsafe
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                return null
            }
            val first = Rclone.buildRemoteSection(source, taskToPopulate.remotePath, this)
            val second = if (isCloudToCloud) {
                Rclone.buildRemoteSection(selectedRemote(remoteDropdown2), taskToPopulate.remotePath2, this)
            } else taskToPopulate.localPath
            if (!rcloneInstance.separateTransferPaths(first, second)) {
                Toast.makeText(this, R.string.task_move_overlap, Toast.LENGTH_LONG).show()
                return null
            }
        }
        return taskToPopulate
    }

    private fun startRemotePicker(remote: RemoteItem, destination: Boolean) {
        pickingDestinationRemote = destination
        val fragment: Fragment = RemoteFolderPickerFragment.newInstance(remote)
        val transaction = supportFragmentManager.beginTransaction()
        transaction.replace(R.id.create_task_layout, fragment, "FILE_EXPLORER_FRAGMENT_TAG")
        transaction.addToBackStack("FILE_EXPLORER_FRAGMENT_TAG")
        transaction.commit()
        fab.visibility = View.GONE
    }

    override fun selectFolder(path: String) {
        val dropdown = if (pickingDestinationRemote) remoteDropdown2 else remoteDropdown
        val field = if (pickingDestinationRemote) remotePath2 else remotePath
        if (selectedRemote(dropdown) != null) field.setText(path)
        fab.visibility = View.VISIBLE
    }

    private fun prepareLocal() {
        existingTask.let {
            localPath.setText(it?.localPath ?: "")
        }
        localPath.onFocusChangeListener =
            View.OnFocusChangeListener { v: View?, hasFocus: Boolean ->
                if (hasFocus) {
                    val intent = Intent(this.applicationContext, FilePicker::class.java)
                    intent.putExtra(FilePicker.FILE_PICKER_PICK_DESTINATION_TYPE, true)
                    startActivityForResult(intent, REQUEST_CODE_FP_LOCAL)
                }
            }
    }

    private fun prepareRemote(dropdown: ExposedChoice, field: EditText, destination: Boolean,
                              name: String?, path: String?) {
        dropdown.setChoices(ArrayAdapter(this, android.R.layout.simple_list_item_1, remoteItems))
        if (!name.isNullOrEmpty()) dropdown.selectPosition(remoteItems.indexOfFirst { it.remote.name == name })
        var boundName = selectedRemote(dropdown)?.name
        field.setText(if (boundName != null && boundName == name) path.orEmpty() else "")
        dropdown.onChoiceChanged = {
            val current = selectedRemote(dropdown)?.name
            if (current != boundName) field.setText("")
            boundName = current
        }
        field.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) {
                selectedRemote(dropdown)?.let { startRemotePicker(it, destination) }
                field.clearFocus()
            }
        }
    }

    private fun restoreRemote(dropdown: ExposedChoice, field: EditText, name: String?) {
        val path = field.text.toString()
        dropdown.selectPosition(remoteItems.indexOfFirst { it.remote.name == name })
        field.setText(if (selectedRemote(dropdown) != null) path else "")
    }

    private fun updateRemoteFieldVisibility(direction: Int) {
        val cloudToCloud = SyncDirectionObject.isRemoteToRemote(direction)
        val move = SyncDirectionObject.isMove(direction)
        switchDeleteExcluded.isEnabled = !move
        if (move) switchDeleteExcluded.isChecked = false
        taskRemote2Card.visibility = if (cloudToCloud) View.VISIBLE else View.GONE
        taskLocalCard.visibility = if (cloudToCloud) View.GONE else View.VISIBLE
    }

    private fun prepareFollowup(dropdown: ExposedChoice, id: Long?) {
        dropdown.setChoices(ArrayAdapter(this, android.R.layout.simple_list_item_1, taskListWithNone))
        selectFollowup(dropdown, id)
    }

    private fun selectFollowup(dropdown: ExposedChoice, id: Long?) {
        dropdown.selectPosition(taskListWithNone.indexOfFirst { it.id == id }.coerceAtLeast(0))
    }

    private fun followupId(dropdown: ExposedChoice) = (dropdown.selectedItem as? TaskNameIdPair)?.id ?: -1L

    private fun prepareFilterDropdown(id: Long?) {
        filterItems = dbHandler.allFilters.filter { it.id > 0 }
        val titles = listOf(getString(R.string.task_edit_filter_nofilter)) + filterItems.map { it.title }
        filterDropdown.setChoices(FilterSpinnerAdapter(this, android.R.layout.simple_spinner_dropdown_item, titles))
        filterDropdown.selectPosition(filterItems.indexOfFirst { it.id == id } + 1)
        createNewFilterButton.visibility = if (filterItems.isEmpty()) View.VISIBLE else View.INVISIBLE
        (filterDropdown.parent.parent as View).visibility = if (filterItems.isEmpty()) View.INVISIBLE else View.VISIBLE
    }

    private fun showFilterMenu(view: View, filter: Filter?) {
        val popupMenu = PopupMenu(this, view)
        popupMenu.menuInflater.inflate(R.menu.filter_item_menu, popupMenu.menu)
        androidx.core.view.MenuCompat.setGroupDividerEnabled(popupMenu.menu, true)
        val menu = popupMenu.menu
        for (i in 0 until menu.size()) {
            val menuItem = menu.getItem(i)
            if (menuItem.itemId == R.id.action_edit_filter ||
                    menuItem.itemId == R.id.action_delete_filter) {
                menuItem.isVisible = filter != null
            }
        }
        popupMenu.setOnMenuItemClickListener { item: MenuItem ->
            when (item.itemId) {
                R.id.action_create_new_filter -> {
                    openFilterActivity()
                }
                R.id.action_edit_filter -> {
                    openFilterActivity(filter)
                }
                R.id.action_delete_filter -> {
                    if (dbHandler.deleteFilter(filter!!.id) == 0) {
                        Toast.makeText(this, R.string.task_filter_in_use, Toast.LENGTH_LONG).show()
                    } else {
                        prepareFilterDropdown(null)
                    }
                }
                else -> return@setOnMenuItemClickListener false
            }
            true
        }
        popupMenu.show()
    }
    private fun openFilterActivity(filter: Filter? = null) {
        val intent = Intent(this, FilterActivity::class.java)
        if(filter != null) {
            intent.putExtra(FilterActivity.ID_EXTRA, filter.id)
        }
        startActivityForResult(intent, REQUEST_CODE_FILTER)
    }

    private fun prepareSyncDirectionDropdown() {
        val options = SyncDirectionObject.getOptionsArray(this)
        val directionAdapter =
            ArrayAdapter(this, android.R.layout.simple_list_item_1, options)
        syncDirection.setChoices(directionAdapter)
        syncDirection.onChoiceChanged = { position ->
                val direction = SyncDirectionObject.directionForSpinnerPosition(position)
                updateSpinnerDescription(direction)
                updateRemoteFieldVisibility(direction)
        }
        val initialDirection = existingTask?.direction ?: SyncDirectionObject.SYNC_LOCAL_TO_REMOTE
        syncDirection.selectPosition(SyncDirectionObject.spinnerPositionForDirection(initialDirection))
        updateSpinnerDescription(initialDirection)
        updateRemoteFieldVisibility(initialDirection)
    }

    private fun prepareTransfersDropdown() {
        val entries = resources.getStringArray(R.array.task_transfers_entries)
        transfersDropdown.setChoices(
            ArrayAdapter(this, android.R.layout.simple_list_item_1, entries))
        val current = existingTask?.transfers
        var selection = 0
        if (current != null) {
            val values = resources.getStringArray(R.array.task_transfers_values)
            val idx = values.indexOfFirst { it.toIntOrNull() == current }
            if (idx >= 0) selection = idx
        }
        transfersDropdown.selectPosition(selection)
    }

    private fun updateSpinnerDescription(value: Int) {
        var text = getString(R.string.description_sync_direction_sync_toremote)
        when (value) {
            SyncDirectionObject.SYNC_LOCAL_TO_REMOTE -> text =
                getString(R.string.description_sync_direction_sync_toremote)
            SyncDirectionObject.SYNC_REMOTE_TO_LOCAL -> text =
                getString(R.string.description_sync_direction_sync_tolocal)
            SyncDirectionObject.COPY_LOCAL_TO_REMOTE -> text =
                getString(R.string.description_sync_direction_copy_toremote)
            SyncDirectionObject.COPY_REMOTE_TO_LOCAL -> text =
                getString(R.string.description_sync_direction_copy_tolocal)
            SyncDirectionObject.SYNC_REMOTE_TO_REMOTE -> text =
                getString(R.string.description_sync_direction_sync_remotetoremote)
            SyncDirectionObject.COPY_REMOTE_TO_REMOTE -> text =
                getString(R.string.description_sync_direction_copy_remotetoremote)
            SyncDirectionObject.MOVE_LOCAL_TO_REMOTE -> text =
                getString(R.string.description_sync_direction_move_toremote)
            SyncDirectionObject.MOVE_REMOTE_TO_LOCAL -> text =
                getString(R.string.description_sync_direction_move_tolocal)
            SyncDirectionObject.MOVE_REMOTE_TO_REMOTE -> text =
                getString(R.string.description_sync_direction_move_remotetoremote)
            SyncDirectionObject.SYNC_BIDIRECTIONAL -> text =
                getString(R.string.description_sync_direction_sync_bidirectional)
        }
        syncDescription.text = text
    }

    companion object {
        @JvmStatic
        @JvmOverloads
        fun confirmMove(context: Context, task: Task, saving: Boolean, onConfirm: Runnable, filterRemoved: Boolean = false): androidx.appcompat.app.AlertDialog? {
            fun endpoint(name: String, path: String) = if (path == "//$name") "$name:" else "$name:$path"
            val remote = endpoint(task.remoteId, task.remotePath)
            val (source, destination) = when (task.direction) {
                SyncDirectionObject.MOVE_LOCAL_TO_REMOTE -> task.localPath to remote
                SyncDirectionObject.MOVE_REMOTE_TO_LOCAL -> remote to task.localPath
                SyncDirectionObject.MOVE_REMOTE_TO_REMOTE -> remote to endpoint(task.remoteId2, task.remotePath2)
                else -> return null
            }
            var message = context.getString(R.string.task_move_confirmation, source, destination)
            if (filterRemoved) message += "\n\n" + context.getString(R.string.task_move_filter_removed)
            if (saving) message += "\n\n" + context.getString(R.string.task_move_recurring_warning)
            return MaterialAlertDialogBuilder(context, R.style.RoundedCornersDialog)
                .setTitle(if (saving) R.string.task_move_save_title else R.string.task_move_start_title)
                .setMessage(message)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(if (saving) R.string.save else R.string.move) { _, _ -> onConfirm.run() }
                .show()
        }

        const val ID_EXTRA = "TASK_EDIT_ID"
        const val REQUEST_CODE_FP_LOCAL = 500
        const val REQUEST_CODE_FP_REMOTE = 444
        const val REQUEST_CODE_FILTER = 333
        private const val STATE_PICKING_DESTINATION_REMOTE = "picking_destination_remote"
    }

    inner class TaskNameIdPair(var id: Long, private var name: String) {
        override fun toString(): String {
            return name
        }
    }
}