package net.druidlabs.dotfiles.sync.gdrive.files;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import net.druidlabs.dotfiles.sync.exceptions.SyncException;

/**
 * What Drive receives and returns is a contract: the queries must keep finding the folder and file earlier builds
 * created, or every synced copy looks missing and the next push makes a second one, and the checksum must be in the
 * form Drive gives {@code md5Checksum} in, or every fetch fails as damaged.
 */
class DriveFileUtilTest {

    @Test
    void md5Hex_ofEmptyInput_isDrivesLowerCaseHexForm() {
        assertEquals("d41d8cd98f00b204e9800998ecf8427e", DriveFileUtil.md5Hex(new byte[0]));
    }

    @Test
    void md5Hex_ofText_matchesKnownDigest() {
        byte[] bytes = "The quick brown fox jumps over the lazy dog".getBytes(StandardCharsets.UTF_8);

        assertEquals("9e107d9d372bb6826bd81d3542a419d6", DriveFileUtil.md5Hex(bytes));
    }

    @Test
    void readSaveFile_atTheLimit_readsEverything() throws Exception {
        byte[] contents = new byte[DriveFileUtil.MAX_SAVE_FILE_BYTES];

        assertEquals(contents.length, DriveFileUtil.readSaveFile(new ByteArrayInputStream(contents)).length);
    }

    @Test
    void readSaveFile_oneBytePastTheLimit_shouldRefuseRunawayFile() {
        byte[] contents = new byte[DriveFileUtil.MAX_SAVE_FILE_BYTES + 1];

        assertThrows(SyncException.class, () -> DriveFileUtil.readSaveFile(new ByteArrayInputStream(contents)));
    }

    @Test
    void maxSaveFileBytes_shouldStayWhatEarlierBuildsUploadAndFetch() {
        // Another machine may run an older or newer build: a lower limit there refuses files this one uploaded
        assertEquals(16 * 1024 * 1024, DriveFileUtil.MAX_SAVE_FILE_BYTES);
    }

    @Test
    void encodeForUpload_atTheLimit_returnsEveryByte() throws Exception {
        String content = "a".repeat(DriveFileUtil.MAX_SAVE_FILE_BYTES);

        assertEquals(DriveFileUtil.MAX_SAVE_FILE_BYTES, DriveFileUtil.encodeForUpload(content).length);
    }

    @Test
    void encodeForUpload_oneBytePastTheLimit_shouldRefuseAndNameTheLimit() {
        String content = "a".repeat(DriveFileUtil.MAX_SAVE_FILE_BYTES + 1);

        SyncException e = assertThrows(SyncException.class, () -> DriveFileUtil.encodeForUpload(content));

        assertTrue(e.getMessage().contains("16 MB"), e.getMessage());
    }

    @Test
    void encodeForUpload_underTheLimitInCharactersButOverInBytes_shouldRefuse() {
        // 'é' is two bytes in UTF-8, so this is half the limit in characters and one character more
        String content = "é".repeat(DriveFileUtil.MAX_SAVE_FILE_BYTES / 2 + 1);

        assertTrue(content.length() < DriveFileUtil.MAX_SAVE_FILE_BYTES);
        assertThrows(SyncException.class, () -> DriveFileUtil.encodeForUpload(content));
    }

    @Test
    void encodeForUpload_nonAsciiContents_shouldComeBackUnchangedFromAFetch() throws Exception {
        String content = "[{\"key\":\"gitconfig\",\"fileContents\":\"name = José Ñúñez ✓ 日本\"}]";

        byte[] uploaded = DriveFileUtil.encodeForUpload(content);
        byte[] fetched = DriveFileUtil.readSaveFile(new ByteArrayInputStream(uploaded));

        assertEquals(content, new String(fetched, StandardCharsets.UTF_8));
        assertEquals(DriveFileUtil.md5Hex(uploaded), DriveFileUtil.md5Hex(fetched));
    }

    @Test
    void encodeForUpload_null_shouldThrow() {
        assertThrows(IllegalArgumentException.class, () -> DriveFileUtil.encodeForUpload(null));
    }

    @Test
    void dotfilesFolderQuery_shouldKeepFindingTheFolderEarlierBuildsCreated() {
        String expected = "name = 'dotfiles' and mimeType = 'application/vnd.google-apps.folder' "
                + "and 'root' in parents and trashed = false";

        assertEquals(expected, DriveFileUtil.dotfilesFolderQuery().getQueryString());
    }

    @Test
    void saveFileQuery_shouldKeepFindingTheFileEarlierBuildsCreated() {
        String expected = "name = 'dotfiles.json' and '1AbC-x_9' in parents and trashed = false";

        assertEquals(expected, DriveFileUtil.saveFileQuery("1AbC-x_9").getQueryString());
    }
}
