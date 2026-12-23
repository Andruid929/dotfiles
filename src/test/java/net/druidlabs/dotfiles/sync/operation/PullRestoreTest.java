package net.druidlabs.dotfiles.sync.operation;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.fasterxml.jackson.core.JsonProcessingException;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;

import net.druidlabs.dotfiles.Dotfile;
import net.druidlabs.dotfiles.backup.BackupStore;
import net.druidlabs.dotfiles.persistence.JsonPersistence;
import net.druidlabs.dotfiles.persistence.Persistence;
import net.druidlabs.dotfiles.persistence.SyncSnapshotIO;
import net.druidlabs.dotfiles.sync.InMemoryRemoteStore;
import net.druidlabs.dotfiles.sync.exceptions.RemoteUnreadableException;
import net.druidlabs.dotfiles.sync.exceptions.SyncException;
import net.druidlabs.dotfiles.sync.exceptions.SyncRecordNotSavedException;
import net.druidlabs.dotfiles.sync.state.SyncSnapshot;
import net.druidlabs.dotfiles.sync.state.SyncState;
import net.druidlabs.dotfiles.transformer.HashHandler;
import net.druidlabs.dotfiles.transformer.JsonHandler;

/**
 * Checks replacing a {@code .files} that won't load with the remote dotfiles (plan §5), on {@link InMemoryRemoteStore}
 * and a temporary app folder. Each starting point is what a real pull leaves (a {@code .sync} with an undo record and
 * its backup), then {@code .files} broken the ways it breaks in practice: a hand edit, merge markers in a linked file,
 * a hand-restricted file. The broken file must survive every outcome, as a copy or unchanged.
 */
class PullRestoreTest {

    private static final String SECRET = "hunter2";

    /**
     * The time every restore in these tests happens at, in UTC, so the copy's name is fixed.
     */
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-18T10:00:00Z"), ZoneOffset.UTC);

    private static final String COPY_NAME = ".files.broken-20261218-100000";

    /**
     * A hand edit that lost a comma, in a file holding a secret.
     */
    private static final String HAND_EDITED = """
            [{"key":"netrc","fileContents":"password %s\\n","filePath":"~" "filename":".netrc"}]""".formatted(SECRET);

    @TempDir
    Path appFolder;

    private Path filesPath;

    private Path syncFile;

    private Path backupDir;

    private final InMemoryRemoteStore store = new InMemoryRemoteStore();

    private PullOperation pull;

    @BeforeEach
    void setUp() {
        filesPath = appFolder.resolve(".files");
        syncFile = appFolder.resolve(".sync");
        backupDir = appFolder.resolve("backups");

        pull = new PullOperation(store, new JsonPersistence(filesPath), new BackupStore(backupDir), syncFile, CLOCK);
    }

    private static Dotfile bashrc() {
        return new Dotfile("bashrc", "alias ll='ls -l'\n", "~", ".bashrc");
    }

    private static Dotfile vimrc() {
        return new Dotfile("vimrc", "set number\n", "~", ".vimrc");
    }

    private static Dotfile gitconfig() {
        return new Dotfile("gitconfig", "[user]\n\tname = Andrew\n", "~", ".gitconfig");
    }

    private static Set<Dotfile> remoteSet() {
        return Set.of(bashrc(), vimrc(), gitconfig());
    }

    private void remoteHolds(Set<Dotfile> dotfiles) throws JsonProcessingException {
        store.setRemote(JsonHandler.canonicalSerialiseToJsonString(dotfiles));
    }

    /**
     * Makes the usual starting point: this machine pulled the remote over its own dotfiles, so {@code .sync} has a
     * {@code PULL} undo record naming a backup, then {@code .files} was broken.
     *
     * @return the hash of the backup the pull left.
     */
    private String pulledThenBroken(String brokenContents) throws Exception {
        new JsonPersistence(filesPath).save(Set.of(bashrc()));

        remoteHolds(remoteSet());

        pull.execute(pull.prepare(Set.of(bashrc())));

        String backupHash = new SyncSnapshotIO().readSnapshot(syncFile).orElseThrow().undo().backupHash();

        Files.writeString(filesPath, brokenContents);

        return backupHash;
    }

    /**
     * Every file in the app folder with its bytes.
     */
    private Map<Path, String> appFolderContents() throws IOException {
        Map<Path, String> contents = new TreeMap<>();

        try (Stream<Path> paths = Files.walk(appFolder)) {
            for (Path path : paths.toList()) {
                String bytes = Files.isRegularFile(path) ? Files.readString(path, StandardCharsets.ISO_8859_1) : "";

                contents.put(appFolder.relativize(path), bytes);
            }
        }

        return contents;
    }

