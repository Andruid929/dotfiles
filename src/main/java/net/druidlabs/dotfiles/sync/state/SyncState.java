package net.druidlabs.dotfiles.sync.state;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import net.druidlabs.dotfiles.exceptions.BlankValueException;
import net.druidlabs.dotfiles.transformer.HashHandler;

/**
 * Where this machine and the remote copy stand, from comparing the hash of each side's dotfiles with the snapshot
 * taken at the last push or pull (plan §3). It reads nothing and knows nothing about providers.
 * <p>
 * What a state means is up to the command: {@link #REMOTE_CHANGED} is a conflict for push but a download for pull.
 */
public enum SyncState {

    /**
     * Both sides hold the dotfiles the last sync left.
     */
    IN_SYNC,

    /**
     * Both sides hold the same dotfiles, but the snapshot is missing or records something else: the dotfiles were
     * uploaded before this machine had a snapshot, the same change was made on both sides, or a sync went through
     * but its snapshot couldn't be saved. Nothing needs to move, only the snapshot needs recording.
     */
    UNRECORDED_MATCH,

    /**
     * There is no remote copy: the remote is new, or the file was deleted or put in the bin there.
     */
    NO_REMOTE,

    /**
     * Only this machine's dotfiles changed since the last sync.
     */
    LOCAL_CHANGED,

    /**
     * Only the remote copy changed since the last sync, such as an edit made on a phone or a push from another
     * machine.
     */
    REMOTE_CHANGED,

    /**
     * Both sides changed since the last sync, and differently.
     */
    BOTH_CHANGED,

    /**
     * There is no snapshot to go by and the two sides differ, so there's no telling which one changed: a new machine,
     * or the first sync after a {@code purge} or a switch of provider.
     */
    FIRST_SYNC;

    SyncState() {
    }

    /**
     * Works out the state. The checks run in this order, so each is a single comparison: no remote copy, then both
     * sides the same, then no snapshot, then which side still matches the snapshot.
     * <p>
     * Every hash is {@link HashHandler#hashDotfiles} of the dotfiles, never the provider's tag (Drive's MD5), which
     * could never match one and would make every push a conflict.
     *
     * @param localHash    the hash of this machine's dotfiles.
     * @param remoteHash   the hash of the remote dotfiles once parsed, or {@code null} if there is no remote copy.
     * @param snapshotHash the hash recorded at the last sync, or {@code null} if there's none to go by: none saved,
     *                     one that couldn't be read, or one taken with another provider.
     * @return the state.
     * @throws BlankValueException      if {@code localHash} is null or blank, or another hash given is blank.
     * @throws IllegalArgumentException if a hash given isn't a SHA-256 hash in {@link HashHandler}'s form. Every
     *                                  hash given is checked, whichever state it ends up deciding.
     */
    public static @NotNull SyncState of(@NotNull String localHash, @Nullable String remoteHash,
                                        @Nullable String snapshotHash) {
        HashHandler.requireHash(localHash, "Local hash");

        if (remoteHash != null) {
            HashHandler.requireHash(remoteHash, "Remote hash");
        }

        if (snapshotHash != null) {
            HashHandler.requireHash(snapshotHash, "Snapshot hash");
        }

        if (remoteHash == null) {
            return NO_REMOTE;
        }

        if (localHash.equals(remoteHash)) {
            if (localHash.equals(snapshotHash)) {
                return IN_SYNC;
            }

            return UNRECORDED_MATCH;
        }

        if (snapshotHash == null) {
            return FIRST_SYNC;
        }

        if (remoteHash.equals(snapshotHash)) {
            return LOCAL_CHANGED;
        }

        if (localHash.equals(snapshotHash)) {
            return REMOTE_CHANGED;
        }

        return BOTH_CHANGED;
    }
}
