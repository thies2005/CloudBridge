package ca.pkay.rcloneexplorer.Items;

import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.*;

public class TransferPathsTest {
    private static TransferPaths.Selection selection() throws JSONException {
        return new TransferPaths.Selection(new JSONObject("{"
                + "\"one\":{\"type\":\"sftp\"},\"two\":{\"type\":\"sftp\"},"
                + "\"device\":{\"type\":\"local\"},\"other\":{\"type\":\"local\"},"
                + "\"photos\":{\"type\":\"alias\",\"remote\":\"one:media/photos\"},"
                + "\"nested\":{\"type\":\"alias\",\"remote\":\"photos:2026\"},"
                + "\"folder\":{\"type\":\"alias\",\"remote\":\"/storage/example\"},"
                + "\"hashed\":{\"type\":\"hasher\",\"remote\":\"folder:\"},"
                + "\"chunks\":{\"type\":\"chunker\",\"remote\":\"hashed:sub\"},"
                + "\"zipped\":{\"type\":\"compress\",\"remote\":\"one:compressed\"},"
                + "\"vault\":{\"type\":\"crypt\",\"remote\":\"one:encrypted\"},"
                + "\"vaultAlias\":{\"type\":\"alias\",\"remote\":\"vault:docs\"},"
                + "\"vault2\":{\"type\":\"crypt\",\"remote\":\"vault:inner\"},"
                + "\"vaultDup\":{\"type\":\"crypt\",\"remote\":\"one:encrypted\"},"
                + "\"merged\":{\"type\":\"union\",\"remote\":\"\",\"upstreams\":\"one:u1:ro two:u2\"},"
                + "\"combo\":{\"type\":\"combine\",\"upstreams\":\"pics=one:media/photos docs=two:docs\"},"
                + "\"cycle\":{\"type\":\"alias\",\"remote\":\"cycle:\"}}"));
    }

    @Test
    public void preservesHomeAbsoluteAndSubfolderDestinations() {
        assertEquals("item", TransferPaths.destination("one", "//one", "item"));
        assertEquals("/item", TransferPaths.destination("one", "/", "item"));
        assertEquals("folder/item", TransferPaths.destination("one", "folder", "item"));
        assertEquals("/folder/item", TransferPaths.destination("one", "/folder/", "item"));
    }

    @Test
    public void folderCreationAndRefreshPreserveSftpRoots() {
        assertEquals("//one", TransferPaths.folderPath("one", "//one", false));
        assertEquals("/", TransferPaths.folderPath("one", "//one", true));
        assertEquals("/a", TransferPaths.folderPath("one", "/a", true));
        assertEquals("a", TransferPaths.folderPath("one", "a", false));
        assertEquals("//one", TransferPaths.refreshPath("one", "/", true));
        assertEquals("//one", TransferPaths.refreshPath("one", "//one", false));
        assertEquals("/a", TransferPaths.refreshPath("one", "/a", true));
        assertEquals("a", TransferPaths.refreshPath("one", "/a", false));
    }

    @Test
    public void rejectsUnsafeSavedOperandsBeforeResolvingAliases() throws JSONException {
        assertFalse(selection().add("device:/storage/files/../../private"));
        assertFalse(selection().add("device:relative"));
        assertFalse(selection().add("folder:../sibling"));
        assertFalse(selection().add("one:a/./b"));
        assertFalse(selection().add("one:a\0b"));
        assertTrue(selection().add("one:"));
        assertTrue(selection().add("folder:"));
    }

    @Test
    public void rejectsTraversalAndMismatchedBasenames() {
        assertTrue(TransferPaths.validItem("photos/-file ü.txt", "-file ü.txt"));
        assertFalse(TransferPaths.validItem("photos/../file", "file"));
        assertFalse(TransferPaths.validItem("photos/file", "other"));
        assertFalse(TransferPaths.validItem("photos/file", "../file"));
        assertFalse(TransferPaths.validItem("photos/.", "."));
        assertFalse(TransferPaths.validItem("photos/..", ".."));
    }

