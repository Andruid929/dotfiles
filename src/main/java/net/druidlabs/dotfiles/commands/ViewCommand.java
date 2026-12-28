package net.druidlabs.dotfiles.commands;

import static io.github.andruid929.leutils.stringutil.StringFormatter.interpolate;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;

import net.druidlabs.dotfiles.Worker;
import net.druidlabs.dotfiles.util.UserNotification;
import picocli.CommandLine.Command;
import picocli.CommandLine.ExitCode;
import picocli.CommandLine.Parameters;

/**
 * Command to view the details and content of a saved dotfile.
 * Displays the key, file path, and the full content of the dotfile.
 */
@Command(name = "view", description = "View details about a saved file")
public final class ViewCommand extends CommandAction {

    @Parameters(index = "0", description = "The key for the file to view")
    String key;

    @Override
    public Integer call() {
        String k = sanitiseKey(key);

        //Checked after sanitiseKey, since a key such as '...' is blank only in its saved form
        if (k.isBlank()) {
            UserNotification.notifyFailure("I cannot show a file without its key");

            return ExitCode.USAGE;
        }

        var dotfile = Worker.getDotfile(k);

        if (dotfile == null) {
            notifyKeyNotFound(k);

            return ExitCode.USAGE;
        }

        int keyWidth = Math.max(dotfile.getKey().length(), "Key".length());

        UserNotification.notify(formatData(keyWidth, "Key", "File location"));
        UserNotification.notify(formatData(keyWidth, dotfile.getKey(), dotfile.getPathToFile()));

        if (dotfile.isTemplate()) {
            UserNotification.notify("A template: place it with -p");
        }

        UserNotification.notify("--------------");
        UserNotification.notify(dotfile.getFileContents());

        return ExitCode.OK;
    }

    /**
     * Formats one row of the header in fixed-width columns: key, then file location.
     *
     * @param keyWidth the key column's width: the key's length, and never narrower than its heading.
     */
    @NotNull
    @Contract(pure = true)
    private String formatData(int keyWidth, @NotNull Object arg1, @NotNull Object arg2) {
        String format = interpolate("%-{}s  %s", keyWidth);

        return format.formatted(arg1, arg2);
    }
}
