package net.druidlabs.dotfiles.commands;

import static io.github.andruid929.leutils.stringutil.StringFormatter.interpolate;

import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import net.druidlabs.dotfiles.Dotfile;
import net.druidlabs.dotfiles.Worker;
import net.druidlabs.dotfiles.exceptions.BlankValueException;
import net.druidlabs.dotfiles.util.ExceptionUtil;
import net.druidlabs.dotfiles.util.PathUtil;
import net.druidlabs.dotfiles.util.UserNotification;
import picocli.CommandLine.Command;
import picocli.CommandLine.ExitCode;
import picocli.CommandLine.Option;

/**
 * Command to save a new configuration file into the dotfiles manager.
 * Reads the content of the specified file and stores it with a unique key.
 */
@Command(name = "save", description = "Save new config")
public final class SaveCommand extends CommandAction {

    @Option(names = {"-k", "--key"}, description = "The key for this file, made from its filename if left out")
    String key;

    @Option(names = {"-f", "--file"}, required = true, description = "Where the file is located")
    String filePath;

    @Option(names = "--template",
            description = "Save it as a template, which 'place' only puts in a folder named with -p")
    boolean template = false;

    @Override
    public Integer call() {
        try {
            Path fileToRead;

            try {
                fileToRead = getFilePathToRead();

            } catch (CommandUsageException e) {
                UserNotification.notifyFailure(e.getMessage());

                return ExitCode.USAGE;
            }

            String content;

            try {
                content = Files.readString(fileToRead);

            } catch (IOException e) {
                String message = ExceptionUtil.describeIOFailure(e, "Failed to read target file because {}",
                        "Failed to read target file");

                notifyAndLogFailureWithException(message, e);

                return ExitCode.SOFTWARE;
            }

            //Without -k the filename is the key, in the same saved form as a typed one: .tmux.conf is tmux_conf
            String sanitisedKey = sanitiseKey(key == null ? fileToRead.getFileName().toString() : key);

            if (sanitisedKey.isBlank()) {
                if (key == null) {
                    UserNotification.notifyFailure("Couldn't make a key from '{}', give one with -k",
                            fileToRead.getFileName());

                } else {
                    UserNotification.notifyFailure("Key cannot be blank or empty");
                }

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

            Dotfile dotfile = new Dotfile(sanitisedKey, content, fileLocation, filename, template);

            Worker.addDotfile(dotfile);

            notifyAndLog("Successfully added new file with key '{}'", dotfile.getKey());

        } catch (BlankValueException e) {
            UserNotification.notifyFailure("You left something blank: {}", e.getMessage());

            LOGGER.error("Error adding dotfile: ", e);

            return ExitCode.USAGE;
        }

        return ExitCode.OK;
    }

    /**
     * Resolves the {@code -f} value to the file to save.
     *
     * @return the expanded path to an existing file.
     * @throws CommandUsageException if the path is blank, is a folder or does not exist.
     */
    private @NotNull Path getFilePathToRead() throws CommandUsageException {
        if (filePath.isBlank()) {
            throw new CommandUsageException("Use the '-f' flag to direct me to the file I should read");
        }

        String expandedPath = sanitise(filePath);

        Path pathToFile = Path.of(expandedPath);

        if (Files.exists(pathToFile)) {

            if (Files.isDirectory(pathToFile)) {
                String message = interpolate("I'm called dotFILES not dotFOLDERS: '{}' is a folder", pathToFile);

                throw new CommandUsageException(message);
            }

            return pathToFile;
        }

        String message = interpolate("I cannot find the file '{}', you sure it exists?", pathToFile);

        throw new CommandUsageException(message);
    }

    private boolean isExistingKey(String key) {
        return Worker.getDotfile(key) != null;
    }
}
