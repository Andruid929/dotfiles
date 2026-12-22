package net.druidlabs.dotfiles.sync.exceptions;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import net.druidlabs.dotfiles.sync.RemoteStore;

/**
 * Thrown when a sync operation against a {@link RemoteStore} fails.
 */
public class SyncException extends Exception {

    /**
     * @param message the message to show the user.
     */
    public SyncException(@NotNull String message) {
        super(message);
    }

    /**
     * @param message the message to show the user.
     * @param cause   the underlying failure, for the log file.
     */
    public SyncException(@NotNull String message, @Nullable Throwable cause) {
        super(message, cause);
    }
}
