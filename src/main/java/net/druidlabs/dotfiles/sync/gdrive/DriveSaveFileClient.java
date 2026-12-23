package net.druidlabs.dotfiles.sync.gdrive;

import com.google.api.client.http.ByteArrayContent;
import com.google.api.services.drive.Drive;
import com.google.api.services.drive.model.File;
import com.google.api.services.drive.model.FileList;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import net.druidlabs.dotfiles.constants.Names;
import net.druidlabs.dotfiles.sync.FetchResult;
import net.druidlabs.dotfiles.sync.exceptions.RemoteUnreadableException;
import net.druidlabs.dotfiles.sync.exceptions.SyncException;
import net.druidlabs.dotfiles.sync.gdrive.files.DriveFileUtil;
import net.druidlabs.dotfiles.sync.gdrive.files.DriveSearchQuery;

/**
 * The requests made for the save file on Google Drive: finding the app's folder and the save file in it,
 * downloading it, uploading it, creating the folder or the file when they're missing, and moving it to the bin.
 * Every failed request goes through {@link DriveErrors#requestFailure(IOException, String)}.
 * <p>
 * It sends requests and checks that what Drive answered is complete, such as an upload's checksum matching the bytes
 * sent. Logging in, and deciding what to do with what comes back (retrying a download that doesn't match its
 * checksum), stay in {@link GoogleDriveRemoteStore}.
 */
final class DriveSaveFileClient {

    private final Drive driveService;

    /**
     * @param driveService the authorised client to send every request with.
     */
    DriveSaveFileClient(@NotNull Drive driveService) {
        this.driveService = driveService;
    }

    /**
     * Finds and downloads the save file.
     *
     * @return the checksum Drive listed for the file and the bytes downloaded, or {@code null} if there is no save
     * file. They come from separate requests, so check {@link SaveFileDownload#isIntact()} before using them.
     * @throws SyncException if finding or downloading the file failed.
     */
    @Nullable SaveFileDownload download() throws SyncException {
        File dotfilesFolder = findDotfilesFolder();

        if (dotfilesFolder == null) {
            return null;
        }

        File saveFile = findSaveFile(dotfilesFolder.getId());

        if (saveFile == null) {
            return null;
        }

        Drive.Files files = driveService.files();

        try (InputStream downloadStream = files.get(saveFile.getId()).executeMediaAsInputStream()) {
            byte[] contents = DriveFileUtil.readSaveFile(downloadStream);

            return new SaveFileDownload(saveFile.getMd5Checksum(), contents);

        } catch (IOException e) {
            throw DriveErrors.requestFailure(e, "download dotfiles from Google Drive");
        }
    }

    /**
     * Finds the app's folder at the top of the user's Drive. Folders in the bin are not searched.
     *
     * @return the folder, with its ID, or {@code null} if the folder could not be found because
     * it doesn't exist.
     * @throws SyncException if the Drive search failed, found more than one dotfiles folder, or Drive's answer left
     *                       out the folder's ID.
     */
    private @Nullable File findDotfilesFolder() throws SyncException {
        List<File> folders = searchDrive(DriveFileUtil.dotfilesFolderQuery(), "files(id)", "search Google Drive");

        File folder = getResultFromSearch(folders,
                "Found multiple dotfiles folders on Drive, merge or delete the extra one");

        if (folder == null) {
            return null;
        }

        String folderId = folder.getId();

        if (folderId == null || folderId.isBlank()) {
            throw new SyncException("Google Drive left out the dotfiles folder's ID. Try again");
        }

        return folder;
    }

    /**
     * Attempts to find the save file by searching inside the specified folder. Files in the bin are not searched.
     *
     * @param dotfilesFolderId the ID of the folder to look in.
     * @return the save file with its ID and checksum, or {@code null} if the file doesn't exist.
     * @throws SyncException if a search failed, the file was found more than once, or Drive's answer left out its ID
     *                       or checksum.
     */
    private @Nullable File findSaveFile(@NotNull String dotfilesFolderId) throws SyncException {
        List<File> saveFiles = searchDrive(DriveFileUtil.saveFileQuery(dotfilesFolderId),
                "files(id, md5Checksum)", "search the dotfiles folder on Google Drive");

        File saveFile = getResultFromSearch(saveFiles,
                "Found multiple dotfiles files on Drive, merge or delete the extra one");

        if (saveFile == null) {
            return null;
        }

        String saveFileId = saveFile.getId();

        if (saveFileId == null || saveFileId.isBlank()) {
            throw new SyncException("Google Drive left out the saved file's ID. Try again");
        }

        if (saveFile.getMd5Checksum() == null) {
            throw new SyncException("Saved file on Drive does not have a checksum");
        }

        return saveFile;
    }

