package net.druidlabs.dotfiles.sync.operation;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * What {@link SyncStatusCheck#local} found, for {@code status} to word.
 *
 * @param state   how this machine's dotfiles compare with the record of the last sync.
 * @param problem why the record couldn't be read, worded for the user, when {@code state} is
 *                {@link LocalSyncState#UNREADABLE}, and {@code null} otherwise.
 */
public record LocalSyncStatus(@NotNull LocalSyncState state, @Nullable String problem) {

    /**
     * @throws IllegalArgumentException if {@code state} is missing, or {@code problem} is given for any state but
     *                                  {@link LocalSyncState#UNREADABLE} or missing for it.
     */
    public LocalSyncStatus {
        //noinspection ConstantValue
        if (state == null) {
            throw new IllegalArgumentException("A local sync state is required");
        }

        if (state == LocalSyncState.UNREADABLE && problem == null) {
            throw new IllegalArgumentException("A problem is required when the sync record can't be read");
        }

        if (state != LocalSyncState.UNREADABLE && problem != null) {
            throw new IllegalArgumentException("A problem is only given when the sync record can't be read");
        }
    }
}
