package net.druidlabs.dotfiles.sync.operation;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.fasterxml.jackson.core.JsonProcessingException;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import net.druidlabs.dotfiles.Dotfile;
import net.druidlabs.dotfiles.backup.BackupStore;
import net.druidlabs.dotfiles.backup.SyncOperation;
import net.druidlabs.dotfiles.backup.UndoRecord;
import net.druidlabs.dotfiles.persistence.JsonPersistence;
import net.druidlabs.dotfiles.persistence.Persistence;
import net.druidlabs.dotfiles.persistence.SyncSnapshotIO;
import net.druidlabs.dotfiles.sync.InMemoryRemoteStore;
import net.druidlabs.dotfiles.sync.SyncProvider;
import net.druidlabs.dotfiles.sync.exceptions.RemoteUnreadableException;
import net.druidlabs.dotfiles.sync.exceptions.SyncAuthenticationException;
import net.druidlabs.dotfiles.sync.exceptions.SyncException;
import net.druidlabs.dotfiles.sync.exceptions.SyncRecordNotSavedException;
import net.druidlabs.dotfiles.sync.state.SyncSnapshot;
import net.druidlabs.dotfiles.sync.state.SyncState;
import net.druidlabs.dotfiles.transformer.HashHandler;
import net.druidlabs.dotfiles.transformer.JsonHandler;

/**
 * Checks pulling against {@link InMemoryRemoteStore} and a temporary app folder holding {@code .files}, {@code .sync}
 * and {@code backups/}. Preparing: every state from pull's side, from what's really on the remote and in
 * {@code .sync}, and that it never writes anything. Executing: what {@code .files} and {@code .sync} hold afterwards
 * and which backups are left, in every state and when a step fails partway.
 */
class PullOperationTest {

    private static final String SECRET = "hunter2";

    /**
     * The time every pull in these tests happens at.
     */
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-13T10:00:00Z"), ZoneOffset.UTC);

    /**
     * When the earlier sync in these tests happened.
     */
    private static final Instant EARLIER = Instant.parse("2026-12-01T09:00:00Z");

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

    private static Dotfile editedVimrc() {
        return new Dotfile("vimrc", "set number\nset relativenumber\n", "~", ".vimrc");
    }

    private static Dotfile gitconfig() {
        return new Dotfile("gitconfig", "[user]\n\tname = Andrew\n", "~", ".gitconfig");
    }

    /**
     * The two dotfiles this machine and the remote start with.
     */
    private static Set<Dotfile> dotfiles() {
        return Set.of(bashrc(), vimrc());
    }

    /**
     * What another machine pushed since: vimrc edited and gitconfig added.
     */
    private static Set<Dotfile> otherMachines() {
        return Set.of(bashrc(), editedVimrc(), gitconfig());
    }

    /**
     * {@link #dotfiles()} as a person or another program would write them rather than as a push does: out of key
     * order, indented, and with a field from a newer version.
     */
    private static final String HAND_WRITTEN_REMOTE = """
            [
              {
                "key": "vimrc",
                "fileContents": "set number\\n",
                "filePath": "~",
                "filename": ".vimrc"
              },
              {
                "key": "bashrc",
                "fileContents": "alias ll='ls -l'\\n",
                "filePath": "~",
                "filename": ".bashrc",
                "addedIn": "v3"
              }
            ]
            """;

    private static String hashOf(Set<Dotfile> dotfiles) throws JsonProcessingException {
        return HashHandler.hashDotfiles(dotfiles);
    }

    private static String backupName(Set<Dotfile> dotfiles) throws JsonProcessingException {
        return hashOf(dotfiles) + ".json";
    }

    /**
     * Puts the given dotfiles on the remote as a push would, in canonical form.
     */
    private void remoteHolds(Set<Dotfile> dotfiles) throws JsonProcessingException {
        store.setRemote(JsonHandler.canonicalSerialiseToJsonString(dotfiles));
    }

