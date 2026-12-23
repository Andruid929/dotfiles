package net.druidlabs.dotfiles.exceptions;

import static io.github.andruid929.leutils.stringutil.StringFormatter.interpolate;

import com.fasterxml.jackson.core.JsonProcessingException;

import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.stream.Collectors;

/**
 * Exception thrown when an entry in a save file is {@code null} rather than a dotfile, as a hand edit or another tool
 * can leave it. It's found after parsing, so Jackson gives no position, and the message names the entries by number
 * instead, counting from 1. It is a {@link JsonProcessingException} so that anything already handling a file that
 * can't be parsed handles it the same way.
 */
public class NullEntriesException extends JsonProcessingException {

    /**
     * Which entries are {@code null}, counting from 1, in order.
     */
    private final List<Integer> entryNumbers;

    /**
     * @param entryNumbers which entries are {@code null}, counting from 1, in order. The message names them, such as
     *                     {@code Entry 2 is null} or {@code Entries 1, 3 are null}.
     */
    public NullEntriesException(@NotNull List<Integer> entryNumbers) {
        this.entryNumbers = List.copyOf(entryNumbers);

        String numbers = entryNumbers.stream().map(String::valueOf).collect(Collectors.joining(", "));

        String message = (entryNumbers.size() == 1)
                ? interpolate("Entry {} is null", numbers)
                : interpolate("Entries {} are null", numbers);

        super(message);
    }

    /**
     * @return which entries are {@code null}, counting from 1, in order.
     */
    public List<Integer> getEntryNumbers() {
        return entryNumbers;
    }
}
