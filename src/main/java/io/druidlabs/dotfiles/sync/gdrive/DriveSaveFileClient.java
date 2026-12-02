package io.druidlabs.dotfiles.sync.gdrive;

import com.google.api.services.drive.Drive;
import com.google.api.services.drive.model.File;
import com.google.api.services.drive.model.FileList;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import io.druidlabs.dotfiles.sync.FetchResult;
import io.druidlabs.dotfiles.sync.exceptions.SyncException;
import io.druidlabs.dotfiles.sync.gdrive.files.DriveFileUtil;
import io.druidlabs.dotfiles.sync.gdrive.files.DriveSearchQuery;

/**
 * The requests made for the save file on Google Drive: finding the app's folder and the save file in it, and
 * downloading it. Every failed request goes through {@link DriveErrors#requestFailure(IOException, String)}.
 * <p>
 * It only sends requests. Logging in, and deciding what to do with what comes back (retrying a download that doesn't
 * match its checksum), stay in {@link GoogleDriveRemoteStore}.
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
     * @throws SyncException if the Drive search failed or found more than one dotfiles folder.
     */
    private @Nullable File findDotfilesFolder() throws SyncException {
        List<File> folders = searchDrive(DriveFileUtil.dotfilesFolderQuery(), "files(id)", "search Google Drive");

        return getResultFromSearch(folders,
                "Found multiple dotfiles folders on Drive, merge or delete the extra one");
    }

    /**
     * Attempts to find the save file by searching inside the specified folder. Files in the bin are not searched.
     *
     * @param dotfilesFolderId the ID of the folder to look in.
     * @return the save file with its ID and checksum, or {@code null} if the file doesn't exist.
     * @throws SyncException            if a search failed, the file was found more than once, or the file has no
     *                                  checksum.
     * @throws IllegalArgumentException if {@code dotfilesFolderId} is null or blank, such as the ID of a folder whose
     *                                  request didn't ask for the {@code id} field.
     */
    private @Nullable File findSaveFile(@NotNull String dotfilesFolderId) throws SyncException {
        //noinspection ConstantValue
        if (dotfilesFolderId == null || dotfilesFolderId.isBlank()) {
            throw new IllegalArgumentException("Dotfiles folder ID is required");
        }

        List<File> saveFiles = searchDrive(DriveFileUtil.saveFileQuery(dotfilesFolderId),
                "files(id, md5Checksum)", "search the dotfiles folder on Google Drive");

        File saveFile = getResultFromSearch(saveFiles,
                "Found multiple dotfiles files on Drive, merge or delete the extra one");

        if (saveFile == null) {
            return null;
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
         */
        @NotNull FetchResult toFetchResult() {
            return new FetchResult(tag, new String(contents, StandardCharsets.UTF_8));
        }
    }
}
