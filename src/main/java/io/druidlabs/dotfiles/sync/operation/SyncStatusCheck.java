package io.druidlabs.dotfiles.sync.operation;

import com.fasterxml.jackson.core.JsonProcessingException;

import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Set;

import io.druidlabs.dotfiles.Dotfile;
import io.druidlabs.dotfiles.backup.BackupStore;
import io.druidlabs.dotfiles.constants.FilePaths;
import io.druidlabs.dotfiles.sync.RemoteStore;
import io.druidlabs.dotfiles.sync.SyncProvider;
import io.druidlabs.dotfiles.sync.state.SyncSnapshot;
import io.druidlabs.dotfiles.transformer.HashHandler;

/**
 * Works out the sync state for {@code status}, without writing anything: {@link #local} compares this machine's
 * dotfiles with the record of the last sync, offline. Nothing here talks to the user: what it finds comes back for
 * the command to word.
 * <p>
 * The {@code .sync} file is passed in, so tests run it against a temporary folder, never the real app folder.
 */
public final class SyncStatusCheck {

    /**
     * What is treated as a first sync when {@code .sync} can't be read, as in "so the next push or pull is treated as
     * a first sync": {@code status} changes nothing itself, so the warning is about what comes next.
     */
    private static final String NEXT_SYNC = "the next push or pull";

    /**
     * The store whose provider the record has to match.
     */
    private final RemoteStore remoteStore;

    /**
     * Reads {@code .sync}. Its backup store is never used, since a check never writes or deletes anything.
     */
    private final SyncRecorder recorder;

    /**
     * Creates a check that reads the given {@code .sync} file, such as one in a test's temporary folder.
     *
     * @param remoteStore  the store for the provider set now. Only its provider is used.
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
}
