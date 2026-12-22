package net.druidlabs.dotfiles.sync.exceptions;

/**
 * Thrown when the remote save file exists but can't be read as dotfiles: it isn't valid JSON, isn't a list of
 * dotfiles, holds only {@code null} or a {@code null} entry, or has a duplicate key, say after a hand edit on another
 * device. Nothing is written when it's thrown, and the user has to fix or delete the file on the provider's side, so
 * commands exit {@code USAGE} for it.
 */
public class RemoteUnreadableException extends SyncException {

    /**
     * @param message the message to show the user.
     */
    public RemoteUnreadableException(String message) {
        super(message);
    }

    /**
     * @param message the message to show the user.
     * @param cause   the underlying failure, for the log file.
     */
    public RemoteUnreadableException(String message, Throwable cause) {
        super(message, cause);
    }
}
