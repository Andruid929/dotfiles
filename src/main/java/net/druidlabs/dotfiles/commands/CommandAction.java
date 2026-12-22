package net.druidlabs.dotfiles.commands;

import static io.github.andruid929.leutils.stringutil.StringFormatter.interpolate;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Scanner;
import java.util.concurrent.Callable;

import net.druidlabs.dotfiles.Dotfile;
import net.druidlabs.dotfiles.Worker;
import net.druidlabs.dotfiles.util.ExceptionUtil;
import net.druidlabs.dotfiles.util.KeyUtil;
import net.druidlabs.dotfiles.util.PathUtil;
import net.druidlabs.dotfiles.util.UserNotification;
import picocli.CommandLine.ExitCode;
import picocli.CommandLine.Option;

/**
 * Base class for all dotfiles commands.
 * Provides common utility methods like input sanitisation and logging.
 */
public abstract class CommandAction implements Callable<Integer> {

    /**
     * Reads the answers to {@link #confirm} prompts. Shared and never closed, since closing it would also close
     * {@code System.in} for any later prompt.
     */
    private static final Scanner INPUT = new Scanner(System.in);

    /**
     * Logger named after the concrete command class. It writes to the log file only, so use the
     * {@code notifyAndLog} helpers or {@link UserNotification} for anything the user should see.
     */
    protected final Logger LOGGER = LoggerFactory.getLogger(this.getClass());

    /**
     * {@code -h} or {@code --help} on every command: picocli prints the command's usage and exits.
     */
    @Option(names = {"-h", "--help"}, description = "Show this help message and exit", usageHelp = true)
    boolean help = false;

    /**
     * Trims a path given by the user, expands a leading {@code ~}, resolves a relative path against the current
     * folder and normalises it. Every path a user types must go through this, so a relative path means the same
     * file to every command.
     *
     * @param path the path to sanitise.
     * @return the full, sanitised path.
     */
    protected final @NotNull Path sanitise(@NotNull String path) {
        Path currentFolder = Path.of("").toAbsolutePath();

        return PathUtil.resolveUserPath(path, currentFolder);
    }

    /**
     * Puts a key given by the user in the form {@link net.druidlabs.dotfiles.Dotfile} saves keys in
     * ({@link KeyUtil#normalise}: no dots or whitespace at either end, each run of them inside as {@code _}, lower
     * case), so messages show a key as it's saved. Every command that takes a key must use this, so the same input
     * always finds the same dotfile, and {@code -k .tmux.conf} gives the same key as a {@code save} that makes it from
     * the filename.
     *
     * @param key the key to sanitise.
     * @return the sanitised key, blank if {@code key} was blank.
     */
    protected final @NotNull String sanitiseKey(@NotNull String key) {
        return KeyUtil.normalise(key);
    }

    /**
     * Asks the user a yes/no question, asking again until they answer y, yes, n or no in any case.
     * If input ends before a valid answer, such as Ctrl-D or piped input running out, the answer is taken as no.
     *
     * @param question the question to ask, without the {@code (y/n)} suffix.
     * @return {@code true} if the user answered yes.
     */
    protected final boolean confirm(@NotNull String question) {
        while (true) {
            System.out.print(question + " (y/n): ");

            if (!INPUT.hasNextLine()) {
                System.out.println();

                return false;
            }

            switch (INPUT.nextLine().trim().toLowerCase(Locale.ROOT)) {
                case "y", "yes" -> {
                    return true;
                }

                case "n", "no" -> {
                    return false;
                }

                default -> {
                    // Ask again
                }
            }
        }
    }

    /**
     * Looks up the dotfile a command was given the key of, through {@link #sanitiseKey}, and reports why when there's
     * none: a key that's blank in its saved form ({@link #refuseBlankKey}), or one nothing is saved under
     * ({@link #notifyKeyNotFound}). The caller exits {@code USAGE} when it returns {@code null}.
     *
     * @param typedKey the key as typed.
     * @return the dotfile held in the session, or {@code null} if there's none, which was reported.
     */
    protected final @Nullable Dotfile findDotfile(@NotNull String typedKey) {
        String key = sanitiseKey(typedKey);

        if (refuseBlankKey(typedKey, key)) {
            return null;
        }

        Dotfile dotfile = Worker.getDotfile(key);

        if (dotfile == null) {
            notifyKeyNotFound(key);
        }

        return dotfile;
    }

    /**
     * Refuses a key that's blank in its saved form, worded the same by every command that takes one. It's checked
     * after {@link #sanitiseKey}, since a key such as {@code ...} is blank only in its saved form. The caller exits
     * {@code USAGE} when it returns {@code true}.
     *
     * @param typedKey the key as typed.
     * @param savedKey the same key after {@link #sanitiseKey}.
     * @return {@code true} if the key is blank, which was reported.
     */
    protected final boolean refuseBlankKey(@NotNull String typedKey, @NotNull String savedKey) {
        if (!savedKey.isBlank()) {
            return false;
        }

        if (typedKey.isBlank()) {
            UserNotification.notifyFailure("I can't do anything without a key");

        } else {
            UserNotification.notifyFailure("'{}' leaves me no key once the whitespace and dots at its ends are "
                    + "removed", typedKey.strip());
        }

        return true;
    }

