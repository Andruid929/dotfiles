package net.druidlabs.dotfiles.commands;

import net.druidlabs.dotfiles.Worker;
import net.druidlabs.dotfiles.util.UserNotification;
import picocli.CommandLine.Command;
import picocli.CommandLine.ExitCode;
import picocli.CommandLine.Parameters;

/**
 * Command to remove a dotfile entry from the manager's internal storage.
 * Does NOT delete the physical file from the disk.
 */
@Command(name = "remove", description = "Remove a saved file")
public final class RemoveCommand extends CommandAction {

    @Parameters(index = "0", defaultValue = "", description = "The key of the dotfile to remove")
    String key;

    @Override
    public Integer call() {
        String dotfileKey = sanitiseKey(key);

        //Checked after sanitiseKey, since a key such as '...' is blank only in its saved form
        if (dotfileKey.isBlank()) {
            UserNotification.notifyFailure("It's hard to remove an element whose key I don't know");

            return ExitCode.USAGE;
        }

        // Checked before asking, so the user never answers yes to something that can only fail
        if (Worker.getDotfile(dotfileKey) == null) {
            notifyKeyNotFound(dotfileKey);

            return ExitCode.USAGE;
        }

        UserNotification.notify("I hope it goes without saying that there's no Ctrl+Z for this operation");

        if (!confirm("Are you sure?")) {
            UserNotification.notify("Remove operation cancelled");

            return ExitCode.OK;
        }

        Worker.removeDotfile(dotfileKey);

        notifyAndLog("Successfully removed file with key '{}'", dotfileKey);

        return ExitCode.OK;
    }

}