    /**
     * Saves the given dotfiles in {@code .files}, as this machine holds them, and returns them for {@code prepare}.
     */
    private Set<Dotfile> localHolds(Set<Dotfile> dotfiles) throws IOException {
        new JsonPersistence(filesPath).save(dotfiles);

        return dotfiles;
    }

    /**
     * Writes a {@code .sync} recording that the given dotfiles were last synced with Google Drive, with no undo record.
     */
    private void lastSynced(Set<Dotfile> dotfiles) throws IOException {
        new SyncSnapshotIO().saveSnapshot(syncFile,
                new SyncSnapshot(SyncProvider.GOOGLE_DRIVE.getId(), hashOf(dotfiles), null));
    }

    /**
     * Leaves {@code .sync} and the backups folder as an earlier pull of {@code pulled} over {@code replaced} would:
     * the record names the backup, and the backup is there.
     */
    private void earlierPull(Set<Dotfile> pulled, Set<Dotfile> replaced) throws IOException {
        String backupHash = new BackupStore(backupDir).save(replaced);

        UndoRecord undo = new UndoRecord(SyncOperation.PULL, EARLIER, null, backupHash, null);

        new SyncSnapshotIO().saveSnapshot(syncFile,
                new SyncSnapshot(SyncProvider.GOOGLE_DRIVE.getId(), hashOf(pulled), undo));
    }

    private Set<Dotfile> readFiles() throws IOException {
        return new JsonPersistence(filesPath).load();
    }

    private SyncSnapshot readSync() throws IOException {
        return new SyncSnapshotIO().readSnapshot(syncFile).orElseThrow();
    }

    private Set<Dotfile> readBackup(Set<Dotfile> dotfiles) throws IOException {
        return JsonHandler.deserialiseToSet(Files.readString(backupDir.resolve(backupName(dotfiles))));
    }

    /**
     * @return the names of the files in the backups folder, sorted, or none if it doesn't exist.
     */
    private List<String> backups() throws IOException {
        if (!Files.exists(backupDir)) {
            return List.of();
        }

        try (Stream<Path> files = Files.list(backupDir)) {
            return files.map(file -> file.getFileName().toString()).sorted().toList();
        }
    }

    private static byte[] bytesOf(Path file) throws IOException {
        return Files.exists(file) ? Files.readAllBytes(file) : null;
    }

    /**
     * Checks that nothing was written on either side: no upload, no new backup, and {@code .files} and {@code .sync}
     * byte for byte as they were.
     */
    private void assertNothingWritten(byte[] filesBefore, byte[] syncBefore, List<String> backupsBefore)
            throws IOException {
        assertEquals(List.of(), store.getUploads());
        assertArrayEquals(filesBefore, bytesOf(filesPath));
        assertArrayEquals(syncBefore, bytesOf(syncFile));
        assertEquals(backupsBefore, backups());
    }

    /**
     * Takes away write permission on a folder for the length of a test, so writing a file in it fails.
     *
     * @return whether it worked; tests skip when it didn't, as on Windows or when running as root.
     */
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

    // prepare

    @Test
    void prepare_withNothingOnTheRemote_shouldBeNoRemote() throws Exception {
        Set<Dotfile> local = localHolds(dotfiles());

        PreparedPull prepared = pull.prepare(local);

        assertEquals(SyncState.NO_REMOTE, prepared.getSyncState());
        assertNull(prepared.getRemoteDotfiles());
        assertNull(prepared.getRemoteDotfilesHash());
        assertFalse(prepared.isRemoteEmpty());
    }

    @Test
    void prepare_afterAnotherMachinePushed_shouldBeRemoteChangedAndWriteNothing() throws Exception {
        Set<Dotfile> local = localHolds(dotfiles());
        lastSynced(dotfiles());
        remoteHolds(otherMachines());
        byte[] filesBefore = bytesOf(filesPath);
        byte[] syncBefore = bytesOf(syncFile);

        PreparedPull prepared = pull.prepare(local);

        assertEquals(SyncState.REMOTE_CHANGED, prepared.getSyncState());
        assertEquals(otherMachines(), prepared.getRemoteDotfiles());
        assertEquals(hashOf(otherMachines()), prepared.getRemoteDotfilesHash());
        assertEquals(hashOf(dotfiles()), prepared.getLocalDotfilesHash());
        assertEquals(List.of("gitconfig"), prepared.getDifferences().getOnlyRemote());
        assertEquals(List.of("vimrc"), prepared.getDifferences().getChanged());
        assertNothingWritten(filesBefore, syncBefore, List.of());
    }

