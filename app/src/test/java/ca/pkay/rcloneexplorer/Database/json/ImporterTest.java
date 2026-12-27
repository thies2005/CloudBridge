package ca.pkay.rcloneexplorer.Database.json;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import java.util.Arrays;
import ca.pkay.rcloneexplorer.Items.Trigger;
import ca.pkay.rcloneexplorer.Items.SyncDirectionObject;
import static org.junit.Assert.assertEquals;

import ca.pkay.rcloneexplorer.Items.Task;

public class ImporterTest {

    @Test
    public void restorePausesOnlyAutomaticEntriesIntoMoves() {
        Task move = new Task(1);
        move.setDirection(SyncDirectionObject.MOVE_REMOTE_TO_LOCAL);
        Task copy = new Task(2);
        copy.setDirection(SyncDirectionObject.COPY_REMOTE_TO_LOCAL);
        copy.setOnSuccessFollowup(1L);
        copy.setOnFailFollowup(1L);
        move.setOnSuccessFollowup(2L);
        Trigger direct = new Trigger(1);
        direct.setTriggerTarget(1L);
        Trigger indirect = new Trigger(2);
        indirect.setTriggerTarget(2L);
        assertTrue(Importer.pauseImportedMoves(Arrays.asList(direct, indirect), Arrays.asList(move, copy)));
        assertFalse(direct.isEnabled());
        assertTrue(indirect.isEnabled());
        assertEquals(Long.valueOf(-1), copy.getOnSuccessFollowup());
        assertEquals(Long.valueOf(-1), copy.getOnFailFollowup());
        assertEquals(Long.valueOf(2), move.getOnSuccessFollowup());
    }

    private static final String DATA_DIR = "/data/user/0/de.schuelken.cloudbridge";

    @Test
    public void acceptsRcloneNamesAndRejectsFlagsAndPaths() {
        for (String name : new String[]{"Облако", "Диск-1", "東京 ２", "a+b@example", ".hidden", "_drive"}) {
            assertTrue(name, Importer.isSafeRemoteName(name));
        }
        for (String name : new String[]{"", " ", " drive", "drive ", "-flag", "a/b", "a:b", "a\\b", "a\nb", "a\tb"}) {
            assertFalse(name, Importer.isSafeRemoteName(name));
        }
    }

    @Test
    public void failsClosedWhenInternalDataDirMissing() {
        Task task = new Task(1L);
        task.setRemoteId("gdrive");
        task.setLocalPath("/storage/emulated/0/Documents");
        assertFalse(Importer.isSafeTask(task, null));
        assertFalse(Importer.isSafeTask(task, ""));
        assertFalse(Importer.isSafeTask(null, DATA_DIR));
    }

    @Test
    public void rejectsUnsafeRemoteIdsIncludingDestinationRemote() {
        Task badSource = new Task(1L);
        badSource.setRemoteId("--rc-addr=evil");
        badSource.setLocalPath("/storage/emulated/0/Sync");
        assertFalse(Importer.isSafeTask(badSource, DATA_DIR));

        Task badDest = new Task(2L);
        badDest.setRemoteId("gdrive");
        badDest.setRemoteId2("-h");
        assertFalse(Importer.isSafeTask(badDest, DATA_DIR));

        Task colonRemote = new Task(3L);
        colonRemote.setRemoteId("gdrive:secret");
        assertFalse(Importer.isSafeTask(colonRemote, DATA_DIR));
    }

    @Test
    public void rejectsInternalDataExactChildAncestorAndInvalidLocalPaths() {
        String[] unsafePaths = new String[]{
                DATA_DIR,
                DATA_DIR + "/files/rclone.conf",
                "/data/data/de.schuelken.cloudbridge/files",
                "/data/user/10/de.schuelken.cloudbridge/files",
                "/data/user_de/0/de.schuelken.cloudbridge/files",
                "/data/user_de",
                "/data/user_de/0",
                "/proc/self/cwd",
                "/proc/./self/environ",
                "/proc/1234/fd/3",
                "/data/user/0/de.schuelken.cloudbridge/../de.schuelken.cloudbridge/rclone.conf",
                "/data/user/0",
                "/data",
                "/",
                "relative/path",
                ":local",
                "/storage/emulated/0/file\0name"
        };
        for (String path : unsafePaths) {
            Task task = new Task(10L);
            task.setRemoteId("gdrive");
            task.setLocalPath(path);
            assertFalse("Must reject unsafe localPath: " + path, Importer.isSafeTask(task, DATA_DIR));
        }
    }

    @Test
    public void acceptsSafeLocalAndCloudToCloudTasks() {
        Task localTask = new Task(11L);
        localTask.setRemoteId("My Drive_1.sync-test");
        localTask.setLocalPath("/storage/emulated/0/Documents/Notes");
        assertTrue(Importer.isSafeTask(localTask, DATA_DIR));

        Task cloudTask = new Task(12L);
        cloudTask.setRemoteId("gdrive");
        cloudTask.setRemoteId2("b2-backup");
        cloudTask.setLocalPath("");
        assertTrue(Importer.isSafeTask(cloudTask, DATA_DIR));
    }
}
