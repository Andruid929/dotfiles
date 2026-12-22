package net.druidlabs.dotfiles.sync.operation;

import com.fasterxml.jackson.core.JsonProcessingException;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import net.druidlabs.dotfiles.Dotfile;
import net.druidlabs.dotfiles.sync.FetchResult;
import net.druidlabs.dotfiles.sync.RemoteStore;
import net.druidlabs.dotfiles.sync.SyncProvider;
import net.druidlabs.dotfiles.sync.exceptions.RemoteUnreadableException;
import net.druidlabs.dotfiles.sync.exceptions.SyncException;
import net.druidlabs.dotfiles.sync.state.SyncDifferences;
import net.druidlabs.dotfiles.sync.state.SyncSnapshot;
import net.druidlabs.dotfiles.sync.state.SyncState;
import net.druidlabs.dotfiles.transformer.HashHandler;

/**
 * How this machine's dotfiles, the remote copy and the last sync compare: the part of preparing that push and pull
 * share, since both read the same three things the same way and only act on the result differently.
 *
 * @param syncState      how the two sides compare with each other and with the last sync.
 * @param differences    which dotfiles differ between the two sides.
 * @param remoteDotfiles the dotfiles in the remote save file, or {@code null} if there is none. Copied.
 * @param remoteHash     the hash of {@code remoteDotfiles}, or {@code null} if there's no remote save file.
 * @param snapshot       the usable snapshot of the last sync, or {@code null} if there is none.
 * @param warnings       problems that didn't stop the comparison, to show the user. Copied.
 */
record SyncComparison(@NotNull SyncState syncState, @NotNull SyncDifferences differences,
                      @Nullable @Unmodifiable Set<Dotfile> remoteDotfiles, @Nullable String remoteHash,
                      @Nullable SyncSnapshot snapshot, @NotNull @Unmodifiable List<String> warnings) {

    /**
     * Copies the remote dotfiles and the warnings, so neither can change once compared.
     */
    SyncComparison {
        remoteDotfiles = (remoteDotfiles == null) ? null : Set.copyOf(remoteDotfiles);
        warnings = List.copyOf(warnings);
    }

    /**
     * @return {@code true} if there's a remote save file and it holds no dotfiles, which push never uploads, so it
     * was made by hand.
     */
    boolean isRemoteEmpty() {
        return remoteDotfiles != null && remoteDotfiles.isEmpty();
    }

    /**
     * Compares as {@link #compare(RemoteStore, SyncRecorder, Set, String, String, String)} does, for an operation run
     * again by its own name, as in "then push again".
     *
     * @param remoteStore   the store to fetch from.
     * @param recorder      reads {@code .sync}.
     * @param localDotfiles this machine's dotfiles.
     * @param localHash     their hash, which the caller has already worked out in the form it needs.
     * @param operation     the operation comparing, for its messages, such as {@code push}.
     * @return what was found.
     * @throws JsonProcessingException   if the remote dotfiles can't be hashed.
     * @throws RemoteUnreadableException if the remote save file exists but can't be read as dotfiles.
     * @throws SyncException             if the remote save file can't be fetched, such as when offline or logged out.
     */
    static @NotNull SyncComparison compare(@NotNull RemoteStore remoteStore, @NotNull SyncRecorder recorder,
                                           @NotNull Set<Dotfile> localDotfiles, @NotNull String localHash,
                                           @NotNull String operation) throws JsonProcessingException, SyncException {
        return compare(remoteStore, recorder, localDotfiles, localHash, operation, operation);
    }

    /**
     * Compares this machine's dotfiles with the remote copy and the last sync, without writing anything. It reads
     * {@code .sync}, fetches the remote save file once, and compares the hashes of both sides with the last sync
     * ({@link SyncState}) and the dotfiles themselves ({@link SyncDifferences}).
     * <p>
     * The remote is hashed from its parsed set, never its raw text, so a remote file holding the same dotfiles in
     * another order or layout, such as one uploaded by hand or reformatted by an editor, counts as the same.
     * <p>
     * A {@code .sync} that can't be read, damaged or not, is a warning and counts as no snapshot, as does one taken
     * with another provider (silently, since switching providers is normal). With no snapshot the result is at worst
     * a conflict, never a silent overwrite.
     *
     * @param remoteStore   the store to fetch from.
     * @param recorder      reads {@code .sync}.
     * @param localDotfiles this machine's dotfiles.
     * @param localHash     their hash, which the caller has already worked out in the form it needs.
     * @param operation     the operation comparing, for its warnings, as in "so this push is treated as a first sync".
     * @param runAgain      what to run once a broken remote save file is fixed, as in "then push again" or "then run
     *                      'dotfiles status --fetch' again".
     * @return what was found.
     * @throws JsonProcessingException   if the remote dotfiles can't be hashed.
     * @throws RemoteUnreadableException if the remote save file exists but can't be read as dotfiles. Its message
     *                                   never includes the file's contents, which may hold secrets.
     * @throws SyncException             if the remote save file can't be fetched, such as when offline or logged out.
     */
    static @NotNull SyncComparison compare(@NotNull RemoteStore remoteStore, @NotNull SyncRecorder recorder,
                                           @NotNull Set<Dotfile> localDotfiles, @NotNull String localHash,
                                           @NotNull String operation, @NotNull String runAgain)
            throws JsonProcessingException, SyncException {
        SyncProvider provider = remoteStore.getSyncProvider();

        List<String> warnings = new ArrayList<>();

        SyncSnapshot snapshot = recorder.readUsableSnapshot(provider, operation, warnings);

        String snapshotHash = (snapshot == null) ? null : snapshot.hash();

        FetchResult fetched = remoteStore.fetch().orElse(null);

        Set<Dotfile> remoteDotfiles = null;

        String remoteHash = null;

        if (fetched != null) {
            remoteDotfiles = RemoteDotfiles.parse(fetched.content(), provider, runAgain);

            remoteHash = HashHandler.hashDotfiles(remoteDotfiles);
        }

        SyncState syncState = SyncState.of(localHash, remoteHash, snapshotHash);

        SyncDifferences differences = SyncDifferences.of(localDotfiles,
                Objects.requireNonNullElse(remoteDotfiles, Set.of()));

        return new SyncComparison(syncState, differences, remoteDotfiles, remoteHash, snapshot, warnings);
    }
}
