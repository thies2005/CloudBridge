package ca.pkay.rcloneexplorer.workmanager

import android.app.Notification
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
import android.net.wifi.WifiManager
import android.os.Build
import androidx.annotation.StringRes
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import androidx.preference.PreferenceManager
import androidx.work.ForegroundInfo
import androidx.work.Worker
import androidx.work.WorkerParameters
import ca.pkay.rcloneexplorer.BroadcastReceivers.SyncRestartAction
import ca.pkay.rcloneexplorer.Database.DatabaseHandler
import ca.pkay.rcloneexplorer.Items.SyncDirectionObject
import ca.pkay.rcloneexplorer.Items.Task
import ca.pkay.rcloneexplorer.Items.RemoteItem
import ca.pkay.rcloneexplorer.Items.TransferPaths
import ca.pkay.rcloneexplorer.Items.Filter
import ca.pkay.rcloneexplorer.Log2File
import ca.pkay.rcloneexplorer.ProcessRegistry
import ca.pkay.rcloneexplorer.R
import ca.pkay.rcloneexplorer.Rclone
import ca.pkay.rcloneexplorer.notifications.GenericSyncNotification
import ca.pkay.rcloneexplorer.notifications.ReportNotifications
import ca.pkay.rcloneexplorer.notifications.SyncServiceNotifications
import ca.pkay.rcloneexplorer.notifications.SyncServiceNotifications.Companion.GROUP_ID
import ca.pkay.rcloneexplorer.notifications.support.StatusObject
import ca.pkay.rcloneexplorer.util.FLog
import ca.pkay.rcloneexplorer.util.SyncLog
import ca.pkay.rcloneexplorer.util.TransferLocks
import ca.pkay.rcloneexplorer.util.WifiConnectivitiyUtil
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.json.JSONException
import org.json.JSONObject
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.io.InterruptedIOException
import java.security.MessageDigest
import java.util.Random
import java.util.concurrent.atomic.AtomicBoolean

class SyncWorker (private var mContext: Context, workerParams: WorkerParameters): Worker(mContext, workerParams) {

    companion object {
        const val TASK_ID = "TASK_ID"
        const val TASK_EPHEMERAL = "TASK_EPHEMERAL"
        internal const val EXPECTED_TASK = "EXPECTED_TASK"

        // A fixed-size snapshot avoids exceeding WorkManager's input limit for long paths.
        // SQLite reads NULL Long columns as 0L; normalize 0L and null while keeping -1L (missing filter) distinct.
        internal fun taskFingerprint(task: Task, rules: String? = null): ByteArray {
            val normalized = Task.fromString(Json.encodeToString(task)).apply {
                filterId = filterId?.takeIf { it != 0L }
                onFailFollowup = onFailFollowup?.takeIf { it > 0L }
                onSuccessFollowup = onSuccessFollowup?.takeIf { it > 0L }
            }
            return MessageDigest.getInstance("SHA-256").digest(Json.encodeToString(normalized to rules).toByteArray())
        }

        internal fun canRunSavedTask(task: Task, expected: ByteArray?, rules: String? = null): Boolean {
            if (expected != null) return expected.contentEquals(taskFingerprint(task, rules))
            // Legacy requests and notification retries cannot authorize a newly configured Move.
            return !SyncDirectionObject.isMove(task.direction)
        }

        private const val TAG = "SyncWorker"

        //those Extras do not follow the above schema, because they are exposed to external applications
        //That means shorter values make it easier to use. There is no other technical reason
        const val TASK_SYNC_ACTION = "START_TASK"
        const val TASK_CANCEL_ACTION = "CANCEL_TASK"
        const val EXTRA_TASK_ID = "task"

        // Todo: Allow SyncWorker to run in silent mode, or remove this!
        const val EXTRA_TASK_SILENT = "notification"

        internal fun processFailureReason(
            exitCode: Int?,
            currentReason: FAILURE_REASON
        ): FAILURE_REASON {
            return when {
                currentReason != FAILURE_REASON.NO_FAILURE -> currentReason
                exitCode == null -> FAILURE_REASON.RCLONE_ERROR
                exitCode == 0 -> FAILURE_REASON.NO_FAILURE
                else -> FAILURE_REASON.RCLONE_ERROR
            }
        }

        // A move can change either end before rclone fails or the user cancels it.
        internal fun remotesToRefresh(task: Task, reason: FAILURE_REASON): List<Pair<String, String>> {
            val move = SyncDirectionObject.isMove(task.direction)
            val writesRemote = task.direction == SyncDirectionObject.COPY_REMOTE_TO_REMOTE ||
                    task.direction == SyncDirectionObject.COPY_LOCAL_TO_REMOTE
            if (!move && !writesRemote && reason != FAILURE_REASON.NO_FAILURE) return emptyList()
            val primary = task.remoteId to task.remotePath
            if (!SyncDirectionObject.isRemoteToRemote(task.direction)) return listOf(primary)
            val destination = task.remoteId2 to task.remotePath2
            return if (move) listOf(primary, destination) else listOf(destination)
        }

        internal fun workResult(reason: FAILURE_REASON): Result {
            return if (reason == FAILURE_REASON.NO_FAILURE) Result.success() else Result.failure()
        }
    }