    private SyncSnapshot readSync() throws IOException {
        return new SyncSnapshotIO().readSnapshot(syncFile).orElseThrow();
    }

    private static boolean lockFolder(Path folder) throws IOException {
        if (!FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
            return false;
        }

        Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("r-x------"));

        return !Files.isWritable(folder);
    }

    /**
     * Gives write permission back after {@link #lockFolder}. It runs in {@code finally} blocks, so it must do nothing
     * where there are no POSIX permissions (Windows): throwing there would hide the test's skip and fail it instead.
     */
    private static void unlockFolder(Path folder) throws IOException {
        if (!FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
            return;
        }

        Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwx------"));
    }

    // prepareRestore

    @Test
    void prepareRestore_shouldFindTheRemoteDotfiles_andWriteNothing() throws Exception {
        pulledThenBroken(HAND_EDITED);

        Map<Path, String> before = appFolderContents();

        int fetches = store.getFetchCount();

        PreparedRestore prepared = pull.prepareRestore();

        assertTrue(prepared.canRestore());
        assertEquals(remoteSet(), prepared.getRemoteDotfiles());

        assertEquals(fetches + 1, store.getFetchCount());
        assertEquals(before, appFolderContents());
    }

    @Test
    void prepareRestore_withNoRemoteOrAnEmptyOne_shouldHaveNothingToRestoreFrom() throws Exception {
        Files.writeString(filesPath, HAND_EDITED);

        PreparedRestore none = pull.prepareRestore();

        assertFalse(none.hasRemote());
        assertFalse(none.canRestore());

        store.setRemote("[]");

        PreparedRestore empty = pull.prepareRestore();

        assertTrue(empty.isRemoteEmpty());
        assertFalse(empty.canRestore());

        assertThrows(IllegalStateException.class, () -> pull.executeRestore(none));
        assertThrows(IllegalStateException.class, () -> pull.executeRestore(empty));

        assertEquals(HAND_EDITED, Files.readString(filesPath));
        assertFalse(Files.exists(appFolder.resolve(COPY_NAME)));
    }

    @Test
    void prepareRestore_withABrokenRemote_shouldThrow_withoutQuotingEitherFile() throws Exception {
        Files.writeString(filesPath, HAND_EDITED);

        store.setRemote("[{\"key\":\"netrc\",\"fileContents\":" + SECRET + ",\"filePath\":\"~\",\"filename\":\".n\"}]");

        RemoteUnreadableException e = assertThrows(RemoteUnreadableException.class, () -> pull.prepareRestore());

        assertFalse(e.getMessage().contains(SECRET), e.getMessage());
        assertTrue(e.getMessage().endsWith("then pull again"), e.getMessage());
    }

    // executeRestore

    @Test
    void executeRestore_shouldKeepTheBrokenFile_restoreTheRemote_andRecordIt() throws Exception {
        String oldBackup = pulledThenBroken(HAND_EDITED);

        Path copy = pull.executeRestore(pull.prepareRestore());

        assertEquals(appFolder.resolve(COPY_NAME), copy);
        assertEquals(HAND_EDITED, Files.readString(copy), "The copy must be the broken file exactly");

        Set<Dotfile> restored = new JsonPersistence(filesPath).load();

        assertEquals(remoteSet(), restored);

        SyncSnapshot snapshot = readSync();

        assertEquals(HashHandler.hashDotfiles(remoteSet()), snapshot.hash());
        assertNull(snapshot.undo(), "A broken file can't be a backup, so there's nothing for undo");

        assertFalse(Files.exists(backupDir.resolve(oldBackup + ".json")), "The old .sync's backup is unused now");

        //The next pull and undo see a normal, synced machine
        assertEquals(SyncState.IN_SYNC, pull.prepare(restored).getSyncState());

        UndoOperation undo = new UndoOperation(() -> store, new JsonPersistence(filesPath), new BackupStore(backupDir),
                syncFile);

        assertEquals(UndoState.NOTHING_TO_UNDO, undo.prepare(restored).getUndoState());
    }

    @Test
    void executeRestore_onMergeMarkers_withNoEarlierSync_shouldRestoreAndRecord() throws Exception {
        //A .files linked into a repo, after a merge that conflicted, on a machine that never synced
        String merged = """
                <<<<<<< HEAD
                [{"key":"vimrc","fileContents":"set number\\n","filePath":"~","filename":".vimrc"}]
                =======
                [{"key":"vimrc","fileContents":"set nonumber\\n","filePath":"~","filename":".vimrc"}]
                >>>>>>> laptop
                """;

        Files.writeString(filesPath, merged);

        remoteHolds(remoteSet());

        Path copy = pull.executeRestore(pull.prepareRestore());

        assertEquals(merged, Files.readString(copy));
        assertEquals(remoteSet(), new JsonPersistence(filesPath).load());
        assertEquals(HashHandler.hashDotfiles(remoteSet()), readSync().hash());
    }

    @Test
    void executeRestore_shouldKeepTheBrokenFilesPermissions_andWhenItWasLastChanged() throws Exception {
        assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"), "Needs POSIX permissions");

        pulledThenBroken(HAND_EDITED);

        //Restricted by hand, since it holds a .netrc, and broken by an edit a few days before anyone noticed
        Files.setPosixFilePermissions(filesPath, PosixFilePermissions.fromString("rw-------"));

        FileTime brokenAt = FileTime.from(Instant.parse("2026-12-15T21:30:00Z"));

        Files.setLastModifiedTime(filesPath, brokenAt);

        Path copy = pull.executeRestore(pull.prepareRestore());

        assertEquals(brokenAt, Files.getLastModifiedTime(copy), "The copy shows when the file was last changed");
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(copy)));
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(filesPath)));
    }

    @Test
    void executeRestore_twiceInTheSameSecond_shouldNeverOverwriteAnEarlierCopy() throws Exception {
        pulledThenBroken(HAND_EDITED);

        Path first = pull.executeRestore(pull.prepareRestore());

        String brokenAgain = "[{\"key\":";

        Files.writeString(filesPath, brokenAgain);

        Path second = pull.executeRestore(pull.prepareRestore());

        assertEquals(appFolder.resolve(COPY_NAME + "-2"), second);
        assertEquals(HAND_EDITED, Files.readString(first));
        assertEquals(brokenAgain, Files.readString(second));
    }

    @Test
    void executeRestore_onASymlinkedSaveFile_shouldCopyTheContents_andRestoreThroughTheLink() throws Exception {
        //.files linked into a dotfiles repo
        Path repoFile = appFolder.resolve("repo").resolve("files.json");

        Files.createDirectories(repoFile.getParent());
        Files.writeString(repoFile, HAND_EDITED);

        try {
            Files.createSymbolicLink(filesPath, repoFile);

        } catch (IOException | UnsupportedOperationException e) {
            assumeTrue(false, "Can't create symlinks here");
        }

        remoteHolds(remoteSet());

        Path copy = pull.executeRestore(pull.prepareRestore());

        assertFalse(Files.isSymbolicLink(copy), "The copy holds the contents, not the link");
        assertEquals(HAND_EDITED, Files.readString(copy));

        assertTrue(Files.isSymbolicLink(filesPath), "The link survives");
        assertEquals(remoteSet(), new JsonPersistence(repoFile).load());
    }

    @Test
    void executeRestore_whenTheCopyCantBeMade_shouldChangeNothing() throws Exception {
        pulledThenBroken(HAND_EDITED);

        PreparedRestore prepared = pull.prepareRestore();

        Map<Path, String> before = appFolderContents();

        try {
            assumeTrue(lockFolder(appFolder), "Can't make a folder read-only here");

            SyncException e = assertThrows(SyncException.class, () -> pull.executeRestore(prepared));

            assertEquals("Couldn't keep a copy of the broken save file because access has been denied, so nothing "
                    + "was changed", e.getMessage());
        } finally {
            unlockFolder(appFolder);
        }

        assertEquals(before, appFolderContents());
    }

    @Test
    void executeRestore_whenTheSaveFails_shouldLeaveTheBrokenFile_andSayWhereTheCopyIs() throws Exception {
        pulledThenBroken(HAND_EDITED);

        byte[] syncBefore = Files.readAllBytes(syncFile);

        JsonPersistence files = new JsonPersistence(filesPath);

        Persistence failingSave = new Persistence() {
            @Override
            public Set<Dotfile> load() throws IOException {
                return files.load();
            }

            @Override
            public void save(Set<Dotfile> setOfDotfiles) throws IOException {
                throw new AccessDeniedException(filesPath.toString());
            }

            @Override
            public Path copyAside(String suffix) throws IOException {
                return files.copyAside(suffix);
            }
        };

        PullOperation failingPull = new PullOperation(store, failingSave, new BackupStore(backupDir), syncFile, CLOCK);

        SyncException e = assertThrows(SyncException.class,
                () -> failingPull.executeRestore(failingPull.prepareRestore()));

        assertEquals("Couldn't save the dotfiles from Google Drive because access has been denied, so the broken save "
                + "file is unchanged. A copy of it was kept as " + appFolder.resolve(COPY_NAME), e.getMessage());

        assertEquals(HAND_EDITED, Files.readString(filesPath));
        assertArrayEquals(syncBefore, Files.readAllBytes(syncFile));
    }

    @Test
    void executeRestore_whenTheSyncRecordFails_shouldKeepTheOldOne_andPullingAgainRecordsIt() throws Exception {
        String oldBackup = pulledThenBroken(HAND_EDITED);

        byte[] syncBefore = Files.readAllBytes(syncFile);

        JsonPersistence files = new JsonPersistence(filesPath);

        //Fails exactly between the two writes: .files is saved, then the folder is locked before .sync
        Persistence thenLock = new Persistence() {
            @Override
            public Set<Dotfile> load() throws IOException {
                return files.load();
            }

            @Override
            public void save(Set<Dotfile> setOfDotfiles) throws IOException {
                files.save(setOfDotfiles);

                lockFolder(appFolder);
            }

            @Override
            public Path copyAside(String suffix) throws IOException {
                return files.copyAside(suffix);
            }
        };

        PullOperation lockingPull = new PullOperation(store, thenLock, new BackupStore(backupDir), syncFile, CLOCK);

        PreparedRestore prepared = lockingPull.prepareRestore();

        //The fake locks the folder itself, so check first that locking works here
        boolean canLock = lockFolder(appFolder);

        unlockFolder(appFolder);

        assumeTrue(canLock, "Can't make a folder read-only here");

        try {
            SyncRecordNotSavedException e = assertThrows(SyncRecordNotSavedException.class,
                    () -> lockingPull.executeRestore(prepared));

            assertEquals("The dotfiles from Google Drive were saved on this machine, but the sync record couldn't be "
                    + "saved because access has been denied. Pull again before changing any dotfiles to record it. "
                    + "The broken save file was kept as " + appFolder.resolve(COPY_NAME), e.getMessage());
        } finally {
            unlockFolder(appFolder);
        }

        assertArrayEquals(syncBefore, Files.readAllBytes(syncFile), "The old .sync stays");
        assertTrue(Files.exists(backupDir.resolve(oldBackup + ".json")), "So does the backup it names");

        //Following the message: the pulled dotfiles now load, and a pull records them
        Set<Dotfile> local = new JsonPersistence(filesPath).load();

        PreparedPull again = pull.prepare(local);

        pull.execute(again);

        assertEquals(HashHandler.hashDotfiles(remoteSet()), readSync().hash());
        assertEquals(SyncState.IN_SYNC, pull.prepare(local).getSyncState());
    }

    @Test
    void executeRestore_withADamagedSyncRecord_shouldStillRestore_andReplaceIt() throws Exception {
        pulledThenBroken(HAND_EDITED);

        Files.writeString(syncFile, "{\"providerId\":");

        pull.executeRestore(pull.prepareRestore());

        assertEquals(HashHandler.hashDotfiles(remoteSet()), readSync().hash());
    }

    @Test
    void executeRestore_withASyncRecordFromAnotherProvider_shouldLeaveTheBackupItNames() throws Exception {
        String otherProvidersBackup = pulledThenBroken(HAND_EDITED);

        //This machine last synced through another provider, then switched before the save file broke
        SyncSnapshot pulled = readSync();

        new SyncSnapshotIO().saveSnapshot(syncFile, new SyncSnapshot("OneDrive", pulled.hash(), pulled.undo()));

        pull.executeRestore(pull.prepareRestore());

        assertEquals(HashHandler.hashDotfiles(remoteSet()), readSync().hash());
        assertTrue(Files.exists(backupDir.resolve(otherProvidersBackup + ".json")),
                "Nothing is known about another provider's backups, so push and pull leave them, and so must this");
    }

    @Test
    void executeRestore_withNothingGiven_shouldThrow() {
        //noinspection DataFlowIssue
        assertThrows(IllegalArgumentException.class, () -> pull.executeRestore(null));
    }

    @Test
    void executeRestore_shouldLeaveOnlyTheCopyBehind() throws Exception {
        pulledThenBroken(HAND_EDITED);

        pull.executeRestore(pull.prepareRestore());

        try (Stream<Path> files = Files.list(appFolder)) {
            assertEquals(List.of(".files", COPY_NAME, ".sync", "backups"),
                    files.map(path -> path.getFileName().toString()).sorted().toList());
        }

        try (Stream<Path> backups = Files.list(backupDir)) {
            assertEquals(0, backups.count(), "The only backup was the old .sync's");
        }
    }
}