    @Test
    void prepare_afterAnEditOnThisMachine_shouldBeLocalChanged() throws Exception {
        //The conflict for a pull: pulling would lose the edit
        lastSynced(dotfiles());
        remoteHolds(dotfiles());

        PreparedPull prepared = pull.prepare(localHolds(Set.of(bashrc(), editedVimrc())));

        assertEquals(SyncState.LOCAL_CHANGED, prepared.getSyncState());
        assertEquals(List.of("vimrc"), prepared.getDifferences().getChanged());
    }

    @Test
    void prepare_withBothSidesChangedSinceTheLastSync_shouldBeBothChanged() throws Exception {
        lastSynced(dotfiles());
        remoteHolds(otherMachines());

        PreparedPull prepared = pull.prepare(localHolds(Set.of(bashrc())));

        assertEquals(SyncState.BOTH_CHANGED, prepared.getSyncState());
    }

    @Test
    void prepare_onANewMachine_shouldBeAFirstSyncListingEveryRemoteKey() throws Exception {
        //Setting up a new laptop: nothing saved yet, no .sync, and the remote holds everything
        remoteHolds(otherMachines());

        PreparedPull prepared = pull.prepare(Set.of());

        assertEquals(SyncState.FIRST_SYNC, prepared.getSyncState());
        assertEquals(List.of("bashrc", "gitconfig", "vimrc"), prepared.getDifferences().getOnlyRemote());
        assertEquals(List.of(), prepared.getDifferences().getOnlyLocal());
        assertNull(prepared.getSnapshot());
    }

    @Test
    void prepare_withAHandWrittenRemoteOfTheSameDotfiles_shouldBeAnUnrecordedMatch() throws Exception {
        //No .sync either, so this also checks a match is found before a first sync
        store.setRemote(HAND_WRITTEN_REMOTE);

        PreparedPull prepared = pull.prepare(localHolds(dotfiles()));

        assertEquals(SyncState.UNRECORDED_MATCH, prepared.getSyncState());
        assertEquals(prepared.getLocalDotfilesHash(), prepared.getRemoteDotfilesHash());
    }

    @Test
    void prepare_withASnapshotFromAnotherProvider_shouldTreatItAsNone() throws Exception {
        remoteHolds(otherMachines());
        new SyncSnapshotIO().saveSnapshot(syncFile, new SyncSnapshot("Folder", hashOf(dotfiles()), null));

        PreparedPull prepared = pull.prepare(localHolds(dotfiles()));

        //Counted, it would be REMOTE_CHANGED and replace the local dotfiles without asking
        assertEquals(SyncState.FIRST_SYNC, prepared.getSyncState());
        assertNull(prepared.getSnapshot());
        assertEquals(List.of(), prepared.getWarnings());
    }

    @Test
    void prepare_withADamagedSyncRecord_shouldWarnAndTreatItAsAFirstSync() throws Exception {
        remoteHolds(otherMachines());
        Files.writeString(syncFile, "{\"providerId\":\"GDrive\",\"ha");
        byte[] syncBefore = bytesOf(syncFile);
        Set<Dotfile> local = localHolds(dotfiles());
        byte[] filesBefore = bytesOf(filesPath);

        PreparedPull prepared = pull.prepare(local);

        assertEquals(SyncState.FIRST_SYNC, prepared.getSyncState());
        assertEquals(List.of("Couldn't read the sync record because it is damaged, so this pull is treated as a first "
                + "sync"), prepared.getWarnings());
        assertNothingWritten(filesBefore, syncBefore, List.of());
    }