    internal enum class FAILURE_REASON {
        NO_FAILURE, NO_UNMETERED, NO_CONNECTION, RCLONE_ERROR, CONNECTIVITY_CHANGED, CANCELLED, NO_TASK, UNSUPPORTED_DIRECTION, MISSING_FILTER, UNSAFE_FILTER, TASK_CHANGED, MOVE_INTERRUPTED, FOLLOWUP_CYCLE
    }

    // Objects
    private var mRclone = Rclone(mContext)
    private var mDatabase = DatabaseHandler(mContext)
    private var mNotificationManager = SyncServiceNotifications(mContext)
    private val mPreferences = PreferenceManager.getDefaultSharedPreferences(mContext)


    private var log2File: Log2File? = Log2File(mContext)



    // States
    private val sIsLoggingEnabled = mPreferences.getBoolean(getString(R.string.pref_key_logs), false)
    private val rcloneProcess = TransferProcess()
    private val statusObject = StatusObject(mContext)
    @Volatile private var failureReason = FAILURE_REASON.NO_FAILURE
    @Volatile private var moveStarted = false
    private val endNotificationAlreadyPosted = AtomicBoolean()
    private val ongoingNotificationID = Random().nextInt(Int.MAX_VALUE - 1) + 1


    // Task
    private var mTask: Task = Task(-1)
    private var mTitle: String = mContext.getString(R.string.sync_service_notification_startingsync)



    override fun doWork(): Result {
        prepareNotifications()
        registerBroadcastReceivers()
        try {
            return runTask()
        } finally {
            mContext.unregisterReceiver(connectivityChangeBroadcastReceiver)
            mDatabase.close()
        }
    }

    private fun runTask(): Result {
        var ephemeralTask: Task? = null

        if(inputData.keyValueMap.containsKey(TASK_ID)){
            val id = inputData.getLong(TASK_ID, -1)
            ephemeralTask = mDatabase.getTask(id)
        }

        if(inputData.keyValueMap.containsKey(TASK_EPHEMERAL)){
            val taskString = inputData.getString(TASK_EPHEMERAL) ?: ""
            if(taskString.isNotEmpty()) {
                try {
                    ephemeralTask = Json.decodeFromString<Task>(taskString)
                } catch (e: Exception) {
                    log("Could not deserialize")
                }
            }
        }

        if (ephemeralTask != null) {
            mTask = ephemeralTask
            mTitle = mTask.title.ifEmpty { mTask.remotePath }
            mNotificationManager.direction = mTask.direction
            // Check and execute the same filter snapshot, even if the editor saves concurrently.
            val taskFilter = mTask.filterId?.takeIf { it > 0 }?.let { mDatabase.getFilter(it) }
            when {
                inputData.keyValueMap.containsKey(TASK_ID) && !canRunSavedTask(mTask,
                    inputData.getByteArray(EXPECTED_TASK), taskFilter?.getFiltersRaw()) ->
                    failureReason = FAILURE_REASON.TASK_CHANGED
                runAttemptCount > 0 && SyncDirectionObject.isMove(mTask.direction) ->
                    failureReason = FAILURE_REASON.MOVE_INTERRUPTED
                inputData.keyValueMap.containsKey(TASK_ID) &&
                    ((mTask.onSuccessFollowup ?: 0L) > 0 || (mTask.onFailFollowup ?: 0L) > 0) &&
                    mTask.hasFollowupCycle(mDatabase.allTasks) ->
                    failureReason = FAILURE_REASON.FOLLOWUP_CYCLE
                else -> handleTask(taskFilter)
            }
            postSync()
        } else {
            failureReason = FAILURE_REASON.NO_TASK
            postSync()
        }

        // WorkManager must observe the same outcome that was reported to the user.
        return workResult(if (isStopped) FAILURE_REASON.CANCELLED else failureReason)
    }

