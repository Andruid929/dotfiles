package net.druidlabs.dotfiles.commands;

import static io.github.andruid929.leutils.stringutil.StringFormatter.interpolate;
import static io.github.andruid929.leutils.stringutil.StringFormatter.interpolateAll;

import java.nio.file.Files;
import java.nio.file.Path;

import net.druidlabs.dotfiles.Dotfile;
import net.druidlabs.dotfiles.Worker;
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
@Command(name = "update", description = "Re-read a dotfile's file, rename it or change where it belongs")
public final class UpdateCommand extends CommandAction {

    /**
     * The key of the dotfile to update, as typed; {@link #findDotfile} sanitises it.
     */
    @Parameters(index = "0", paramLabel = "<key>", description = "The key to update")
    String key;

    /**
     * {@code -k}: the key to rename it to, as typed. {@code null} when not given.
     */
    @Option(names = {"-k", "--key"}, paramLabel = "<new-key>", description = "The new key")
    String newKey;

    /**
     * {@code -p}: the path of the file it now belongs at, which is read unless {@code -d} is given. {@code null} when
     * not given.
     */
    @Option(names = {"-p", "--path"}, paramLabel = "<new-path>", description = "The new file path")
    String pathString;

    /**
     * {@code -d}: change only the key or the path, without re-reading the file.
     */
    @Option(names = {"-d", "--no-read"}, description = "Only change the key or path, without re-reading the file")
    boolean doNotRead;

    @Override
    public Integer call() {
        Dotfile dotfile = findDotfile(key);

        if (dotfile == null) {
            return ExitCode.USAGE;
        }

        //Kept, since setKey below changes the dotfile's
        String savedKey = dotfile.getKey();

        String k = null;

        Path newFile = null;

        if (newKey != null) {
            k = sanitiseKey(newKey);

            if (refuseBlankKey(newKey, k)) {
                return ExitCode.USAGE;
            }

            if (k.equalsIgnoreCase(savedKey)) {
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
                        + "so it names a folder. Give -p the path of the file itself", pathString.strip(), savedKey);

                return ExitCode.USAGE;
            }

            Path newPath = sanitise(pathString);

            //-p names the file itself, so a folder would leave a dotfile 'place' can never put back
            if (Files.isDirectory(newPath)) {
                UserNotification.notifyFailure("Cannot use '{}' as the path of '{}' because that's a folder, "
                        + "not a file", newPath, savedKey);

                return ExitCode.USAGE;
            }

            //A root that isn't a folder, such as a missing drive's 'Z:\', names no file, which setPathToFile refuses
            if (newPath.getFileName() == null) {
                UserNotification.notifyFailure("Cannot use '{}' as the path of '{}' because it names no file", newPath,
                        savedKey);

                return ExitCode.USAGE;
            }

            if (newPath.equals(dotfile.getPathToFile())) {
                UserNotification.notify("Path already set to '{}'", dotfile.getPathToFile());

            } else {
                newFile = newPath;
            }
        }

        if (doNotRead && k == null && newFile == null) {
            UserNotification.notifyFailure("Nothing to change");
            UserNotification.notifyFailure("Give -k or -p, or leave out -d to re-read the file");

            return ExitCode.USAGE;
        }

        String contents = null;

        if (!doNotRead) {
            Path fileToRead = (newFile == null) ? dotfile.getPathToFile() : newFile;

            //A saved path that's gone or a folder (put there by hand, or by a build that let 'update -d -p' take one)
            //rather than a mistyped -p, so say how to point the dotfile somewhere else
            String pathHint = (newFile != null) ? null
                    : interpolateAll("Use 'dotfiles update {} -p <file>' to read it from another file, or 'dotfiles "
                    + "update {} -d -p <file>' to only change where it belongs", savedKey);

            SourceFile source = readSourceFile(fileToRead, pathHint);

            contents = source.contents();

            if (contents == null) {
                return source.exitCode();
            }

            //Nothing would be lost by replacing contents with the same contents, so there's nothing to ask
            if (contents.equals(dotfile.getFileContents())) {
                contents = null;

                if (k == null && newFile == null) {
                    UserNotification.notify("'{}' is already up to date with '{}'", savedKey, fileToRead);

                    return ExitCode.OK;
                }

            } else {
                String question = interpolate("Update '{}' and replace its saved contents with '{}'?", savedKey,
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

            notifyAndLog("Key '{}' updated to '{}'", savedKey, k);
        }

        if (newFile != null) {
            Path oldPath = dotfile.getPathToFile();

            dotfile.setPathToFile(newFile);

            notifyAndLog("Path of '{}' updated from '{}' to '{}'", dotfile.getKey(), oldPath, dotfile.getPathToFile());
        }

        if (contents != null) {
            dotfile.setFileContents(contents);

            notifyAndLog("Updated the saved contents of '{}' from '{}'", dotfile.getKey(), dotfile.getPathToFile());
        }

        return ExitCode.OK;
    }
}