    /**
     * Tells the user no dotfile is saved under {@code key} and how to see the keys that are, worded the same by every
     * command that looks a key up. The caller exits {@code USAGE}.
     *
     * @param key the key as looked up, after {@link #sanitiseKey}.
     */
    protected final void notifyKeyNotFound(@NotNull String key) {
        UserNotification.notifyFailure("No dotfile is saved under '{}'", key);
        UserNotification.notifyFailure("Use 'dotfiles list' to see the saved keys");
    }

    /**
     * Tells the user a dotfile is already saved under {@code key}, worded the same by every command that refuses a
     * taken key. The caller adds what to do instead and exits {@code USAGE}.
     *
     * @param key the key, after {@link #sanitiseKey}.
     */
    protected final void notifyKeyTaken(@NotNull String key) {
        UserNotification.notifyFailure("A dotfile is already saved under '{}'", key);
    }

    /**
     * Reads a file whose contents go into a dotfile, for {@code save} and {@code update}, and reports why when it
     * can't, so both say the same for the same problem. A folder, a missing file, a file that isn't UTF-8 text and an
     * empty one are the user's to fix and exit {@code USAGE}; any other failure to read is logged and exits
     * {@code SOFTWARE}.
     *
     * @param file     the file to read, already through {@link #sanitise}.
     * @param pathHint a line to show after a folder or a missing file, such as how to point the dotfile at another
     *                 file, or {@code null} for none.
     * @return the contents, never blank, or, with no contents, the exit code for the failure just reported.
     */
    protected final @NotNull SourceFile readSourceFile(@NotNull Path file, @Nullable String pathHint) {
        String unusablePath = null;

        if (Files.isDirectory(file)) {
            unusablePath = "I'm called dotFILES not dotFOLDERS: '{}' is a folder";

        } else {
            try {
                String contents = Files.readString(file);

                if (!contents.isBlank()) {
                    return new SourceFile(contents, ExitCode.OK);
                }

                UserNotification.notifyFailure("'{}' is empty, and I can't save a dotfile with nothing in it", file);

                return new SourceFile(null, ExitCode.USAGE);

            } catch (NoSuchFileException e) {
                unusablePath = "I cannot find the file '{}', you sure it exists?";

            } catch (CharacterCodingException e) {
                UserNotification.notifyFailure("I can only save text, and '{}' isn't UTF-8 text", file);

                return new SourceFile(null, ExitCode.USAGE);

            } catch (IOException e) {
                String failed = "Failed to read '" + file + "'";

                notifyAndLogFailureWithException(ExceptionUtil.withReason(e, failed), e);

                return new SourceFile(null, ExitCode.SOFTWARE);
            }
        }

        UserNotification.notifyFailure(unusablePath, file);

        if (pathHint != null) {
            UserNotification.notifyFailure(pathHint);
        }

        return new SourceFile(null, ExitCode.USAGE);
    }

    /**
     * What {@link #readSourceFile} gave.
     *
     * @param contents the file's contents, never blank, or {@code null} if it couldn't be used, which was reported.
     * @param exitCode {@code OK} with contents, otherwise the code the command returns.
     */
    protected record SourceFile(@Nullable String contents, int exitCode) {
    }

    /**
     * Shows a message to the user and writes it to the log file at info level.
     *
     * @param message the message, with {@code {}} placeholders for {@code args}.
     * @param args    the values for the placeholders.
     */
    protected final void notifyAndLog(String message, Object... args) {
        UserNotification.notify(message, args);
        LOGGER.info(message, args);
    }

    /**
     * Shows an error to the user on stderr and writes it to the log file at error level.
     *
     * @param errorMessage the message, with {@code {}} placeholders for {@code args}.
     * @param args         the values for the placeholders.
     */
    protected final void notifyAndLogFailure(String errorMessage, Object... args) {
        UserNotification.notifyFailure(errorMessage, args);
        LOGGER.error(errorMessage, args);
    }

    /**
     * Shows an error to the user on stderr and writes it to the log file with the exception's stack trace,
     * which the user never sees.
     *
     * @param errorMessage the message, with {@code {}} placeholders for {@code args}.
     * @param e            the exception to log.
     * @param args         the values for the placeholders.
     */
    protected final void notifyAndLogFailureWithException(String errorMessage, Exception e, Object... args) {
        UserNotification.notifyFailure(errorMessage, args);

        String logMessage = interpolate(errorMessage, args);

        LOGGER.error(logMessage, e);
    }

}
