package ca.pkay.rcloneexplorer.workmanager

import androidx.work.ListenableWorker
import ca.pkay.rcloneexplorer.Items.SyncDirectionObject
import ca.pkay.rcloneexplorer.Items.Task
import ca.pkay.rcloneexplorer.Items.Filter
import ca.pkay.rcloneexplorer.Items.FilterEntry
import ca.pkay.rcloneexplorer.workmanager.SyncWorker.FAILURE_REASON
import ca.pkay.rcloneexplorer.workmanager.SyncWorker.Companion.processFailureReason
import ca.pkay.rcloneexplorer.workmanager.SyncWorker.Companion.remotesToRefresh
import ca.pkay.rcloneexplorer.workmanager.SyncWorker.Companion.workResult
import org.junit.Assert.assertEquals
import org.junit.Test

class SyncWorkerTest {

    @Test
    fun staleWorkAndLegacyRetriesCannotStartANewMove() {
        val task = Task(42).apply {
            direction = SyncDirectionObject.COPY_REMOTE_TO_REMOTE
            remotePath = "inbox"
            remotePath2 = "archive"
        }
        val copy = SyncWorker.taskFingerprint(task)
        assertEquals(true, SyncWorker.canRunSavedTask(task, null))
        assertEquals(true, SyncWorker.canRunSavedTask(task, copy))
        task.direction = SyncDirectionObject.MOVE_REMOTE_TO_REMOTE
        assertEquals(false, SyncWorker.canRunSavedTask(task, null))
        assertEquals(false, SyncWorker.canRunSavedTask(task, copy))
        val move = SyncWorker.taskFingerprint(task)
        assertEquals(true, SyncWorker.canRunSavedTask(Task.fromString(task.asJSON().toString()), move))
        task.remotePath2 = "different"
        assertEquals(false, SyncWorker.canRunSavedTask(task, move))
        task.remotePath2 = "archive"
        task.filterId = 12L
        assertEquals(false, SyncWorker.canRunSavedTask(task, move))
        val filtered = SyncWorker.taskFingerprint(task, "-*.jpg")
        assertEquals(true, SyncWorker.canRunSavedTask(task, filtered, "-*.jpg"))
        assertEquals(false, SyncWorker.canRunSavedTask(task, filtered, "-*.png"))
        assertEquals(false, SyncWorker.canRunSavedTask(task, filtered, null))
        // SQLite reads NULL filterId as 0L; null and 0L must match while -1L stays distinct.
        task.filterId = null
        val nullFilter = SyncWorker.taskFingerprint(task)
        task.filterId = 0L
        assertEquals(true, SyncWorker.canRunSavedTask(task, nullFilter))
        task.filterId = -1L
        assertEquals(false, SyncWorker.canRunSavedTask(task, nullFilter))
    }

    @Test
    fun followupChecksBothOutcomesAndUsesDraftInsteadOfStoredTask() {
        val draft = Task(1)
        val middle = Task(2).apply { onFailFollowup = 3 }
        val end = Task(3).apply { onSuccessFollowup = 1 }
        val tasks = listOf(Task(1), middle, end)
        draft.onFailFollowup = 1
        assertEquals(true, draft.hasFollowupCycle(tasks))
        draft.onFailFollowup = -1
        draft.onSuccessFollowup = 2
        assertEquals(true, draft.hasFollowupCycle(tasks))
        end.onSuccessFollowup = 2
        assertEquals(false, draft.hasFollowupCycle(tasks))
        end.onSuccessFollowup = null
        assertEquals(false, draft.hasFollowupCycle(tasks))
    }

