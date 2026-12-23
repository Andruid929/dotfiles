package net.druidlabs.dotfiles.sync.operation;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.util.List;
import java.util.Set;

import net.druidlabs.dotfiles.Dotfile;
import net.druidlabs.dotfiles.sync.state.SyncDifferences;
import net.druidlabs.dotfiles.sync.state.SyncSnapshot;
import net.druidlabs.dotfiles.sync.state.SyncState;

/**
 * What {@link PushOperation#prepare} found: how this machine's dotfiles and the remote copy compare, and everything
 * executing the push needs, so nothing is read twice. Only {@code prepare} creates one, so every instance comes from a
 * real comparison.
 */
public final class PreparedPush {

    /**
     * How the two sides compare with each other and with the last sync.
     */
    private final @NotNull SyncState syncState;

    /**
     * Which dotfiles differ between the two sides.
     */
    private final @NotNull SyncDifferences differences;

    /**
     * The local dotfiles in canonical form, exactly what gets uploaded.
     */
    private final @NotNull String localDotfilesCanonical;

    /**
     * The hash of {@link #localDotfilesCanonical}.
     */
    private final @NotNull String localDotfilesHash;

    /**
     * The dotfiles in the remote save file, or {@code null} if there is none.
     */
    private final @Nullable @Unmodifiable Set<Dotfile> remoteDotfiles;

    /**
     * The usable snapshot of the last sync, or {@code null} if there is none.
     */
    private final @Nullable SyncSnapshot snapshot;

    /**
     * Problems that didn't stop the comparison, to show the user.
     */
    private final @NotNull @Unmodifiable List<String> warnings;

    /**
     * @param syncState              how the two sides compare.
     * @param differences            which dotfiles differ.
     * @param localDotfilesCanonical the local dotfiles in canonical form.
     * @param localDotfilesHash      the hash of {@code localDotfilesCanonical}.
     * @param remoteDotfiles         the remote dotfiles, or {@code null} if there's no remote save file. Copied.
     * @param snapshot               the usable snapshot, or {@code null} if there is none.
     * @param warnings               problems to show the user. Copied.
     */
    PreparedPush(@NotNull SyncState syncState, @NotNull SyncDifferences differences,
                 @NotNull String localDotfilesCanonical, @NotNull String localDotfilesHash,
                 @Nullable Set<Dotfile> remoteDotfiles, @Nullable SyncSnapshot snapshot,
                 @NotNull List<String> warnings) {

        this.syncState = syncState;
        this.differences = differences;
        this.localDotfilesCanonical = localDotfilesCanonical;
        this.localDotfilesHash = localDotfilesHash;
        this.remoteDotfiles = (remoteDotfiles == null) ? null : Set.copyOf(remoteDotfiles);
        this.snapshot = snapshot;
        this.warnings = List.copyOf(warnings);
    }

    /**
     * @return how this machine's dotfiles, the remote copy and the last sync compare, which decides whether the push
     * uploads, has nothing to do or needs the user to choose.
     */
    public @NotNull SyncState getSyncState() {
        return syncState;
    }

    /**
     * @return which dotfiles are only on this machine, only on the remote, or on both but different, to show the user
     * before they choose.
     */
    public @NotNull SyncDifferences getDifferences() {
        return differences;
    }

    /**
     * @return the local dotfiles in canonical form, the exact text to upload, so the upload and the recorded hash
     * can't come from two serialisations that differ.
     */
    public @NotNull String getLocalDotfilesCanonical() {
        return localDotfilesCanonical;
    }

    /**
     * @return the hash of {@link #getLocalDotfilesCanonical()}, which {@code .sync} records once it's uploaded.
     */
    public @NotNull String getLocalDotfilesHash() {
        return localDotfilesHash;
    }

    /**
     * @return the dotfiles in the remote save file, which a push backs up before replacing them, or {@code null} if
     * there's no remote save file and so nothing to back up. An empty set is a remote file holding no dotfiles, which
     * is still backed up.
     */
    public @Nullable @Unmodifiable Set<Dotfile> getRemoteDotfiles() {
        return remoteDotfiles;
    }

    /**
     * @return the snapshot of the last sync with this provider, or {@code null} if there is none, it couldn't be read
     * or it was taken with another provider. Its hash becomes the new undo record's previous hash, and its undo
     * record names the backup to delete once the new one is recorded.
     */
    public @Nullable SyncSnapshot getSnapshot() {
        return snapshot;
    }

    /**
     * @return problems that didn't stop the comparison, such as a damaged {@code .sync}, to show the user. Empty if
     * there were none.
     */
    public @NotNull @Unmodifiable List<String> getWarnings() {
        return warnings;
    }
}