    override fun onStopped() {
        super.onStopped()
        rcloneProcess.stop()
        SyncLog.info(mContext, mTitle, mNotificationManager.cancelledTitle)
        SyncLog.info(mContext, mTitle, statusObject.toString())
        failureReason = FAILURE_REASON.CANCELLED
        postSync()
    }

    private fun handleTask(taskFilter: Filter?) {
        mNotificationManager.setCancelId(id)
        val starting = when {
            SyncDirectionObject.isMove(mTask.direction) -> R.string.task_move_starting
            SyncDirectionObject.isCopy(mTask.direction) -> R.string.worker_copy_initialtitle
            else -> R.string.sync_service_notification_startingsync
        }
        updateForegroundNotification(mNotificationManager.updateSyncNotification(
            mTitle, getString(starting), ArrayList(), 0, ongoingNotificationID
        ))
        statusObject.syncDirection = mTask.direction
        if (!isDirectionSupported(mTask.direction)) {
            failureReason = FAILURE_REASON.UNSUPPORTED_DIRECTION
            return
        }
        if(arePreconditionsMet()) {
            // The saved type does not retain alias/crypt/cache metadata.
            val remoteItem = mRclone.getRemoteItemFromName(mTask.remoteId)
            if (remoteItem == null) {
                failureReason = FAILURE_REASON.RCLONE_ERROR
                log("Sync: source or destination remote is no longer configured")
                return
            }
            val transferLocks = TransferLocks.acquire(mContext, "sync")
            try {
                val move = SyncDirectionObject.isMove(mTask.direction)
                val deleteExcluded = !move && mTask.deleteExcluded
                // SQLite reads a NULL filter ID as 0. Never silently broaden a filtered move.
                val taskFilterList = taskFilter?.getFilters() ?: ArrayList()
                if (move && (mTask.filterId ?: 0L) != 0L && !Filter.safeForMove(taskFilterList)) {
                    failureReason = if (taskFilterList.isEmpty()) FAILURE_REASON.MISSING_FILTER else FAILURE_REASON.UNSAFE_FILTER
                    return
                }
                val remoteItem2 = if (SyncDirectionObject.isRemoteToRemote(mTask.direction)) {
                    mRclone.getRemoteItemFromName(mTask.remoteId2) ?: run {
                        failureReason = FAILURE_REASON.RCLONE_ERROR
                        log("Sync: destination remote is no longer configured")
                        return
                    }
                } else null
                if (move && (remoteItem.type != mTask.remoteType ||
                        (remoteItem2 != null && remoteItem2.type != mTask.remoteType2))) {
                    failureReason = FAILURE_REASON.TASK_CHANGED
                    return
                }
                if (isStopped) return
                val processExitCode = rcloneProcess.run(launch = {
                    if (remoteItem2 != null) {
                        mRclone.sync(
                            remoteItem,
                            mTask.remotePath,
                            remoteItem2,
                            mTask.remotePath2,
                            mTask.direction,
                            mTask.md5sum,
                            taskFilterList,
                            deleteExcluded,
                            mTask.transfers?.toString()
                        )
                    } else {
                        mRclone.sync(
                            remoteItem,
                            mTask.localPath,
                            mTask.remotePath,
                            mTask.direction,
                            mTask.md5sum,
                            taskFilterList,
                            deleteExcluded,
                            mTask.transfers?.toString()
                        )
                    }
                }) { process ->
                    moveStarted = move
                    ProcessRegistry.updateProgress(
                        process,
                        mTitle,
                        0,
                        false,
                        getString(starting),
                        "",
                        "",
                        emptyList()
                    )
                    handleSync(process, mTitle)
                }
                failureReason = if (isStopped) FAILURE_REASON.CANCELLED
                    else processFailureReason(processExitCode, failureReason)
                remotesToRefresh(mTask, failureReason).forEach { (remote, path) ->
                    val target = if (remote == remoteItem.name) remoteItem else remoteItem2
                    val sftp = target?.isRemoteType(RemoteItem.SFTP) == true
                    sendUploadFinishedBroadcast(remote, TransferPaths.refreshPath(remote, path, sftp), sftp)
                }
                if (isStopped) return
                if (failureReason != FAILURE_REASON.NO_FAILURE) {
                    if (processExitCode == null) {
                        log("Sync: rclone process did not return an exit code")
                    } else {
                        log("Sync: rclone process failed with exit code $processExitCode")
                    }
                }
            } finally {
                transferLocks?.release()
            }
        }
    }

