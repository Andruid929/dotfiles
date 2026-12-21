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
import net.druidlabs.dotfiles.exceptions.ContentCheckException;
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
     * Builds a user-facing message for an {@link IOException}: {@code head}, then " because " and the reason when it's
     * a {@link FileSystemException} of a kind {@link #knownReason} recognises, then {@code tail}. Any other failure
     * gives {@code head} and {@code tail} alone, since "because filesystem error" says nothing, and the OS's own
     * reason, such as "Is a directory", is in the log (Windows translates it). The parts are joined as they are, never
     * interpolated, so a path holding {@code {}} is shown as it is.
     *
     * @param e    the exception to describe.
     * @param head what failed, such as "Failed to read '/home/me/.vimrc'".
     * @param tail what follows the reason, such as ", so nothing was pushed", or empty.
     * @return the message.
     */
    @Contract(pure = true)
    public static @NotNull String withReason(@NotNull IOException e, @NotNull String head, @NotNull String tail) {
        String reason = (e instanceof FileSystemException fse) ? knownReason(fse) : null;

        return (reason == null) ? head + tail : head + " because " + reason.toLowerCase(Locale.ROOT) + tail;
    }

    /**
     * As {@link #withReason(IOException, String, String)}, with nothing after the reason.
     *
     * @param e    the exception to describe.
     * @param head what failed, such as "Failed to read log file".
     * @return the message.
     */
    @Contract(pure = true)
    public static @NotNull String withReason(@NotNull IOException e, @NotNull String head) {
        return withReason(e, head, "");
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
        //Found after parsing, so they have no position, and their messages are this program's own
        if (e instanceof ContentCheckException) {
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
