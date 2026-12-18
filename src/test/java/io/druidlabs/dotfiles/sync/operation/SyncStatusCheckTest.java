package io.druidlabs.dotfiles.sync.operation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;

import io.druidlabs.dotfiles.Dotfile;
import io.druidlabs.dotfiles.backup.BackupStore;
import io.druidlabs.dotfiles.persistence.JsonPersistence;
import io.druidlabs.dotfiles.persistence.SyncSnapshotIO;
import io.druidlabs.dotfiles.sync.InMemoryRemoteStore;
import io.druidlabs.dotfiles.sync.state.SyncSnapshot;
import io.druidlabs.dotfiles.transformer.HashHandler;
import io.druidlabs.dotfiles.transformer.JsonHandler;

/**
 * Checks the offline half of {@code status} against a temporary app folder. Each starting point is made by the real
 * {@link PushOperation} and {@link PullOperation}, so the {@code .sync} read is the one they really write, then changed
 * the ways a real machine changes it: dotfiles edited, added, removed or moved, {@code .sync} cut off, hand-edited,
 * taken with another provider or written by a newer build. The check must never write anything.
 */
class SyncStatusCheckTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-18T10:00:00Z"), ZoneOffset.UTC);

    /**
     * The warning push and pull give for a damaged {@code .sync}, worded for what comes next.
     */
    private static final String DAMAGED = "Couldn't read the sync record because it is damaged, so the next push or "
            + "pull is treated as a first sync";

    @TempDir
    Path appFolder;

    private Path filesPath;

    private Path syncFile;

    private Path backupDir;

    private final InMemoryRemoteStore store = new InMemoryRemoteStore();

    private SyncStatusCheck check;

    @BeforeEach
    void setUp() {
        filesPath = appFolder.resolve(".files");
        syncFile = appFolder.resolve(".sync");
        backupDir = appFolder.resolve("backups");

        check = new SyncStatusCheck(store, syncFile);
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

    private static Set<Dotfile> dotfiles() {
        return Set.of(bashrc(), vimrc());
    }

    private static Set<Dotfile> setOf(Dotfile... dotfiles) {
        return new HashSet<>(List.of(dotfiles));
    }

    /**
     * Pushes the given dotfiles as {@code push --force} would, leaving a {@code .sync} with a {@code PUSH} undo record.
     */
    private void push(Set<Dotfile> local) throws Exception {
        PushOperation push = new PushOperation(store, new BackupStore(backupDir), syncFile, CLOCK);

        new JsonPersistence(filesPath).save(local);

        push.execute(push.prepare(local));
    }

    /**
     * Pulls the remote onto the given dotfiles as {@code pull --force} would.
     *
     * @return this machine's dotfiles afterwards.
     */
    private Set<Dotfile> pull(Set<Dotfile> local) throws Exception {
        PullOperation pull = new PullOperation(store, new JsonPersistence(filesPath), new BackupStore(backupDir),
                syncFile, CLOCK);

        new JsonPersistence(filesPath).save(local);

        pull.execute(pull.prepare(local));

        return new JsonPersistence(filesPath).load();
    }

    /**
     * Every file in the app folder with its bytes, to show a check wrote nothing.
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

    /**
     * Checks this machine's dotfiles, failing if anything in the app folder changed.
     */
    private LocalSyncStatus checkUnchangedOnDisk(Set<Dotfile> local) throws IOException {
        Map<Path, String> before = appFolderContents();

        LocalSyncStatus status = check.local(local);

        assertEquals(before, appFolderContents(), "The check wrote something");

        return status;
    }

    @Test
    void local_onAFreshInstall_shouldBeNotSynced_andCreateNothing() throws IOException {
        LocalSyncStatus status = checkUnchangedOnDisk(dotfiles());

        assertEquals(LocalSyncState.NOT_SYNCED, status.state());
        assertNull(status.problem());

        assertTrue(Files.notExists(syncFile));
        assertTrue(Files.notExists(backupDir));
    }

    @Test
    void local_afterAPush_shouldBeUnchanged_withItsUndoRecordThere() throws Exception {
        push(dotfiles());

        assertNotNull(new SyncSnapshotIO().readSnapshot(syncFile).orElseThrow().undo());

        assertEquals(LocalSyncState.UNCHANGED, checkUnchangedOnDisk(dotfiles()).state());
    }

    @Test
    void local_afterAPull_shouldBeUnchanged() throws Exception {
        store.setRemote(JsonHandler.canonicalSerialiseToJsonString(Set.of(bashrc(), vimrc(), gitconfig())));

        Set<Dotfile> pulled = pull(Set.of(bashrc()));

        assertEquals(LocalSyncState.UNCHANGED, checkUnchangedOnDisk(pulled).state());
    }

    @Test
    void local_afterAnEditAnAdditionOrARemoval_shouldBeChanged() throws Exception {
        push(dotfiles());

        Dotfile editedVimrc = new Dotfile("vimrc", "set number\nset relativenumber\n", "~", ".vimrc");

        List<Set<Dotfile>> changes = List.of(setOf(bashrc(), editedVimrc), setOf(bashrc(), vimrc(), gitconfig()),
                setOf(bashrc()), Set.of());

        for (Set<Dotfile> changed : changes) {
            assertEquals(LocalSyncState.CHANGED, checkUnchangedOnDisk(changed).state(), changed.toString());
        }
    }

    @Test
    void local_afterAFileMovedOrRenamed_shouldBeChanged() throws Exception {
        push(dotfiles());

        Dotfile moved = new Dotfile("vimrc", "set number\n", "~/.config/vim", ".vimrc");

        Dotfile renamed = new Dotfile("vimrc", "set number\n", "~", "vimrc");

        assertEquals(LocalSyncState.CHANGED, checkUnchangedOnDisk(setOf(bashrc(), moved)).state());
        assertEquals(LocalSyncState.CHANGED, checkUnchangedOnDisk(setOf(bashrc(), renamed)).state());
    }

    @Test
    void local_withTheSameDotfilesLoadedInAnotherOrder_shouldBeUnchanged() throws Exception {
        push(dotfiles());

        Set<Dotfile> reversed = new LinkedHashSet<>(List.of(vimrc(), bashrc()));

        //A key typed in another case is the same dotfile, since keys are lower-cased
        Set<Dotfile> typedInCaps = setOf(new Dotfile("BashRC", "alias ll='ls -l'\n", "~", ".bashrc"), vimrc());

        assertEquals(LocalSyncState.UNCHANGED, checkUnchangedOnDisk(reversed).state());
        assertEquals(LocalSyncState.UNCHANGED, checkUnchangedOnDisk(typedInCaps).state());
    }

    @Test
    void local_withASyncRecordFromAnotherProvider_shouldSaySo_evenWhenTheHashMatches() throws Exception {
        new SyncSnapshotIO().saveSnapshot(syncFile, new SyncSnapshot("OneDrive", HashHandler.hashDotfiles(dotfiles()),
                null));

        LocalSyncStatus status = checkUnchangedOnDisk(dotfiles());

        assertEquals(LocalSyncState.OTHER_PROVIDER, status.state());
        assertNull(status.problem());
    }

    @Test
    void local_withASyncRecordCutOffMidWrite_shouldBeUnreadable_withPushAndPullsWarning() throws Exception {
        push(dotfiles());

        String written = Files.readString(syncFile);

        Files.writeString(syncFile, written.substring(0, written.length() / 2));

        LocalSyncStatus status = checkUnchangedOnDisk(dotfiles());

        assertEquals(LocalSyncState.UNREADABLE, status.state());
        assertEquals(DAMAGED, status.problem());
    }

    @Test
    void local_withASyncRecordWhoseHashWasHandEdited_shouldBeUnreadable() throws Exception {
        push(dotfiles());

        String written = Files.readString(syncFile);

        String hash = new SyncSnapshotIO().readSnapshot(syncFile).orElseThrow().hash();

        //Someone shortening the hash by hand, so it no longer passes the record's own check
        Files.writeString(syncFile, written.replace(hash, hash.substring(0, 8)));

        LocalSyncStatus status = checkUnchangedOnDisk(dotfiles());

        assertEquals(LocalSyncState.UNREADABLE, status.state());
        assertEquals(DAMAGED, status.problem());
    }

    @Test
    void local_withAnEmptySyncRecord_shouldBeUnreadable() throws IOException {
        //A blank .sync is never written, so it can only be a cut-off write
        Files.writeString(syncFile, "");

        assertEquals(DAMAGED, checkUnchangedOnDisk(dotfiles()).problem());
    }

    @Test
    void local_whenTheSyncRecordCantBeReadAtAll_shouldSayWhy_andWhatHappensNext() throws IOException {
        //A folder where .sync should be: reading it fails as a filesystem problem, not as damaged JSON
        Files.createDirectory(syncFile);

        LocalSyncStatus status = checkUnchangedOnDisk(dotfiles());

        assertEquals(LocalSyncState.UNREADABLE, status.state());

        String problem = status.problem();

        assertNotNull(problem);
        assertTrue(problem.startsWith("Couldn't read the sync record"), problem);
        assertTrue(problem.endsWith(", so the next push or pull is treated as a first sync"), problem);
        assertNotEquals(DAMAGED, problem);
    }

    @Test
    void local_withASyncRecordFromANewerBuild_shouldStillCompare() throws Exception {
        push(dotfiles());

        String written = Files.readString(syncFile);

        //A later build adding a field: the shared mapper ignores unknown properties
        Files.writeString(syncFile, written.replaceFirst("\\{", "{\"lastChecked\":\"2027-01-01T00:00:00Z\","));

        assertEquals(LocalSyncState.UNCHANGED, checkUnchangedOnDisk(dotfiles()).state());
        assertEquals(LocalSyncState.CHANGED, checkUnchangedOnDisk(setOf(bashrc())).state());
    }

    @Test
    void local_shouldNeverAskTheStoreForMoreThanItsProvider() throws Exception {
        push(dotfiles());

        int fetches = store.getFetchCount();

        List<String> uploads = new ArrayList<>(store.getUploads());

        check.local(dotfiles());
        check.local(setOf(bashrc()));

        assertEquals(fetches, store.getFetchCount());
        assertEquals(uploads, store.getUploads());
    }

    @Test
    void local_withNoDotfilesGiven_shouldThrow() {
        //noinspection DataFlowIssue
        assertThrows(IllegalArgumentException.class, () -> check.local(null));
    }
}
