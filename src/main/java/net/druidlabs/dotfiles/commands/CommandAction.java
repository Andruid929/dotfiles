package net.druidlabs.dotfiles.commands;

import static io.github.andruid929.leutils.stringutil.StringFormatter.interpolate;

import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.Scanner;
import java.util.concurrent.Callable;

import net.druidlabs.dotfiles.util.KeyUtil;
import net.druidlabs.dotfiles.util.PathUtil;
import net.druidlabs.dotfiles.util.UserNotification;
import picocli.CommandLine.Option;

/**
 * Base class for all dotfiles commands.
 * Provides common utility methods like input sanitisation and logging.
 */
public abstract class CommandAction implements Callable<Integer> {

    // Shared and never closed, since closing it would also close System.in for any later prompt
    private static final Scanner INPUT = new Scanner(System.in);

    /**
     * Logger named after the concrete command class. It writes to the log file only, so use the
     * {@code notifyAndLog} helpers or {@link UserNotification} for anything the user should see.
     */
    protected final Logger LOGGER = LoggerFactory.getLogger(this.getClass());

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
    @NotNull
    protected final String sanitise(@NotNull String path) {
        Path currentFolder = Path.of("").toAbsolutePath();

        return PathUtil.resolveUserPath(path, currentFolder).toString();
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

            switch (INPUT.nextLine().trim().toLowerCase()) {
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
