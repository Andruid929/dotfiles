package net.druidlabs.dotfiles.commands;

import static io.github.andruid929.leutils.stringutil.StringFormatter.interpolate;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import net.druidlabs.dotfiles.Dotfile;
import net.druidlabs.dotfiles.util.ExceptionUtil;
import net.druidlabs.dotfiles.util.PathUtil;
import net.druidlabs.dotfiles.util.UserNotification;
import picocli.CommandLine.Command;
import picocli.CommandLine.ExitCode;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/**
 * Command to restore a dotfile from the internal storage to its original or an overridden location.
 * Includes a confirmation step before overwriting existing files.
 */
@Command(name = "place", description = "Place the file at the location saved")
public final class PlaceCommand extends CommandAction {

    /**
     * The key of the dotfile to place, as typed; {@link #findDotfile} sanitises it.
     */
    @Parameters(index = "0", paramLabel = "<key>", description = "The key of the file to place")
    String targetKey;

    /**
     * {@code -p}: where to place it instead of where it belongs, like {@code cp}'s destination: an existing folder gets
     * the saved filename inside it, anything else is the file's own path. {@code null} when not given.
     */
    @Option(names = {"-p", "--path"}, paramLabel = "<path>",
            description = "Place at this file, or in this folder under the saved filename")
    String pathOverride = null;

    /**
     * {@code -c}: create any missing folders on the way to the file instead of refusing.
     */
    @Option(names = {"-c", "--create-folders"}, description = "Create any missing folders when placing")
    boolean createMissingDir = false;

    @Override
    public Integer call() {
        Dotfile dotfile = findDotfile(targetKey);

        if (dotfile == null) {
            return ExitCode.USAGE;
        }

        Path filePath = validateOverridePath(dotfile.getPathToFile());

        Path folder = filePath.getParent();

        // Checked before asking, so the user never answers yes to something that can only fail
        if (folder != null && Files.exists(folder) && !Files.isDirectory(folder)) {
            UserNotification.notifyFailure("Cannot place '{}' in '{}' because that's a file, not a folder",
                    filePath.getFileName(), folder);

            return ExitCode.USAGE;
        }

        boolean folderMissing = folder != null && Files.notExists(folder);

        if (folderMissing && !createMissingDir) {
            UserNotification.notifyFailure("The folder '{}' doesn't exist, add -c to create it", folder);

            return ExitCode.USAGE;
        }

        if (Files.isDirectory(filePath)) {
            UserNotification.notifyFailure("Cannot place '{}' at '{}' because that's a folder, not a file",
                    dotfile.getFilename(), filePath);

            if (pathOverride == null) {
                UserNotification.notifyFailure("Use -p to place it somewhere else");

            } else {
                UserNotification.notifyFailure("Give -p the path of the file to place it under another name");
            }

            return ExitCode.USAGE;
        }

        boolean overwriting = Files.exists(filePath);

        String question;

        if (overwriting) {
            question = interpolate("File '{}' already exists, this operation will overwrite it. Are you sure?",
                    filePath);

        } else if (folderMissing) {
            question = interpolate("I am about to create '{}' in '{}', along with any missing folders, continue?",
                    filePath.getFileName(), folder);

        } else {
            question = interpolate("I am about to create '{}' in '{}', continue?", filePath.getFileName(), folder);
        }

        if (!confirm(question)) {
            UserNotification.notify("Place cancelled, nothing was written");

            // Only when it was the saved file being overwritten, since that's the file 'update' reads
            if (overwriting && pathOverride == null) {
                UserNotification.notify("Use 'dotfiles update {}' to save that file's contents first, then you can "
                        + "safely overwrite it", dotfile.getKey());
            }

            return ExitCode.OK;
        }

        try {
            //Only with -c by now, since a missing folder without it was refused above
            if (folderMissing) {
                Files.createDirectories(folder);
            }

            placeFile(dotfile.getFileContents(), filePath);

        } catch (IOException e) {
            String message = ExceptionUtil.withReason(e, "Oof tough luck, something bad happened while placing file");

            UserNotification.notifyFailure(message);

            String logMessage = interpolate("Error placing dotfile with key '{}' at '{}'", dotfile.getKey(), filePath);

            LOGGER.error(logMessage, e);

            return ExitCode.SOFTWARE;
        }

        return ExitCode.OK;
    }

    /**
     * Writes {@code contents} to {@code file}, creating it if needed and overwriting it otherwise.
     * The file's folder must already exist.
     *
     * @throws IOException if the file could not be created or written.
     */
    private void placeFile(String contents, Path file) throws IOException {
        Files.writeString(file, contents);

        notifyAndLog("Successfully placed '{}' in '{}'", file.getFileName(), file.getParent());
    }

    /**
     * Works out where to place the file, the way {@code cp} treats its destination. Without {@code -p} it is the saved
     * path. A {@code -p} naming an existing folder ({@code .} included), or ending in a separator, places the saved
     * filename inside it; anything else is the path of the file itself. A relative path is resolved against the
     * current folder. A {@code -p} ending in a separator that's a file, or a folder that's missing without {@code -c},
     * is then refused by the checks on the file's folder, as {@code cp} refuses it.
     *
     * @param def the saved path.
     * @return the path to place the file at.
     */
    private Path validateOverridePath(Path def) {
        if (pathOverride == null) {
            return def;
        }

        Path path = sanitise(pathOverride);

        //Checked on the typed text, since sanitise drops the separator: '~/missing/' would otherwise be a file
        if (Files.isDirectory(path) || PathUtil.endsWithSeparator(pathOverride)) {
            return path.resolve(def.getFileName());
        }

        return path;
    }
}
