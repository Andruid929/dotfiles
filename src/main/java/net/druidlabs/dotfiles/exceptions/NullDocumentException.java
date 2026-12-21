package net.druidlabs.dotfiles.exceptions;

import static io.github.andruid929.leutils.stringutil.StringFormatter.interpolate;

import com.fasterxml.jackson.core.JsonProcessingException;

import org.jetbrains.annotations.NotNull;

/**
 * Exception thrown when a whole file holds nothing but {@code null}, which Jackson reads as a {@code null} value
 * rather than an error, so it would otherwise surface as a {@code NullPointerException}. A hand edit or another tool
 * can leave it in {@code .files}, the remote save file or {@code .sync}. It is a {@link JsonProcessingException} so
 * that anything already handling a file that can't be parsed handles it the same way, and its message is this
 * program's own, since there's nothing in the file to quote.
 */
public class NullDocumentException extends JsonProcessingException {

    /**
     * @param expected what the file should hold, such as {@code a list of dotfiles}. The message is
     *                 {@code It holds null rather than a list of dotfiles}.
     */
    public NullDocumentException(@NotNull String expected) {
        super(interpolate("It holds null rather than {}", expected));
    }
}