    /**
     * Lists the files on Drive matching a query.
     *
     * @param searchQuery the files to look for.
     * @param fields      the fields to return for each file, as a Drive fields mask such as {@code files(id)}.
     * @param action      what the search is for, completing "Failed to ..." in the error message.
     * @return the matching files, or {@code null} if Drive left the list out of its answer.
     * @throws SyncException if the request failed, as described by
     *                       {@link DriveErrors#requestFailure(IOException, String)}.
     */
    private @Nullable List<File> searchDrive(@NotNull DriveSearchQuery searchQuery, @NotNull String fields,
                                             @NotNull String action) throws SyncException {
        try {
            FileList results = driveService.files().list()
                    .setQ(searchQuery.getQueryString())
                    .setSpaces("drive")
                    .setFields(fields)
                    .execute();

            return results.getFiles();

        } catch (IOException e) {
            throw DriveErrors.requestFailure(e, action);
        }
    }

    /**
     * @param results      the files a search found.
     * @param errorMessage the message if there is more than one.
     * @return the only file found, or {@code null} if there were none.
     * @throws SyncException if the search found more than one.
     */
    private @Nullable File getResultFromSearch(@Nullable List<File> results, @NotNull String errorMessage)
            throws SyncException {

        if (results == null || results.isEmpty()) {
            return null;
        }

        if (results.size() > 1) {
            throw new SyncException(errorMessage);
        }

        return results.getFirst();
    }

    /**
     * @return the metadata for a new app folder at the top of the user's Drive, matching what
     * {@link DriveFileUtil#dotfilesFolderQuery()} looks for.
     */
    private @NotNull File dotfilesFolderMetadata() {
        File dotfilesFolderMetadata = new File();

        dotfilesFolderMetadata.setMimeType(DriveFileUtil.DRIVE_FOLDER_MIME_TYPE);
        dotfilesFolderMetadata.setName(Names.APP_NAME);
        dotfilesFolderMetadata.setParents(List.of("root"));

        return dotfilesFolderMetadata;
    }

    /**
     * @param dotfilesFolderId the ID of the app's folder.
     * @return the metadata for a new save file in that folder, matching what
     * {@link DriveFileUtil#saveFileQuery(String)} looks for.
     */
    private @NotNull File saveFileMetadata(@NotNull String dotfilesFolderId) {
        File saveFileMetadata = new File();

        saveFileMetadata.setMimeType(DriveFileUtil.DRIVE_SAVE_FILE_MIME_TYPE);
        saveFileMetadata.setName(DriveFileUtil.DRIVE_SAVE_FILENAME);
        saveFileMetadata.setParents(List.of(dotfilesFolderId));

        return saveFileMetadata;
    }

    /**
     * Creates the app's folder at the top of the user's Drive. Only called once a search found none, so it never
     * makes a second one; two machines uploading for the first time at once can, and the next search then reports
     * multiple folders.
     *
     * @return the new folder's ID.
     * @throws SyncException if the request failed, or Drive's answer left out the ID. The folder may exist by then,
     *                       and the next upload finds it.
     */
    private @NotNull String createDotfilesFolder() throws SyncException {
        try {
            File result = driveService.files()
                    .create(dotfilesFolderMetadata())
                    .setFields("id")
                    .execute();

            String folderId = result.getId();

            if (folderId == null || folderId.isBlank()) {
                throw new SyncException("Failed to create the dotfiles folder on Google Drive. Try again");
            }

            return folderId;

        } catch (IOException e) {
            throw DriveErrors.requestFailure(e, "create the dotfiles folder on Google Drive");
        }
    }

    /**
     * Creates the save file in the app's folder, in one request.
     *
     * @param dotfilesFolderId the ID of the app's folder.
     * @param contentAsBytes   the save file, from {@link DriveFileUtil#encodeForUpload(String)}.
     * @return the checksum Drive worked out for what it stored, or {@code null} if its answer left it out.
     * @throws SyncException if the request failed.
     */
    private @Nullable String createSaveFile(@NotNull String dotfilesFolderId, byte @NotNull [] contentAsBytes)
            throws SyncException {
        var byteArrayContent = new ByteArrayContent(DriveFileUtil.DRIVE_SAVE_FILE_MIME_TYPE, contentAsBytes);

        File saveFileMetadata = saveFileMetadata(dotfilesFolderId);

        try {
            Drive.Files.Create create = driveService.files()
                    .create(saveFileMetadata, byteArrayContent)
                    .setFields("md5Checksum");

            create.getMediaHttpUploader().setDirectUploadEnabled(true);

            File result = create.execute();

            return result.getMd5Checksum();

        } catch (IOException e) {
            throw DriveErrors.requestFailure(e, "upload dotfiles to Google Drive");
        }
    }

