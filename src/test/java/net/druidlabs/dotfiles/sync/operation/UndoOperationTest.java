package net.druidlabs.dotfiles.sync.operation;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
import net.druidlabs.dotfiles.sync.exceptions.MissingSyncProviderException;
import net.druidlabs.dotfiles.sync.exceptions.RemoteUnreadableException;
import net.druidlabs.dotfiles.sync.exceptions.SyncException;
import net.druidlabs.dotfiles.sync.exceptions.SyncRecordNotSavedException;
import net.druidlabs.dotfiles.sync.state.SyncDifferences;
import net.druidlabs.dotfiles.sync.state.SyncSnapshot;
import net.druidlabs.dotfiles.sync.state.SyncState;
import net.druidlabs.dotfiles.transformer.HashHandler;
import net.druidlabs.dotfiles.transformer.JsonHandler;

/**
 * Checks undo against {@link InMemoryRemoteStore} and a temporary app folder holding {@code .files}, {@code .sync} and
 * {@code backups/}. Each starting point is made by the real {@link PushOperation} and {@link PullOperation}, so the
 * undo records are the ones they really write. Preparing: every state, from what's on disk and on the remote, that a
 * pull's undo never asks for the store, and that preparing never writes anything. Executing: that a push or pull then
 * an undo leaves both sides and {@code .sync} as they were before it, so the next push or pull compares the same way,
 * and that a step failing partway can be finished by undoing again.
 */
class UndoOperationTest {

    private static final String SECRET = "hunter2";

    /**
     * The time every push and pull in these tests happens at.
     */
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-17T10:00:00Z"), ZoneOffset.UTC);

    @TempDir
    Path appFolder;

    private Path filesPath;

    private Path syncFile;

    private Path backupDir;

    private final InMemoryRemoteStore store = new InMemoryRemoteStore();

    /**
     * How many times undo asked for the store.
     */
    private int storeRequests;

    private UndoOperation undo;

