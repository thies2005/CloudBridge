package ca.pkay.rcloneexplorer.Activities

import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import ca.pkay.rcloneexplorer.Database.DatabaseHandler
import ca.pkay.rcloneexplorer.Items.SyncDirectionObject
import ca.pkay.rcloneexplorer.R
import ca.pkay.rcloneexplorer.workmanager.SyncManager
import ca.pkay.rcloneexplorer.workmanager.SyncWorker.Companion.EXTRA_TASK_ID
import ca.pkay.rcloneexplorer.workmanager.SyncWorker.Companion.TASK_SYNC_ACTION

class ShortcutServiceActivity : AppCompatActivity() {

    private var confirmDialog: AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getLongExtra(EXTRA_TASK_ID, -1L)
        val task = if (intent.action == TASK_SYNC_ACTION && id >= 0)
            DatabaseHandler(this).use { it.getTask(id) } else null
        if (task == null) {
            Toast.makeText(this, R.string.taskactivity_task_not_found, Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        val manager = SyncManager(applicationContext)
        if (SyncDirectionObject.isMove(task.direction)) {
            confirmDialog = TaskActivity.confirmMove(this, task, false, {
                manager.queue(task)
                Toast.makeText(this, R.string.task_move_starting, Toast.LENGTH_SHORT).show()
            })?.apply {
                setOnDismissListener { finish() }
            }
        } else {
            manager.queue(task)
            Toast.makeText(this, R.string.shortcut_start_service, Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    override fun onDestroy() {
        confirmDialog?.setOnDismissListener(null)
        confirmDialog?.dismiss()
        confirmDialog = null
        super.onDestroy()
    }
}
