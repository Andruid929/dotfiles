package net.druidlabs.dotfiles.util;

import static io.github.andruid929.leutils.stringutil.StringFormatter.interpolate;

import com.fasterxml.jackson.core.JsonLocation;
import com.fasterxml.jackson.core.JsonProcessingException;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.NoSuchFileException;
import java.nio.file.NotDirectoryException;
import java.util.Locale;

import net.druidlabs.dotfiles.exceptions.BlankValueException;
import net.druidlabs.dotfiles.exceptions.DuplicateKeysException;
import net.druidlabs.dotfiles.exceptions.NullDocumentException;
import net.druidlabs.dotfiles.exceptions.NullEntriesException;
import net.druidlabs.dotfiles.transformer.JsonHandler;

/**
 * Utility class for turning exceptions into user-facing messages: filesystem failures, and JSON that couldn't be read
 * as dotfiles, described without quoting any of it.
 */
public final class ExceptionUtil {

    private ExceptionUtil() {
        //Utility classes cannot be instantiated
    }

    /**
     * @param e the exception to describe.
     * @return a short, capitalised reason for {@code e}, for user-facing messages, or {@code "Filesystem error"} for a
     * kind of failure it doesn't recognise.
     */
    @Contract(pure = true)
    public static @NotNull String getFileSystemExceptionReason(@NotNull FileSystemException e) {
        String reason = knownReason(e);

        return (reason == null) ? "Filesystem error" : reason;
    }

    /**
     * @param e the exception to describe.
     * @return a short, capitalised reason for {@code e}, or {@code null} for a kind of failure this doesn't recognise.
     * The OS's own reason is never used, since it can't be worded into a sentence and Windows translates it.
     */
    @Contract(pure = true)
    private static @Nullable String knownReason(@NotNull FileSystemException e) {
        return switch (e) {
            case AccessDeniedException _ -> "Access has been denied";
            case DirectoryNotEmptyException _ -> "Folder is not empty";
            case FileAlreadyExistsException _ -> "File already exists";
            case NoSuchFileException _ -> "File does not exist";
            case NotDirectoryException _ -> "The program expected a folder";
            default -> null;
        };
    }

    /**
     * Builds a user-facing message for an {@link IOException}, describing the reason when it is a
     * {@link FileSystemException} of a kind {@link #getFileSystemExceptionReason} recognises, and falling back
     * otherwise, since "because filesystem error" says nothing and doesn't read as a sentence. The log keeps the full
     * exception either way.
     *
     * @param e        the exception to describe.
     * @param template message template with a single {@code {}} placeholder for the lowercased reason,
     *                 used when {@code e} is a {@link FileSystemException}.
     * @param fallback message used when {@code e} is not a {@link FileSystemException}, or is one of a kind with no
     *                 known reason.
     * @return the resulting message.
     */
    @Contract(pure = true)
    public static @NotNull String describeIOFailure(@NotNull IOException e, @NotNull String template, @NotNull String fallback) {
        String reason = (e instanceof FileSystemException fse) ? knownReason(fse) : null;

        if (reason != null) {
            return interpolate(template, reason.toLowerCase(Locale.ROOT));
        }

        return fallback;
    }

    /**
     * Describes why some JSON couldn't be read as dotfiles, for the user, without quoting any of it: the JSON can hold
     * secrets, and Jackson's own messages can quote the token they stopped at (a value that lost its quotes in a hand
     * edit, say). Only messages this program writes are used, with the line and column Jackson reports.
     *
     * @param e the failure from {@link JsonHandler#deserialiseToSet(String)}.
     * @return the duplicate keys ("Duplicate key: vimrc"), the entries that are {@code null} ("Entry 2 is null"), a
     * missing or blank value with where it is ("File contents are required (near line 6, column 3)"), or where the
     * JSON breaks ("Check near line 5, column 5"); {@code null} if Jackson gave no position and there's no message of
     * this program's own to show.
     */
    public static @Nullable String describeParseFailure(@NotNull JsonProcessingException e) {
        //All three are found after parsing, so they have no position, and their messages are this program's own
        if (e instanceof DuplicateKeysException || e instanceof NullEntriesException
                || e instanceof NullDocumentException) {
            return e.getMessage();
        }

        String position = describePosition(e.getLocation());

        if (e.getCause() instanceof BlankValueException blank) {
            return (position == null)
                    ? blank.getMessage()
                    : interpolate("{} ({})", blank.getMessage(), position);
        }

        return (position == null) ? null : "Check " + position;
    }

    /**
     * @param location where Jackson stopped, or {@code null}.
     * @return {@code near line N, column M}, or {@code null} if the location is missing or unknown. "Near", because
     * Jackson reports where it stopped reading, which can be just past the mistake: a missing comma is reported at the
     * start of the next field.
     */
    private static @Nullable String describePosition(@Nullable JsonLocation location) {
        if (location == null || location.getLineNr() < 1) {
            return null;
        }

        return interpolate("near line {}, column {}", location.getLineNr(), location.getColumnNr());
    }
}
