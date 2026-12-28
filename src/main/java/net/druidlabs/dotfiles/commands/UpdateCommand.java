package net.druidlabs.dotfiles.commands;

import static io.github.andruid929.leutils.stringutil.StringFormatter.interpolate;
import static io.github.andruid929.leutils.stringutil.StringFormatter.interpolateAll;

import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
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
import picocli.CommandLine.Parameters;

/**
 * Command to update an existing dotfile entry.
 * Can be used to change the key, file path, or refresh the stored content from the disk.
 */
@Command(name = "update", description = "Update a saved file")
public final class UpdateCommand extends CommandAction {

    @Parameters(index = "0", description = "The key to update")
    String targetKey;

    @Option(names = {"-k", "--key"}, description = "The new key")
    String newKey = null;

    @Option(names = {"-p", "--path"}, description = "The new file path")
    String pathString = null;

    @Option(names = {"-d", "--no-read"}, description = "Only change the key or path, without re-reading the file")
    boolean doNotRead = false;

    @Option(names = "--template", negatable = true,
            description = "Make it a template, which 'place' only puts in a folder named with -p "
                    + "(--no-template undoes it)")
    Boolean template = null;

    @Override
    public Integer call() {
        String key = sanitiseKey(targetKey);

        //Checked after sanitiseKey, since a key such as '...' is blank only in its saved form
        if (key.isBlank()) {
            UserNotification.notifyFailure("Key cannot be blank");

            return ExitCode.USAGE;
        }

        if (isNoOp()) {
            UserNotification.notifyFailure("Nothing to change");
            UserNotification.notifyFailure("Give -k, -p or --[no-]template, or leave out -d to re-read the file");

            return ExitCode.USAGE;
        }

        Dotfile dotfile = Worker.getDotfile(key);

        if (dotfile == null) {
            notifyKeyNotFound(key);

            return ExitCode.USAGE;
        }

        String k = null;

        String[] pathParts = null;

        if (newKey != null) {
            k = sanitiseKey(newKey);

            if (k.isBlank()) {
                UserNotification.notifyFailure("New key cannot be blank");

                return ExitCode.USAGE;
            }

            if (k.equalsIgnoreCase(key)) {
                UserNotification.notify("Key already set to '{}'", k);

                k = null;

            } else if (Worker.getDotfile(k) != null) {
                notifyKeyTaken(k);

                return ExitCode.USAGE;
            }
        }

        if (pathString != null) {
            //Checked on the typed text, since sanitise drops the separator and '~/missing/' would become a file
            if (PathUtil.endsWithSeparator(pathString)) {
                UserNotification.notifyFailure("Cannot use '{}' as the path of '{}' because it ends in a separator, "
                        + "so it names a folder. Give -p the path of the file itself", pathString.strip(), key);

                return ExitCode.USAGE;
            }

            Path newPath = Path.of(sanitise(pathString));

            //-p names the file itself, so a folder would leave a dotfile 'place' can never put back
            if (Files.isDirectory(newPath)) {
                UserNotification.notifyFailure("Cannot use '{}' as the path of '{}' because that's a folder, "
                        + "not a file", newPath, key);

                return ExitCode.USAGE;
            }

            try {
                pathParts = PathUtil.getPathAndFile(newPath);

            } catch (IllegalArgumentException e) {
                UserNotification.notifyFailure(e.getMessage());

                return ExitCode.USAGE;
            }

            if (Path.of(pathParts[0], pathParts[1]).equals(dotfile.getPathToFile())) {
                UserNotification.notify("Path already set to '{}'", dotfile.getPathToFile());

                pathParts = null;
            }
        }

        Boolean newTemplate = null;

        if (template != null) {
            if (template == dotfile.isTemplate()) {

                String message = template ? "'{}' is already a template" : "'{}' isn't a template";

                UserNotification.notify(message, key);

            } else {
                newTemplate = template;
            }
        }

        if (!readsFile() && k == null && pathParts == null && newTemplate == null) {
            //The flag alone was asked for and it already has it: answered above, as a re-read that finds nothing is
            if (onlyTheFlag()) {
                return ExitCode.OK;
            }

            UserNotification.notifyFailure("Nothing to change");
            UserNotification.notifyFailure("Give -k, -p or --[no-]template, or leave out -d to re-read the file");

            return ExitCode.USAGE;
        }

        String contents = null;

        if (readsFile()) {
            Path fileToRead = pathParts == null ? dotfile.getPathToFile() : Path.of(pathParts[0], pathParts[1]);

            //Only the saved path can be a folder here, since -p was checked above: one put there by hand, or by a build
            //that let 'update -d -p' take a folder
            if (Files.isDirectory(fileToRead)) {
                UserNotification.notifyFailure("Cannot update contents because '{}' is a folder, not a file",
                        fileToRead);
                UserNotification.notifyFailure("Use 'dotfiles update {} -p <file>' to read it from a file", key);

                return ExitCode.USAGE;
            }

            try {
                contents = readContents(fileToRead);

            } catch (BlankValueException e) {
                UserNotification.notifyFailure("{}, cannot update dotfile", e.getMessage());

                return ExitCode.USAGE;

            } catch (NoSuchFileException e) {
                String message = interpolate("Cannot update contents because the file '{}' does not exist",
                        fileToRead);

                notifyAndLogFailure(message);

                //The saved file is gone, rather than a mistyped -p, so say how to point the dotfile somewhere else
                if (pathParts == null) {
                    String hint = interpolateAll("Use 'dotfiles update {} -p <file>' to read it from another file, "
                            + "or 'dotfiles update {} -d -p <file>' to only change where it belongs", key);

                    UserNotification.notifyFailure(hint);
                }

                return ExitCode.USAGE;

            } catch (IOException e) {
                String message = ExceptionUtil.describeIOFailure(e, "Failed to update contents because {}",
                        "Failed to update contents, IO error occurred");

                notifyAndLogFailureWithException(message, e);

                return ExitCode.SOFTWARE;
            }

            //Nothing would be lost by replacing contents with the same contents, so there's nothing to ask
            if (contents.equals(dotfile.getFileContents())) {
                contents = null;

                if (k == null && pathParts == null && newTemplate == null) {
                    UserNotification.notify("'{}' is already up to date with '{}'", key, fileToRead);

                    return ExitCode.OK;
                }

            } else {
                String question = interpolate("Update '{}' and replace its saved contents with '{}'?", key,
                        fileToRead);

                if (!confirm(question)) {
                    UserNotification.notify("Update cancelled, nothing was changed");

                    return ExitCode.OK;
                }
            }
        }

        //Every change has been checked and the file read by now, so nothing below can leave the dotfile half updated

        if (k != null) {
            dotfile.setKey(k);

            notifyAndLog("Key '{}' updated to '{}'", key, k);
        }

        if (pathParts != null) {
            Path oldPath = dotfile.getPathToFile();

            dotfile.setFilePath(pathParts[0]);
            dotfile.setFilename(pathParts[1]);

            notifyAndLog("Path of '{}' updated from '{}' to '{}'", dotfile.getKey(), oldPath, dotfile.getPathToFile());
        }

        if (contents != null) {
            dotfile.setFileContents(contents);

            notifyAndLog("Updated the saved contents of '{}' from '{}'", dotfile.getKey(), dotfile.getPathToFile());
        }

        if (newTemplate != null) {
            dotfile.setTemplate(newTemplate);

            if (newTemplate) {
                notifyAndLog("'{}' is a template now, so 'place' needs a folder for it with -p", dotfile.getKey());

            } else {
                notifyAndLog("'{}' isn't a template anymore, so 'place' puts it back at '{}'", dotfile.getKey(),
                        dotfile.getPathToFile());
            }
        }

        return ExitCode.OK;
    }

    /**
     * Reads the file a dotfile's contents will be updated from.
     *
     * @param path the file to read.
     * @return the file's contents, never blank.
     * @throws IOException         if the file could not be read.
     * @throws BlankValueException if the file is blank.
     */
    private @NotNull String readContents(@NotNull Path path) throws IOException, BlankValueException {
        String contents = Files.readString(path);

        if (contents.isBlank()) {
            String message = interpolate("Dotfile at '{}' is empty", path);

            throw new BlankValueException(message);
        }

        return contents;
    }

    private boolean isNoOp() {
        return doNotRead && newKey == null && pathString == null && template == null;
    }

    /**
     * Whether this update re-reads the file: always, unless {@code -d} says not to or the template flag is the only
     * change asked for, which only changes the flag.
     */
    private boolean readsFile() {
        return !doNotRead && !onlyTheFlag();
    }

    private boolean onlyTheFlag() {
        return template != null && newKey == null && pathString == null;
    }
}
