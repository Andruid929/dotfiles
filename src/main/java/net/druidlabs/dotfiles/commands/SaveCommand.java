package net.druidlabs.dotfiles.commands;

import java.nio.file.Path;

import net.druidlabs.dotfiles.Dotfile;
import net.druidlabs.dotfiles.Worker;
import net.druidlabs.dotfiles.exceptions.BlankValueException;
import net.druidlabs.dotfiles.util.PathUtil;
import net.druidlabs.dotfiles.util.UserNotification;
import picocli.CommandLine.Command;
import picocli.CommandLine.ExitCode;
import picocli.CommandLine.Option;

/**
 * Command to save a new configuration file into the dotfiles manager.
 * Reads the content of the specified file and stores it with a unique key.
 */
@Command(name = "save", description = "Save a file under a new key")
public final class SaveCommand extends CommandAction {

    /**
     * {@code -k}: the key to save it under, as typed. {@code null} when not given, and the filename is made into the
     * key.
     */
    @Option(names = {"-k", "--key"}, paramLabel = "<key>",
            description = "The key for this file, made from its filename if left out")
    String key;

    /**
     * {@code -f}: the file to read, as typed; {@link #sanitise} turns it into a path.
     */
    @Option(names = {"-f", "--file"}, paramLabel = "<file>", required = true, description = "Where the file is located")
    String filePath;

    @Override
    public Integer call() {
        if (filePath.isBlank()) {
            UserNotification.notifyFailure("Use the -f flag to direct me to the file I should read");

            return ExitCode.USAGE;
        }

        Path fileToRead = sanitise(filePath);

        SourceFile source = readSourceFile(fileToRead, null);

        String content = source.contents();

        if (content == null) {
            return source.exitCode();
        }

        try {

            //Without -k the filename is the key, in the same saved form as a typed one: .tmux.conf is tmux_conf
            String sanitisedKey = sanitiseKey(key == null ? fileToRead.getFileName().toString() : key);

            if (key == null && sanitisedKey.isBlank()) {
                UserNotification.notifyFailure("Couldn't make a key from '{}', give one with -k",
                        fileToRead.getFileName());

                return ExitCode.USAGE;

            } else if (key != null && refuseBlankKey(key, sanitisedKey)) {
                return ExitCode.USAGE;
            }

            if (isExistingKey(sanitisedKey)) {
                notifyKeyTaken(sanitisedKey);
                UserNotification.notifyFailure("Use 'dotfiles update {}' to update that dotfile instead", sanitisedKey);

                // A key made from the filename most likely clashed with another file of the same name
                if (key == null) {
                    UserNotification.notifyFailure("or give this one another key with -k");
                }

                return ExitCode.USAGE;
            }

            String[] fileAndPath = PathUtil.getPathAndFile(fileToRead);

            String fileLocation = fileAndPath[0];
            String filename = fileAndPath[1];

            Dotfile dotfile = new Dotfile(sanitisedKey, content, fileLocation, filename);

            Worker.addDotfile(dotfile);

            notifyAndLog("Successfully added new file with key '{}'", dotfile.getKey());

        } catch (BlankValueException e) {
            //A user mistake, so it isn't logged, as update doesn't log it either
            UserNotification.notifyFailure("You left something blank: {}", e.getMessage());

            return ExitCode.USAGE;
        }

        return ExitCode.OK;
    }

    /**
     * @param key a key in its saved form.
     * @return whether a dotfile is already saved under it.
     */
    private boolean isExistingKey(String key) {
        return Worker.getDotfile(key) != null;
    }
}
