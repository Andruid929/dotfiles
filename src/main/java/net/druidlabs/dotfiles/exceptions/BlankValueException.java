package net.druidlabs.dotfiles.exceptions;

import org.jetbrains.annotations.NotNull;

/**
 * Thrown when a required value, such as a key or a file's contents, is missing or blank.
 */
public class BlankValueException extends IllegalArgumentException {

    /**
     * @param message a message naming the value that was missing or blank.
     */
    public BlankValueException(@NotNull String message) {
        super(message);
    }

}
