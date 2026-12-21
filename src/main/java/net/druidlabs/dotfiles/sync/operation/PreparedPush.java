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
     * How the two sides and the last sync compare, as {@link SyncComparison#compare} found.
     */
    private final @NotNull SyncComparison comparison;

    /**
     * The local dotfiles in canonical form, exactly what gets uploaded.
     */
    private final @NotNull String localDotfilesCanonical;

    /**
     * The hash of {@link #localDotfilesCanonical}.
     */
    private final @NotNull String localDotfilesHash;

    /**
     * @param comparison             how the two sides and the last sync compare.
     * @param localDotfilesCanonical the local dotfiles in canonical form.
     * @param localDotfilesHash      the hash of {@code localDotfilesCanonical}.
     */
    PreparedPush(@NotNull SyncComparison comparison, @NotNull String localDotfilesCanonical,
                 @NotNull String localDotfilesHash) {
        this.comparison = comparison;
        this.localDotfilesCanonical = localDotfilesCanonical;
        this.localDotfilesHash = localDotfilesHash;
    }

    /**
     * @return how this machine's dotfiles, the remote copy and the last sync compare, which decides whether the push
     * uploads, has nothing to do or needs the user to choose.
     */
    public @NotNull SyncState getSyncState() {
        return comparison.syncState();
    }

    /**
     * @return which dotfiles are only on this machine, only on the remote, or on both but different, to show the user
     * before they choose.
     */
    public @NotNull SyncDifferences getDifferences() {
        return comparison.differences();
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
        return comparison.remoteDotfiles();
    }

    /**
     * @return the snapshot of the last sync with this provider, or {@code null} if there is none, it couldn't be read
     * or it was taken with another provider. Its hash becomes the new undo record's previous hash, and its undo
     * record names the backup to delete once the new one is recorded.
     */
    public @Nullable SyncSnapshot getSnapshot() {
        return comparison.snapshot();
    }

    /**
     * @return problems that didn't stop the comparison, such as a damaged {@code .sync}, to show the user. Empty if
     * there were none.
     */
    public @NotNull @Unmodifiable List<String> getWarnings() {
        return comparison.warnings();
    }
}