    private fun isDirectionSupported(direction: Int): Boolean {
        return direction == SyncDirectionObject.SYNC_LOCAL_TO_REMOTE ||
               direction == SyncDirectionObject.SYNC_REMOTE_TO_LOCAL ||
               direction == SyncDirectionObject.COPY_LOCAL_TO_REMOTE ||
               direction == SyncDirectionObject.COPY_REMOTE_TO_LOCAL ||
               direction == SyncDirectionObject.SYNC_REMOTE_TO_REMOTE ||
               direction == SyncDirectionObject.COPY_REMOTE_TO_REMOTE ||
               SyncDirectionObject.isMove(direction)
    }

    private fun handleSync(localProcessReference: Process, title: String): Int? {
        SyncLog.info(mContext, mTitle, getString(when {
            moveStarted -> R.string.task_move_starting
            SyncDirectionObject.isCopy(mTask.direction) -> R.string.worker_copy_initialtitle
            else -> R.string.operation_start_sync
        }))
        var exitCode: Int? = null
        try {
            try {
                val reader = BufferedReader(InputStreamReader(localProcessReference.errorStream))
                val iterator = reader.lineSequence().iterator()
                var lastNotifyMs = 0L
                val minNotifyIntervalMs = 500L
                while(iterator.hasNext()) {
                    val line = iterator.next()
                    try {
                        val logline = JSONObject(line)
                        //todo: migrate this to StatusObject, so that we can handle everything properly.
                        if (logline.getString("level") == "error") {
                            if (sIsLoggingEnabled) {
                                log2File?.log(line)
                            }
                        }
                        
                        // Process all log lines for stats/progress updates, not just error/warning
                        // This fixes the notification being stuck on "starting sync"
                        statusObject.parseLoglineToStatusObject(logline)
                        if (statusObject.notificationContent.isNotEmpty() || statusObject.notificationPercent > 0) {
                            ProcessRegistry.updateFromStatusObject(localProcessReference, title, statusObject)
                        }

                        // Only update notification if we have content to show, throttled to match EphemeralWorker
                        if (statusObject.notificationContent.isNotEmpty()) {
                            val now = System.currentTimeMillis()
                            if (now - lastNotifyMs >= minNotifyIntervalMs) {
                                lastNotifyMs = now
                                updateForegroundNotification(mNotificationManager.updateSyncNotification(
                                    title,
                                    statusObject.notificationContent,
                                    statusObject.notificationBigText,
                                    statusObject.notificationPercent,
                                    ongoingNotificationID
                                ))
                            }
                        }
                    } catch (e: JSONException) {
                        FLog.e(TAG, "SyncService-Error: the offending line: $line")
                        //FLog.e(TAG, "onHandleIntent: error reading json", e)
                    }
                }
            } catch (e: InterruptedIOException) {
                FLog.e(TAG, "onHandleIntent: I/O interrupted, stream closed", e)
            } catch (e: IOException) {
                FLog.e(TAG, "onHandleIntent: error reading stdout", e)
            }
            try {
                exitCode = localProcessReference.waitFor()
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                FLog.e(TAG, "onHandleIntent: error waiting for process", e)
            }
        } finally {
            mNotificationManager.cancelSyncNotification(ongoingNotificationID)
        }
        return exitCode
    }

