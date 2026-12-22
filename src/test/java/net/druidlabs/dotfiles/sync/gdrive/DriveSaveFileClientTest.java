package net.druidlabs.dotfiles.sync.gdrive;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.api.client.http.LowLevelHttpRequest;
import com.google.api.client.http.LowLevelHttpResponse;
import com.google.api.client.json.Json;
import com.google.api.client.testing.http.MockHttpTransport;
import com.google.api.client.testing.http.MockLowLevelHttpRequest;
import com.google.api.client.testing.http.MockLowLevelHttpResponse;
import com.google.api.services.drive.Drive;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.zip.GZIPInputStream;

import net.druidlabs.dotfiles.sync.exceptions.RemoteUnreadableException;
import net.druidlabs.dotfiles.sync.exceptions.SyncException;
import net.druidlabs.dotfiles.sync.gdrive.DriveSaveFileClient.SaveFileDownload;
import net.druidlabs.dotfiles.sync.gdrive.files.DriveFileUtil;

/**
 * Runs the client against a Drive that answers each request with the next scripted answer and records what it was
 * sent, so each test checks both what comes back and which requests went out. The answers are shaped like the real
 * Drive's, checked against it on 2026-12-02.
 * <p>
 * What matters most here is the upload never returning a tag for content Drive didn't store, and never sending a
 * request it shouldn't: an upload over a file found twice, or a second folder created beside the first.
 */
class DriveSaveFileClientTest {

    /**
     * A save file with non-ASCII contents, so a checksum worked out on anything but its UTF-8 bytes would differ.
     */
    private static final String SAVE_FILE = "[{\"key\":\"bashrc\",\"fileContents\":\"export PS1='café> '\","
            + "\"filePath\":\"~\",\"filename\":\".bashrc\"}]";

    private static final String SAVE_FILE_MD5 = DriveFileUtil.md5Hex(SAVE_FILE.getBytes(StandardCharsets.UTF_8));

    private static final String FOLDER_ID = "folder-id";

    private static final String FILE_ID = "file-id";

    private static final String NO_FILES = "{\"files\":[]}";

    private static final String ONE_FOLDER = "{\"files\":[{\"id\":\"" + FOLDER_ID + "\"}]}";

    private static final String ONE_SAVE_FILE = saveFileListing(FILE_ID, SAVE_FILE_MD5);

    private static String saveFileListing(String id, String md5) {
        return "{\"files\":[{\"id\":\"" + id + "\",\"md5Checksum\":\"" + md5 + "\"}]}";
    }

    private static String checksumAnswer(String md5) {
        return "{\"md5Checksum\":\"" + md5 + "\"}";
    }

    /**
     * Drive's error body, as the real Drive sends it.
     */
    private static String driveError(int status, String reason) {
        return "{\"error\":{\"code\":" + status + ",\"message\":\"m\",\"errors\":[{\"reason\":\"" + reason
                + "\",\"message\":\"m\"}]}}";
    }

    // Upload: which requests go out

    @Test
    void existingSaveFile_shouldBeUpdatedInPlace() throws SyncException {
        ScriptedDrive drive = new ScriptedDrive()
                .answer(ONE_FOLDER)
                .answer(ONE_SAVE_FILE)
                .answer(checksumAnswer(SAVE_FILE_MD5));

        assertEquals(SAVE_FILE_MD5, drive.client().uploadSaveFile(SAVE_FILE));

        assertEquals(3, drive.sent.size());
        assertTrue(drive.sent.get(1).query().contains("'" + FOLDER_ID + "' in parents"));

        SentRequest update = drive.sent.get(2);

        assertEquals("PATCH", update.method());
        assertTrue(update.url().contains("/upload/drive/v3/files/" + FILE_ID + "?"), update.url());
        assertTrue(update.body().contains(SAVE_FILE), "The save file wasn't sent as UTF-8");
        assertFalse(update.body().contains(DriveFileUtil.DRIVE_SAVE_FILENAME),
                "An update should leave the file's name and folder alone");
    }