    @Test
    void prepare_withABrokenRemote_shouldFailWithoutShowingItsContents() throws Exception {
        //Edited on a phone and cut off, with a saved .netrc in it
        store.setRemote("[{\"key\":\"netrc\",\"fileContents\":\"machine example.com password " + SECRET + "\"");
        Set<Dotfile> local = localHolds(dotfiles());
        byte[] filesBefore = bytesOf(filesPath);

        RemoteUnreadableException e = assertThrows(RemoteUnreadableException.class, () -> pull.prepare(local));

        assertEquals("Failed to read the dotfiles on Google Drive. Check near line 1, column 70. Fix or delete the "
                + "save file on Google Drive, then pull again", e.getMessage());
        assertFalse(e.getMessage().contains(SECRET));
        assertFalse(e.getCause().getMessage().contains(SECRET));
        assertNothingWritten(filesBefore, null, List.of());
    }

    @Test
    void prepare_whenTheFetchFails_shouldPassTheFailureOnUnchanged() {
        SyncAuthenticationException expired = new SyncAuthenticationException("Your login has expired");
        store.failFetchWith(expired);

        assertSame(expired, assertThrows(SyncException.class, () -> pull.prepare(dotfiles())));
    }

    @Test
    void prepare_withARemoteHoldingNoDotfiles_shouldSayItsEmpty() throws Exception {
        //Every dotfile deleted from the save file by hand
        store.setRemote("[]");
        lastSynced(dotfiles());

        PreparedPull prepared = pull.prepare(localHolds(dotfiles()));

        assertEquals(SyncState.REMOTE_CHANGED, prepared.getSyncState());
        assertTrue(prepared.isRemoteEmpty());
    }

    @Test
    void prepare_shouldKeepItsOwnCopyOfTheLocalDotfiles() throws Exception {
        //Execute backs these up, so a later change to the caller's set mustn't reach the backup
        remoteHolds(otherMachines());
        Set<Dotfile> local = new HashSet<>(dotfiles());

        PreparedPull prepared = pull.prepare(local);
        local.add(gitconfig());

        assertEquals(dotfiles(), prepared.getLocalDotfiles());
        assertThrows(UnsupportedOperationException.class, () -> prepared.getLocalDotfiles().clear());
        assertThrows(UnsupportedOperationException.class, () -> prepared.getRemoteDotfiles().clear());
    }

    @Test
    void prepare_withNullDotfiles_shouldThrowBeforeFetching() {
        //noinspection DataFlowIssue
        assertThrows(IllegalArgumentException.class, () -> pull.prepare(null));
        assertEquals(0, store.getFetchCount());
    }

    // execute

    @Test
    void execute_afterAnotherMachinePushed_shouldReplaceTheLocalDotfilesAndBackThemUp() throws Exception {
        Set<Dotfile> local = localHolds(dotfiles());
        lastSynced(dotfiles());
        remoteHolds(otherMachines());

        PullResult result = pull.execute(pull.prepare(local));

        assertEquals(PullResult.DOWNLOADED, result);
        assertEquals(otherMachines(), readFiles());
        assertEquals(List.of(backupName(dotfiles())), backups());
        assertEquals(dotfiles(), readBackup(dotfiles()));

        UndoRecord undo = new UndoRecord(SyncOperation.PULL, CLOCK.instant(), hashOf(dotfiles()), hashOf(dotfiles()),
                null);
        assertEquals(new SyncSnapshot(SyncProvider.GOOGLE_DRIVE.getId(), hashOf(otherMachines()), undo), readSync());

        //A pull never touches the remote, and never fetches twice
        assertEquals(List.of(), store.getUploads());
        assertEquals(1, store.getFetchCount());
    }

    @Test
    void execute_thenPrepareAgain_shouldBeInSync() throws Exception {
        //What .sync records has to match what the next run loads from .files, or every pull leaves a false conflict
        localHolds(dotfiles());
        lastSynced(dotfiles());
        store.setRemote(HAND_WRITTEN_REMOTE.replace("set number", "set number\\nset relativenumber"));

        pull.execute(pull.prepare(readFiles()));

        assertEquals(SyncState.IN_SYNC, pull.prepare(readFiles()).getSyncState());
    }