    private fun postSync() {
        if (!endNotificationAlreadyPosted.compareAndSet(false, true)) {
            return
        }

        val notificationId = Random().nextInt()

        val transfer = SyncDirectionObject.isMove(mTask.direction) || SyncDirectionObject.isCopy(mTask.direction)
        var content = mContext.getString(R.string.operation_failed_unknown, mTitle)
        when (if (isStopped) FAILURE_REASON.CANCELLED else failureReason) {
            FAILURE_REASON.NO_FAILURE -> {
                showSuccessNotification(notificationId)
                followupTask(mTask.onSuccessFollowup)
                return
            }
            FAILURE_REASON.CANCELLED -> {
                showCancelledNotification(notificationId)
                return
            }
            FAILURE_REASON.FOLLOWUP_CYCLE -> {
                showFailNotification(notificationId, getString(R.string.task_followup_cycle))
                return
            }
            FAILURE_REASON.TASK_CHANGED, FAILURE_REASON.MOVE_INTERRUPTED -> {
                // Skipping a stale request must not launch its newly configured failure task.
                val message = if (failureReason == FAILURE_REASON.TASK_CHANGED) R.string.task_changed
                    else R.string.task_move_interrupted
                showFailNotification(notificationId, getString(message))
                return
            }
            FAILURE_REASON.NO_TASK -> {
                content = getString(R.string.operation_failed_notask)
            }
            FAILURE_REASON.CONNECTIVITY_CHANGED -> {
                content = if (transfer) getString(R.string.transfer_failed_data_change)
                    else mContext.getString(R.string.operation_failed_data_change, mTitle)
            }
            FAILURE_REASON.NO_UNMETERED -> {
                content = if (transfer) getString(R.string.transfer_failed_no_unmetered)
                    else mContext.getString(R.string.operation_failed_no_unmetered, mTitle)
            }
            FAILURE_REASON.NO_CONNECTION -> {
                content = if (transfer) getString(R.string.transfer_failed_no_connection)
                    else mContext.getString(R.string.operation_failed_no_connection, mTitle)
            }
            FAILURE_REASON.RCLONE_ERROR -> {
                val message = when {
                    SyncDirectionObject.isMove(mTask.direction) -> R.string.task_move_failed
                    SyncDirectionObject.isCopy(mTask.direction) -> R.string.task_copy_failed
                    else -> R.string.operation_failed_unknown_rclone_error
                }
                content = mContext.getString(message, mTitle)
            }
            FAILURE_REASON.MISSING_FILTER, FAILURE_REASON.UNSAFE_FILTER -> {
                val message = if (failureReason == FAILURE_REASON.MISSING_FILTER) R.string.task_move_filter_missing
                    else R.string.task_move_filter_unsafe
                showFailNotification(notificationId, getString(message))
                return
            }
            FAILURE_REASON.UNSUPPORTED_DIRECTION -> {
                content = mContext.getString(R.string.operation_failed_unsupported_direction, mTitle)
            }
        }
        followupTask(mTask.onFailFollowup)
        showFailNotification(notificationId, withMoveWarning(content))
    }

    private fun withMoveWarning(content: String): String {
        return if (moveStarted) "$content\n${getString(R.string.task_move_partial)}" else content
    }