    @Test
    void saveFileInTheBin_shouldBeCreatedInTheFolderThatIsLeft() throws SyncException {
        ScriptedDrive drive = new ScriptedDrive()
                .answer(ONE_FOLDER)
                .answer(NO_FILES)
                .answer(checksumAnswer(SAVE_FILE_MD5));

        assertEquals(SAVE_FILE_MD5, drive.client().uploadSaveFile(SAVE_FILE));

        assertEquals(3, drive.sent.size());

        SentRequest create = drive.sent.get(2);

        assertEquals("POST", create.method());
        assertTrue(create.url().contains("/upload/drive/v3/files?"), create.url());
        assertTrue(create.body().contains("\"" + DriveFileUtil.DRIVE_SAVE_FILENAME + "\""));
        assertTrue(create.body().contains("\"parents\":[\"" + FOLDER_ID + "\"]"), create.body());
        assertTrue(create.body().contains(SAVE_FILE));
    }

    @Test
    void firstUploadToADrive_shouldCreateTheFolderThenTheFileInIt_withoutSearchingTheNewFolder()
            throws SyncException {

        ScriptedDrive drive = new ScriptedDrive()
                .answer(NO_FILES)
                .answer("{\"id\":\"new-folder-id\"}")
                .answer(checksumAnswer(SAVE_FILE_MD5));

        assertEquals(SAVE_FILE_MD5, drive.client().uploadSaveFile(SAVE_FILE));

        assertEquals(3, drive.sent.size(), "A folder created just now is empty, so it shouldn't be searched");

        SentRequest folder = drive.sent.get(1);

        assertEquals("POST", folder.method());
        assertTrue(folder.url().startsWith("https://www.googleapis.com/drive/v3/files?"), folder.url());
        assertTrue(folder.body().contains(DriveFileUtil.DRIVE_FOLDER_MIME_TYPE));
        assertTrue(folder.body().contains("\"parents\":[\"root\"]"), folder.body());

        assertTrue(drive.sent.get(2).body().contains("\"parents\":[\"new-folder-id\"]"),
                "The file should go in the folder just created");
    }

    // Upload: never returning a tag for content Drive didn't store

    @Test
    void checksumFromDriveNotMatchingWhatWasSent_shouldThrow() {
        ScriptedDrive drive = new ScriptedDrive()
                .answer(ONE_FOLDER)
                .answer(ONE_SAVE_FILE)
                .answer(checksumAnswer("0123456789abcdef0123456789abcdef"));

        SyncException e = assertThrows(SyncException.class, () -> drive.client().uploadSaveFile(SAVE_FILE));

        assertTrue(e.getMessage().contains("doesn't match what was sent"), e.getMessage());
    }

    @Test
    void driveLeavingOutTheChecksum_shouldThrow() {
        ScriptedDrive drive = new ScriptedDrive()
                .answer(ONE_FOLDER)
                .answer(NO_FILES)
                .answer("{}");

        assertThrows(SyncException.class, () -> drive.client().uploadSaveFile(SAVE_FILE));
    }

    // Upload: stopping before writing anything

    @Test
    void dotfilesTooLargeToFetchBack_shouldBeRefusedBeforeAnyRequest() {
        ScriptedDrive drive = new ScriptedDrive();

        String tooLarge = "a".repeat(DriveFileUtil.MAX_SAVE_FILE_BYTES + 1);

        assertThrows(SyncException.class, () -> drive.client().uploadSaveFile(tooLarge));

        assertTrue(drive.sent.isEmpty(), "Refusing it shouldn't need the network");
    }

    @Test
    void twoDotfilesFolders_shouldStopBeforeUploading() {
        ScriptedDrive drive = new ScriptedDrive()
                .answer("{\"files\":[{\"id\":\"one\"},{\"id\":\"two\"}]}");

        SyncException e = assertThrows(SyncException.class, () -> drive.client().uploadSaveFile(SAVE_FILE));

        assertEquals("Found more than one dotfiles folder on Google Drive, merge them or delete the extra one",
                e.getMessage());
        assertEquals(1, drive.sent.size());
    }

    @Test
    void twoSaveFiles_shouldStopBeforeUploading() {
        ScriptedDrive drive = new ScriptedDrive()
                .answer(ONE_FOLDER)
                .answer("{\"files\":[{\"id\":\"one\",\"md5Checksum\":\"" + SAVE_FILE_MD5 + "\"},"
                        + "{\"id\":\"two\",\"md5Checksum\":\"" + SAVE_FILE_MD5 + "\"}]}");

        SyncException e = assertThrows(SyncException.class, () -> drive.client().uploadSaveFile(SAVE_FILE));

        assertEquals("Found more than one save file in the dotfiles folder on Google Drive, merge them or delete the "
                + "extra one", e.getMessage());
        assertEquals(2, drive.sent.size());
    }