    @Test
    void execute_forcedOnANewMachine_shouldBackUpTheEmptySetup() throws Exception {
        //Even nothing is backed up, so the undo record always has a backup to restore
        remoteHolds(otherMachines());

        PullResult result = pull.execute(pull.prepare(localHolds(Set.of())));

        assertEquals(PullResult.DOWNLOADED, result);
        assertEquals(otherMachines(), readFiles());
        assertEquals(List.of(backupName(Set.of())), backups());

        UndoRecord undo = readSync().undo();
        assertNull(undo.previousSyncHash());
        assertEquals(hashOf(Set.of()), undo.backupHash());
        assertNull(undo.uploadTag());
    }

    @Test
    void execute_overAConflictTheUserChoseToOverwrite_shouldKeepThisMachinesEditsInTheBackup() throws Exception {
        lastSynced(dotfiles());
        remoteHolds(otherMachines());
        Set<Dotfile> edited = localHolds(Set.of(bashrc(), editedVimrc()));

        pull.execute(pull.prepare(edited));

        assertEquals(otherMachines(), readFiles());
        assertEquals(edited, readBackup(edited));

        //The previous hash is the last sync's, not this machine's: undo needs to know what was synced before
        assertEquals(hashOf(dotfiles()), readSync().undo().previousSyncHash());
    }

    @Test
    void execute_afterAnEarlierPull_shouldDropTheOlderBackup() throws Exception {
        earlierPull(dotfiles(), Set.of(bashrc()));
        remoteHolds(otherMachines());

        pull.execute(pull.prepare(localHolds(dotfiles())));

        assertEquals(List.of(backupName(dotfiles())), backups());
        assertEquals(hashOf(dotfiles()), readSync().undo().backupHash());
    }

    @Test
    void execute_afterTheFileTheLastPullReplacedWasPutBack_shouldKeepTheBackupBothRecordsName() throws Exception {
        //The last pull replaced dotfiles() and kept them in a backup; the user put them back by hand and pulls again
        //with --force, so the new backup is the same file as the old one
        earlierPull(otherMachines(), dotfiles());
        remoteHolds(otherMachines());

        PreparedPull prepared = pull.prepare(localHolds(dotfiles()));
        assertEquals(SyncState.LOCAL_CHANGED, prepared.getSyncState());

        pull.execute(prepared);

        assertEquals(List.of(backupName(dotfiles())), backups());
        assertEquals(hashOf(dotfiles()), readSync().undo().backupHash());
    }

    @Test
    void execute_whenInSync_shouldWriteNothing() throws Exception {
        Set<Dotfile> local = localHolds(dotfiles());
        lastSynced(dotfiles());
        remoteHolds(dotfiles());
        byte[] filesBefore = bytesOf(filesPath);
        byte[] syncBefore = bytesOf(syncFile);

        assertEquals(PullResult.ALREADY_IN_SYNC, pull.execute(pull.prepare(local)));
        assertNothingWritten(filesBefore, syncBefore, List.of());
    }

    @Test
    void execute_withNothingOnTheRemote_shouldWriteNothing() throws Exception {
        Set<Dotfile> local = localHolds(dotfiles());
        lastSynced(dotfiles());
        byte[] filesBefore = bytesOf(filesPath);
        byte[] syncBefore = bytesOf(syncFile);

        assertEquals(PullResult.NOTHING_TO_PULL, pull.execute(pull.prepare(local)));
        assertNothingWritten(filesBefore, syncBefore, List.of());
    }

    @Test
    void execute_withARemoteHoldingNoDotfiles_shouldWriteNothingRatherThanEmptyThisMachine() throws Exception {
        //Even forced: a conflict with an empty remote gets here when the command lets it through
        store.setRemote("[]");
        Set<Dotfile> local = localHolds(dotfiles());
        byte[] filesBefore = bytesOf(filesPath);

        PreparedPull prepared = pull.prepare(local);
        assertEquals(SyncState.FIRST_SYNC, prepared.getSyncState());

        assertEquals(PullResult.REMOTE_EMPTY, pull.execute(prepared));
        assertNothingWritten(filesBefore, null, List.of());
    }

