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
 * What {@link PullOperation#prepare} found: how this machine's dotfiles and the remote copy compare, and everything
 * executing the pull needs, so nothing is read twice. Only {@code prepare} creates one, so every instance comes from a
 * real comparison.
 */
public final class PreparedPull {

    /**
     * How the two sides compare with each other and with the last sync.
     */
    private final @NotNull SyncState syncState;

    /**
     * Which dotfiles differ between the two sides.
     */
    private final @NotNull SyncDifferences differences;

    /**
     * This machine's dotfiles, which a pull backs up before replacing them.
     */
    private final @NotNull @Unmodifiable Set<Dotfile> localDotfiles;

    /**
     * The hash of {@link #localDotfiles}.
     */
    private final @NotNull String localDotfilesHash;

    /**
     * The dotfiles in the remote save file, or {@code null} if there is none.
     */
    private final @Nullable @Unmodifiable Set<Dotfile> remoteDotfiles;

    /**
     * The hash of {@link #remoteDotfiles}, or {@code null} if there's no remote save file.
     */
    private final @Nullable String remoteDotfilesHash;

    /**
     * The usable snapshot of the last sync, or {@code null} if there is none.
     */
    private final @Nullable SyncSnapshot snapshot;

    /**
     * Problems that didn't stop the comparison, to show the user.
     */
    private final @NotNull @Unmodifiable List<String> warnings;

    /**
     * @param comparison        how the two sides and the last sync compare.
     * @param localDotfiles     this machine's dotfiles. Copied.
     * @param localDotfilesHash their hash.
     */
    PreparedPull(@NotNull SyncComparison comparison, @NotNull Set<Dotfile> localDotfiles,
                 @NotNull String localDotfilesHash) {
        this.syncState = comparison.syncState();
        this.differences = comparison.differences();
        this.localDotfiles = Set.copyOf(localDotfiles);
        this.localDotfilesHash = localDotfilesHash;
        this.remoteDotfiles = comparison.remoteDotfiles();
        this.remoteDotfilesHash = comparison.remoteHash();
        this.snapshot = comparison.snapshot();
        this.warnings = comparison.warnings();
    }

    /**
     * @return how this machine's dotfiles, the remote copy and the last sync compare, which decides whether the pull
     * replaces the local dotfiles, has nothing to do or is a conflict.
     */
    public @NotNull SyncState getSyncState() {
        return syncState;
    }

    /**
     * @return which dotfiles are only on this machine, only on the remote, or on both but different, to show the user
     * when a conflict is refused.
     */
    public @NotNull SyncDifferences getDifferences() {
        return differences;
    }

    /**
     * @return this machine's dotfiles as they were when prepared, which a pull backs up before replacing them, even
     * when there are none.
     */
    public @NotNull @Unmodifiable Set<Dotfile> getLocalDotfiles() {
        return localDotfiles;
    }

    /**
     * @return the hash of {@link #getLocalDotfiles()}.
     */
    public @NotNull String getLocalDotfilesHash() {
        return localDotfilesHash;
    }

    /**
     * @return the dotfiles in the remote save file, which a pull saves on this machine, or {@code null} if there's no
     * remote save file.
     */
    public @Nullable @Unmodifiable Set<Dotfile> getRemoteDotfiles() {
        return remoteDotfiles;
    }

    /**
     * @return the hash of {@link #getRemoteDotfiles()}, which {@code .sync} records once they're saved, or
     * {@code null} if there's no remote save file.
     */
    public @Nullable String getRemoteDotfilesHash() {
        return remoteDotfilesHash;
    }

    /**
     * Whether the remote save file exists but holds no dotfiles. Push never uploads an empty set, so such a file was
     * made by hand, and pulling it would empty this machine: it's refused whatever the state, even with
     * {@code --force}, so the command checks this before it looks for a conflict.
     *
     * @return {@code true} if there's a remote save file and it holds no dotfiles.
     */
    public boolean isRemoteEmpty() {
        return remoteDotfiles != null && remoteDotfiles.isEmpty();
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
