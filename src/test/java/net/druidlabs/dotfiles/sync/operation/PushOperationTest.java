package net.druidlabs.dotfiles.sync.operation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import net.druidlabs.dotfiles.Dotfile;
import net.druidlabs.dotfiles.backup.BackupStore;
import net.druidlabs.dotfiles.backup.SyncOperation;
import net.druidlabs.dotfiles.backup.UndoRecord;
import net.druidlabs.dotfiles.exceptions.DuplicateKeysException;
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
 * Checks pushing against {@link InMemoryRemoteStore} and a temporary app folder. Preparing: every state the comparison
 * can reach from what's really on the remote and in {@code .sync}, and that it never writes anything. Executing: what
 * each state uploads, what {@code .sync} holds afterwards and which backups are left, including when a step fails
 * partway.
 */
class PushOperationTest {

    private static final String SECRET = "hunter2";

    @TempDir
    Path appFolder;

    /**
     * The time every push in these tests happens at.
     */
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-09T10:00:00Z"), ZoneOffset.UTC);

    private Path syncFile;

    private Path backupDir;

    private final InMemoryRemoteStore store = new InMemoryRemoteStore();

    private PushOperation push;

    @BeforeEach
    void setUp() {
        syncFile = appFolder.resolve(".sync");
        backupDir = appFolder.resolve("backups");

        push = new PushOperation(store, new BackupStore(backupDir), syncFile, CLOCK);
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

    /**
     * Puts the given dotfiles on the remote as a push would, in canonical form.
     */
    private void remoteHolds(Set<Dotfile> dotfiles) throws JsonProcessingException {
        store.setRemote(JsonHandler.canonicalSerialiseToJsonString(dotfiles));
    }

    /**
     * Writes a {@code .sync} recording that the given dotfiles were last synced with Google Drive.
     */
    private void lastSynced(Set<Dotfile> dotfiles) throws IOException {
        SyncSnapshot snapshot = new SyncSnapshot(SyncProvider.GOOGLE_DRIVE.getId(), HashHandler.hashDotfiles(dotfiles),
                null);

        new SyncSnapshotIO().saveSnapshot(syncFile, snapshot);
    }

    /**
     * Checks that preparing wrote nothing: no upload, no backup, and {@code .sync} as it was.
     */
    private void assertNothingWritten(byte[] syncBefore) throws IOException {
        assertEquals(List.of(), store.getUploads());
        assertFalse(Files.exists(backupDir));

        if (syncBefore == null) {
            assertFalse(Files.exists(syncFile));
        } else {
            assertEquals(new String(syncBefore), Files.readString(syncFile));
        }
    }

    private byte[] syncBytes() throws IOException {
        return Files.exists(syncFile) ? Files.readAllBytes(syncFile) : null;
    }

    @Test
    void prepare_onANewRemote_shouldBeNoRemoteWithNothingToBackUp() throws Exception {
        PreparedPush prepared = push.prepare(dotfiles());

        assertEquals(SyncState.NO_REMOTE, prepared.getSyncState());
        assertNull(prepared.getRemoteDotfiles());
        assertNull(prepared.getSnapshot());
        assertEquals(List.of("bashrc", "vimrc"), prepared.getDifferences().getOnlyLocal());
        assertEquals(List.of(), prepared.getWarnings());
        assertEquals(1, store.getFetchCount());
        assertNothingWritten(null);
    }

    @Test
    void prepare_withAHandWrittenRemoteOfTheSameDotfiles_shouldBeAnUnrecordedMatch() throws Exception {
        //The first upload to Drive was done by hand, so the file isn't in canonical form
        store.setRemote(HAND_WRITTEN_REMOTE);

        PreparedPush prepared = push.prepare(dotfiles());

        assertEquals(SyncState.UNRECORDED_MATCH, prepared.getSyncState());
        assertTrue(prepared.getDifferences().isEmpty());
        assertNothingWritten(null);
    }

    @Test
    void prepare_rightAfterAPush_shouldBeInSync() throws Exception {
        remoteHolds(dotfiles());
        lastSynced(dotfiles());
        byte[] syncBefore = syncBytes();

        PreparedPush prepared = push.prepare(dotfiles());

        assertEquals(SyncState.IN_SYNC, prepared.getSyncState());
        assertEquals(HashHandler.hashDotfiles(dotfiles()), prepared.getSnapshot().hash());
        assertNothingWritten(syncBefore);
    }

    @Test
    void prepare_afterTheRemoteWasOnlyReformatted_shouldStillBeInSync() throws Exception {
        //Opened and saved in a phone editor that indents JSON, nothing changed
        lastSynced(dotfiles());
        store.setRemote(HAND_WRITTEN_REMOTE);

        assertEquals(SyncState.IN_SYNC, push.prepare(dotfiles()).getSyncState());
    }

    @Test
    void prepare_afterAnEditOnThisMachine_shouldBeLocalChanged() throws Exception {
        remoteHolds(dotfiles());
        lastSynced(dotfiles());

        PreparedPush prepared = push.prepare(Set.of(bashrc(), editedVimrc(), gitconfig()));

        assertEquals(SyncState.LOCAL_CHANGED, prepared.getSyncState());
        assertEquals(List.of("gitconfig"), prepared.getDifferences().getOnlyLocal());
        assertEquals(List.of("vimrc"), prepared.getDifferences().getChanged());
        assertEquals(dotfiles(), prepared.getRemoteDotfiles());
    }

    @Test
    void prepare_afterAnotherMachinePushed_shouldBeRemoteChanged() throws Exception {
        remoteHolds(Set.of(bashrc(), editedVimrc()));
        lastSynced(dotfiles());

        PreparedPush prepared = push.prepare(dotfiles());

        assertEquals(SyncState.REMOTE_CHANGED, prepared.getSyncState());
        assertEquals(List.of("vimrc"), prepared.getDifferences().getChanged());
        assertNothingWritten(syncBytes());
    }

    @Test
    void prepare_withBothSidesChangedSinceTheLastSync_shouldBeBothChanged() throws Exception {
        remoteHolds(Set.of(bashrc(), editedVimrc()));
        lastSynced(dotfiles());

        PreparedPush prepared = push.prepare(Set.of(bashrc(), vimrc(), gitconfig()));

        assertEquals(SyncState.BOTH_CHANGED, prepared.getSyncState());
        assertEquals(List.of("gitconfig"), prepared.getDifferences().getOnlyLocal());
        assertEquals(List.of("vimrc"), prepared.getDifferences().getChanged());
    }

    @Test
    void prepare_fromAFreshInstallOntoAnExistingRemote_shouldBeFirstSync() throws Exception {
        //A new machine with no dotfiles yet must not quietly replace the remote with nothing
        remoteHolds(dotfiles());

        PreparedPush prepared = push.prepare(Set.of());

        assertEquals(SyncState.FIRST_SYNC, prepared.getSyncState());
        assertEquals(List.of("bashrc", "vimrc"), prepared.getDifferences().getOnlyRemote());
        assertNothingWritten(null);
    }

    @Test
    void prepare_withARemoteHoldingNoDotfiles_shouldKeepItAsSomethingToBackUp() throws Exception {
        //Another machine removed every dotfile and pushed
        store.setRemote("[]");
        lastSynced(dotfiles());

        PreparedPush prepared = push.prepare(dotfiles());

        assertEquals(SyncState.REMOTE_CHANGED, prepared.getSyncState());
        assertEquals(Set.of(), prepared.getRemoteDotfiles());
    }

    @Test
    void prepare_withASnapshotFromAnotherProvider_shouldTreatItAsNone() throws Exception {
        //Last synced with a provider since switched away from; its hash says nothing about this remote
        remoteHolds(dotfiles());
        SyncSnapshot otherProvider = new SyncSnapshot("Folder", HashHandler.hashDotfiles(dotfiles()), null);
        new SyncSnapshotIO().saveSnapshot(syncFile, otherProvider);

        PreparedPush prepared = push.prepare(Set.of(bashrc(), editedVimrc()));

        //Counted, it would be LOCAL_CHANGED and upload without --force
        assertEquals(SyncState.FIRST_SYNC, prepared.getSyncState());
        assertNull(prepared.getSnapshot());
        assertEquals(List.of(), prepared.getWarnings());
    }

    @Test
    void prepare_shouldKeepTheSnapshotsUndoRecordForExecute() throws Exception {
        remoteHolds(dotfiles());
        UndoRecord undo = new UndoRecord(SyncOperation.PUSH, Instant.parse("2026-12-01T09:00:00Z"), null,
                HashHandler.hashDotfiles(Set.of(bashrc())), InMemoryRemoteStore.tagFor("[]"));
        new SyncSnapshotIO().saveSnapshot(syncFile,
                new SyncSnapshot(SyncProvider.GOOGLE_DRIVE.getId(), HashHandler.hashDotfiles(dotfiles()), undo));

        assertEquals(undo, push.prepare(dotfiles()).getSnapshot().undo());
    }

    @Test
    void prepare_withADamagedSyncRecord_shouldWarnAndTreatItAsAFirstSync() throws Exception {
        //Cut off by a crash in a build before atomic saves
        remoteHolds(Set.of(bashrc(), editedVimrc()));
        Files.writeString(syncFile, "{\"providerId\":\"GDrive\",\"ha");
        byte[] syncBefore = syncBytes();

        PreparedPush prepared = push.prepare(dotfiles());

        assertEquals(SyncState.FIRST_SYNC, prepared.getSyncState());
        assertNull(prepared.getSnapshot());
        assertEquals(List.of("Couldn't read the sync record because it is damaged, so this push is treated as a first "
                + "sync"), prepared.getWarnings());
        assertNothingWritten(syncBefore);
    }

    @Test
    void prepare_withASyncRecordHoldingOnlyNull_shouldWarnAndTreatItAsAFirstSync() throws Exception {
        remoteHolds(Set.of(bashrc(), editedVimrc()));
        Files.writeString(syncFile, "null");
        byte[] syncBefore = syncBytes();

        PreparedPush prepared = push.prepare(dotfiles());

        assertEquals(SyncState.FIRST_SYNC, prepared.getSyncState());
        assertEquals(List.of("Couldn't read the sync record because it is damaged, so this push is treated as a first "
                + "sync"), prepared.getWarnings());
        assertNothingWritten(syncBefore);
    }

    @Test
    void prepare_withASyncRecordThatCantBeOpened_shouldWarnWithTheReason() throws Exception {
        assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));