    @Test
    void execute_afterTheSameEditOnBothMachines_shouldOnlyRecordItAndDropTheOldBackup() throws Exception {
        earlierPull(dotfiles(), Set.of(bashrc()));
        Set<Dotfile> local = localHolds(otherMachines());
        remoteHolds(otherMachines());
        byte[] filesBefore = bytesOf(filesPath);

        assertEquals(PullResult.RECORDED, pull.execute(pull.prepare(local)));

        assertArrayEquals(filesBefore, bytesOf(filesPath));
        assertEquals(new SyncSnapshot(SyncProvider.GOOGLE_DRIVE.getId(), hashOf(otherMachines()), null), readSync());
        assertEquals(List.of(), backups());
    }

    @Test
    void execute_whenTheBackupCantBeWritten_shouldChangeNothing() throws Exception {
        Set<Dotfile> local = localHolds(dotfiles());
        lastSynced(dotfiles());
        remoteHolds(otherMachines());
        byte[] filesBefore = bytesOf(filesPath);
        byte[] syncBefore = bytesOf(syncFile);
        PreparedPull prepared = pull.prepare(local);
        Files.createDirectories(backupDir);

        try {
            assumeTrue(lockFolder(backupDir), "Can't make a folder read-only here");

            SyncException e = assertThrows(SyncException.class, () -> pull.execute(prepared));

            assertEquals(SyncException.class, e.getClass());
            assertEquals("Couldn't back up the dotfiles on this machine because access has been denied, so nothing "
                    + "was pulled", e.getMessage());
            assertInstanceOf(IOException.class, e.getCause());
        } finally {
            unlockFolder(backupDir);
        }

        assertNothingWritten(filesBefore, syncBefore, List.of());
    }

    @Test
    void execute_whenTheSaveFileCantBeWritten_shouldChangeNothingAndLeaveNoNewBackup() throws Exception {
        earlierPull(dotfiles(), Set.of(bashrc()));
        Set<Dotfile> local = localHolds(dotfiles());
        remoteHolds(otherMachines());
        byte[] filesBefore = bytesOf(filesPath);
        byte[] syncBefore = bytesOf(syncFile);
        PreparedPull prepared = pull.prepare(local);

        //The backups folder already exists and stays writable, so only .files and .sync fail
        try {
            assumeTrue(lockFolder(appFolder), "Can't make a folder read-only here");

            SyncException e = assertThrows(SyncException.class, () -> pull.execute(prepared));

            assertEquals(SyncException.class, e.getClass());
            assertEquals("Couldn't save the dotfiles from Google Drive because access has been denied, so nothing "
                    + "was changed", e.getMessage());
        } finally {
            unlockFolder(appFolder);
        }

        assertNothingWritten(filesBefore, syncBefore, List.of(backupName(Set.of(bashrc()))));
    }

    @Test
    void execute_whenTheSaveFileFailsAfterBackingUpTheFileTheRecordNames_shouldKeepIt() throws Exception {
        earlierPull(otherMachines(), dotfiles());
        remoteHolds(otherMachines());
        PreparedPull prepared = pull.prepare(localHolds(dotfiles()));

        try {
            assumeTrue(lockFolder(appFolder), "Can't make a folder read-only here");

            assertThrows(SyncException.class, () -> pull.execute(prepared));
        } finally {
            unlockFolder(appFolder);
        }

        //The old .sync still names it
        assertEquals(List.of(backupName(dotfiles())), backups());
        assertEquals(hashOf(dotfiles()), readSync().undo().backupHash());
    }

