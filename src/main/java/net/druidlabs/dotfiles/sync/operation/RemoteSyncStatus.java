package net.druidlabs.dotfiles.sync.operation;

import org.jetbrains.annotations.NotNull;

import net.druidlabs.dotfiles.sync.state.SyncDifferences;
import net.druidlabs.dotfiles.sync.state.SyncState;

/**
 * What {@link SyncStatusCheck#remote} found by comparing this machine's dotfiles with the provider's, for
 * {@code status --fetch} to word and to recommend a command from.
 *
 * @param state       how the two sides compare with each other and with the record of the last sync, as push and
 *                    pull would see them.
 * @param differences what differs between this machine and the provider.
 * @param localEmpty  whether this machine has no dotfiles, which push refuses to upload.
 * @param remoteEmpty whether the provider's save file exists but holds no dotfiles, which pull refuses to bring in.
 */
public record RemoteSyncStatus(@NotNull SyncState state, @NotNull SyncDifferences differences, boolean localEmpty,
                               boolean remoteEmpty) {

    /**
     * @throws IllegalArgumentException if {@code state} or {@code differences} is missing.
     */
    public RemoteSyncStatus {
        //noinspection ConstantValue
        if (state == null) {
            throw new IllegalArgumentException("A sync state is required");
        }

        //noinspection ConstantValue
        if (differences == null) {
            throw new IllegalArgumentException("The differences are required");
        }
    }
}