    @Test
    void folderListedWithoutItsId_shouldStopBeforeSearchingInIt() {
        ScriptedDrive drive = new ScriptedDrive().answer("{\"files\":[{}]}");

        SyncException e = assertThrows(SyncException.class, () -> drive.client().uploadSaveFile(SAVE_FILE));

        assertEquals("Google Drive left out the dotfiles folder's ID. Try again", e.getMessage());
        assertEquals(1, drive.sent.size(), "Nothing should be searched for, created or uploaded without the folder");
    }

    @Test
    void saveFileListedWithoutItsId_shouldStopBeforeUploading() {
        ScriptedDrive drive = new ScriptedDrive()
                .answer(ONE_FOLDER)
                .answer("{\"files\":[{\"md5Checksum\":\"" + SAVE_FILE_MD5 + "\"}]}");

        SyncException e = assertThrows(SyncException.class, () -> drive.client().uploadSaveFile(SAVE_FILE));

        assertTrue(e.getMessage().contains("left out the save file's ID"), e.getMessage());
        assertEquals(2, drive.sent.size());
    }

    @Test
    void createdFolderWithoutItsId_shouldStopBeforeCreatingTheFile() {
        ScriptedDrive drive = new ScriptedDrive()
                .answer(NO_FILES)
                .answer("{}");

        SyncException e = assertThrows(SyncException.class, () -> drive.client().uploadSaveFile(SAVE_FILE));

        assertEquals("Failed to create the dotfiles folder on Google Drive. Try again", e.getMessage());
        assertEquals(2, drive.sent.size(), "A file with no folder to go in shouldn't be created");
    }

    // Upload: failed requests

    @Test
    void driveFullWhileCreatingTheFolder_shouldSaySoAndNameTheFolder() {
        ScriptedDrive drive = new ScriptedDrive()
                .answer(NO_FILES)
                .answer(403, driveError(403, "storageQuotaExceeded"));

        SyncException e = assertThrows(SyncException.class, () -> drive.client().uploadSaveFile(SAVE_FILE));

        assertEquals("Failed to create the dotfiles folder on Google Drive because your Google Drive is full. "
                + "Free up space and try again", e.getMessage());
    }

    @Test
    void saveFileDeletedBetweenTheSearchAndTheUpdate_shouldSayItWasRemoved() {
        ScriptedDrive drive = new ScriptedDrive()
                .answer(ONE_FOLDER)
                .answer(ONE_SAVE_FILE)
                .answer(404, driveError(404, "notFound"));

        SyncException e = assertThrows(SyncException.class, () -> drive.client().uploadSaveFile(SAVE_FILE));

        assertEquals("Failed to upload dotfiles to Google Drive because the file was removed from Google Drive in "
                + "the meantime. Try again", e.getMessage());
        assertEquals(3, drive.sent.size(), "A failed upload shouldn't be retried, it may have gone through");
    }

    // Download

    @Test
    void downloadWithNoFolder_shouldFindNothing() throws SyncException {
        ScriptedDrive drive = new ScriptedDrive().answer(NO_FILES);

        assertNull(drive.client().download());
        assertEquals(1, drive.sent.size());
    }

    @Test
    void downloadWithTheSaveFileInTheBin_shouldFindNothing() throws SyncException {
        ScriptedDrive drive = new ScriptedDrive()
                .answer(ONE_FOLDER)
                .answer(NO_FILES);

        assertNull(drive.client().download());
    }

    @Test
    void download_shouldReturnTheListedChecksumAndTheBytes() throws SyncException {
        byte[] bytes = SAVE_FILE.getBytes(StandardCharsets.UTF_8);

        ScriptedDrive drive = new ScriptedDrive()
                .answer(ONE_FOLDER)
                .answer(ONE_SAVE_FILE)
                .media(bytes);

        SaveFileDownload download = drive.client().download();

        assertEquals(SAVE_FILE_MD5, download.tag());
        assertArrayEquals(bytes, download.contents());
        assertTrue(download.isIntact());
        assertEquals(SAVE_FILE, download.toFetchResult().content());

        assertTrue(drive.sent.get(2).url().contains("/drive/v3/files/" + FILE_ID + "?"), drive.sent.get(2).url());
        assertTrue(drive.sent.get(2).url().contains("alt=media"));
    }

