package ca.pkay.rcloneexplorer.workmanager

import android.content.Context
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkRequest
import androidx.work.BackoffPolicy
import androidx.work.WorkInfo
import ca.pkay.rcloneexplorer.Database.DatabaseHandler
import ca.pkay.rcloneexplorer.Items.Task
import ca.pkay.rcloneexplorer.Items.Trigger
import java.util.Random
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantReadWriteLock

class SyncManager(private var mContext: Context) {

    companion object {
        internal const val SYNC_WORK_TAG = "sync_work"

        // Keep scheduled launches out of the gap between the pending-work check and restore.
        private val configLock = ReentrantReadWriteLock()

        @JvmStatic
        fun withConfigImport(action: java.util.concurrent.Callable<Boolean>): Boolean {
            val lock = configLock.writeLock()
            lock.lock()
            return try {
                action.call()
            } finally {
                lock.unlock()
            }
        }

        // A restored configuration may reuse a remote name for a different account.
        @JvmStatic
        fun hasPendingTransfers(context: Context): Boolean {
            val manager = WorkManager.getInstance(context)
            return listOf(SYNC_WORK_TAG, EphemeralTaskManager.EPHEMERAL_WORK_TAG).any { tag ->
                manager.getWorkInfosByTag(tag).get().any { !it.state.isFinished }
            }
        }
    }

    fun queue(trigger: Trigger) {
        val lock = configLock.readLock()
        if (!lock.tryLock()) return
        try {
            val current = DatabaseHandler(mContext).use { it.getTrigger(trigger.id) }
            if (current?.isEnabled == true && current.triggerTarget == trigger.triggerTarget) {
                queue(trigger.triggerTarget)
            }
        } finally {
            lock.unlock()
        }
    }

    fun queue(task: Task) {
        queueTask(task.id, snapshot(task))
    }

    private fun snapshot(task: Task): ByteArray {
        val rules = task.filterId?.takeIf { it > 0 }?.let { DatabaseHandler(mContext).use { db -> db.getFilter(it) } }
        return SyncWorker.taskFingerprint(task, rules?.getFiltersRaw())
    }

    private fun snapshot(taskID: Long) = DatabaseHandler(mContext).use { it.getTask(taskID) }?.let { snapshot(it) }

    fun queue(taskID: Long) = queueTask(taskID, snapshot(taskID))

    fun queueRetry(taskID: Long) = queueTask(taskID)

    fun queueFollowup(taskID: Long) {
        // Called by a worker: record the current generation so duplicate requests can be
        // coalesced even when another run starts before their dispatchers execute.
        val manager = WorkManager.getInstance(mContext)
        val current = manager.getWorkInfosForUniqueWork("task-$taskID").get()
        if (current.any { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED }) return
        val data = Data.Builder().putLong(SyncWorker.TASK_ID, taskID)
            .putStringArray(FollowupWorker.KNOWN_WORK_IDS, current.map { it.id.toString() }.toTypedArray())
        snapshot(taskID)?.let { data.putByteArray(SyncWorker.EXPECTED_TASK, it) }
        val request = OneTimeWorkRequestBuilder<FollowupWorker>()
            .setInputData(data.build())
            .addTag(taskID.toString())
            .addTag(SYNC_WORK_TAG)
            .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS)
            .build()
        manager.enqueueUniqueWork("task-followup-$taskID", ExistingWorkPolicy.APPEND_OR_REPLACE, request).result.get()
    }

    internal fun queueTask(taskID: Long, expectedTask: ByteArray? = null): androidx.work.Operation {
        val uploadWorkRequest = OneTimeWorkRequestBuilder<SyncWorker>()

        val data = Data.Builder()
        data.putLong(SyncWorker.TASK_ID, taskID)
        if (expectedTask != null) data.putByteArray(SyncWorker.EXPECTED_TASK, expectedTask)

        uploadWorkRequest.setInputData(data.build())
        uploadWorkRequest.addTag(taskID.toString())
        uploadWorkRequest.addTag(SYNC_WORK_TAG)
        return WorkManager.getInstance(mContext).enqueueUniqueWork("task-$taskID", ExistingWorkPolicy.KEEP, uploadWorkRequest.build())
    }

    fun queueEphemeral(task: Task) {

        task.id = Random().nextLong()
        val uploadWorkRequest = OneTimeWorkRequestBuilder<SyncWorker>()

        val data = Data.Builder()
        data.putString(SyncWorker.TASK_EPHEMERAL, task.asJSON().toString())

        uploadWorkRequest.setInputData(data.build())
        uploadWorkRequest.addTag(task.id.toString())
        uploadWorkRequest.addTag(SYNC_WORK_TAG)
        work(uploadWorkRequest.build())
    }

    private fun work(request: WorkRequest) {
        WorkManager.getInstance(mContext)
            .enqueue(request)
    }

    fun cancel() {
        WorkManager.getInstance(mContext)
            .cancelAllWorkByTag(SYNC_WORK_TAG)
    }
    fun cancel(tag: String) {
        WorkManager
            .getInstance(mContext)
            .cancelAllWorkByTag(tag)
    }
}