    /**
     * Replaces the save file's contents, in one request. The metadata sent is empty, so the file keeps its ID, name
     * and folder.
     *
     * @param fileId         the save file's ID.
     * @param contentAsBytes the save file, from {@link DriveFileUtil#encodeForUpload(String)}.
     * @return the checksum Drive worked out for what it stored, or {@code null} if its answer left it out.
     * @throws SyncException if the request failed, including a 404 if the file was deleted since the search.
     */
    private @Nullable String updateSaveFile(@NotNull String fileId, byte @NotNull [] contentAsBytes)
            throws SyncException {
        var byteArrayContent = new ByteArrayContent(DriveFileUtil.DRIVE_SAVE_FILE_MIME_TYPE, contentAsBytes);

        try {
            Drive.Files.Update update = driveService.files()
                    .update(fileId, new File(), byteArrayContent)
                    .setFields("md5Checksum");

            update.getMediaHttpUploader().setDirectUploadEnabled(true);

            File result = update.execute();

            return result.getMd5Checksum();

        } catch (IOException e) {
            throw DriveErrors.requestFailure(e, "upload dotfiles to Google Drive");
        }
    }

    /**
     * Uploads the save file, replacing the one on Drive. The folder and the file are each created if they're
     * missing, such as when the file was put in the bin but the folder wasn't. It doesn't check whether another
     * machine uploaded since the last fetch; that is up to the caller.
     *
     * @param content the save file to upload.
     * @return the save file's new checksum, the tag a later fetch will report.
     * @throws SyncException if the content is too large to fetch back, a request failed, or the checksum Drive
     *                       answered with doesn't match the bytes sent.
     */
    @NotNull String uploadSaveFile(@NotNull String content) throws SyncException {
        byte[] contentAsBytes = DriveFileUtil.encodeForUpload(content);

        File dotfilesFolder = findDotfilesFolder();

        String folderId = (dotfilesFolder == null) ? createDotfilesFolder() : dotfilesFolder.getId();

        //A folder created just now is empty, so there's no file to search for
        File saveFile = (dotfilesFolder == null) ? null : findSaveFile(folderId);

        String checksum = (saveFile == null)
                ? createSaveFile(folderId, contentAsBytes)
                : updateSaveFile(saveFile.getId(), contentAsBytes);

        if (checksum == null || !checksum.equals(DriveFileUtil.md5Hex(contentAsBytes))) {
            throw new SyncException("Failed to upload dotfiles to Google Drive, "
                    + "the copy on Drive doesn't match what was sent. Try again");
        }

        return checksum;
    }

    /**
     * Moves the save file to the bin, leaving the folder, so the next upload creates a new file in it. Drive keeps a
     * binned file for 30 days. It doesn't check whether another machine uploaded since the last fetch; that is up to
     * the caller.
     *
     * @throws SyncException if there is no save file, a request failed, or Drive's answer doesn't say the file is in
     *                       the bin.
     */
    void trashSaveFile() throws SyncException {
        File dotfilesFolder = findDotfilesFolder();

        File saveFile = (dotfilesFolder == null) ? null : findSaveFile(dotfilesFolder.getId());

        if (saveFile == null) {
            throw new SyncException("Failed to move the save file on Google Drive to the bin, there is none");
        }

        File result;

        try {
            result = driveService.files()
                    .update(saveFile.getId(), new File().setTrashed(true))
                    .setFields("trashed")
                    .execute();

        } catch (IOException e) {
            throw DriveErrors.requestFailure(e, "move the save file on Google Drive to the bin");
        }

        if (!Boolean.TRUE.equals(result.getTrashed())) {
            throw new SyncException("Failed to move the save file on Google Drive to the bin, "
                    + "Google Drive didn't confirm it. Try again");
        }
    }

    /**
     * A downloaded save file, with the checksum Drive listed for it.
     *
     * @param tag      the file's {@code md5Checksum} from the search.
     * @param contents the bytes downloaded.
     */
    record SaveFileDownload(@NotNull String tag, byte[] contents) {

        /**
         * @return whether the bytes match the listed checksum. They don't if another machine uploaded between the
         * search and the download, or if the download arrived damaged.
         */
        boolean isIntact() {
            return DriveFileUtil.md5Hex(contents).equals(tag);
        }

        /**
         * @return the download as a fetch result, with the contents read as UTF-8.
         * @throws RemoteUnreadableException if the contents aren't UTF-8 text. They're refused rather than read with
         *                                   replacement characters, which a pull would then save as the dotfiles'
         *                                   contents, the same way a {@code .files} or a backup that isn't UTF-8 is.
         */
        @NotNull FetchResult toFetchResult() throws RemoteUnreadableException {
            try {
                //A new decoder reports malformed input rather than replacing it
                String content = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(contents)).toString();

                return new FetchResult(tag, content);

            } catch (CharacterCodingException e) {
                throw new RemoteUnreadableException("Failed to read the dotfiles on Google Drive. The save file "
                        + "isn't valid UTF-8 text. Fix or delete it on Google Drive, then try again", e);
            }
        }
    }
}
