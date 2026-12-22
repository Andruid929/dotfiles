package net.druidlabs.dotfiles.io;

import static net.druidlabs.dotfiles.constants.FilePaths.APP_FOLDER_DIR;
import static net.druidlabs.dotfiles.constants.FilePaths.CONFIG_FILE;
import static net.druidlabs.dotfiles.constants.FilePaths.LOG_FILE;
import static net.druidlabs.dotfiles.constants.FilePaths.SAVE_FILE;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileStore;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryFlag;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.nio.file.attribute.UserPrincipalLookupService;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import net.druidlabs.dotfiles.constants.Names;

/**
 * Utility class for the app's file operations: creating and deleting its folders and files, saving a file atomically,
 * reading the end of the log and listing the copies a broken save file's restore keeps.
 */
public final class IOTasks {

    /**
     * How many bytes {@link #readLastLines} reads at a time while scanning backwards: the same 8 KB block GNU
     * {@code tail} uses, small enough to keep and large enough that a log needs few reads.
     */
    private static final int READ_BLOCK_SIZE = 8192;

    private IOTasks() {
        //Utility classes cannot be instantiated
    }

    /**
     * Deletes a folder and everything in it, deepest first, like {@link Files#deleteIfExists} for a folder. Links
     * inside it are deleted, never followed. If a deletion fails, whatever was already deleted stays deleted. A log
     * file inside it must have logback's file appender detached first ({@code LoggerUtil.detachFileAppender()}), or
     * Windows refuses to delete it while it's open.
     *
     * @param folderPath the folder to delete.
     * @return {@code true} if it was deleted, {@code false} if it didn't exist.
     * @throws IOException if anything in it could not be deleted.
     */
    public static boolean deleteFolderIfExists(@NotNull Path folderPath) throws IOException {
        if (Files.notExists(folderPath, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }

        try (Stream<Path> dirStream = Files.walk(folderPath)) {
            List<Path> dirContents = dirStream.sorted(Comparator.reverseOrder()).toList();

            for (Path path : dirContents) {
                Files.delete(path);
            }
        }

        return true;
    }

    /**
     * Creates an empty file unless it already exists. The folder must already exist.
     *
     * @param path the file to create.
     * @throws IOException if it couldn't be created, including {@link java.nio.file.FileAlreadyExistsException} for a
     *                     link to nothing in its place.
     */
    private static void createFileIfNotExists(@NotNull Path path) throws IOException {
        if (Files.notExists(path)) {

            Files.createFile(path);
        }
    }

    /**
     * Creates the app folder and its save, log and config files if any are missing. The sync folder is left out on
     * purpose, so a sync problem can never stop ordinary commands.
     *
     * @throws IOException if anything could not be created.
     */
    public static void validateAppPaths() throws IOException {
        if (Files.notExists(APP_FOLDER_DIR)) {
            Files.createDirectories(APP_FOLDER_DIR);
        }

        createFileIfNotExists(SAVE_FILE);
        createFileIfNotExists(LOG_FILE);
        createFileIfNotExists(CONFIG_FILE);
    }

    /**
     * Creates a folder for sync credentials if needed, then restricts it to the current user. Only the folder
     * itself is restricted, any parent folders created along the way get the default permissions.
     *
     * @param path the folder to create.
     * @throws java.nio.file.FileAlreadyExistsException if something other than a folder is in its place. It's left
     *                                                  as it is.
     * @throws IOException                              if the folder could not be created or restricted.
     */
    public static void createSyncAuthFolder(@NotNull Path path) throws IOException {
        Files.createDirectories(path);

        restrictFolderToOwner(path);
    }

    /**
     * Restricts a folder to the current user. On file systems with POSIX permissions it is set to
     * {@code rwx------}. Otherwise, as on Windows, its ACL is replaced with a single full-control entry for the
     * current user that everything inside inherits.
     *
     * @param path the folder to restrict, which exists.
     * @throws IOException if the permissions could not be set, or the file system supports neither POSIX permissions
     *                     nor ACLs.
     */
    private static void restrictFolderToOwner(@NotNull Path path) throws IOException {
        FileStore fileStore = Files.getFileStore(path);

        if (fileStore.supportsFileAttributeView(PosixFileAttributeView.class)) { // Linux/Mac
            Set<PosixFilePermission> permissions = PosixFilePermissions.fromString("rwx------");

            Files.setPosixFilePermissions(path, permissions);

        } else { //Windows
            AclFileAttributeView view = Files.getFileAttributeView(path, AclFileAttributeView.class);

            if (view == null) {
                var failureCause = new UnsupportedOperationException("File system has no ACL support");

                throw new IOException(failureCause);
            }

            FileSystem winFileSystem = FileSystems.getDefault();

            UserPrincipalLookupService lookupService = winFileSystem.getUserPrincipalLookupService();

            String username = System.getProperty("user.name");

            UserPrincipal principal = lookupService.lookupPrincipalByName(username);

            AclEntry aclEntry = AclEntry.newBuilder()
                    .setType(AclEntryType.ALLOW)
                    .setPrincipal(principal)
                    .setPermissions(AclEntryPermission.values())
                    .setFlags(AclEntryFlag.DIRECTORY_INHERIT, AclEntryFlag.FILE_INHERIT)
                    .build();

            view.setAcl(List.of(aclEntry));
        }
    }

    /**
     * @param path the file being saved.
     * @return the temporary file {@link #atomicSave(Path, String)} writes before moving it over {@code path}: the
     * same name plus {@code .tmp}, beside it. A crash between the write and the move leaves it behind.
     */
    public static @NotNull Path tempFileFor(@NotNull Path path) {
        return path.resolveSibling(path.getFileName() + ".tmp");
    }

    /**
     * Deletes a file saved through {@link #atomicSave(Path, String)} and the temporary file a crash mid-save may have
     * left beside it ({@link #tempFileFor}), the temporary one first, so a failure partway leaves the file itself as
     * it was. Either may be missing.
     *
     * @param path the file to delete.
     * @throws IOException if either exists but can't be deleted.
     */
    public static void deleteWithTempFile(@NotNull Path path) throws IOException {
        Files.deleteIfExists(tempFileFor(path));
        Files.deleteIfExists(path);
    }

    /**
     * Saves {@code content} as UTF-8 so that a crash or power cut leaves the old file or the new one, never part of
     * each: it's written to {@link #tempFileFor} beside the target, forced to disk, then moved over the target. A
     * symlinked target is saved through to the file it points to, keeping the link, and the target's POSIX permissions
     * are kept. A target that exists but isn't writable is refused, on every system (2026-12-20).
     *
     * @param path    the file to save. Its folder must exist.
     * @param content what to save.
     * @throws AccessDeniedException if {@code path} exists but is read-only. Nothing is written.
     * @throws NoSuchFileException   if {@code path} is a symlink to nothing.
     * @throws IOException           if the content couldn't be written or moved into place. The target is unchanged.
     */
    public static void atomicSave(@NotNull Path path, @NotNull String content) throws IOException {
        atomicSave(path, content.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Saves {@code contentBytes} exactly as given, the same way as {@link #atomicSave(Path, String)}, for a file whose
     * bytes were checked before saving, such as an imported {@code credentials.json}.
     *
     * @param path         the file to save. Its folder must exist.
     * @param contentBytes what to save.
     * @throws AccessDeniedException if {@code path} exists but is read-only. Nothing is written.
     * @throws NoSuchFileException   if {@code path} is a symlink to nothing.
     * @throws IOException           if the content couldn't be written or moved into place. The target is unchanged.
     */
    public static void atomicSave(@NotNull Path path, byte @NotNull [] contentBytes) throws IOException {
        //The move replaces whatever is at the path, so a symlink would become a regular file. Save to the file it
        //points to instead, with the temp file beside that. A link to nothing throws NoSuchFileException
        if (Files.isSymbolicLink(path)) {
            path = path.toRealPath();
        }

        //A read-only file is the user saying "don't change this". Windows refuses the move over one anyway, but Linux
        //and macOS would replace it, since a rename only needs the folder's write permission, so refuse it everywhere
        //before writing anything
        if (Files.exists(path) && !Files.isWritable(path)) {
            throw new AccessDeniedException(path.toString(), null, "the file is read-only");
        }

        Path tempFile = tempFileFor(path);

        StandardOpenOption[] openOptions = {StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE};

        Set<PosixFilePermission> targetPermissions = posixPermissionsOf(path);

        try {

            try (FileChannel writeChannel = FileChannel.open(tempFile, openOptions)) {
                //The temp file is created with the default permissions, so without this every save would undo a
                //chmod of the target. Set before writing, so the contents are never open to more than before. Only
                //when they differ, since file systems such as FAT on Linux refuse any change
                if (targetPermissions != null && !targetPermissions.equals(Files.getPosixFilePermissions(tempFile))) {
                    Files.setPosixFilePermissions(tempFile, targetPermissions);
                }

                ByteBuffer buffer = ByteBuffer.wrap(contentBytes);

                while (buffer.hasRemaining()) {
                    int _ = writeChannel.write(buffer);
                }

                writeChannel.force(true);
            }

            Files.move(tempFile, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);

        } catch (IOException | RuntimeException e) {
            try {
                Files.deleteIfExists(tempFile);

            } catch (IOException deleteFailure) {
                e.addSuppressed(deleteFailure);
            }

            throw e;
        }
    }

    /**
     * Finds the copies {@code pull --force} kept of a broken save file: the regular files beside it named like it
     * plus {@link Names#BROKEN_COPY_SUFFIX}. A link or folder with such a name isn't one, since only regular files are
     * ever made, so deleting what this returns never follows a link out of the folder.
     *
     * @param saveFile the save file.
     * @return the copies, sorted by name, so oldest first; empty if there are none. The list is unmodifiable.
     * @throws IOException if the save file's folder can't be read.
     */
    public static @NotNull @Unmodifiable List<Path> brokenCopiesOf(@NotNull Path saveFile) throws IOException {
        String prefix = saveFile.getFileName() + Names.BROKEN_COPY_SUFFIX;

        try (Stream<Path> files = Files.list(saveFile.toAbsolutePath().getParent())) {
            return files.filter(file -> file.getFileName().toString().startsWith(prefix))
                    .filter(file -> Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
                    .sorted()
                    .toList();
        }
    }

    /**
     * Reads the last lines of a text file, the way {@code tail -n} does: it scans backwards from the end in blocks,
     * counting newline bytes until it knows where the last {@code count} lines start, then reads from there to the
     * end and decodes it as UTF-8 in one go. Only the end of the file is read, however long it is.
     * <p>
     * Scanning bytes is safe because a newline byte is never part of a multi-byte UTF-8 character, and the decoding
     * always starts at the beginning of the file or just after a newline, so never in the middle of a character.
     * Blank lines count as lines, a final newline doesn't start an empty last line, and {@code \r\n} line endings are
     * read like {@code \n}.
     *
     * @param path  the file to read.
     * @param count how many lines to read from the end, at least 1.
     * @return the last {@code count} lines in the order they appear in the file, or every line if the file has fewer;
     * empty for an empty file. The list is unmodifiable.
     * @throws IllegalArgumentException if {@code count} is less than 1.
     * @throws EOFException             if the file got shorter while it was being read.
     * @throws IOException              if the file can't be read.
     */
    public static @NotNull @Unmodifiable List<String> readLastLines(@NotNull Path path, int count) throws IOException {
        if (count < 1) {
            throw new IllegalArgumentException("The number of lines must be at least 1, but was " + count);
        }

        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.READ)) {
            long size = channel.size();

            long start = findStartOfLastLines(channel, size, count);

            ByteBuffer lastLines = ByteBuffer.allocate(Math.toIntExact(size - start));

            readFully(channel, lastLines, start);

            lastLines.flip();

            return StandardCharsets.UTF_8.decode(lastLines)
                    .toString()
                    .lines()
                    .toList();
        }
    }

    /**
     * Scans {@code channel} backwards from the end, a block at a time, for the newline that comes just before the
     * last {@code count} lines. The file's final newline is skipped, since it ends the last line rather than starting
     * a new one.
     *
     * @param channel the open file.
     * @param size    the file's size, read once so every block agrees on where the end is.
     * @param count   how many lines to find, at least 1.
     * @return the position of the first byte of those lines, or 0 if the file has no more lines than that.
     * @throws IOException if a block can't be read.
     */
    private static long findStartOfLastLines(@NotNull FileChannel channel, long size, int count) throws IOException {
        ByteBuffer block = ByteBuffer.allocate(READ_BLOCK_SIZE);

        long end = size;

        int newlinesFound = 0;

        while (end > 0) {
            long blockStart = Math.max(0, end - READ_BLOCK_SIZE);

            block.clear().limit((int) (end - blockStart));

            readFully(channel, block, blockStart);

            for (int i = block.limit() - 1; i >= 0; i--) {
                long position = blockStart + i;

                if (block.get(i) != '\n' || position == size - 1) {
                    continue;
                }

                newlinesFound++;

                if (newlinesFound == count) {
                    return position + 1;
                }
            }

            end = blockStart;
        }

        return 0;
    }

    /**
     * Fills {@code buffer} from {@code channel}, starting at {@code position}, looping because a single read can
     * return fewer bytes than asked for. The channel's own position isn't used or moved.
     *
     * @param channel  the open file.
     * @param buffer   the buffer to fill, from its position to its limit.
     * @param position where in the file to start reading.
     * @throws EOFException if the file ends before the buffer is full, such as when it got shorter while being read.
     * @throws IOException  if the read fails.
     */
    private static void readFully(@NotNull FileChannel channel, @NotNull ByteBuffer buffer, long position)
            throws IOException {
        while (buffer.hasRemaining()) {
            int read = channel.read(buffer, position + buffer.position());

            if (read == -1) {
                throw new EOFException("The file got shorter while it was being read");
            }
        }
    }

    /**
     * @param path the file to check.
     * @return the file's POSIX permissions, or {@code null} if it doesn't exist or its file system has none, as on
     * Windows.
     * @throws IOException if the permissions could not be read.
     */
    private static @Nullable Set<PosixFilePermission> posixPermissionsOf(@NotNull Path path) throws IOException {
        if (Files.getFileAttributeView(path, PosixFileAttributeView.class) == null) {
            return null;
        }

        try {
            return Files.getPosixFilePermissions(path);

        } catch (NoSuchFileException e) {
            return null;
        }
    }
}
