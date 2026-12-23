package de.schuelken.cloudbridge.notifications.implementations

import android.content.Context
import ca.pkay.rcloneexplorer.Items.FileItem
import ca.pkay.rcloneexplorer.R
import ca.pkay.rcloneexplorer.notifications.prototypes.WorkerNotification
import ca.pkay.rcloneexplorer.notifications.support.StatusObject

class MoveWorkerNotification(context: Context, private val copy: Boolean = false) : WorkerNotification(context) {

    override val CHANNEL_ID = if (copy) "de.schuelken.cloudbridge.copy_service" else "de.schuelken.cloudbridge.move_service"

    override val initialTitle = string(if (copy) R.string.worker_copy_initialtitle else R.string.worker_move_initialtitle)
    override val serviceOngoingTitle = initialTitle
    override val serviceFailed = string(if (copy) R.string.worker_copy_failed else R.string.worker_move_failed)
    override val serviceCancelled = string(if (copy) R.string.worker_copy_cancelled else R.string.worker_move_cancelled)
    override val serviceSuccess = string(if (copy) R.string.worker_copy_success else R.string.worker_move_success)

    // use only a single channel
    override val CHANNEL_SUCCESS_ID = CHANNEL_ID
    override val CHANNEL_FAIL_ID = CHANNEL_ID

    override val channel_ongoing_title = string(if (copy) R.string.copy_service_notification_title else R.string.move_service_notification_title)
    override val channel_ongoing_description =string(if (copy) R.string.copy_service_notification_description else R.string.move_service_notification_description)
    override val channel_success_title = channel_ongoing_title
    override val channel_success_description = channel_ongoing_description
    override val channel_failed_title = channel_ongoing_title
    override val channel_failed_description = channel_ongoing_description

    override val PERSISTENT_NOTIFICATION_ID = if (copy) 53 else 43

    override val SUMMARY_ID = if (copy) 54 else 44

    override fun generateSuccessMessage(statusObject: StatusObject, fileItem: FileItem): String {
        if (copy) return mContext.getString(R.string.worker_copy_message, fileItem.name)
        return mContext.resources.getQuantityString(
                R.plurals.worker_move_success_message,
                statusObject.getTransfers().coerceAtLeast(1),
                fileItem.name
        )
    }

}