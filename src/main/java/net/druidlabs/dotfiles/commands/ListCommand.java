package net.druidlabs.dotfiles.commands;

import static io.github.andruid929.leutils.stringutil.StringFormatter.interpolate;

import java.util.Comparator;
import java.util.List;
import java.util.Set;

import net.druidlabs.dotfiles.Dotfile;
import net.druidlabs.dotfiles.Worker;
import net.druidlabs.dotfiles.util.UserNotification;
import picocli.CommandLine.Command;
import picocli.CommandLine.ExitCode;

/**
 * Command to list all currently managed dotfiles.
 * Displays a table with index, key, and the original file path for each entry, one row per dotfile, sorted by key. The
 * key column is as wide as the longest key, so the paths line up however long the keys are.
 */
@Command(name = "list", description = "List every saved dotfile")
public final class ListCommand extends CommandAction {

    @Override
    public Integer call() {
        Set<Dotfile> loadedDotfiles = Worker.getLoadedDotfilesSet();

        if (loadedDotfiles.isEmpty()) {
            UserNotification.notify("Nothing to see here... yet");
            UserNotification.notify("Use 'dotfiles save -f <file>' to save one");

            return ExitCode.OK;
        }

        int count = 0;

        List<Dotfile> sortedDotfiles = loadedDotfiles.stream()
                .sorted(Comparator.comparing(Dotfile::getKey))
                .toList();

        int keyWidth = sortedDotfiles.stream()
                .mapToInt(dotfile -> dotfile.getKey().length())
                .max()
                .orElse(0);

        keyWidth = Math.max(keyWidth, 3);

        String format = interpolate("%-5s %-{}s  %s", keyWidth);

        UserNotification.notify(format.formatted("Num", "Key", "Filepath"));
        UserNotification.notify(format.formatted("---", "---", "--------"));

        for (Dotfile dotfile : sortedDotfiles) {
            String formatted = format.formatted(++count, dotfile.getKey(), dotfile.getPathToFile());

            UserNotification.notify(formatted);
        }

        return ExitCode.OK;
    }

}
