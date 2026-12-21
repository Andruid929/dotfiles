package net.druidlabs.dotfiles.sync.operation;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.util.Set;

import net.druidlabs.dotfiles.Dotfile;

/**
 * What {@link PullOperation#prepareRestore()} found on the remote, for replacing a save file on this machine that
 * won't load. There's no comparison: with nothing readable on this machine, the only question is whether the remote
 * has dotfiles to restore from.
 */
public final class PreparedRestore {

    /**
     * The remote dotfiles, or {@code null} if there's no remote save file.
     */
    private final @Nullable @Unmodifiable Set<Dotfile> remoteDotfiles;

    /**
     * Their hash, or {@code null} if there's no remote save file.
     */
    private final @Nullable String remoteDotfilesHash;

    /**
     * The backup the current {@code .sync} names, deleted once a new {@code .sync} replaces it, or {@code null} if
     * there's none or {@code .sync} can't be read.
     */
    private final @Nullable String oldBackupHash;

    /**
     * @param remoteDotfiles     the remote dotfiles, or {@code null} if there's no remote save file.
     * @param remoteDotfilesHash their hash, or {@code null} if there's no remote save file.
     * @param oldBackupHash      the backup the current {@code .sync} names, if any.
     */
    PreparedRestore(@Nullable Set<Dotfile> remoteDotfiles, @Nullable String remoteDotfilesHash,
                    @Nullable String oldBackupHash) {
        this.remoteDotfiles = (remoteDotfiles == null) ? null : Set.copyOf(remoteDotfiles);
        this.remoteDotfilesHash = remoteDotfilesHash;
        this.oldBackupHash = oldBackupHash;
    }

    /**
     * @return the remote dotfiles, or {@code null} if there's no remote save file.
     */
    public @Nullable @Unmodifiable Set<Dotfile> getRemoteDotfiles() {
        return remoteDotfiles;
    }

    /**
     * @return whether there's a remote save file at all.
     */
    public boolean hasRemote() {
        return remoteDotfiles != null;
    }

    /**
     * @return whether the remote save file exists but holds no dotfiles.
     */
    public boolean isRemoteEmpty() {
        return remoteDotfiles != null && remoteDotfiles.isEmpty();
    }

    /**
     * @return whether there are remote dotfiles to restore from. Replacing a broken save file with none would only
     * lose what's still in it.
     */
    public boolean canRestore() {
        return remoteDotfiles != null && !remoteDotfiles.isEmpty();
    }

    /**
     * @return the remote dotfiles' hash, or {@code null} if there's no remote save file.
     */
    @Nullable String getRemoteDotfilesHash() {
        return remoteDotfilesHash;
    }

    /**
     * @return the backup the current {@code .sync} names, or {@code null}.
     */
    @Nullable String getOldBackupHash() {
        return oldBackupHash;
    }

    /**
     * @return the remote dotfiles, once {@link #canRestore()} says there are some, for the command's messages and
     * {@link PullOperation#executeRestore}.
     * @throws IllegalStateException if there are none to restore from.
     */
    public @NotNull @Unmodifiable Set<Dotfile> requireRemoteDotfiles() {
        Set<Dotfile> dotfiles = remoteDotfiles;

        if (dotfiles == null || dotfiles.isEmpty() || remoteDotfilesHash == null) {
            throw new IllegalStateException("There are no remote dotfiles to restore from");
        }

        return dotfiles;
    }
}