    private fun retryAction(notificationId: Int): PendingIntent? {
        if (mTask.id == -1L || failureReason == FAILURE_REASON.TASK_CHANGED ||
            failureReason == FAILURE_REASON.FOLLOWUP_CYCLE || SyncDirectionObject.isMove(mTask.direction)) return null
        return SyncRestartAction.pendingIntent(mContext, id, inputData, notificationId)
    }

    private fun showCancelledNotification(notificationId: Int) {
        SyncLog.info(mContext, mTitle, withMoveWarning(mNotificationManager.cancelledTitle))
        mNotificationManager.showCancelledNotificationOrReport(
            withMoveWarning(mTitle),
            notificationId,
            retryAction(notificationId)
        )
    }

    private fun showSuccessNotification(notificationId: Int) {
        //Todo: Show sync-errors in notification. Also see line 169

        var message = generateSuccessMessage(statusObject)
        mNotificationManager.showSuccessNotificationOrReport(
            mTitle,
            message,
            notificationId
        )

        message += """
                        
        Est. Speed: ${statusObject.getEstimatedAverageSpeed()}
        Avg. Speed: ${statusObject.getLastItemAverageSpeed()}
                        """.trimIndent()
        SyncLog.info(mContext, mNotificationManager.successTitle(mTitle), message)
    }

    // this is currently only a useless mapper. It is supposed to keep this worker in sync with the ephemeral one.
    // when they are merged eventually, this can be easily extracted.
    private fun generateSuccessMessage(statusObject: StatusObject): String {
        // rclone can remove a matching source without reporting any transferred bytes.
        if (SyncDirectionObject.isMove(mTask.direction)) return getString(R.string.task_move_completed)
        if (SyncDirectionObject.isCopy(mTask.direction)) {
            val count = statusObject.getTotalTransfers()
            if (count == 0) return getString(R.string.operation_success_description_zero)
            return mContext.resources.getQuantityString(R.plurals.task_copy_details, count, count, statusObject.getTotalSize())
        }
        var message = mContext.resources.getQuantityString(
                R.plurals.operation_success_description,
                statusObject.getTotalTransfers(),
                mTitle,
                statusObject.getTotalSize(),
                statusObject.getTotalTransfers()
        )
        if (statusObject.getTotalTransfers() == 0) {
            message = mContext.resources.getString(R.string.operation_success_description_zero)
        }
        if (statusObject.getDeletions() > 0) {
            message += """
                        
                        ${
                mContext.getString(
                        R.string.operation_success_description_deletions_prefix,
                        statusObject.getDeletions()
                )
            }
                        """.trimIndent()
        }
        return message
    }

    private fun showFailNotification(notificationId: Int, content: String, wasCancelled: Boolean = false) {
        var text = content
        //Todo: check if we should also add errors on success
        statusObject.printErrors()
        val errors = statusObject.getAllErrorMessages()
        if (errors.isNotEmpty()) {
            text += """
                        
                        
                        
                        ${statusObject.getAllErrorMessages()}
                        """.trimIndent()
        }

        var notifyTitle = mNotificationManager.failureTitle
        if (wasCancelled) {
            notifyTitle = mContext.getString(R.string.operation_failed_cancelled)
        }
        SyncLog.error(mContext, notifyTitle, "$mTitle: $text")
        mNotificationManager.showFailedNotificationOrReport(
            mTitle,
            text,
            notificationId,
            retryAction(notificationId)
        )
    }

    private fun arePreconditionsMet(): Boolean {
        val connection = WifiConnectivitiyUtil.dataConnection(this.applicationContext)
        if (mTask.wifionly && connection === WifiConnectivitiyUtil.Connection.METERED) {
            failureReason = FAILURE_REASON.NO_UNMETERED
            return false
        } else if (connection === WifiConnectivitiyUtil.Connection.DISCONNECTED || connection === WifiConnectivitiyUtil.Connection.NOT_AVAILABLE) {
            failureReason = FAILURE_REASON.NO_CONNECTION
            return false
        }

        return true
    }