    @Test
    void execute_whenTheRecordCantBeSavedAfterSaving_shouldSaySoAndRecordItOnTheNextPull() throws Exception {
        boolean canLock = lockFolder(appFolder);
        unlockFolder(appFolder);
        assumeTrue(canLock, "Can't make a folder read-only here");

        earlierPull(dotfiles(), Set.of(bashrc()));
        localHolds(dotfiles());
        remoteHolds(otherMachines());
        byte[] syncBefore = bytesOf(syncFile);

        //Fails exactly between the two writes: .files is saved, then the folder is locked before .sync
        JsonPersistence files = new JsonPersistence(filesPath);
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
        PreparedPull prepared = lockingPull.prepare(readFiles());

        try {
            SyncRecordNotSavedException e = assertThrows(SyncRecordNotSavedException.class,
                    () -> lockingPull.execute(prepared));

            assertEquals("The dotfiles from Google Drive were saved on this machine, but the sync record couldn't be "
                    + "saved because access has been denied. Pull again before changing any dotfiles to record it",
                    e.getMessage());
        } finally {
            unlockFolder(appFolder);
        }

        assertEquals(otherMachines(), readFiles());
        assertArrayEquals(syncBefore, bytesOf(syncFile));

        //The old record still names its backup, and the new one is the only copy of what the pull replaced
        assertEquals(List.of(backupName(Set.of(bashrc())), backupName(dotfiles())).stream().sorted().toList(),
                backups());

        //As the message says, pulling again records it without replacing anything
        assertEquals(PullResult.RECORDED, pull.execute(pull.prepare(readFiles())));
        assertEquals(hashOf(otherMachines()), readSync().hash());
    }

    @Test
    void execute_whenAMatchCantBeRecorded_shouldKeepTheOldRecordAndItsBackup() throws Exception {
        earlierPull(dotfiles(), Set.of(bashrc()));
        Set<Dotfile> local = localHolds(otherMachines());
        remoteHolds(otherMachines());
        byte[] filesBefore = bytesOf(filesPath);
        byte[] syncBefore = bytesOf(syncFile);
        PreparedPull prepared = pull.prepare(local);

        try {
            assumeTrue(lockFolder(appFolder), "Can't make a folder read-only here");

            SyncRecordNotSavedException e = assertThrows(SyncRecordNotSavedException.class,
                    () -> pull.execute(prepared));

            assertEquals("Nothing needed pulling, but the sync record couldn't be saved because access has been "
                    + "denied", e.getMessage());
        } finally {
            unlockFolder(appFolder);
        }

        assertNothingWritten(filesBefore, syncBefore, List.of(backupName(Set.of(bashrc()))));
    }

    @Test
    void execute_whenAnOldBackupCantBeDeleted_shouldStillSucceed() throws Exception {
        earlierPull(dotfiles(), Set.of(bashrc()));
        Set<Dotfile> local = localHolds(otherMachines());
        remoteHolds(otherMachines());
        PreparedPull prepared = pull.prepare(local);

        PullResult result;

        try {
            assumeTrue(lockFolder(backupDir), "Can't make a folder read-only here");

            result = pull.execute(prepared);
        } finally {
            unlockFolder(backupDir);
        }

        assertEquals(PullResult.RECORDED, result);
        assertNull(readSync().undo());
        assertEquals(List.of(backupName(Set.of(bashrc()))), backups());
    }

    @Test
    void execute_afterAnotherPushSincePreparing_shouldSaveWhatPrepareFetchedAndLoseNothing() throws Exception {
        //The race, from pull's side: the newer push isn't pulled, but it's still on the remote for the next pull
        Set<Dotfile> local = localHolds(dotfiles());
        lastSynced(dotfiles());
        remoteHolds(Set.of(bashrc(), editedVimrc()));
        PreparedPull prepared = pull.prepare(local);

        remoteHolds(otherMachines());

        pull.execute(prepared);

        assertEquals(Set.of(bashrc(), editedVimrc()), readFiles());
        assertEquals(1, store.getFetchCount());
        assertEquals(SyncState.REMOTE_CHANGED, pull.prepare(readFiles()).getSyncState());
    }

    @Test
    void execute_withNull_shouldThrowAndWriteNothing() {
        //noinspection DataFlowIssue
        assertThrows(IllegalArgumentException.class, () -> pull.execute(null));

        assertFalse(Files.exists(filesPath));
        assertFalse(Files.exists(syncFile));
    }
}