    @Test
    public void detectsConflictingTargetsInEitherOrderAndAcrossAnEntireSelection() throws JSONException {
        TransferPaths.Selection paths = selection();
        assertTrue(paths.add("one:src/photos"));
        assertTrue(paths.add("two:src/photos"));
        assertTrue(paths.add("one:src/photos2"));
        assertFalse(paths.add("one:/src/./PHOTOS/"));
        assertFalse(paths.add("one:src/photos/subfolder"));
        assertFalse(paths.add("one:src"));
        assertFalse(paths.add("two:src/photos"));
        assertFalse(paths.add("one:"));
    }

    @Test
    public void wrappersCannotMoveOntoTheirOwnBackingFiles() throws JSONException {
        TransferPaths.Selection paths = selection();
        assertTrue(paths.add("device:/storage/example/sub/file"));
        assertFalse(paths.add("hashed:sub/file"));
        assertFalse(paths.add("chunks:file"));
        assertFalse(paths.add("chunks:"));
        assertTrue(paths.add("chunks:different"));
    }

    @Test
    public void compressCryptUnionAndCombineWrappersBlockBackingOverlaps() throws JSONException {
        TransferPaths.Selection compress = selection();
        assertTrue(compress.add("zipped:report.pdf"));
        assertFalse(compress.add("one:compressed/report.pdf"));
        assertFalse(compress.add("one:compressed"));
        assertTrue(compress.add("one:compressed/other.pdf"));

        TransferPaths.Selection crypt = selection();
        assertTrue(crypt.add("vault:a"));
        assertTrue(crypt.add("vault:b"));
        assertTrue(crypt.add("vaultAlias:file"));
        assertFalse(crypt.add("vault:docs/file"));
        assertFalse(crypt.add("vault:a/nested"));
        assertFalse(crypt.add("one:encrypted/anything"));
        assertFalse(crypt.add("one:"));
        assertFalse(crypt.add("vaultDup:x"));
        assertTrue(crypt.add("one:separate/file"));

        TransferPaths.Selection nestedCrypt = selection();
        assertTrue(nestedCrypt.add("vault2:secret"));
        assertTrue(nestedCrypt.add("vault:other"));
        assertFalse(nestedCrypt.add("vault:inner/file"));
        assertFalse(nestedCrypt.add("one:encrypted/file"));

        TransferPaths.Selection reverseCrypt = selection();
        assertTrue(reverseCrypt.add("one:encrypted/anything"));
        assertFalse(reverseCrypt.add("vault:a"));
        assertFalse(reverseCrypt.add("vault2:secret"));
        assertTrue(reverseCrypt.add("one:separate/file"));

        TransferPaths.Selection union = selection();
        assertTrue(union.add("merged:inbox"));
        assertFalse(union.add("one:u1/inbox"));
        assertFalse(union.add("two:u2/inbox/file"));
        assertTrue(union.add("one:u1/other"));

        TransferPaths.Selection combine = selection();
        assertTrue(combine.add("combo:pics/2026"));
        assertFalse(combine.add("one:media/photos/2026"));
        assertFalse(combine.add("photos:2026"));
        assertTrue(combine.add("combo:docs/2026"));
        assertFalse(combine.add("two:docs/2026"));

        TransferPaths.Selection combineRoot = selection();
        assertTrue(combineRoot.add("combo:"));
        assertFalse(combineRoot.add("one:media/photos/a"));
        assertFalse(combineRoot.add("two:docs/b"));
        assertTrue(combineRoot.add("two:other/b"));
    }

    @Test
    public void resolvesLocalStorageAndNestedAliasesBeforeComparing() throws JSONException {
        TransferPaths.Selection paths = selection();
        assertTrue(paths.add("device:/storage/example/item"));
        assertFalse(paths.add("other:/storage/example/item"));
        assertFalse(paths.add("/storage/example/item"));
        assertFalse(paths.add("folder:item"));
        assertTrue(paths.add("one:media/photos/2026/file.jpg"));
        assertFalse(paths.add("nested:file.jpg"));
        assertFalse(paths.add("photos:2026"));
        assertTrue(paths.add("nested:other.jpg"));
        assertFalse(paths.add("cycle:file"));
        assertFalse(paths.add("removed:file"));
    }
}
