package io.druidlabs.dotfiles.sync.operation;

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
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import io.druidlabs.dotfiles.Dotfile;
import io.druidlabs.dotfiles.backup.BackupStore;
import io.druidlabs.dotfiles.backup.SyncOperation;
import io.druidlabs.dotfiles.backup.UndoRecord;
import io.druidlabs.dotfiles.exceptions.DuplicateKeysException;
import io.druidlabs.dotfiles.persistence.SyncSnapshotIO;
import io.druidlabs.dotfiles.sync.InMemoryRemoteStore;
import io.druidlabs.dotfiles.sync.SyncProvider;
import io.druidlabs.dotfiles.sync.exceptions.RemoteUnreadableException;
import io.druidlabs.dotfiles.sync.exceptions.SyncAuthenticationException;
import io.druidlabs.dotfiles.sync.exceptions.SyncException;
import io.druidlabs.dotfiles.sync.state.SyncSnapshot;
import io.druidlabs.dotfiles.sync.state.SyncState;
import io.druidlabs.dotfiles.transformer.HashHandler;
import io.druidlabs.dotfiles.transformer.JsonHandler;

/**
 * Checks preparing a push against {@link InMemoryRemoteStore} and a temporary app folder: every state the comparison
 * can reach from what's really on the remote and in {@code .sync}, and that preparing never writes anything.
 */
class PushOperationTest {

    private static final String SECRET = "hunter2";

    @TempDir
    Path appFolder;

    private Path syncFile;

    private Path backupDir;

    private final InMemoryRemoteStore store = new InMemoryRemoteStore();

    private PushOperation push;

    @BeforeEach
    void setUp() {
        syncFile = appFolder.resolve(".sync");
        backupDir = appFolder.resolve("backups");

        push = new PushOperation(store, new BackupStore(backupDir), syncFile);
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

        //Counted, it would be LOCAL_CHANGED and upload without asking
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
}
