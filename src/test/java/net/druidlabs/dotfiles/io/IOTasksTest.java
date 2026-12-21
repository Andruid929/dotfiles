package net.druidlabs.dotfiles.io;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

class IOTasksTest {

    @TempDir
    Path folder;

    /**
     * Creates a symlink, skipping the test where that isn't allowed (Windows without Developer Mode or admin rights).
     */
    private static void createLink(Path link, Path target) throws IOException {
        try {
            Files.createSymbolicLink(link, target);

        } catch (UnsupportedOperationException | FileSystemException e) {
            assumeTrue(false, "Can't create symlinks here: " + e);
        }
    }

    /**
     * A save file kept in a dotfiles repo or a synced folder and linked into the app folder.
     */
    @Test
    void atomicSave_toSymlinkedFile_shouldWriteThroughTheLinkAndKeepIt() throws IOException {
        Path repo = Files.createDirectories(folder.resolve("repo"));
        Path appFolder = Files.createDirectories(folder.resolve("app"));

        Path realFile = Files.writeString(repo.resolve("files.json"), "old");
        Path link = appFolder.resolve(".files");

        createLink(link, realFile);

        IOTasks.atomicSave(link, "new");

        assertTrue(Files.isSymbolicLink(link), "The link was replaced by a regular file");
        assertEquals("new", Files.readString(realFile));
        assertFalse(Files.exists(repo.resolve("files.json.tmp")));
        assertFalse(Files.exists(appFolder.resolve(".files.tmp")));
    }

    /**
     * A link left behind after the folder it pointed into was moved or deleted. Writing a regular file in its place
     * would hide that the saves are no longer going where the user thinks.
     */
    @Test
    void atomicSave_toLinkPointingAtNothing_shouldThrowAndLeaveTheLink() throws IOException {
        Path link = folder.resolve(".files");

        createLink(link, folder.resolve("moved-away").resolve("files.json"));

        assertThrows(NoSuchFileException.class, () -> IOTasks.atomicSave(link, "new"));

        assertTrue(Files.isSymbolicLink(link));
        assertFalse(Files.exists(folder.resolve(".files.tmp")));
    }

