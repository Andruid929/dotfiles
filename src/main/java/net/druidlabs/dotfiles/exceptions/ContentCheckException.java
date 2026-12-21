package net.druidlabs.dotfiles.exceptions;

import com.fasterxml.jackson.core.JsonProcessingException;

import org.jetbrains.annotations.NotNull;

/**
 * A file that parsed as JSON, but whose contents failed a check made after parsing, such as two dotfiles with the same
 * key. It is a {@link JsonProcessingException} so that anything already handling a file that can't be parsed handles
 * it the same way. Jackson gives it no position, so its message is this program's own and is shown as it is
 * ({@link net.druidlabs.dotfiles.util.ExceptionUtil#describeParseFailure}); a new check made after parsing extends this
 * class so it's shown the same way.
 */
public abstract class ContentCheckException extends JsonProcessingException {

    /**
     * @param message what failed, worded for the user, never quoting the file.
     */
    protected ContentCheckException(@NotNull String message) {
        super(message);
    }
}