    @Test
    fun moveRequiresMeaningfulExclusionWhenFiltered() {
        val include = FilterEntry(FilterEntry.FILTER_INCLUDE, "*.jpg")
        val exclude = FilterEntry(FilterEntry.FILTER_EXCLUDE, "**")
        assertEquals(false, Filter.safeForMove(emptyList()))
        assertEquals(false, Filter.safeForMove(listOf(include)))
        assertEquals(false, Filter.safeForMove(listOf(include, FilterEntry(FilterEntry.FILTER_EXCLUDE, " "))))
        val narrow = FilterEntry(FilterEntry.FILTER_EXCLUDE, "*.tmp")
        assertEquals(false, Filter.safeForMove(listOf(include, narrow)))
        assertEquals(true, Filter.safeForMove(listOf(narrow)))
        assertEquals(true, Filter.safeForMove(listOf(include, narrow, exclude)))
        assertEquals(true, Filter.safeForMove(listOf(include, exclude)))
        assertEquals(true, Filter.safeForMove(listOf(exclude)))
    }

    @Test
    fun remoteMoveRefreshesBothEndsEvenAfterPartialFailureOrCancellation() {
        val task = Task(1).apply {
            direction = SyncDirectionObject.MOVE_REMOTE_TO_REMOTE
            remoteId = "cloud"
            remotePath = "/inbox"
            remoteId2 = "cloud"
            remotePath2 = "/archive"
        }
        val both = listOf("cloud" to "/inbox", "cloud" to "/archive")
        for (reason in listOf(FAILURE_REASON.NO_FAILURE, FAILURE_REASON.RCLONE_ERROR,
            FAILURE_REASON.CANCELLED, FAILURE_REASON.CONNECTIVITY_CHANGED)) {
            assertEquals(both, remotesToRefresh(task, reason))
        }
        task.direction = SyncDirectionObject.COPY_REMOTE_TO_REMOTE
        assertEquals(listOf("cloud" to "/archive"), remotesToRefresh(task, FAILURE_REASON.NO_FAILURE))
        assertEquals(listOf("cloud" to "/archive"), remotesToRefresh(task, FAILURE_REASON.RCLONE_ERROR))
    }

    @Test
    fun moveToOrFromDeviceRefreshesTheOnlyRemoteAfterFailure() {
        val task = Task(1).apply {
            remoteId = "cloud"
            remotePath = "/inbox"
        }
        for (direction in listOf(SyncDirectionObject.MOVE_LOCAL_TO_REMOTE, SyncDirectionObject.MOVE_REMOTE_TO_LOCAL)) {
            task.direction = direction
            assertEquals(listOf("cloud" to "/inbox"), remotesToRefresh(task, FAILURE_REASON.RCLONE_ERROR))
        }
    }

    @Test
    fun successfulProcessExitPreservesNoFailure() {
        assertEquals(
            FAILURE_REASON.NO_FAILURE,
            processFailureReason(0, FAILURE_REASON.NO_FAILURE)
        )
    }

    @Test
    fun nonzeroProcessExitBecomesRcloneFailure() {
        assertEquals(
            FAILURE_REASON.RCLONE_ERROR,
            processFailureReason(2, FAILURE_REASON.NO_FAILURE)
        )
    }

    @Test
    fun missingProcessExitBecomesRcloneFailure() {
        assertEquals(
            FAILURE_REASON.RCLONE_ERROR,
            processFailureReason(null, FAILURE_REASON.NO_FAILURE)
        )
    }

    @Test
    fun processExitDoesNotMaskEarlierFailure() {
        assertEquals(
            FAILURE_REASON.CANCELLED,
            processFailureReason(0, FAILURE_REASON.CANCELLED)
        )
        assertEquals(
            FAILURE_REASON.CONNECTIVITY_CHANGED,
            processFailureReason(2, FAILURE_REASON.CONNECTIVITY_CHANGED)
        )
    }

    @Test
    fun workResultMatchesFailureReason() {
        assertEquals(ListenableWorker.Result.success(), workResult(FAILURE_REASON.NO_FAILURE))
        FAILURE_REASON.entries.forEach { reason ->
            if (reason != FAILURE_REASON.NO_FAILURE) {
                assertEquals(
                    "Expected WorkManager failure for $reason",
                    ListenableWorker.Result.failure(),
                    workResult(reason)
                )
            }
        }
    }
}