        remoteHolds(dotfiles());
        lastSynced(dotfiles());
        Files.setPosixFilePermissions(syncFile, PosixFilePermissions.fromString("---------"));

        try {
            assumeTrue(!Files.isReadable(syncFile), "Running with permissions that ignore the file's mode");

            PreparedPush prepared = push.prepare(dotfiles());

            assertEquals(SyncState.UNRECORDED_MATCH, prepared.getSyncState());
            assertEquals(List.of("Couldn't read the sync record because access has been denied, so this push is "
                    + "treated as a first sync"), prepared.getWarnings());
        } finally {
            Files.setPosixFilePermissions(syncFile, PosixFilePermissions.fromString("rw-------"));
        }
    }

    @Test
    void prepare_withABrokenRemote_shouldFailWithoutShowingItsContents() throws Exception {
        //Edited on a phone and cut off, with a saved .netrc in it
        store.setRemote("[{\"key\":\"netrc\",\"fileContents\":\"machine example.com password " + SECRET + "\"");

        RemoteUnreadableException e = assertThrows(RemoteUnreadableException.class,
                () -> push.prepare(dotfiles()));

        assertEquals("Failed to read the dotfiles on Google Drive. Check near line 1, column 70. Fix or delete the "
                + "save file on Google Drive, then push again", e.getMessage());
        assertFalse(e.getMessage().contains(SECRET));

        //The cause goes into events.log with the command's message
        assertInstanceOf(JsonProcessingException.class, e.getCause());
        assertFalse(e.getCause().getMessage().contains(SECRET));
        assertNothingWritten(null);
    }

    /**
     * A save file on the remote that holds only {@code null}, which made push, pull and {@code status --fetch} crash
     * with "Unexpected error occurred" rather than say the remote needs fixing.
     */
    @Test
    void prepare_withARemoteHoldingOnlyNull_shouldFailAsUnreadable() throws Exception {
        store.setRemote("null");

        RemoteUnreadableException e = assertThrows(RemoteUnreadableException.class,
                () -> push.prepare(dotfiles()));

        assertEquals("Failed to read the dotfiles on Google Drive. It holds null rather than a list of dotfiles. Fix "
                + "or delete the save file on Google Drive, then push again", e.getMessage());
        assertNothingWritten(null);
    }

    @Test
    void prepare_withARemoteThatIsntAList_shouldFailAsUnreadable() {
        store.setRemote("{\"key\":\"vimrc\",\"fileContents\":\"set number\",\"filePath\":\"~\",\"filename\":\".vimrc\"}");

        assertThrows(RemoteUnreadableException.class, () -> push.prepare(dotfiles()));
    }

    @Test
    void prepare_withADuplicateKeyOnTheRemote_shouldNameTheKey() throws Exception {
        //An entry copied in a hand edit, with its case changed
        store.setRemote("[{\"key\":\"vimrc\",\"fileContents\":\"set number\",\"filePath\":\"~\",\"filename\":\".vimrc\"},"
                + "{\"key\":\"Vimrc\",\"fileContents\":\"" + SECRET + "\",\"filePath\":\"~\",\"filename\":\".vimrc\"}]");

        RemoteUnreadableException e = assertThrows(RemoteUnreadableException.class,
                () -> push.prepare(dotfiles()));

        assertEquals("Failed to read the dotfiles on Google Drive. Duplicate key: vimrc. Fix or delete the save file "
                + "on Google Drive, then push again", e.getMessage());
        assertInstanceOf(DuplicateKeysException.class, e.getCause());
        assertNothingWritten(null);
    }

    @Test
    void prepare_whenTheFetchFails_shouldPassTheFailureOnUnchanged() throws Exception {
        remoteHolds(dotfiles());
        lastSynced(dotfiles());
        byte[] syncBefore = syncBytes();

        SyncAuthenticationException expired = new SyncAuthenticationException("Your login has expired");
        store.failFetchWith(expired);

        assertSame(expired, assertThrows(SyncException.class, () -> push.prepare(dotfiles())));
        assertNothingWritten(syncBefore);
    }

    @Test
    void prepare_shouldUploadExactlyWhatItHashes() throws Exception {
        //Iterated in reverse key order, so a serialisation that doesn't sort gives other text
        Set<Dotfile> reverseOrder = new LinkedHashSet<>(List.of(vimrc(), bashrc()));

        PreparedPush prepared = push.prepare(reverseOrder);

        assertEquals(JsonHandler.canonicalSerialiseToJsonString(dotfiles()), prepared.getLocalDotfilesCanonical());
        assertEquals(HashHandler.hash(prepared.getLocalDotfilesCanonical()), prepared.getLocalDotfilesHash());
        assertEquals(HashHandler.hashDotfiles(dotfiles()), prepared.getLocalDotfilesHash());
    }

    @Test
    void prepare_shouldGiveResultsThatCantBeChanged() throws Exception {
        store.setRemote(HAND_WRITTEN_REMOTE);
        Files.writeString(syncFile, "not json");

        PreparedPush prepared = push.prepare(dotfiles());

        assertThrows(UnsupportedOperationException.class, () -> prepared.getRemoteDotfiles().clear());
        assertThrows(UnsupportedOperationException.class, () -> prepared.getWarnings().clear());
    }

    @Test
    void prepare_withNullDotfiles_shouldThrowBeforeFetching() {
        //noinspection DataFlowIssue
        assertThrows(IllegalArgumentException.class, () -> push.prepare(null));
        assertEquals(0, store.getFetchCount());
    }

    /**
     * When the earlier push in these tests happened.
     */
    private static final Instant EARLIER = Instant.parse("2026-12-01T09:00:00Z");

    private static String hashOf(Set<Dotfile> dotfiles) throws JsonProcessingException {
        return HashHandler.hashDotfiles(dotfiles);
    }

    private static String canonical(Set<Dotfile> dotfiles) throws JsonProcessingException {
        return JsonHandler.canonicalSerialiseToJsonString(dotfiles);
    }

    /**
     * The file a backup of the given dotfiles is kept in.
     */
    private static String backupName(Set<Dotfile> dotfiles) throws JsonProcessingException {
        return hashOf(dotfiles) + ".json";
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

    private SyncSnapshot readSync() throws IOException {
        return new SyncSnapshotIO().readSnapshot(syncFile).orElseThrow();
    }

    /**
     * Leaves {@code .sync} and the backups folder as an earlier push of {@code pushed} over {@code replaced} would: the
     * record names the backup, and the backup is there.
     */
    private void earlierPush(Set<Dotfile> pushed, Set<Dotfile> replaced) throws IOException {
        String backupHash = new BackupStore(backupDir).save(replaced);

        UndoRecord undo = new UndoRecord(SyncOperation.PUSH, EARLIER, null, backupHash,
                InMemoryRemoteStore.tagFor(canonical(pushed)));

        new SyncSnapshotIO().saveSnapshot(syncFile,
                new SyncSnapshot(SyncProvider.GOOGLE_DRIVE.getId(), hashOf(pushed), undo));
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

    @Test
    void execute_firstPushToANewRemote_shouldUploadAndRecordItWithNoBackup() throws Exception {
        PushResult result = push.execute(push.prepare(dotfiles()));

        assertEquals(PushResult.UPLOADED, result);
        assertEquals(List.of(canonical(dotfiles())), store.getUploads());

        //Nothing was replaced, so undoing it bins the remote file
        UndoRecord undo = new UndoRecord(SyncOperation.PUSH, CLOCK.instant(), null, null,
                InMemoryRemoteStore.tagFor(canonical(dotfiles())));
        assertEquals(new SyncSnapshot(SyncProvider.GOOGLE_DRIVE.getId(), hashOf(dotfiles()), undo), readSync());
        assertEquals(List.of(), backups());
        assertEquals(1, store.getFetchCount());
    }

    @Test
    void execute_afterAnEditOnThisMachine_shouldBackUpTheRemoteAndDropTheOlderBackup() throws Exception {
        earlierPush(dotfiles(), Set.of(bashrc()));
        remoteHolds(dotfiles());
        Set<Dotfile> local = Set.of(bashrc(), editedVimrc(), gitconfig());

        PushResult result = push.execute(push.prepare(local));

        assertEquals(PushResult.UPLOADED, result);
        assertEquals(List.of(canonical(local)), store.getUploads());

        SyncSnapshot sync = readSync();
        assertEquals(hashOf(local), sync.hash());
        assertEquals(new UndoRecord(SyncOperation.PUSH, CLOCK.instant(), hashOf(dotfiles()), hashOf(dotfiles()),
                InMemoryRemoteStore.tagFor(canonical(local))), sync.undo());

        //Only the newest push can be undone, so the backup the old record named goes
        assertEquals(List.of(backupName(dotfiles())), backups());
        assertEquals(canonical(dotfiles()), Files.readString(backupDir.resolve(backupName(dotfiles()))));
    }

    @Test
    void execute_overAConflictTheUserChoseToOverwrite_shouldKeepTheOtherMachinesWorkInTheBackup() throws Exception {
        //Another machine pushed an edited vimrc, and this one added gitconfig without pulling first
        earlierPush(dotfiles(), Set.of(bashrc()));
        Set<Dotfile> otherMachine = Set.of(bashrc(), editedVimrc());
        remoteHolds(otherMachine);
        Set<Dotfile> local = Set.of(bashrc(), vimrc(), gitconfig());

        PreparedPush prepared = push.prepare(local);
        assertEquals(SyncState.BOTH_CHANGED, prepared.getSyncState());

        assertEquals(PushResult.UPLOADED, push.execute(prepared));

        //Undo puts back the last sync's hash, which isn't what the remote held this time
        UndoRecord undo = readSync().undo();
        assertEquals(hashOf(dotfiles()), undo.previousSyncHash());
        assertEquals(hashOf(otherMachine), undo.backupHash());
        assertNotEquals(undo.previousSyncHash(), undo.backupHash());

        assertEquals(List.of(backupName(otherMachine)), backups());
        assertEquals(otherMachine, JsonHandler.deserialiseToSet(
                Files.readString(backupDir.resolve(backupName(otherMachine)))));
    }

    @Test
    void execute_forcedFromAFreshInstall_shouldKeepTheRemoteInABackup() throws Exception {
        //A new machine with no dotfiles pushed with --force: the worst mistake push allows, so it must be undoable
        remoteHolds(dotfiles());

        PreparedPush prepared = push.prepare(Set.of());
        assertEquals(SyncState.FIRST_SYNC, prepared.getSyncState());

        assertEquals(PushResult.UPLOADED, push.execute(prepared));

        assertEquals(List.of("[]"), store.getUploads());
        UndoRecord undo = readSync().undo();
        assertNull(undo.previousSyncHash());
        assertEquals(hashOf(dotfiles()), undo.backupHash());
        assertEquals(List.of(backupName(dotfiles())), backups());
    }

    @Test
    void execute_overARemoteHoldingNoDotfiles_shouldStillBackItUp() throws Exception {
        //Another machine removed every dotfile and pushed. Recording no backup would make undo bin the remote file
        //instead of putting the empty list back
        store.setRemote("[]");
        lastSynced(dotfiles());

        push.execute(push.prepare(dotfiles()));

        assertEquals(hashOf(Set.of()), readSync().undo().backupHash());
        assertEquals(List.of(backupName(Set.of())), backups());
    }

    @Test
    void execute_whenInSync_shouldWriteNothing() throws Exception {
        earlierPush(dotfiles(), Set.of(bashrc()));
        remoteHolds(dotfiles());
        byte[] syncBefore = syncBytes();

        assertEquals(PushResult.ALREADY_IN_SYNC, push.execute(push.prepare(dotfiles())));

        assertEquals(List.of(), store.getUploads());
        assertEquals(new String(syncBefore), Files.readString(syncFile));
        assertEquals(List.of(backupName(Set.of(bashrc()))), backups());
    }

    @Test
    void execute_afterAFirstUploadByHand_shouldOnlyRecordIt() throws Exception {
        store.setRemote(HAND_WRITTEN_REMOTE);

        assertEquals(PushResult.RECORDED, push.execute(push.prepare(dotfiles())));

        //Uploading would only rewrite the remote in canonical form, and back up a copy of the same dotfiles
        assertEquals(List.of(), store.getUploads());
        assertEquals(HAND_WRITTEN_REMOTE, store.getContent());
        assertEquals(new SyncSnapshot(SyncProvider.GOOGLE_DRIVE.getId(), hashOf(dotfiles()), null), readSync());
        assertEquals(List.of(), backups());
    }

    @Test
    void execute_afterTheSameEditOnBothMachines_shouldRecordItAndDropTheOldBackup() throws Exception {
        //The same vimrc change was made here and pushed from another machine
        earlierPush(dotfiles(), Set.of(bashrc()));
        Set<Dotfile> edited = Set.of(bashrc(), editedVimrc());
        remoteHolds(edited);

        PreparedPush prepared = push.prepare(edited);
        assertEquals(SyncState.UNRECORDED_MATCH, prepared.getSyncState());

        assertEquals(PushResult.RECORDED, push.execute(prepared));

        assertEquals(new SyncSnapshot(SyncProvider.GOOGLE_DRIVE.getId(), hashOf(edited), null), readSync());
        assertEquals(List.of(), backups());
    }

    @Test
    void execute_recordingAMatchAfterADamagedRecord_shouldLeaveTheBackupsAlone() throws Exception {
        //Nothing is known about a backup a damaged .sync may have named, so it can't be called unused
        new BackupStore(backupDir).save(Set.of(bashrc()));
        Files.writeString(syncFile, "{\"providerId\":\"GDrive\",\"ha");
        remoteHolds(dotfiles());

        assertEquals(PushResult.RECORDED, push.execute(push.prepare(dotfiles())));

        assertEquals(List.of(backupName(Set.of(bashrc()))), backups());
    }

    @Test
    void execute_afterTheRemoteWasPutBackToWhatTheLastPushReplaced_shouldKeepTheBackupBothRecordsName()
            throws Exception {
        //Drive's version history was used to restore the file the last push replaced, and this machine overwrites it
        //again: the new backup is the same file as the old one
        Set<Dotfile> restored = Set.of(bashrc());
        earlierPush(dotfiles(), restored);
        remoteHolds(restored);

        PreparedPush prepared = push.prepare(dotfiles());
        assertEquals(SyncState.REMOTE_CHANGED, prepared.getSyncState());

        push.execute(prepared);

        assertEquals(hashOf(restored), readSync().undo().backupHash());
        assertEquals(List.of(backupName(restored)), backups());
    }

    @Test
    void execute_whenTheUploadFails_shouldChangeNothingAndLeaveNoNewBackup() throws Exception {
        earlierPush(dotfiles(), Set.of(bashrc()));
        remoteHolds(dotfiles());
        byte[] syncBefore = syncBytes();
        PreparedPush prepared = push.prepare(Set.of(bashrc(), editedVimrc()));

        SyncException offline = new SyncException("Failed to upload the save file to Google Drive, check your "
                + "internet connection");
        store.failUploadWith(offline);

        assertSame(offline, assertThrows(SyncException.class, () -> push.execute(prepared)));

        assertEquals(canonical(dotfiles()), store.getContent());
        assertEquals(new String(syncBefore), Files.readString(syncFile));
        assertEquals(List.of(backupName(Set.of(bashrc()))), backups());
    }

    @Test
    void execute_whenTheUploadFailsAfterBackingUpTheFileTheRecordNames_shouldKeepIt() throws Exception {
        Set<Dotfile> restored = Set.of(bashrc());
        earlierPush(dotfiles(), restored);
        remoteHolds(restored);
        PreparedPush prepared = push.prepare(dotfiles());

        store.failUploadWith(new SyncAuthenticationException("Your login has expired"));

        assertThrows(SyncAuthenticationException.class, () -> push.execute(prepared));

        //The old record still names it, and it's still the only copy of what the last push replaced
        assertEquals(hashOf(restored), readSync().undo().backupHash());
        assertEquals(List.of(backupName(restored)), backups());
    }

    @Test
    void execute_whenTheBackupCantBeWritten_shouldUploadNothing() throws Exception {
        remoteHolds(dotfiles());
        lastSynced(dotfiles());
        byte[] syncBefore = syncBytes();
        PreparedPush prepared = push.prepare(Set.of(bashrc(), editedVimrc()));
        Files.createDirectories(backupDir);

        try {
            assumeTrue(lockFolder(backupDir), "Can't make a folder read-only here");

            SyncException e = assertThrows(SyncException.class, () -> push.execute(prepared));

            //A plain SyncException: the command has nothing more to say than its message
            assertEquals(SyncException.class, e.getClass());
            assertEquals("Couldn't back up the dotfiles on Google Drive because access has been denied, so nothing "
                    + "was pushed", e.getMessage());
            assertInstanceOf(IOException.class, e.getCause());
        } finally {
            unlockFolder(backupDir);
        }

        assertEquals(List.of(), store.getUploads());
        assertEquals(new String(syncBefore), Files.readString(syncFile));
        assertEquals(List.of(), backups());
    }

    @Test
    void execute_whenTheRecordCantBeSavedAfterUploading_shouldSaySoAndRecordItOnTheNextPush() throws Exception {
        earlierPush(dotfiles(), Set.of(bashrc()));
        remoteHolds(dotfiles());
        byte[] syncBefore = syncBytes();
        Set<Dotfile> local = Set.of(bashrc(), editedVimrc());
        PreparedPush prepared = push.prepare(local);

        try {
            assumeTrue(lockFolder(appFolder), "Can't make a folder read-only here");

            SyncRecordNotSavedException e = assertThrows(SyncRecordNotSavedException.class,
                    () -> push.execute(prepared));

            assertEquals("The dotfiles were uploaded to Google Drive, but the sync record couldn't be saved because "
                    + "access has been denied. Push again before changing any dotfiles to record it", e.getMessage());
        } finally {
            unlockFolder(appFolder);
        }

        assertEquals(List.of(canonical(local)), store.getUploads());
        assertEquals(new String(syncBefore), Files.readString(syncFile));

        //The old record still names its backup, and the new one is the only copy of what the upload replaced
        assertEquals(List.of(backupName(Set.of(bashrc())), backupName(dotfiles())).stream().sorted().toList(),
                backups());

        //As the message says, pushing again records it without uploading
        assertEquals(PushResult.RECORDED, push.execute(push.prepare(local)));
        assertEquals(hashOf(local), readSync().hash());
        assertEquals(1, store.getUploads().size());
    }

    @Test
    void execute_whenAMatchCantBeRecorded_shouldKeepTheOldRecordAndItsBackup() throws Exception {
        earlierPush(dotfiles(), Set.of(bashrc()));
        Set<Dotfile> edited = Set.of(bashrc(), editedVimrc());
        remoteHolds(edited);
        byte[] syncBefore = syncBytes();
        PreparedPush prepared = push.prepare(edited);

        try {
            assumeTrue(lockFolder(appFolder), "Can't make a folder read-only here");

            SyncRecordNotSavedException e = assertThrows(SyncRecordNotSavedException.class,
                    () -> push.execute(prepared));

            assertEquals("Nothing needed uploading, but the sync record couldn't be saved because access has been "
                    + "denied", e.getMessage());
        } finally {
            unlockFolder(appFolder);
        }

        assertEquals(List.of(), store.getUploads());
        assertEquals(new String(syncBefore), Files.readString(syncFile));
        assertEquals(List.of(backupName(Set.of(bashrc()))), backups());
    }

    @Test
    void execute_whenAnOldBackupCantBeDeleted_shouldStillSucceed() throws Exception {
        //A leftover backup is only clutter, so it mustn't fail a push that otherwise worked
        earlierPush(dotfiles(), Set.of(bashrc()));
        Set<Dotfile> edited = Set.of(bashrc(), editedVimrc());
        remoteHolds(edited);
        PreparedPush prepared = push.prepare(edited);

        PushResult result;

        try {
            assumeTrue(lockFolder(backupDir), "Can't make a folder read-only here");

            result = push.execute(prepared);
        } finally {
            unlockFolder(backupDir);
        }

        assertEquals(PushResult.RECORDED, result);
        assertNull(readSync().undo());
        assertEquals(List.of(backupName(Set.of(bashrc()))), backups());
    }

    @Test
    void execute_afterAnotherPushSincePreparing_shouldBackUpWhatPrepareFetched() throws Exception {
        //The accepted race: the remote isn't fetched again, so the push made in between is overwritten unbacked
        remoteHolds(dotfiles());
        lastSynced(dotfiles());
        PreparedPush prepared = push.prepare(Set.of(bashrc(), editedVimrc()));

        store.setRemote(canonical(Set.of(bashrc(), gitconfig())));

        push.execute(prepared);

        assertEquals(1, store.getFetchCount());
        assertEquals(List.of(backupName(dotfiles())), backups());
        assertEquals(canonical(Set.of(bashrc(), editedVimrc())), store.getContent());
    }

    @Test
    void execute_withNull_shouldThrowAndWriteNothing() {
        //noinspection DataFlowIssue
        assertThrows(IllegalArgumentException.class, () -> push.execute(null));

        assertEquals(List.of(), store.getUploads());
        assertFalse(Files.exists(syncFile));
    }
}
