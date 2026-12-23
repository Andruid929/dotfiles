package net.druidlabs.dotfiles;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;

import net.druidlabs.dotfiles.persistence.JsonPersistence;
import net.druidlabs.dotfiles.sync.SyncProvider;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/**
 * Checks how a {@code .files} that won't load is sorted and worded. Each file is one that turns up in practice (a hand
 * edit, merge markers in a {@code .files} linked into a repo, an editor saving in another encoding, a file from an
 * older build), loaded through the real {@link JsonPersistence}, so each failure is the one start-up gets.
 * <p>
 * {@link BrokenSaveFile#mayRun} is checked against a command tree shaped like {@code Main}'s rather than {@code Main}
 * itself, whose static initializer would point logging at the real app folder for every test after it.
 */
class BrokenSaveFileTest {

    @TempDir
    Path appFolder;

    /**
     * Writes a save file and loads it as start-up does, returning the failure.
     */
    private IOException loadFailure(byte[] contents) throws IOException {
        Path saveFile = appFolder.resolve(".files");

        Files.write(saveFile, contents);

        return assertThrows(IOException.class, () -> new JsonPersistence(saveFile).load());
    }

    private IOException loadFailure(String contents) throws IOException {
        return loadFailure(contents.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void describeContents_withAHandEditThatLostAComma_shouldSayWhereItBreaks() throws IOException {
        String message = BrokenSaveFile.describeContents(loadFailure("""
                [{"key":"vimrc","fileContents":"set number\\n","filePath":"~" "filename":".vimrc"}]"""));

        assertNotNull(message);
        assertTrue(message.startsWith("Failed to process saved dotfiles. Check near line 1, column "), message);
    }

    /**
     * A save file a script or a hand edit left holding only {@code null}, which Jackson reads as a {@code null} value
     * rather than an error, so every command crashed at start-up with "Unexpected error occurred".
     */
    @Test
    void describeContents_withAFileHoldingOnlyNull_shouldCountAsBroken() throws IOException {
        for (String nullFile : new String[]{"null", "null\n", "  null  "}) {
            String message = BrokenSaveFile.describeContents(loadFailure(nullFile));

            assertEquals("Failed to process saved dotfiles. It holds null rather than a list of dotfiles", message);
        }
    }

    @Test
    void describeContents_withAValueThatLostItsQuotes_shouldNeverQuoteIt() throws IOException {
        String message = BrokenSaveFile.describeContents(loadFailure("""
                [{"key":"netrc","fileContents":password hunter2,"filePath":"~","filename":".netrc"}]"""));

        assertNotNull(message);
        assertFalse(message.contains("hunter2"), message);
    }

    @Test
    void describeContents_withMergeConflictMarkers_shouldCountAsBroken() throws IOException {
        //A .files linked into a dotfiles repo, after a merge that conflicted
        String message = BrokenSaveFile.describeContents(loadFailure("""
                <<<<<<< HEAD
                [{"key":"vimrc","fileContents":"set number\\n","filePath":"~","filename":".vimrc"}]
                =======
                [{"key":"vimrc","fileContents":"set nonumber\\n","filePath":"~","filename":".vimrc"}]
                >>>>>>> laptop
                """));

        assertNotNull(message);
        assertTrue(message.startsWith("Failed to process saved dotfiles"), message);
    }

    @Test
    void describeContents_withKeysAnOlderBuildKeptAsTyped_shouldNameThem() throws IOException {
        //Builds from before 2026-07-28 kept keys as typed, so Bashrc and bashrc could both be saved
        String message = BrokenSaveFile.describeContents(loadFailure("""
                [{"key":"Bashrc","fileContents":"alias ll='ls -l'\\n","filePath":"~","filename":".bashrc"},
                 {"key":"bashrc","fileContents":"alias la='ls -a'\\n","filePath":"~","filename":".bashrc"}]"""));

        assertNotNull(message);
        assertTrue(message.startsWith("Failed to process saved dotfiles. Duplicate key"), message);
        assertTrue(message.contains("bashrc"), message);
    }

    @Test
    void describeContents_withAFieldDeletedByHand_shouldNameIt() throws IOException {
        String message = BrokenSaveFile.describeContents(loadFailure("""
                [{"key":"vimrc","filePath":"~","filename":".vimrc"}]"""));

        assertNotNull(message);
        assertTrue(message.startsWith("Failed to process saved dotfiles. File contents are required"), message);
    }

    @Test
    void describeContents_withAFileCutOff_shouldCountAsBroken() throws IOException {
        //Copied by hand from a backup that was still being written
        String message = BrokenSaveFile.describeContents(loadFailure("""
                [{"key":"vimrc","fileContents":"set num"""));

        assertNotNull(message);
        assertTrue(message.startsWith("Failed to process saved dotfiles"), message);
    }

    @Test
    void describeContents_withAFileAnEditorSavedAsLatin1_shouldSaySoWithoutQuotingIt() throws IOException {
        byte[] latin1 = """
                [{"key":"gitconfig","fileContents":"name = André\\n","filePath":"~","filename":".gitconfig"}]"""
                .getBytes(StandardCharsets.ISO_8859_1);

        assertEquals("Failed to process saved dotfiles. It isn't valid UTF-8 text",
                BrokenSaveFile.describeContents(loadFailure(latin1)));
    }

    @Test
    void describeContents_andDescribeUnreadable_withAFolderInItsPlace_shouldNotCountAsBroken() throws IOException {
        Path saveFile = appFolder.resolve(".files");

        Files.createDirectory(saveFile);

        IOException e = assertThrows(IOException.class, () -> new JsonPersistence(saveFile).load());

        assertNull(BrokenSaveFile.describeContents(e), "A folder can't be replaced by a pull");
        assertEquals("Couldn't read '" + saveFile + "' because it is a folder",
                BrokenSaveFile.describeUnreadable(saveFile, e));
    }

    @Test
    void describeContents_andDescribeUnreadable_withAFileTheProgramMayNotRead_shouldSayAccessWasDenied()
            throws IOException {
        Path saveFile = appFolder.resolve(".files");

        Files.writeString(saveFile, "[]");

        assumeTrue(Files.getFileStore(saveFile).supportsFileAttributeView("posix"), "Needs POSIX permissions");

        Files.setPosixFilePermissions(saveFile, PosixFilePermissions.fromString("---------"));

        try {
            assumeTrue(!Files.isReadable(saveFile), "Running as a user who can read anything, such as root");

            IOException e = assertThrows(IOException.class, () -> new JsonPersistence(saveFile).load());

            assertNull(BrokenSaveFile.describeContents(e));
            assertEquals("Couldn't read '" + saveFile + "' because access has been denied",
                    BrokenSaveFile.describeUnreadable(saveFile, e));

        } finally {
            Files.setPosixFilePermissions(saveFile, PosixFilePermissions.fromString("rw-------"));
        }
    }

    @Test
    void wayOut_shouldNamePullForceOnlyWhenThereIsAProviderToPullFrom() {
        Path saveFile = appFolder.resolve(".files");

        assertEquals("Fix '" + saveFile + "' by hand, or replace it with the copy on Google Drive with 'dotfiles pull "
                + "--force'", BrokenSaveFile.wayOut(saveFile, SyncProvider.GOOGLE_DRIVE));

        assertEquals("Fix '" + saveFile + "' by hand", BrokenSaveFile.wayOut(saveFile, null));
    }

    @Command(name = "dotfiles", subcommands = {PullLike.class, ListLike.class, LoginLike.class, LogoutLike.class})
    static class RootLike implements Runnable {

        @Option(names = {"-V", "-v", "--version"}, versionHelp = true)
        boolean version;

        @Option(names = {"-h", "--help"}, usageHelp = true)
        boolean help;

        @Override
        public void run() {
        }
    }

    @Command(name = "pull")
    static class PullLike implements Runnable {

        @Option(names = {"-h", "--help"}, usageHelp = true)
        boolean help;

        @Option(names = {"-f", "--force"})
        boolean force;

        @Override
        public void run() {
        }
    }

    @Command(name = "list")
    static class ListLike implements Runnable {

        @Option(names = {"-h", "--help"}, usageHelp = true)
        boolean help;

        @Override
        public void run() {
        }
    }

    @Command(name = "login")
    static class LoginLike implements Runnable {

        @Option(names = {"-c", "--credentials"})
        String credentials;

        @Override
        public void run() {
        }
    }

    @Command(name = "logout")
    static class LogoutLike implements Runnable {

        @Option(names = {"-f", "--force"})
        boolean force;

        @Override
        public void run() {
        }
    }

    private static boolean mayRun(String... args) {
        return BrokenSaveFile.mayRun(new CommandLine(new RootLike()).parseArgs(args));
    }

    @Test
    void mayRun_shouldLetHelpAndVersionThroughOnAnyCommand() {
        assertTrue(mayRun("-h"));
        assertTrue(mayRun("--version"));
        assertTrue(mayRun("-v"));
        assertTrue(mayRun("list", "--help"));
        assertTrue(mayRun("pull", "-h"));
    }

    @Test
    void mayRun_shouldLetPullThrough_withOrWithoutForce() {
        assertTrue(mayRun("pull"));
        assertTrue(mayRun("pull", "--force"));
        assertTrue(mayRun("pull", "-f"));
    }

    @Test
    void mayRun_shouldLetLoginAndLogoutThrough_soAUserWhoIsntLoggedInCanGetToThePull() {
        assertTrue(mayRun("login"));
        assertTrue(mayRun("login", "--credentials", "client_secret.json"));
        assertTrue(mayRun("logout"));
        assertTrue(mayRun("logout", "--force"));
    }

    @Test
    void mayRun_shouldStopEveryOtherCommand() {
        assertFalse(mayRun("list"));
        assertFalse(mayRun());
    }
}
