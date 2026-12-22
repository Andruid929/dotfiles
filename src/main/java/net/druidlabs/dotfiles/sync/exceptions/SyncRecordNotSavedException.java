package net.druidlabs.dotfiles.sync.exceptions;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Thrown when a push, a pull, a broken save file's restore or an undo got as far as recording what it did, but the
 * sync record ({@code .sync}) couldn't be written. The old record is kept, so nothing is left inconsistent: running
 * the same command again before changing anything finds the work already done and records it. The message says what
 * was already uploaded, saved or put back, and what to run.
 * <p>
 * Commands exit {@code SOFTWARE} for it, as for other {@link SyncException}s, since the failure is on this machine.
 */
public class SyncRecordNotSavedException extends SyncException {

    /**
     * @param message the message to show the user.
     */
    public SyncRecordNotSavedException(@NotNull String message) {
        super(message);
    }

    /**
     * @param message the message to show the user.
     * @param cause   the underlying failure, for the log file.
     */
    public SyncRecordNotSavedException(@NotNull String message, @Nullable Throwable cause) {
        super(message, cause);
    }
}