    @Test
    void saveFileThatIsNotUtf8_shouldBeRefusedRatherThanReadWithReplacementCharacters() throws SyncException {
        //"café" saved as Latin-1 by an editor on another machine: the é is a lone 0xE9, which isn't UTF-8
        byte[] latin1 = SAVE_FILE.getBytes(StandardCharsets.ISO_8859_1);

        ScriptedDrive drive = new ScriptedDrive()
                .answer(ONE_FOLDER)
                .answer(saveFileListing(FILE_ID, DriveFileUtil.md5Hex(latin1)))
                .media(latin1);

        SaveFileDownload download = drive.client().download();

        assertTrue(download.isIntact(), "Drive stored these bytes, so the checksum matches");

        RemoteUnreadableException e = assertThrows(RemoteUnreadableException.class, download::toFetchResult);

        assertEquals("Failed to read the dotfiles on Google Drive. The save file isn't valid UTF-8 text. Fix or delete "
                + "it on Google Drive, then try again", e.getMessage());
    }

    @Test
    void saveFileChangedBetweenTheSearchAndTheDownload_shouldNotBeIntact() throws SyncException {
        ScriptedDrive drive = new ScriptedDrive()
                .answer(ONE_FOLDER)
                .answer(ONE_SAVE_FILE)
                .media("[]".getBytes(StandardCharsets.UTF_8));

        assertFalse(drive.client().download().isIntact());
    }

    @Test
    void downloadWithTheFolderListedWithoutItsId_shouldThrowRatherThanFindNothing() {
        ScriptedDrive drive = new ScriptedDrive().answer("{\"files\":[{}]}");

        SyncException e = assertThrows(SyncException.class, () -> drive.client().download());

        assertEquals("Google Drive left out the dotfiles folder's ID. Try again", e.getMessage());
        assertEquals(1, drive.sent.size());
    }

    @Test
    void saveFileListedWithoutAChecksum_shouldNotBeDownloaded() {
        ScriptedDrive drive = new ScriptedDrive()
                .answer(ONE_FOLDER)
                .answer("{\"files\":[{\"id\":\"" + FILE_ID + "\"}]}");

        SyncException e = assertThrows(SyncException.class, () -> drive.client().download());

        assertEquals("Google Drive left out the save file's checksum. Try again", e.getMessage());
        assertEquals(2, drive.sent.size());
    }

    // Trash: undoing a first push

    @Test
    void trash_shouldMoveOnlyTheSaveFileToTheBin() throws SyncException {
        ScriptedDrive drive = new ScriptedDrive()
                .answer(ONE_FOLDER)
                .answer(ONE_SAVE_FILE)
                .answer("{\"trashed\":true}");

        drive.client().trashSaveFile();

        assertEquals(3, drive.sent.size());

        SentRequest trash = drive.sent.get(2);

        assertEquals("PATCH", trash.method());
        assertTrue(trash.url().startsWith("https://www.googleapis.com/drive/v3/files/" + FILE_ID + "?"), trash.url());
        assertTrue(trash.body().contains("\"trashed\":true"), trash.body());
        assertFalse(trash.url().contains(FOLDER_ID), "The folder should stay, for the next upload to use");
    }

    @Test
    void trashWithNoFolder_shouldThrowWithoutTrashingAnything() {
        ScriptedDrive drive = new ScriptedDrive().answer(NO_FILES);

        SyncException e = assertThrows(SyncException.class, () -> drive.client().trashSaveFile());

        assertEquals("Failed to move the save file on Google Drive to the bin, there is none", e.getMessage());
        assertEquals(1, drive.sent.size());
    }

    @Test
    void trashWithTheSaveFileAlreadyInTheBin_shouldThrowWithoutTrashingAnything() {
        //Binned by hand since the last fetch
        ScriptedDrive drive = new ScriptedDrive()
                .answer(ONE_FOLDER)
                .answer(NO_FILES);

        assertThrows(SyncException.class, () -> drive.client().trashSaveFile());
        assertEquals(2, drive.sent.size());
    }

