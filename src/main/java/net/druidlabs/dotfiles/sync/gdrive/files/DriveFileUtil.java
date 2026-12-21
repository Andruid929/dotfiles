package net.druidlabs.dotfiles.sync.gdrive.files;

import static io.github.andruid929.leutils.stringutil.StringFormatter.interpolate;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

import io.github.andruid929.leutils.data.DataUnit;
import io.github.andruid929.leutils.data.DataUnitConversion;
import net.druidlabs.dotfiles.constants.Names;
import net.druidlabs.dotfiles.sync.exceptions.SyncException;

/**
 * Names, queries and checksums for the folder and save file sync keeps on Google Drive.
 */
public final class DriveFileUtil {

    /**
     * The MIME type Drive gives folders.
     */
    public static final String DRIVE_FOLDER_MIME_TYPE = "application/vnd.google-apps.folder";

    /**
     * The MIME type for dotfiles save file content and file type.
     */
    public static final String DRIVE_SAVE_FILE_MIME_TYPE = "application/json";

    /**
     * The name of the save file inside the {@link Names#APP_NAME} folder on Drive.
     */
    public static final String DRIVE_SAVE_FILENAME = Names.APP_NAME + ".json";

    /**
     * The save file limit in megabytes, the figure the error messages show. {@link #MAX_SAVE_FILE_BYTES} is worked out
     * from it.
     */
    private static final int MAX_SAVE_FILE_MEGABYTES = 16;

    /**
     * The largest save file sync handles, 16 MB (le-utils' megabyte, 1024 × 1024 bytes). Real ones are a few
     * kilobytes, so this only stops a damaged or runaway file from filling memory. A fetch refuses to read anything
     * larger, so {@link #encodeForUpload} refuses to upload it, or it would write a file no fetch can read back.
     * Builds on different machines must agree on it, so don't lower it.
     */
    public static final int MAX_SAVE_FILE_BYTES;

    private static final String MD5_ALGORITHM = "MD5";

    static {
        long maxBytes = DataUnitConversion.calculate(MAX_SAVE_FILE_MEGABYTES, DataUnit.MEGABYTE, DataUnit.BYTE);

        MAX_SAVE_FILE_BYTES = Math.toIntExact(maxBytes);
    }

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
            String message = interpolate("The save file on Google Drive is over {} MB, far larger than "
                    + "dotfiles ever uploads. Check what's in the dotfiles folder on Drive", MAX_SAVE_FILE_MEGABYTES);

            throw new SyncException(message);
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

    /**
     * Turns the save file's contents into the bytes to upload, checked against {@link #MAX_SAVE_FILE_BYTES} before
     * any request is made. The same bytes are meant for both the upload and the checksum it's compared with, so
     * encode once.
     *
     * @param content the save file's contents.
     * @return {@code content} as UTF-8, the encoding a fetch reads it back in.
     * @throws IllegalArgumentException if {@code content} is {@code null}.
     * @throws SyncException            if the encoded contents are over {@link #MAX_SAVE_FILE_BYTES}. The limit counts
     *                                  bytes, not characters, so text outside ASCII reaches it sooner.
     */
    @Contract(pure = true)
    public static byte @NotNull [] encodeForUpload(String content) throws SyncException {
        if (content == null) {
            throw new IllegalArgumentException("Nothing to encode");
        }

        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);

        if (bytes.length > MAX_SAVE_FILE_BYTES) {
            String message = interpolate("Your dotfiles are over {} MB, too large to upload", MAX_SAVE_FILE_MEGABYTES);

            throw new SyncException(message);
        }

        return bytes;
    }
}
