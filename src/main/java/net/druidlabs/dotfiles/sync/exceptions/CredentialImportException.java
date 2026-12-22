package net.druidlabs.dotfiles.sync.exceptions;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import net.druidlabs.dotfiles.sync.RemoteStore;

/**
 * Thrown when the file given to {@link RemoteStore#importCredentials(java.nio.file.Path, boolean)} can't be imported
 * for a reason the user can fix, such as a wrong path or a file that isn't a valid client credentials file.
 */
public class CredentialImportException extends SyncException {

    /**
     * @param message the message to show the user.
     */
    public CredentialImportException(@NotNull String message) {
        super(message);
    }

    /**
     * @param message the message to show the user.
     * @param cause   the underlying failure, for the log file.
     */
    public CredentialImportException(@NotNull String message, @Nullable Throwable cause) {
        super(message, cause);
    }
}