    @Test
    void trashWithTwoSaveFiles_shouldStopBeforeTrashingEither() {
        ScriptedDrive drive = new ScriptedDrive()
                .answer(ONE_FOLDER)
                .answer("{\"files\":[{\"id\":\"one\",\"md5Checksum\":\"" + SAVE_FILE_MD5 + "\"},"
                        + "{\"id\":\"two\",\"md5Checksum\":\"" + SAVE_FILE_MD5 + "\"}]}");

        SyncException e = assertThrows(SyncException.class, () -> drive.client().trashSaveFile());

        assertEquals("Found more than one save file in the dotfiles folder on Google Drive, merge them or delete the "
                + "extra one", e.getMessage());
        assertEquals(2, drive.sent.size());
    }

    @Test
    void trashNotConfirmedByDrive_shouldThrow() {
        ScriptedDrive drive = new ScriptedDrive()
                .answer(ONE_FOLDER)
                .answer(ONE_SAVE_FILE)
                .answer("{}");

        SyncException e = assertThrows(SyncException.class, () -> drive.client().trashSaveFile());

        assertTrue(e.getMessage().contains("didn't confirm it"), e.getMessage());
    }

    @Test
    void saveFileDeletedBetweenTheSearchAndTheTrash_shouldSayItWasRemoved() {
        ScriptedDrive drive = new ScriptedDrive()
                .answer(ONE_FOLDER)
                .answer(ONE_SAVE_FILE)
                .answer(404, driveError(404, "notFound"));

        SyncException e = assertThrows(SyncException.class, () -> drive.client().trashSaveFile());

        assertEquals("Failed to move the save file on Google Drive to the bin because the file was removed from "
                + "Google Drive in the meantime. Try again", e.getMessage());
    }

    /**
     * A request the client sent.
     *
     * @param body the request body as text, empty for a request with none.
     */
    private record SentRequest(String method, String url, String body) {

        /**
         * @return the search query in the URL, decoded.
         */
        String query() {
            return URLDecoder.decode(url, StandardCharsets.UTF_8);
        }
    }

    /**
     * A Drive that answers each request with the next scripted answer, and fails the test on a request it has no
     * answer for, so an unexpected extra request can't pass unnoticed.
     */
    private static final class ScriptedDrive extends MockHttpTransport {

        private final Deque<MockLowLevelHttpResponse> answers = new ArrayDeque<>();

        private final List<SentRequest> sent = new ArrayList<>();

        ScriptedDrive answer(String json) {
            return answer(200, json);
        }

        ScriptedDrive answer(int status, String json) {
            answers.add(new MockLowLevelHttpResponse()
                    .setStatusCode(status)
                    .setContentType(Json.MEDIA_TYPE)
                    .setContent(json));

            return this;
        }

        ScriptedDrive media(byte[] bytes) {
            answers.add(new MockLowLevelHttpResponse()
                    .setContentType("application/octet-stream")
                    .setContent(bytes));

            return this;
        }

        DriveSaveFileClient client() {
            Drive driveService = new Drive.Builder(this, GoogleDriveRemoteStore.GSON_FACTORY, null)
                    .setApplicationName("dotfiles-test")
                    .build();

            return new DriveSaveFileClient(driveService);
        }

        @Override
        public LowLevelHttpRequest buildRequest(String method, String url) {
            return new MockLowLevelHttpRequest(url) {

                @Override
                public LowLevelHttpResponse execute() throws IOException {
                    sent.add(new SentRequest(method, url, bodyAsUtf8()));

                    MockLowLevelHttpResponse answer = answers.poll();

                    if (answer == null) {
                        throw new AssertionError("Unexpected request: " + method + " " + url);
                    }

                    return answer;
                }

                /**
                 * The mock's own {@code getContentAsString()} reads a body with no charset, such as an upload's
                 * {@code multipart/related}, as ISO-8859-1, which would garble the save file's non-ASCII text.
                 */
                private String bodyAsUtf8() throws IOException {
                    if (getStreamingContent() == null) {
                        return "";
                    }

                    ByteArrayOutputStream out = new ByteArrayOutputStream();

                    getStreamingContent().writeTo(out);

                    byte[] bytes = out.toByteArray();

                    String encoding = getContentEncoding();

                    if (encoding != null && encoding.contains("gzip")) {
                        try (InputStream unzipped = new GZIPInputStream(new ByteArrayInputStream(bytes))) {
                            bytes = unzipped.readAllBytes();
                        }
                    }

                    return new String(bytes, StandardCharsets.UTF_8);
                }
            };
        }
    }
}
