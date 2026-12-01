package io.druidlabs.dotfiles.sync.gdrive.files;

import static io.github.andruid929.leutils.stringutil.StringFormatter.interpolate;

import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

import io.druidlabs.dotfiles.constants.Names;
import io.druidlabs.dotfiles.sync.exceptions.SyncException;

/**
 * Names, queries and checksums for the folder and save file sync keeps on Google Drive.
 */
public final class DriveFileUtil {

    /**
     * The MIME type Drive gives folders.
     */
    public static final String DRIVE_FOLDER_MIME_TYPE = "application/vnd.google-apps.folder";

    /**
     * The name of the save file inside the {@link Names#APP_NAME} folder on Drive.
     */
    public static final String DRIVE_SAVE_FILENAME = Names.APP_NAME + ".json";

    /**
     * The largest save file a fetch reads, 16 MiB. Real ones are a few kilobytes, so this only stops a damaged or
     * runaway file from filling memory. An upload must refuse anything larger, or it would write a file no fetch can
     * read back.
     */
    public static final int MAX_SAVE_FILE_BYTES = 16 * 1024 * 1024;

    private static final String MD5_ALGORITHM = "MD5";

    private DriveFileUtil() {
        //Utility classes cannot be instantiated
    }

    /**
     * @return the query for the app's folder at the top of the user's Drive, left out if it's in the bin.
     */
    public static @NotNull DriveSearchQuery dotfilesFolderQuery() {
        return new DriveSearchQuery.Builder("name = '{}'", Names.APP_NAME)
                .and("mimeType = '{}'", DRIVE_FOLDER_MIME_TYPE)
                .and("'root' in parents")
                .and("trashed = false")
                .build();
    }

    /**
     * @param folderId the Drive ID of the app's folder, from {@link #dotfilesFolderQuery()}.
     * @return the query for the save file in that folder, left out if it's in the bin.
     */
    public static @NotNull DriveSearchQuery saveFileQuery(@NotNull String folderId) {
        return new DriveSearchQuery.Builder("name = '{}'", DRIVE_SAVE_FILENAME)
                .and("'{}' in parents", folderId)
                .and("trashed = false")
                .build();
    }

    /**
     * Reads a downloaded save file, stopping one byte past {@link #MAX_SAVE_FILE_BYTES}. The limit is checked while
     * reading rather than against the size Drive lists, since the file can change between the search and the
     * download.
     *
     * @param downloadStream the download.
     * @return everything in the stream.
     * @throws IOException   if reading failed.
     * @throws SyncException if the stream holds more than {@link #MAX_SAVE_FILE_BYTES}.
     */
    public static byte @NotNull [] readSaveFile(@NotNull InputStream downloadStream)
            throws IOException, SyncException {

        byte[] contents = downloadStream.readNBytes(MAX_SAVE_FILE_BYTES + 1);

        if (contents.length > MAX_SAVE_FILE_BYTES) {
            int limitInMib = MAX_SAVE_FILE_BYTES / (1024 * 1024);

            throw new SyncException(interpolate("The save file on Google Drive is over {} MiB, far larger than "
                    + "dotfiles ever uploads. Check what's in the dotfiles folder on Drive", limitInMib));
        }

        return contents;
    }

    /**
     * @param bytes the bytes to hash.
     * @return their MD5 hash as lower-case hex, the form Drive gives a file's {@code md5Checksum} in.
     * @throws IllegalStateException if MD5 is unavailable, which every Java runtime is required to support.
     */
    public static @NotNull String md5Hex(byte[] bytes) {
        try {
            byte[] md5Hash = MessageDigest.getInstance(MD5_ALGORITHM)
                    .digest(bytes);

            return HexFormat.of().formatHex(md5Hash);

        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("MD5 is supposed to be supported", e);
        }
    }
}
