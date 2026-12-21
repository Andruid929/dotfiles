package net.druidlabs.dotfiles.sync.operation;

import com.fasterxml.jackson.core.JsonProcessingException;

import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Set;

import net.druidlabs.dotfiles.Dotfile;
import net.druidlabs.dotfiles.backup.BackupStore;
import net.druidlabs.dotfiles.constants.FilePaths;
import net.druidlabs.dotfiles.sync.RemoteStore;
import net.druidlabs.dotfiles.sync.SyncProvider;
import net.druidlabs.dotfiles.sync.exceptions.RemoteUnreadableException;
import net.druidlabs.dotfiles.sync.exceptions.SyncException;
import net.druidlabs.dotfiles.sync.state.SyncSnapshot;
import net.druidlabs.dotfiles.transformer.HashHandler;

/**
 * Works out the sync state for {@code status}, without writing anything: {@link #local} compares this machine's
 * dotfiles with the record of the last sync, offline, and {@link #remote} fetches the provider's save file once and
 * compares all three, the way push and pull do ({@link SyncComparison}). Nothing here talks to the user: what it finds
 * comes back for the command to word.
 * <p>
 * The store and the {@code .sync} file are passed in, so tests run it against a fake store and a temporary folder,
 * never the real app folder.
 */
public final class SyncStatusCheck {

    /**
     * What is treated as a first sync when {@code .sync} can't be read, as in "so the next push or pull is treated as
     * a first sync": {@code status} changes nothing itself, so the warning is about what comes next.
     */
    private static final String NEXT_SYNC = "the next push or pull";

    /**
     * The operation's name for the warnings shared with push and pull. {@link #remote} never shows them, since
     * {@link #local} already reports a {@code .sync} that can't be read.
     */
    private static final String OPERATION = "check";

    /**
     * What to run once a broken save file is fixed, as in "Fix or delete the save file on Google Drive, then run
     * 'dotfiles status --fetch' again".
     */
    private static final String RUN_AGAIN = "run 'dotfiles status --fetch'";

    /**
     * The store whose provider the record has to match, and which {@link #remote} fetches from.
     */
    private final RemoteStore remoteStore;

    /**
     * Reads {@code .sync}. Its backup store is never used, since a check never writes or deletes anything.
     */
    private final SyncRecorder recorder;

    /**
     * Creates a check that reads the given {@code .sync} file, such as one in a test's temporary folder.
     *
     * @param remoteStore  the store for the provider set now. {@link #local} only uses its provider.
     * @param snapshotPath the {@code .sync} file. It doesn't need to exist.
     */
    public SyncStatusCheck(@NotNull RemoteStore remoteStore, @NotNull Path snapshotPath) {
        this.remoteStore = remoteStore;

        this.recorder = new SyncRecorder(snapshotPath, new BackupStore());
    }

    /**
     * Creates a check that reads {@link FilePaths#SYNC_SNAPSHOT_FILE}.
     *
     * @param remoteStore the store for the provider set now.
     */
    public SyncStatusCheck(@NotNull RemoteStore remoteStore) {
        this(remoteStore, FilePaths.SYNC_SNAPSHOT_FILE);
    }

    /**
     * Compares this machine's dotfiles with the record of the last sync, without contacting the provider or writing
     * anything. A record from another provider, or one that can't be read, is reported rather than compared, since
     * push and pull treat both as no record.
     *
     * @param localDotfiles this machine's dotfiles.
     * @return what was found.
     * @throws IllegalArgumentException if {@code localDotfiles} is {@code null}.
     * @throws JsonProcessingException  if the local dotfiles can't be serialised to be hashed.
     */
    public @NotNull LocalSyncStatus local(@NotNull Set<Dotfile> localDotfiles) throws JsonProcessingException {
        //noinspection ConstantValue
        if (localDotfiles == null) {
            throw new IllegalArgumentException("Local dotfiles are required to check the sync status");
        }

        Optional<SyncSnapshot> savedSnapshot;

        try {
            savedSnapshot = recorder.read();

        } catch (IOException e) {
            return new LocalSyncStatus(LocalSyncState.UNREADABLE, SyncRecorder.firstSyncWarning(NEXT_SYNC, e));
        }

        if (savedSnapshot.isEmpty()) {
            return new LocalSyncStatus(LocalSyncState.NOT_SYNCED, null);
        }

        SyncSnapshot snapshot = savedSnapshot.get();

        SyncProvider provider = remoteStore.getSyncProvider();

        if (!provider.getId().equals(snapshot.providerId())) {
            return new LocalSyncStatus(LocalSyncState.OTHER_PROVIDER, null);
        }

        boolean unchanged = HashHandler.hashDotfiles(localDotfiles).equals(snapshot.hash());

        return new LocalSyncStatus(unchanged ? LocalSyncState.UNCHANGED : LocalSyncState.CHANGED, null);
    }

    /**
     * Fetches the provider's save file once and compares it with this machine's dotfiles and the record of the last
     * sync, the way push and pull do, so the state is the one either would see now. Writes nothing, not even when both
     * sides already match without that being recorded, and never uploads.
     * <p>
     * A {@code .sync} that can't be read counts as no record here, as it does for push and pull, without a warning:
     * {@link #local} already reports it.
     *
     * @param localDotfiles this machine's dotfiles.
     * @return what was found.
     * @throws IllegalArgumentException  if {@code localDotfiles} is {@code null}.
     * @throws JsonProcessingException   if the local dotfiles can't be serialised to be hashed.
     * @throws RemoteUnreadableException if the provider's save file exists but can't be read as dotfiles. Its message
     *                                   never includes the file's contents, which may hold secrets.
     * @throws SyncException             if the save file can't be fetched, such as when offline or logged out.
     */
    public @NotNull RemoteSyncStatus remote(@NotNull Set<Dotfile> localDotfiles) throws JsonProcessingException,
            SyncException {
        //noinspection ConstantValue
        if (localDotfiles == null) {
            throw new IllegalArgumentException("Local dotfiles are required to check the sync status");
        }

        String localDotfilesHash = HashHandler.hashDotfiles(localDotfiles);

        SyncComparison comparison = SyncComparison.compare(remoteStore, recorder, localDotfiles, localDotfilesHash,
                OPERATION, RUN_AGAIN);

        Set<Dotfile> remoteDotfiles = comparison.remoteDotfiles();

        boolean remoteEmpty = remoteDotfiles != null && remoteDotfiles.isEmpty();

        return new RemoteSyncStatus(comparison.syncState(), comparison.differences(), localDotfiles.isEmpty(),
                remoteEmpty);
    }
}
