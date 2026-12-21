package net.druidlabs.dotfiles.exceptions;

import static io.github.andruid929.leutils.stringutil.StringFormatter.interpolate;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;

/**
 * Exception thrown when a backup's contents no longer match its name. A backup is named after the hash of exactly what
 * it holds, so any change to the file, even a reformat or a newline an editor added, shows up here, and nothing in it
 * can be trusted to be what was backed up. The message names the backup and never quotes it, since a backup can hold
 * secrets.
 */
public class BackupDamagedException extends IOException {

    /**
     * The hash the backup is named after.
     */
    private final String hash;

    /**
     * @param hash  the hash the backup is named after.
     * @param cause what found the damage, such as bytes that aren't UTF-8, or {@code null} when the hash didn't match.
     */
    public BackupDamagedException(@NotNull String hash, @Nullable Throwable cause) {
        super(interpolate("Backup {}.json doesn't match its name, so it was damaged or edited", hash), cause);

        this.hash = hash;
    }

    /**
     * @return the hash the backup is named after.
     */
    public String getHash() {
        return hash;
    }
}
