package net.druidlabs.dotfiles.commands;

import java.util.Comparator;
import java.util.List;
import java.util.Set;

import net.druidlabs.dotfiles.Dotfile;
import net.druidlabs.dotfiles.Worker;
import net.druidlabs.dotfiles.util.UserNotification;
import picocli.CommandLine.Command;
import picocli.CommandLine.ExitCode;
import picocli.CommandLine.Option;

/**
 * Command to list all currently managed dotfiles.
 * Displays a table with index, key, and the original file path for each entry, one row per dotfile, sorted by key. The
 * key column is as wide as the longest key, so the paths line up however long the keys are.
 */
@Command(name = "list", description = "List all saved files")
public final class ListCommand extends CommandAction {

    @Option(names = "--templates", description = "Only list templates")
    boolean templatesOnly = false;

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
                .filter(dotfile -> !templatesOnly || dotfile.isTemplate())
                .sorted(Comparator.comparing(Dotfile::getKey))
                .toList();

        //Only --templates can leave nothing here, since a set with no dotfiles at all returned above
        if (sortedDotfiles.isEmpty()) {
            UserNotification.notify("No template dotfiles to see here... yet");
            UserNotification.notify("Use 'dotfiles save -f <file> --template' to save one");

            return ExitCode.OK;
        }

        int keyWidth = sortedDotfiles.stream()
                .mapToInt(dotfile -> dotfile.getKey().length())
                .max()
                .orElse(0);

        keyWidth = Math.max(keyWidth, 3);

        String format = "%-5s %-" + keyWidth + "s  %s";

        UserNotification.notify(format.formatted("Num", "Key", "Filepath"));
        UserNotification.notify(format.formatted("---", "---", "--------"));

        for (Dotfile dotfile : sortedDotfiles) {
            String formatted = format.formatted(++count, dotfile.getKey(), dotfile.getPathToFile());

            if (dotfile.isTemplate()) {
                UserNotification.notify(formatted + " (template)");

            } else {
                UserNotification.notify(formatted);
            }
        }

        return ExitCode.OK;
    }

}
