package net.druidlabs.dotfiles.sync.exceptions;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import net.druidlabs.dotfiles.sync.RemoteStore;

/**
 * Thrown when a {@link RemoteStore} has no usable credential, either because the user is not logged in
 * or because the stored credential has expired or been revoked.
 */
public class SyncAuthenticationException extends SyncException {

    /**
     * @param message the message to show the user.
     */
    public SyncAuthenticationException(@NotNull String message) {
        super(message);
    }

    /**
     * @param message the message to show the user.
     * @param cause   the underlying failure, for the log file.
     */
    public SyncAuthenticationException(@NotNull String message, @Nullable Throwable cause) {
        super(message, cause);
    }
}
