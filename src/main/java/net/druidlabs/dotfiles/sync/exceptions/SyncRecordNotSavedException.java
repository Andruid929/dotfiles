package net.druidlabs.dotfiles.sync.exceptions;

/**
 * Thrown when a push got as far as recording what it did, but the sync record ({@code .sync}) couldn't be written. The
 * old record is kept, so it still describes the sync before, and nothing is left inconsistent: pushing again before
 * changing anything finds both sides matching and records it. The message says whether anything was uploaded.
 * <p>
 * Commands exit {@code SOFTWARE} for it, as for other {@link SyncException}s, since the failure is on this machine. Its
 * own type lets the command word it differently.
 */
public class SyncRecordNotSavedException extends SyncException {

    /**
     * @param message the message to show the user.
     */
    public SyncRecordNotSavedException(String message) {
        super(message);
    }

    /**
     * @param message the message to show the user.
     * @param cause   the underlying failure, for the log file.
     */
    public SyncRecordNotSavedException(String message, Throwable cause) {
        super(message, cause);
    }
}