    private fun prepareNotifications() {

        GenericSyncNotification(mContext).setNotificationChannel(
                SyncServiceNotifications.CHANNEL_ID,
                getString(R.string.sync_service_notification_channel_title),
                getString(R.string.sync_service_notification_channel_description),
                GROUP_ID,
                getString(R.string.sync_service_notification_group)
        )
        GenericSyncNotification(mContext).setNotificationChannel(
            SyncServiceNotifications.CHANNEL_SUCCESS_ID,
            getString(R.string.sync_service_notification_channel_success_title),
            getString(R.string.sync_service_notification_channel_success_description),
                GROUP_ID,
                getString(R.string.sync_service_notification_group)
        )
        GenericSyncNotification(mContext).setNotificationChannel(
            SyncServiceNotifications.CHANNEL_FAIL_ID,
            getString(R.string.sync_service_notification_channel_fail_title),
            getString(R.string.sync_service_notification_channel_fail_description),
                GROUP_ID,
                getString(R.string.sync_service_notification_group)
        )
        GenericSyncNotification(mContext).setNotificationChannel(
            ReportNotifications.CHANNEL_REPORT_ID,
            getString(R.string.sync_service_notification_channel_report_title),
            getString(R.string.sync_service_notification_channel_report_description),
                GROUP_ID,
                getString(R.string.sync_service_notification_group)
        )

    }

    private fun sendUploadFinishedBroadcast(remote: String, path: String, sftp: Boolean) {
        de.schuelken.cloudbridge.cache.CacheManager.getInstance(mContext).invalidateDirectory(remote, path)
        val intent = Intent()
        intent.action = getString(R.string.background_service_broadcast)
        intent.putExtra(getString(R.string.background_service_broadcast_data_remote), remote)
        intent.putExtra(getString(R.string.background_service_broadcast_data_path), path)
        if (!sftp && !path.startsWith("/")) {
            intent.putExtra(getString(R.string.background_service_broadcast_data_path2), "/$path")
        }
        LocalBroadcastManager.getInstance(mContext).sendBroadcast(intent)
    }

    // Creates an instance of ForegroundInfo which can be used to update the
    // ongoing notification.
    private fun updateForegroundNotification(notification: Notification?) {
        notification?.let {
            try {
                val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ForegroundInfo(ongoingNotificationID, it, FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                } else {
                    ForegroundInfo(ongoingNotificationID, it)
                }
                setForegroundAsync(info)
            } catch (e: Exception) {
                FLog.w(TAG, "Failed to update foreground notification", e)
            }
        }
    }


    private fun log(message: String) {
        FLog.e(TAG, "SyncWorker: $message")
    }

    private fun getString(@StringRes resId: Int): String {
        return mContext.getString(resId)
    }

    private fun registerBroadcastReceivers() {
        val intentFilter = IntentFilter()
        intentFilter.addAction(WifiManager.SUPPLICANT_CONNECTION_CHANGE_ACTION)
        mContext.registerReceiver(connectivityChangeBroadcastReceiver, intentFilter)
    }

    private val connectivityChangeBroadcastReceiver: BroadcastReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (endNotificationAlreadyPosted.get() || !mTask.wifionly) {
                    return
                }
                if (intent.action == WifiManager.SUPPLICANT_CONNECTION_CHANGE_ACTION) {
                    val connected = intent.getBooleanExtra(WifiManager.EXTRA_NEW_STATE, true)
                    if (!connected) {
                        val connection = WifiConnectivitiyUtil.dataConnection(context.applicationContext)
                        if (connection != WifiConnectivitiyUtil.Connection.CONNECTED) {
                            failureReason = FAILURE_REASON.CONNECTIVITY_CHANGED
                            rcloneProcess.stop()
                        }
                    }
                }
            }
        }

    private fun followupTask(followUpTaskID: Long?) {
        if (followUpTaskID == null || followUpTaskID <= 0L) {
            return
        }
        Thread.sleep(1000)
        if (!isStopped) SyncManager(mContext).queueFollowup(followUpTaskID)
    }
}