    @BeforeEach
    void setUp() {
        filesPath = appFolder.resolve(".files");
        syncFile = appFolder.resolve(".sync");
        backupDir = appFolder.resolve("backups");

        undo = new UndoOperation(() -> {
            storeRequests++;

            return store;
        }, new JsonPersistence(filesPath), new BackupStore(backupDir), syncFile);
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

    private static Dotfile netrc() {
        return new Dotfile("netrc", "machine example.com login me password " + SECRET + "\n", "~", ".netrc");
    }

    /**
     * The two dotfiles this machine starts with.
     */
    private static Set<Dotfile> dotfiles() {
        return Set.of(bashrc(), vimrc());
    }

    /**
     * The same dotfiles changed: vimrc edited and gitconfig added, on this machine or another.
     */
    private static Set<Dotfile> changed() {
        return Set.of(bashrc(), editedVimrc(), gitconfig());
    }

    private static String hashOf(Set<Dotfile> dotfiles) throws JsonProcessingException {
        return HashHandler.hashDotfiles(dotfiles);
    }

    private static String canonical(Set<Dotfile> dotfiles) throws JsonProcessingException {
        return JsonHandler.canonicalSerialiseToJsonString(dotfiles);
    }

    /**
     * Saves the given dotfiles in {@code .files}, as this machine holds them, and returns them.
     */
    private Set<Dotfile> localHolds(Set<Dotfile> dotfiles) throws IOException {
        new JsonPersistence(filesPath).save(dotfiles);

        return dotfiles;
    }

    private Set<Dotfile> readFiles() throws IOException {
        return new JsonPersistence(filesPath).load();
    }

    private SyncSnapshot readSync() throws IOException {
        return new SyncSnapshotIO().readSnapshot(syncFile).orElseThrow();
    }

    /**
     * Pushes this machine's dotfiles as {@code push --force} would, whatever the state.
     */
    private void push(Set<Dotfile> local) throws Exception {
        PushOperation push = new PushOperation(store, new BackupStore(backupDir), syncFile, CLOCK);

        push.execute(push.prepare(localHolds(local)));
    }

    /**
     * Pulls onto this machine's dotfiles as {@code pull --force} would, whatever the state.
     *
     * @return this machine's dotfiles afterwards.
     */
    private Set<Dotfile> pull(Set<Dotfile> local) throws Exception {
        PullOperation pull = new PullOperation(store, new JsonPersistence(filesPath), new BackupStore(backupDir),
                syncFile, CLOCK);

        pull.execute(pull.prepare(localHolds(local)));

        return readFiles();
    }

    /**
     * This machine pushes its dotfiles, another machine pushes changes, and this machine pulls them: a plain
     * {@code REMOTE_CHANGED} pull, whose backup holds {@link #dotfiles()}.
     *
     * @return this machine's dotfiles after the pull, {@link #changed()}.
     */
    private Set<Dotfile> afterPull() throws Exception {
        push(dotfiles());
        store.setRemote(canonical(changed()));

        return pull(dotfiles());
    }

    /**
     * This machine pushes its dotfiles, changes them and pushes again: a plain {@code LOCAL_CHANGED} push, whose backup
     * holds {@link #dotfiles()}, and which left {@link #changed()} on the remote.
     *
     * @return this machine's dotfiles after the push.
     */
    private Set<Dotfile> afterPush() throws Exception {
        push(dotfiles());
        push(changed());

        return changed();
    }

    /**
     * This machine pushes to a remote with no save file: a first push, which replaced nothing, so it has no backup.
     *
     * @return this machine's dotfiles after the push.
     */
    private Set<Dotfile> afterFirstPush() throws Exception {
        push(dotfiles());

        return dotfiles();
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
     * Everything undo could change, to compare before and after.
     */
    private record Everything(byte[] files, byte[] sync, List<String> backups, String remote, int uploads,
                              int trashed) {
    }

    private Everything everything() throws IOException {
        return new Everything(bytesOf(filesPath), bytesOf(syncFile), backups(), store.getContent(),
                store.getUploads().size(), store.getTrashed().size());
    }

    private static void assertUnchanged(Everything before, Everything after) {
        assertArrayEquals(before.files(), after.files(), ".files changed");
        assertArrayEquals(before.sync(), after.sync(), ".sync changed");
        assertEquals(before.backups(), after.backups(), "The backups changed");
        assertEquals(before.remote(), after.remote(), "The remote changed");
        assertEquals(before.uploads(), after.uploads(), "Something was uploaded");
        assertEquals(before.trashed(), after.trashed(), "Something was moved to the bin");
    }

    /**
     * Takes away write permission on a folder for the length of a test, so writing or deleting a file in it fails.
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

    /**
     * @return how a push of the given dotfiles would compare right now, without pushing.
     */
    private SyncState pushWouldSee(Set<Dotfile> local) throws Exception {
        return new PushOperation(store, new BackupStore(backupDir), syncFile, CLOCK).prepare(local).getSyncState();
    }

    /**
     * @return how a pull onto the given dotfiles would compare right now, without pulling.
     */
    private SyncState pullWouldSee(Set<Dotfile> local) throws Exception {
        return new PullOperation(store, new JsonPersistence(filesPath), new BackupStore(backupDir), syncFile, CLOCK)
                .prepare(local).getSyncState();
    }

    private UndoResult undoNow(Set<Dotfile> local) throws Exception {
        return undo.execute(undo.prepare(local));
    }

    // Prepare: nothing to undo

    @Test
    void prepare_onAMachineThatNeverSynced_shouldFindNothingToUndo() throws Exception {
        PreparedUndo prepared = undo.prepare(localHolds(dotfiles()));

        assertEquals(UndoState.NOTHING_TO_UNDO, prepared.getUndoState());
        assertNull(prepared.getUndoRecord());
        assertNull(prepared.getDifferences());
        assertEquals(0, storeRequests);
    }

    @Test
    void prepare_afterASyncThatOnlyRecordedAMatch_shouldFindNothingToUndo() throws Exception {
        //Both sides already held the same dotfiles, so the push only wrote .sync, with no undo record
        store.setRemote(canonical(dotfiles()));
        push(dotfiles());

        assertNull(readSync().undo());

        PreparedUndo prepared = undo.prepare(dotfiles());

        assertEquals(UndoState.NOTHING_TO_UNDO, prepared.getUndoState());
        assertEquals(0, storeRequests);
    }

    // Prepare: undoing a pull

    @Test
    void prepare_afterAPull_shouldBeReadyFromThisMachineAlone() throws Exception {
        Set<Dotfile> local = afterPull();
        int fetchesBefore = store.getFetchCount();
        Everything before = everything();

        PreparedUndo prepared = undo.prepare(local);

        assertEquals(UndoState.READY, prepared.getUndoState());
        assertEquals(SyncOperation.PULL, prepared.getUndoRecord().operation());
        assertEquals(dotfiles(), prepared.getBackupDotfiles());
        assertEquals(canonical(dotfiles()), prepared.getBackupText());

        //Undoing it takes gitconfig off this machine and puts the old vimrc back
        SyncDifferences differences = prepared.getDifferences();
        assertEquals(List.of("gitconfig"), differences.getOnlyLocal());
        assertEquals(List.of(), differences.getOnlyRemote());
        assertEquals(List.of("vimrc"), differences.getChanged());

        assertEquals(0, storeRequests, "Undoing a pull shouldn't need the store");
        assertEquals(fetchesBefore, store.getFetchCount());
        assertUnchanged(before, everything());
    }

    @Test
    void prepare_afterAPull_withNoProviderSetAnyMore_shouldStillBeReady() throws Exception {
        Set<Dotfile> local = afterPull();

        UndoOperation noProvider = new UndoOperation(() -> {
            throw new MissingSyncProviderException("Set a sync provider first");
        }, new JsonPersistence(filesPath), new BackupStore(backupDir), syncFile);

        assertEquals(UndoState.READY, noProvider.prepare(local).getUndoState());
    }

    @Test
    void prepare_afterAPullThenALocalChange_shouldBeRefused() throws Exception {
        //A dotfile saved since the pull would be lost
        Set<Dotfile> local = new HashSet<>(afterPull());
        local.add(netrc());
        localHolds(local);
        Everything before = everything();

        PreparedUndo prepared = undo.prepare(local);

        assertEquals(UndoState.LOCAL_CHANGED, prepared.getUndoState());
        assertEquals(List.of("gitconfig", "netrc"), prepared.getDifferences().getOnlyLocal());
        assertUnchanged(before, everything());
    }

    @Test
    void prepare_afterAPullWhoseUndoWasCutShort_shouldOnlyNeedFinishing() throws Exception {
        //The backup was written back to .files, then saving .sync failed, so it still records the pull
        afterPull();
        Set<Dotfile> local = localHolds(dotfiles());

        PreparedUndo prepared = undo.prepare(local);

        assertEquals(UndoState.ALREADY_UNDONE, prepared.getUndoState());
        assertTrue(prepared.getDifferences().isEmpty());
    }

    @Test
    void prepare_afterAFreshMachinesPull_shouldPutBackNoDotfiles() throws Exception {
        //A new machine with nothing saved pulled everything: undoing it leaves it empty again
        store.setRemote(canonical(dotfiles()));
        Set<Dotfile> local = pull(Set.of());

        PreparedUndo prepared = undo.prepare(local);

        assertEquals(UndoState.READY, prepared.getUndoState());
        assertEquals(Set.of(), prepared.getBackupDotfiles());
        assertEquals("[]", prepared.getBackupText());
        assertEquals(List.of("bashrc", "vimrc"), prepared.getDifferences().getOnlyLocal());
    }

    // Prepare: undoing a push

    @Test
    void prepare_afterAPush_shouldBeReadyAndFetchOnce() throws Exception {
        Set<Dotfile> local = afterPush();
        int fetchesBefore = store.getFetchCount();
        Everything before = everything();

        PreparedUndo prepared = undo.prepare(local);

        assertEquals(UndoState.READY, prepared.getUndoState());
        assertEquals(SyncOperation.PUSH, prepared.getUndoRecord().operation());
        assertEquals(dotfiles(), prepared.getBackupDotfiles());
        assertEquals(canonical(dotfiles()), prepared.getBackupText());

        //The remote as it is now against the backup
        assertEquals(List.of("gitconfig"), prepared.getDifferences().getOnlyLocal());
        assertEquals(List.of("vimrc"), prepared.getDifferences().getChanged());

        assertEquals(1, storeRequests);
        assertEquals(fetchesBefore + 1, store.getFetchCount());
        assertUnchanged(before, everything());
    }

    @Test
    void prepare_afterAFirstPush_shouldBeReadyWithNoBackup() throws Exception {
        Set<Dotfile> local = afterFirstPush();

        PreparedUndo prepared = undo.prepare(local);

        assertEquals(UndoState.READY, prepared.getUndoState());
        assertNull(prepared.getUndoRecord().backupHash());
        assertNull(prepared.getBackupDotfiles());
        assertNull(prepared.getBackupText());
        assertEquals(List.of("bashrc", "vimrc"), prepared.getDifferences().getOnlyLocal());
    }

    @Test
    void prepare_afterAPushThenAnotherMachinesPush_shouldBeRefused() throws Exception {
        Set<Dotfile> local = afterPush();
        Set<Dotfile> otherMachines = Set.of(bashrc(), editedVimrc(), gitconfig(), netrc());
        store.setRemote(canonical(otherMachines));
        Everything before = everything();

        PreparedUndo prepared = undo.prepare(local);

        assertEquals(UndoState.REMOTE_CHANGED, prepared.getUndoState());
        assertEquals(List.of("gitconfig", "netrc"), prepared.getDifferences().getOnlyLocal());
        assertUnchanged(before, everything());
    }

    @Test
    void prepare_afterAFirstPushThenAnotherMachinesPush_shouldBeRefused() throws Exception {
        //No backup, so there's nothing for the remote to already match
        Set<Dotfile> local = afterFirstPush();
        store.setRemote(canonical(changed()));

        assertEquals(UndoState.REMOTE_CHANGED, undo.prepare(local).getUndoState());
    }

    @Test
    void prepare_afterAPushWhoseFileWasBinned_shouldBeRefused() throws Exception {
        //Binned by hand on Drive: uploading the backup would bring back a file someone removed
        Set<Dotfile> local = afterPush();
        store.setRemote(null);
        Everything before = everything();

        PreparedUndo prepared = undo.prepare(local);

        assertEquals(UndoState.REMOTE_MISSING, prepared.getUndoState());
        assertEquals(List.of("bashrc", "vimrc"), prepared.getDifferences().getOnlyRemote());
        assertUnchanged(before, everything());
    }

    @Test
    void prepare_afterAFirstPushWhoseUndoWasCutShort_shouldOnlyNeedFinishing() throws Exception {
        //The file was moved to the bin, then saving .sync failed
        Set<Dotfile> local = afterFirstPush();
        store.trash();

        assertEquals(UndoState.ALREADY_UNDONE, undo.prepare(local).getUndoState());
    }

    @Test
    void prepare_afterAPushWhoseUndoWasCutShort_shouldOnlyNeedFinishing() throws Exception {
        //The backup was uploaded, then saving .sync failed
        Set<Dotfile> local = afterPush();
        store.upload(canonical(dotfiles()));

        PreparedUndo prepared = undo.prepare(local);

        assertEquals(UndoState.ALREADY_UNDONE, prepared.getUndoState());
        assertTrue(prepared.getDifferences().isEmpty());
    }

    @Test
    void prepare_afterAPushPutBackFromVersionHistory_shouldOnlyNeedFinishing() throws Exception {
        //Someone restored the old version on Drive by hand, in another layout: the same dotfiles, another tag
        Set<Dotfile> local = afterPush();
        store.setRemote("""
                [ {"key": "vimrc", "fileContents": "set number\\n", "filePath": "~", "filename": ".vimrc"},
                  {"key": "bashrc", "fileContents": "alias ll='ls -l'\\n", "filePath": "~", "filename": ".bashrc"} ]
                """);

        assertEquals(UndoState.ALREADY_UNDONE, undo.prepare(local).getUndoState());
    }

    @Test
    void prepare_afterAPushToAnotherProvider_shouldBeRefusedWithoutFetching() throws Exception {
        //.sync was written with a provider no longer set
        Set<Dotfile> local = afterPush();
        SyncSnapshot snapshot = readSync();
        new SyncSnapshotIO().saveSnapshot(syncFile, new SyncSnapshot("Dropbox", snapshot.hash(), snapshot.undo()));
        int fetchesBefore = store.getFetchCount();
        Everything before = everything();

        PreparedUndo prepared = undo.prepare(local);

        assertEquals(UndoState.OTHER_PROVIDER, prepared.getUndoState());
        assertNull(prepared.getDifferences());
        assertEquals(fetchesBefore, store.getFetchCount());
        assertUnchanged(before, everything());
    }

    @Test
    void prepare_afterAPush_withNoProviderSet_shouldThrow() throws Exception {
        Set<Dotfile> local = afterPush();
        MissingSyncProviderException noProvider = new MissingSyncProviderException("Set a sync provider first");

        UndoOperation withoutProvider = new UndoOperation(() -> {
            throw noProvider;
        }, new JsonPersistence(filesPath), new BackupStore(backupDir), syncFile);

        assertSame(noProvider, assertThrows(SyncException.class, () -> withoutProvider.prepare(local)));
    }

    @Test
    void prepare_afterAPush_whileOffline_shouldThrowTheStoresFailure() throws Exception {
        Set<Dotfile> local = afterPush();
        SyncException offline = new SyncException("Failed to search Google Drive because you are offline");
        store.failFetchWith(offline);
        Everything before = everything();

        assertSame(offline, assertThrows(SyncException.class, () -> undo.prepare(local)));
        assertUnchanged(before, everything());
    }

    @Test
    void prepare_afterAPushOverwrittenWithABrokenFile_shouldThrowWithoutQuotingIt() throws Exception {
        //Edited on a phone, leaving a value without its quotes
        Set<Dotfile> local = afterPush();
        store.setRemote("[{\"key\":\"netrc\",\"fileContents\":" + SECRET
                + ",\"filePath\":\"~\",\"filename\":\".netrc\"}]");

        RemoteUnreadableException e = assertThrows(RemoteUnreadableException.class, () -> undo.prepare(local));

        assertFalse(e.getMessage().contains(SECRET), e.getMessage());
        assertTrue(e.getMessage().endsWith("then undo again"), e.getMessage());
    }

    // Prepare: what undo can't go by

    @Test
    void prepare_withTheBackupDeletedByHand_shouldThrowAndChangeNothing() throws Exception {
        Set<Dotfile> local = afterPull();
        Files.delete(backupDir.resolve(hashOf(dotfiles()) + ".json"));
        Everything before = everything();

        SyncException e = assertThrows(SyncException.class, () -> undo.prepare(local));

        assertEquals("The backup of the last pull is missing, so there's nothing to put back", e.getMessage());
        assertUnchanged(before, everything());
    }

    @Test
    void prepare_withTheBackupEditedByHand_shouldThrowWithoutQuotingIt() throws Exception {
        //A password changed in the backup rather than in .files
        push(Set.of(bashrc(), netrc()));
        push(changed());
        Path backup = backupDir.resolve(hashOf(Set.of(bashrc(), netrc())) + ".json");
        Files.writeString(backup, Files.readString(backup).replace(SECRET, "hunter3"));
        Everything before = everything();

        SyncException e = assertThrows(SyncException.class, () -> undo.prepare(changed()));

        assertEquals("The backup of the last push doesn't match its name, so it was damaged or edited, and nothing "
                + "was undone", e.getMessage());
        assertFalse(e.getMessage().contains("hunter"));
        assertUnchanged(before, everything());
    }

    @Test
    void prepare_withADamagedSyncRecord_shouldThrow() throws Exception {
        afterPull();
        Files.writeString(syncFile, "{\"providerId\":\"GDrive\",\"hash\":");

        SyncException e = assertThrows(SyncException.class, () -> undo.prepare(changed()));

        assertEquals("Couldn't read the sync record because it is damaged, so nothing was undone", e.getMessage());
    }

    @Test
    void prepare_withAnUndoRecordPointingOutsideTheBackups_shouldThrow() throws Exception {
        //A hand edit naming a file beside the backups folder; UndoRecord refuses it, so .sync reads as damaged
        afterPull();
        Files.writeString(syncFile, Files.readString(syncFile)
                .replace("\"backupHash\":\"" + hashOf(dotfiles()) + "\"", "\"backupHash\":\"../.files\""));

        assertThrows(SyncException.class, () -> undo.prepare(changed()));
    }

    @Test
    void prepare_withNullDotfiles_shouldThrowIllegalArgument() {
        assertThrows(IllegalArgumentException.class, () -> undo.prepare(null));
    }

    @Test
    void undoRecord_ofAPull_shouldAlwaysNameItsBackup() throws Exception {
        //What preparing a pull's undo relies on
        afterPull();

        UndoRecord record = readSync().undo();

        assertEquals(hashOf(dotfiles()), record.backupHash());
        assertTrue(Files.exists(backupDir.resolve(record.backupHash() + ".json")));
    }

    // Execute: a push or pull, then an undo, leaves everything as it was before it

    @Test
    void execute_afterAPlainPush_shouldPutTheRemoteBackAsItWas() throws Exception {
        push(dotfiles());
        String remoteBefore = store.getContent();
        push(changed());
        byte[] filesBefore = bytesOf(filesPath);

        assertEquals(UndoResult.RESTORED_REMOTE, undoNow(changed()));

        assertEquals(remoteBefore, store.getContent());
        assertEquals(hashOf(dotfiles()), readSync().hash());
        assertNull(readSync().undo());
        assertEquals(List.of(), backups());
        assertArrayEquals(filesBefore, bytesOf(filesPath), "Undoing a push shouldn't touch this machine");

        assertEquals(SyncState.LOCAL_CHANGED, pushWouldSee(changed()));
        assertEquals(UndoState.NOTHING_TO_UNDO, undo.prepare(changed()).getUndoState(), "Only one level of undo");
    }

    @Test
    void execute_afterAPlainPull_shouldPutThisMachinesDotfilesBack() throws Exception {
        Set<Dotfile> local = afterPull();
        int uploadsBefore = store.getUploads().size();
        String remoteBefore = store.getContent();

        assertEquals(UndoResult.RESTORED_LOCAL, undoNow(local));

        assertEquals(dotfiles(), readFiles());
        assertEquals(hashOf(dotfiles()), readSync().hash());
        assertNull(readSync().undo());
        assertEquals(List.of(), backups());
        assertEquals(remoteBefore, store.getContent(), "Undoing a pull shouldn't touch the remote");
        assertEquals(uploadsBefore, store.getUploads().size());

        assertEquals(SyncState.REMOTE_CHANGED, pullWouldSee(readFiles()));
        assertEquals(UndoState.NOTHING_TO_UNDO, undo.prepare(readFiles()).getUndoState());
    }

    @Test
    void execute_afterAForcedConflictingPush_shouldBeAConflictAgain() throws Exception {
        //Another machine pushed after this one's last sync, and this machine pushed over it with --force
        push(dotfiles());
        Set<Dotfile> otherMachines = Set.of(bashrc(), gitconfig());
        store.setRemote(canonical(otherMachines));
        push(changed());

        assertEquals(UndoResult.RESTORED_REMOTE, undoNow(changed()));

        assertEquals(canonical(otherMachines), store.getContent());
        assertEquals(SyncState.BOTH_CHANGED, pushWouldSee(changed()));
    }

    @Test
    void execute_afterAForcedConflictingPull_shouldBeAConflictAgain() throws Exception {
        //This machine saved netrc after its last sync, and pulled another machine's changes over it with --force
        push(dotfiles());
        store.setRemote(canonical(changed()));
        Set<Dotfile> local = pull(Set.of(bashrc(), netrc()));

        assertEquals(UndoResult.RESTORED_LOCAL, undoNow(local));

        assertEquals(Set.of(bashrc(), netrc()), readFiles());
        assertEquals(SyncState.BOTH_CHANGED, pullWouldSee(readFiles()));
    }

    @Test
    void execute_afterAForcedFirstPushOverAnotherMachinesFile_shouldLeaveNoSyncRecord() throws Exception {
        //No .sync before, so there's nothing to return it to
        store.setRemote(canonical(changed()));
        push(dotfiles());

        assertEquals(UndoResult.RESTORED_REMOTE, undoNow(dotfiles()));

        assertEquals(canonical(changed()), store.getContent());
        assertFalse(Files.exists(syncFile));
        assertEquals(List.of(), backups());
        assertEquals(SyncState.FIRST_SYNC, pushWouldSee(dotfiles()));
    }

    @Test
    void execute_leavingNoSyncRecord_shouldAlsoDeleteALeftoverTemporaryFile() throws Exception {
        //A crash while .sync was being saved once left its temporary file, a full copy of a sync record
        Set<Dotfile> local = afterFirstPush();
        Path leftover = appFolder.resolve(".sync.tmp");
        Files.copy(syncFile, leftover);

        assertEquals(UndoResult.TRASHED_REMOTE, undoNow(local));

        assertFalse(Files.exists(syncFile));
        assertFalse(Files.exists(leftover));
    }

    @Test
    void execute_afterAFreshMachinesPull_shouldLeaveItEmptyAgain() throws Exception {
        store.setRemote(canonical(dotfiles()));
        Set<Dotfile> local = pull(Set.of());

        assertEquals(UndoResult.RESTORED_LOCAL, undoNow(local));

        assertEquals(Set.of(), readFiles());
        assertFalse(Files.exists(syncFile));
        assertEquals(List.of(), backups());
        assertEquals(SyncState.FIRST_SYNC, pullWouldSee(Set.of()));
    }

    @Test
    void execute_afterAFirstPush_shouldMoveItsFileToTheBin() throws Exception {
        Set<Dotfile> local = afterFirstPush();

        assertEquals(UndoResult.TRASHED_REMOTE, undoNow(local));

        assertNull(store.getContent());
        assertEquals(List.of(canonical(dotfiles())), store.getTrashed());
        assertFalse(Files.exists(syncFile));
        assertEquals(SyncState.NO_REMOTE, pushWouldSee(local));
    }

    @Test
    void execute_whenAlreadyUndone_shouldOnlyFinishRecordingIt() throws Exception {
        Set<Dotfile> local = afterPush();
        store.upload(canonical(dotfiles()));
        int uploadsBefore = store.getUploads().size();

        assertEquals(UndoResult.FINISHED, undoNow(local));

        assertEquals(uploadsBefore, store.getUploads().size(), "Nothing needed uploading");
        assertEquals(hashOf(dotfiles()), readSync().hash());
        assertNull(readSync().undo());
        assertEquals(List.of(), backups());
    }

    // Execute: writing nothing

    @Test
    void execute_withNothingToUndo_shouldWriteNothing() throws Exception {
        store.setRemote(canonical(dotfiles()));
        push(dotfiles());
        Everything before = everything();

        assertEquals(UndoResult.NOTHING_TO_UNDO, undoNow(dotfiles()));
        assertUnchanged(before, everything());
    }

    @Test
    void execute_whenRefused_shouldWriteNothingAndKeepTheBackup() throws Exception {
        //Executing a refusal anyway must not overwrite what changed
        Set<Dotfile> local = afterPush();
        store.setRemote(canonical(Set.of(netrc())));
        Everything before = everything();

        PreparedUndo prepared = undo.prepare(local);

        assertEquals(UndoState.REMOTE_CHANGED, prepared.getUndoState());
        assertEquals(UndoResult.REFUSED, undo.execute(prepared));
        assertUnchanged(before, everything());
        assertEquals(List.of(hashOf(dotfiles()) + ".json"), backups());
    }

    @Test
    void execute_withNull_shouldThrowIllegalArgument() {
        assertThrows(IllegalArgumentException.class, () -> undo.execute(null));
    }

    // Execute: failing before anything changed

    @Test
    void execute_whenTheSaveFileCantBeWritten_shouldChangeNothing() throws Exception {
        Set<Dotfile> local = afterPull();
        PreparedUndo prepared = undo.prepare(local);
        Everything before = everything();

        assumeTrue(lockFolder(appFolder));

        try {
            SyncException e = assertThrows(SyncException.class, () -> undo.execute(prepared));

            assertEquals("Couldn't put back the dotfiles this machine had before the pull because access has been "
                    + "denied, so nothing was undone", e.getMessage());
        } finally {
            unlockFolder(appFolder);
        }

        assertUnchanged(before, everything());
    }

    @Test
    void execute_whenTheUploadFails_shouldChangeNothing() throws Exception {
        Set<Dotfile> local = afterPush();
        PreparedUndo prepared = undo.prepare(local);
        SyncException offline = new SyncException("Failed to upload dotfiles to Google Drive because you are offline");
        store.failUploadWith(offline);
        Everything before = everything();

        assertSame(offline, assertThrows(SyncException.class, () -> undo.execute(prepared)));
        assertUnchanged(before, everything());
    }

    @Test
    void execute_whenMovingToTheBinFails_shouldChangeNothing() throws Exception {
        Set<Dotfile> local = afterFirstPush();
        PreparedUndo prepared = undo.prepare(local);
        SyncException offline = new SyncException("Failed to move the save file to the bin because you are offline");
        store.failTrashWith(offline);
        Everything before = everything();

        assertSame(offline, assertThrows(SyncException.class, () -> undo.execute(prepared)));
        assertUnchanged(before, everything());
    }

    // Execute: cut short after putting the backup back, then finished by undoing again

    @Test
    void execute_whenSyncRecordFailsAfterAPullsUndo_shouldBeFinishedByUndoingAgain() throws Exception {
        Set<Dotfile> local = afterPull();
        JsonPersistence files = new JsonPersistence(filesPath);

        boolean canLock = lockFolder(appFolder);
        unlockFolder(appFolder);
        assumeTrue(canLock, "Can't make a folder read-only here");

        //Saves .files, then locks the folder so .sync can't be written next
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

        UndoOperation lockingUndo = new UndoOperation(() -> store, thenLock, new BackupStore(backupDir), syncFile);
        PreparedUndo prepared = lockingUndo.prepare(local);

        try {
            SyncRecordNotSavedException e = assertThrows(SyncRecordNotSavedException.class,
                    () -> lockingUndo.execute(prepared));


            assertEquals("The dotfiles this machine had before the pull were put back, but the sync record couldn't "
                    + "be saved because access has been denied. Run undo again to finish", e.getMessage());
        } finally {
            unlockFolder(appFolder);
        }

        assertEquals(dotfiles(), readFiles());
        assertEquals(SyncOperation.PULL, readSync().undo().operation(), "The old record should still be there");
        assertEquals(List.of(hashOf(dotfiles()) + ".json"), backups(), "The backup should be kept");

        assertEquals(UndoState.ALREADY_UNDONE, undo.prepare(readFiles()).getUndoState());
        assertEquals(UndoResult.FINISHED, undoNow(readFiles()));

        assertEquals(hashOf(dotfiles()), readSync().hash());
        assertNull(readSync().undo());
        assertEquals(List.of(), backups());
    }

    @Test
    void execute_whenSyncRecordFailsAfterAPushsUndo_shouldBeFinishedByUndoingAgain() throws Exception {
        Set<Dotfile> local = afterPush();
        PreparedUndo prepared = undo.prepare(local);

        assumeTrue(lockFolder(appFolder));

        try {
            SyncRecordNotSavedException e = assertThrows(SyncRecordNotSavedException.class,
                    () -> undo.execute(prepared));

            assertEquals("The save file the remote had before the push was put back, but the sync record couldn't be "
                    + "saved because access has been denied. Run undo again to finish", e.getMessage());
        } finally {
            unlockFolder(appFolder);
        }

        assertEquals(canonical(dotfiles()), store.getContent());
        assertEquals(SyncOperation.PUSH, readSync().undo().operation());
        assertEquals(List.of(hashOf(dotfiles()) + ".json"), backups());

        assertEquals(UndoResult.FINISHED, undoNow(local));

        assertEquals(hashOf(dotfiles()), readSync().hash());
        assertEquals(List.of(), backups());
        assertEquals(SyncState.LOCAL_CHANGED, pushWouldSee(local));
    }

    @Test
    void execute_whenSyncRecordCantBeDeletedAfterAFirstPushsUndo_shouldBeFinishedByUndoingAgain() throws Exception {
        Set<Dotfile> local = afterFirstPush();
        PreparedUndo prepared = undo.prepare(local);

        assumeTrue(lockFolder(appFolder));

        try {
            SyncRecordNotSavedException e = assertThrows(SyncRecordNotSavedException.class,
                    () -> undo.execute(prepared));

            assertEquals("The save file the push created was moved to the bin, but the sync record couldn't be saved "
                    + "because access has been denied. Run undo again to finish", e.getMessage());
        } finally {
            unlockFolder(appFolder);
        }

        assertNull(store.getContent());
        assertTrue(Files.exists(syncFile));

        assertEquals(UndoResult.FINISHED, undoNow(local));

        assertFalse(Files.exists(syncFile));
        assertEquals(List.of(canonical(dotfiles())), store.getTrashed(), "Nothing more should be binned");
    }

    @Test
    void execute_whenTheBackupCantBeDeleted_shouldStillUndoAndOnlyLeaveIt() throws Exception {
        //Deleting the backup is only cleanup, once .sync no longer names it
        Set<Dotfile> local = afterPush();
        PreparedUndo prepared = undo.prepare(local);

        assumeTrue(lockFolder(backupDir));

        UndoResult result;

        try {
            result = undo.execute(prepared);
        } finally {
            unlockFolder(backupDir);
        }

        assertEquals(UndoResult.RESTORED_REMOTE, result);
        assertNull(readSync().undo());
        assertEquals(List.of(hashOf(dotfiles()) + ".json"), backups());
    }
}