    /**
     * A save file locked down by hand because it holds a saved {@code .netrc} or {@code .npmrc}. Writing in place
     * kept the mode; a new file would get the default {@code rw-r--r--}.
     */
    @Test
    void atomicSave_overFileRestrictedToOwner_shouldKeepItRestricted() throws IOException {
        assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));

        Set<PosixFilePermission> ownerOnly = PosixFilePermissions.fromString("rw-------");

        Path file = Files.writeString(folder.resolve(".files"), "old");

        Files.setPosixFilePermissions(file, ownerOnly);

        IOTasks.atomicSave(file, "new");

        assertEquals("new", Files.readString(file));
        assertEquals(ownerOnly, Files.getPosixFilePermissions(file));
    }

    /**
     * Log lines naming a dotfile saved from a folder with an accented name, and a value with a symbol. Each of these
     * characters is two or three bytes in UTF-8; decoded a byte at a time, {@code é} came out as {@code Ã©}.
     */
    /**
     * Makes a file read-only the way the user would: {@code chmod a-w} on Linux and macOS, the read-only attribute
     * on Windows ({@code File.setWritable} does either). Skips where that doesn't stop writing, such as when running as
     * root.
     */
    private static void makeReadOnly(Path file) {
        assumeTrue(file.toFile().setWritable(false, false), "Can't make a file read-only here");
        assumeTrue(!Files.isWritable(file), "A read-only file is still writable here, as for root");
    }

    /**
     * A {@code .files} made read-only to protect it, by hand or by an editor's lock. Windows refused the move over it,
     * while Linux replaced it, since a rename only needs the folder's write permission: now both refuse, and leave the
     * file exactly as it was.
     */
    @Test
    void atomicSave_overReadOnlyFile_shouldRefuseAndLeaveItAsItWas() throws IOException {
        Path saveFile = folder.resolve(".files");

        String saved = "[{\"key\":\"vimrc\",\"fileContents\":\"set number\",\"filePath\":\"~\","
                + "\"filename\":\".vimrc\"}]";

        Files.writeString(saveFile, saved);

        try {
            makeReadOnly(saveFile);

            var e = assertThrows(AccessDeniedException.class, () -> IOTasks.atomicSave(saveFile, "[]"));

            assertEquals(saveFile.toString(), e.getFile());
            assertEquals(saved, Files.readString(saveFile));
            assertFalse(Files.isWritable(saveFile), "The file must stay read-only");
            assertFalse(Files.exists(IOTasks.tempFileFor(saveFile)), "Nothing may be written beside it");

        } finally {
            saveFile.toFile().setWritable(true);
        }
    }

    /**
     * {@code .files} linked into a dotfiles repo whose copy is read-only: the link is followed, so the file it points
     * to decides, and it's refused the same way.
     */
    @Test
    void atomicSave_toSymlinkedReadOnlyFile_shouldRefuse() throws IOException {
        Path repoCopy = folder.resolve("repo-files.json");
        Path saveFile = folder.resolve(".files");

        Files.writeString(repoCopy, "[]");
        createLink(saveFile, repoCopy);

        try {
            makeReadOnly(repoCopy);

            assertThrows(AccessDeniedException.class, () -> IOTasks.atomicSave(saveFile, "[{}]"));

            assertEquals("[]", Files.readString(repoCopy));
            assertTrue(Files.isSymbolicLink(saveFile), "The link must be left as it is");

        } finally {
            repoCopy.toFile().setWritable(true);
        }
    }

    @Test
    void atomicSave_ofBytes_shouldSaveThemExactly_evenWhenTheyAreNotUtf8() throws IOException {
        Path credentials = folder.resolve("credentials.json");

        Files.writeString(credentials, "{\"installed\":{\"client_id\":\"old\"}}");

        //A client name typed in Latin-1: a String round trip would turn the 0xE9 into a replacement character
        byte[] downloaded = "{\"installed\":{\"project_id\":\"café\"}}".getBytes(StandardCharsets.ISO_8859_1);

        IOTasks.atomicSave(credentials, downloaded);

        assertArrayEquals(downloaded, Files.readAllBytes(credentials));
        assertFalse(Files.exists(IOTasks.tempFileFor(credentials)), "The temporary file should have been moved");
    }

    @Test
    void atomicSave_toNewFile_shouldStillCreateIt() throws IOException {
        Path snapshot = folder.resolve(".sync");

        IOTasks.atomicSave(snapshot, "{}");

        assertEquals("{}", Files.readString(snapshot));
    }

    /**
     * {@code purge --all} on an app folder whose {@code .files} is linked in from a dotfiles repo: the link goes, the
     * repo file it points to must not.
     */
    @Test
    void deleteFolderIfExists_withALinkInside_shouldDeleteTheLink_notWhatItPointsTo() throws IOException {
        Path repoCopy = Files.writeString(folder.resolve("repo-files.json"), "[]");

        Path appFolder = Files.createDirectory(folder.resolve("dotfiles"));

        createLink(appFolder.resolve(".files"), repoCopy);

        Files.writeString(appFolder.resolve("events.log"), "log");

        assertTrue(IOTasks.deleteFolderIfExists(appFolder));

        assertFalse(Files.exists(appFolder, LinkOption.NOFOLLOW_LINKS));
        assertEquals("[]", Files.readString(repoCopy));
    }

    @Test
    void deleteWithTempFile_afterACrashMidSave_shouldDeleteBoth_andLeaveOtherFilesAlone() throws IOException {
        //A crash between the write and the move leaves a full copy beside the file
        Path syncFile = Files.writeString(folder.resolve(".sync"), "{\"providerId\":\"GDrive\"}");
        Path leftover = Files.writeString(IOTasks.tempFileFor(syncFile), "{\"providerId\":\"GDrive\",\"hash\":");
        Path saveFile = Files.writeString(folder.resolve(".files"), "[]");

        IOTasks.deleteWithTempFile(syncFile);

        assertFalse(Files.exists(syncFile));
        assertFalse(Files.exists(leftover));
        assertEquals("[]", Files.readString(saveFile));
    }

    @Test
    void deleteWithTempFile_whenTheTempFileCantBeDeleted_shouldKeepTheFile() throws IOException {
        Path syncFile = Files.writeString(folder.resolve(".sync"), "{}");

        //A folder in the temporary file's place, holding a file, can't be deleted with deleteIfExists
        Path tempFolder = Files.createDirectory(IOTasks.tempFileFor(syncFile));
        Files.writeString(tempFolder.resolve("inside"), "x");

        assertThrows(DirectoryNotEmptyException.class, () -> IOTasks.deleteWithTempFile(syncFile));

        assertEquals("{}", Files.readString(syncFile));
    }

    @Test
    void deleteWithTempFile_withNeither_shouldDoNothing() throws IOException {
        IOTasks.deleteWithTempFile(folder.resolve(".sync"));

        assertFalse(Files.exists(folder.resolve(".sync")));
    }

    @Test
    void deleteFolderIfExists_withNoFolder_shouldSaySoAndDoNothing() throws IOException {
        assertFalse(IOTasks.deleteFolderIfExists(folder.resolve("backups")));
    }

    /**
     * A file where the sync folder should be (a mistaken {@code touch}, or a download saved under the folder's
     * name): it must be refused, never restricted to the owner as if it were the folder.
     */
    @Test
    void createSyncAuthFolder_withAFileInItsPlace_shouldRefuseAndLeaveIt() throws IOException {
        assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));

        Path file = Files.writeString(folder.resolve("GDrive"), "not a folder");

        Set<PosixFilePermission> before = Files.getPosixFilePermissions(file);

        assertThrows(FileAlreadyExistsException.class, () -> IOTasks.createSyncAuthFolder(file));

        assertEquals("not a folder", Files.readString(file));
        assertEquals(before, Files.getPosixFilePermissions(file));
    }

    @Test
    void createSyncAuthFolder_shouldCreateItRestrictedToTheOwner_andStillRestrictOneAlreadyThere() throws IOException {
        assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));

        Path syncFolder = folder.resolve("dotfiles").resolve("GDrive");

        IOTasks.createSyncAuthFolder(syncFolder);

        assertEquals(PosixFilePermissions.fromString("rwx------"), Files.getPosixFilePermissions(syncFolder));

        Files.setPosixFilePermissions(syncFolder, PosixFilePermissions.fromString("rwxr-xr-x"));

        IOTasks.createSyncAuthFolder(syncFolder);

        assertEquals(PosixFilePermissions.fromString("rwx------"), Files.getPosixFilePermissions(syncFolder));
    }

    @Test
    void brokenCopiesOf_shouldFindOnlyTheCopiesPullKept_oldestFirst() throws IOException {
        Path saveFile = folder.resolve(".files");

        Files.writeString(saveFile, "[]");

        //Two restores, the second within the same second as a third
        Path first = Files.writeString(folder.resolve(".files.broken-20261215-213000"), "[{\"key\":");
        Path third = Files.writeString(folder.resolve(".files.broken-20261218-101500-2"), "<<<<<<< HEAD");
        Path second = Files.writeString(folder.resolve(".files.broken-20261218-101500"), "[{\"key\":");

        //Everything else an app folder holds, and names that only look close
        Files.writeString(folder.resolve(".files.tmp"), "[]");
        Files.writeString(folder.resolve(".sync"), "{}");
        Files.writeString(folder.resolve(".sync.broken-20261218-101500"), "{}");
        Files.writeString(folder.resolve(".files.broken"), "[]");
        Files.writeString(folder.resolve("files.broken-20261218-101500"), "[]");
        Files.createDirectories(folder.resolve("backups"));
        Files.createDirectories(folder.resolve(".files.broken-20261218-120000"));

        assertEquals(List.of(first, second, third), IOTasks.brokenCopiesOf(saveFile));
    }

    @Test
    void brokenCopiesOf_withNone_shouldBeEmpty() throws IOException {
        Path saveFile = folder.resolve(".files");

        Files.writeString(saveFile, "[]");

        assertEquals(List.of(), IOTasks.brokenCopiesOf(saveFile));
    }

    @Test
    void brokenCopiesOf_shouldLeaveOutALinkNamedLikeACopy() throws IOException {
        Path saveFile = folder.resolve(".files");

        Files.writeString(saveFile, "[]");

        Path elsewhere = Files.writeString(folder.resolve("repo-files.json"), "[]");

        createLink(folder.resolve(".files.broken-20261218-101500"), elsewhere);

        assertEquals(List.of(), IOTasks.brokenCopiesOf(saveFile), "Deleting it must never reach the file it points to");
    }

    @Test
    void readLastLines_ofLogWithNonAsciiText_shouldKeepEveryCharacter() throws IOException {
        Path log = Files.writeString(folder.resolve("events.log"), """
                2026-12-11 15:00:00 [main] INFO  SaveCommand - Successfully added new file with key 'vimrc'
                2026-12-11 15:01:00 [main] INFO  SaveCommand - Saved '/home/zoë/Café notes/.vimrc'
                2026-12-11 15:02:00 [main] INFO  UpdateCommand - Thermostat set to 21 ℃ 😀
                """);

        List<String> lines = IOTasks.readLastLines(log, 2);

        assertEquals(List.of(
                "2026-12-11 15:01:00 [main] INFO  SaveCommand - Saved '/home/zoë/Café notes/.vimrc'",
                "2026-12-11 15:02:00 [main] INFO  UpdateCommand - Thermostat set to 21 ℃ 😀"), lines);
    }

    /**
     * A file read in 8 KB blocks can have a multi-byte character fall across the edge of a block, and decoding a block
     * on its own garbles it. Here {@code ℃} sits across both edges a change could bring: 8 KB back from the end of the
     * file, where the backwards scan's first block starts, and 8 KB on from where the lines returned start. A long line
     * of output from a command can put it there.
     */
    @Test
    void readLastLines_withCharacterAcrossTheEdgeOfABlock_shouldReadItWhole() throws IOException {
        String longLine = "a".repeat(8191) + "℃";

        StringBuilder log = new StringBuilder("2026-12-11 14:00:00 earlier line\n").append(longLine).append('\n');

        for (int i = 0; i < 81; i++) {
            log.repeat("x", 99).append('\n');
        }

        log.repeat("y", 88).append('\n');

        byte[] bytes = log.toString().getBytes(StandardCharsets.UTF_8);

        int linesStart = log.indexOf(longLine);
        int symbolMiddle = linesStart + 8191 + 1;

        assertEquals(bytes.length - 8192, symbolMiddle, "℃ isn't across the edge 8 KB back from the end");
        assertEquals(linesStart + 8192, symbolMiddle, "℃ isn't across the edge 8 KB on from the lines' start");

        Path file = Files.write(folder.resolve("events.log"), bytes);

        List<String> lines = IOTasks.readLastLines(file, 83);

        assertEquals(83, lines.size());
        assertEquals(longLine, lines.getFirst());
        assertEquals("y".repeat(88), lines.getLast());
    }

    /**
     * A log many blocks long, read at {@code log -r}'s cap of 200 lines.
     */
    @Test
    void readLastLines_ofLongLog_shouldReturnOnlyTheLastLinesInOrder() throws IOException {
        List<String> all = new ArrayList<>();

        for (int i = 1; i <= 1000; i++) {
            all.add("2026-12-11 15:00:00 [main] DEBUG LogCommand - Line " + i);
        }

        Path log = Files.writeString(folder.resolve("events.log"), String.join("\n", all) + "\n");

        assertEquals(all.subList(800, 1000), IOTasks.readLastLines(log, 200));
    }

    /**
     * A log whose last line was cut off, by a crash or a power cut in the middle of a write, so it has no newline.
     */
    @Test
    void readLastLines_ofLogCutOffMidLine_shouldCountThePartialLine() throws IOException {
        Path log = Files.writeString(folder.resolve("events.log"), "first\nsecond\nthird, cut o");

        assertEquals(List.of("second", "third, cut o"), IOTasks.readLastLines(log, 2));
    }

    /**
     * The final newline ends the last line; it doesn't start an empty one, so asking for one line gets the last real
     * line.
     */
    @Test
    void readLastLines_forOneLine_shouldSkipTheFinalNewline() throws IOException {
        Path log = Files.writeString(folder.resolve("events.log"), "first\nlast\n");

        assertEquals(List.of("last"), IOTasks.readLastLines(log, 1));
    }

    /**
     * A log copied over from Windows, with {@code \r\n} line endings.
     */
    @Test
    void readLastLines_ofLogWithWindowsLineEndings_shouldLeaveNoCarriageReturns() throws IOException {
        Path log = Files.writeString(folder.resolve("events.log"), "first\r\nsecond\r\nthird\r\n");

        assertEquals(List.of("second", "third"), IOTasks.readLastLines(log, 2));
    }

    /**
     * A fresh install's log, shorter than the number of lines asked for.
     */
    @Test
    void readLastLines_ofLogShorterThanAsked_shouldReturnEveryLine() throws IOException {
        Path log = Files.writeString(folder.resolve("events.log"), "first\nsecond\n");

        assertEquals(List.of("first", "second"), IOTasks.readLastLines(log, 200));
    }

    /**
     * The log as {@code validateAppPaths()} creates it, before anything is logged.
     */
    @Test
    void readLastLines_ofEmptyLog_shouldReturnNothing() throws IOException {
        Path log = Files.createFile(folder.resolve("events.log"));

        assertTrue(IOTasks.readLastLines(log, 5).isEmpty());
    }

    /**
     * Blank lines are lines, as in {@code tail}, so they count towards the number asked for.
     */
    @Test
    void readLastLines_withBlankLines_shouldCountThem() throws IOException {
        Path log = Files.writeString(folder.resolve("events.log"), "first\n\nlast\n");

        assertEquals(List.of("", "last"), IOTasks.readLastLines(log, 2));
    }

    @Test
    void readLastLines_withCountBelowOne_shouldThrow() throws IOException {
        Path log = Files.writeString(folder.resolve("events.log"), "first\n");

        assertThrows(IllegalArgumentException.class, () -> IOTasks.readLastLines(log, 0));
        assertThrows(IllegalArgumentException.class, () -> IOTasks.readLastLines(log, -1));
    }

    /**
     * The log deleted by {@code purge} or by hand.
     */
    @Test
    void readLastLines_ofMissingFile_shouldThrowNoSuchFile() {
        assertThrows(NoSuchFileException.class, () -> IOTasks.readLastLines(folder.resolve("events.log"), 5));
    }
}
