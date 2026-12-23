package ca.pkay.rcloneexplorer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import ca.pkay.rcloneexplorer.Items.FilterEntry;
import ca.pkay.rcloneexplorer.Items.SyncDirectionObject;
import io.github.x0b.safdav.file.SafConstants;

public class RcloneSavedTransferArgumentsTest {

    @Test
    public void savedTaskDirectionsRoundTripWithoutRenumberingExistingTasks() {
        int[] directions = {1, 2, 3, 4, 7, 8, 9, 10, 11};
        for (int position = 0; position < directions.length; position++) {
            int direction = directions[position];
            assertEquals(direction, SyncDirectionObject.directionForSpinnerPosition(position));
            assertEquals(position, SyncDirectionObject.spinnerPositionForDirection(direction));
            assertEquals(direction >= 9, SyncDirectionObject.isMove(direction));
            assertEquals(direction == 7 || direction == 8 || direction == 11,
                    SyncDirectionObject.isRemoteToRemote(direction));
        }
    }

    @Test
    public void movesPreserveFiltersAndChecksumButIgnoreSavedDeleteExcluded() {
        List<FilterEntry> filters = Arrays.asList(
                new FilterEntry(FilterEntry.FILTER_INCLUDE, "*.jpg"),
                new FilterEntry(FilterEntry.FILTER_EXCLUDE, "*"));
        for (int direction : new int[]{SyncDirectionObject.MOVE_LOCAL_TO_REMOTE,
                SyncDirectionObject.MOVE_REMOTE_TO_LOCAL, SyncDirectionObject.MOVE_REMOTE_TO_REMOTE}) {
            assertEquals(Arrays.asList("--transfers", "3", "--stats=1s", "--stats-log-level",
                            "NOTICE", "--use-json-log", "--checksum", "--filter", "+ *.jpg", "--filter", "- *"),
                    Rclone.syncOptions(direction, "3", true, filters, true));
        }
        assertTrue(Rclone.syncOptions(SyncDirectionObject.SYNC_REMOTE_TO_REMOTE, "3", true,
                filters, true).contains("--delete-excluded"));
    }

    @Test
    public void remoteDispatchRejectsOverlappingMovesAndWrongDirection() {
        int move = SyncDirectionObject.MOVE_REMOTE_TO_REMOTE;
        assertNull(Rclone.remoteTransferOperation(move, "a", "/source", "a", "source/"));
        assertNull(Rclone.remoteTransferOperation(move, "a", "/source", "a", "source/nested"));
        assertNull(Rclone.remoteTransferOperation(move, "a", "/source/nested", "a", "/source"));
        assertNull(Rclone.remoteTransferOperation(move, "a", "//a", "a", "/destination"));
        assertEquals("move", Rclone.remoteTransferOperation(move, "a", "/source", "a", "/source2"));
        assertEquals("move", Rclone.remoteTransferOperation(move, "a", "/source", "b", "/source"));
        assertEquals("copy", Rclone.remoteTransferOperation(SyncDirectionObject.COPY_REMOTE_TO_REMOTE,
                "a", "/source", "b", "/source"));
        assertNull(Rclone.remoteTransferOperation(SyncDirectionObject.MOVE_REMOTE_TO_LOCAL,
                "a", "/source", "b", "/destination"));
    }

    @Test
    public void savedTransferArgumentsPlaceOptionsBeforePathSeparator() {
        List<String> options = Arrays.asList("--transfers", "4", "--stats=1s");

        ArrayList<String> arguments = Rclone.savedTransferArguments(
                "sync",
                options,
                "--remote-source",
                "--remote-destination"
        );

        assertEquals(
                Arrays.asList(
                        "sync",
                        "--transfers",
                        "4",
                        "--stats=1s",
                        "--",
                        "--remote-source",
                        "--remote-destination"
                ),
                arguments
        );
    }

    @Test
    public void safDavSourceUsesSingleStreamEvenForLargeFiles() {
        assertEquals(
                Arrays.asList("copy", "--transfers", "4", "--multi-thread-streams", "0", "--",
                        "saf:large-file", "/output"),
                Rclone.savedTransferArguments("copy", Arrays.asList("--transfers", "4"),
                        "saf:large-file", "/output", true)
        );
    }

    @Test
    public void remoteTypeRecognizesOnlyTheAppWebDavTransport() {
        assertEquals(SafConstants.SAF_REMOTE_NAME, Rclone.remoteType("webdav", SafConstants.SAF_REMOTE_URL));
        assertEquals(SafConstants.SAF_REMOTE_NAME,
                Rclone.remoteType("webdav", SafConstants.SAF_REMOTE_URL + "directory/"));
        assertEquals("webdav", Rclone.remoteType("webdav", "https://example.com/dav/"));
        assertEquals("http", Rclone.remoteType("http", SafConstants.SAF_REMOTE_URL));
    }
}
