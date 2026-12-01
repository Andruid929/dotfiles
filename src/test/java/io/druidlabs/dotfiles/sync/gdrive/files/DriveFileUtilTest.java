package io.druidlabs.dotfiles.sync.gdrive.files;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import io.druidlabs.dotfiles.sync.exceptions.SyncException;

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
