package net.druidlabs.dotfiles.commands;

import static io.github.andruid929.leutils.stringutil.StringFormatter.interpolate;

import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.List;

import net.druidlabs.dotfiles.Worker;
import net.druidlabs.dotfiles.constants.FilePaths;
import net.druidlabs.dotfiles.io.IOTasks;
import net.druidlabs.dotfiles.util.ExceptionUtil;
import net.druidlabs.dotfiles.util.LoggerUtil;
import net.druidlabs.dotfiles.util.UserNotification;
import picocli.CommandLine.Command;
import picocli.CommandLine.ExitCode;
import picocli.CommandLine.Option;

/**
 * Command to delete application data, such as save files and log files.
 * Provides options to exclude either the log file or the save file from deletion.
 */
@Command(name = "purge", description = "Delete this program's save and log files or exclude either")
public final class PurgeCommand extends CommandAction {

    @Option(names = {"-l", "--log"}, description = "Don't delete the log file")
    boolean excludeLog = false;

    @Option(names = {"-s", "--save"}, description = "Don't delete the save file, or its sync snapshot and backups")
    boolean excludeSave = false;

    @Option(names = {"-a", "--all"}, description = "Delete everything in the app folder")
    boolean purgeAll = false;

    @Override
    public Integer call() {
        if (purgeAll && (excludeLog || excludeSave)) {
            UserNotification.notifyFailure("--all deletes everything, so it can't be combined with --log or --save");

            return ExitCode.USAGE;
        }

        //Asking for nothing is a usage mistake, as 'update -d' with nothing to change is
        if (excludeSave && excludeLog) {
            UserNotification.notifyFailure("Nothing to purge: -s and -l keep everything");

            return ExitCode.USAGE;
        }

        if (purgeAll) {
            if (!confirm(interpolate("This will delete everything in the app folder '{}', are you sure?",
                    FilePaths.APP_FOLDER_DIR))) {
                UserNotification.notify("Purge cancelled");

                return ExitCode.OK;
            }

            return purgeEverything();
        }

        List<Path> brokenCopies = List.of();

        if (!excludeSave) {
            try {
                brokenCopies = IOTasks.brokenCopiesOf(FilePaths.SAVE_FILE);

            } catch (IOException e) {
                notifyAndLogFailureWithException(interpolate("Unable to read the app folder '{}'",
                        FilePaths.APP_FOLDER_DIR), e);

                return ExitCode.SOFTWARE;
            }
        }

        UserNotification.notify("I will purge:");

        if (!excludeLog) {
            UserNotification.notify("Log file '{}'", FilePaths.LOG_FILE);
        }

        if (!excludeSave) {
            UserNotification.notify("Save file '{}'", FilePaths.SAVE_FILE);

            if (Files.exists(FilePaths.SYNC_SNAPSHOT_FILE)) {
                UserNotification.notify("Sync snapshot '{}'", FilePaths.SYNC_SNAPSHOT_FILE);
            }

            if (Files.exists(FilePaths.BACKUPS_DIR)) {
                UserNotification.notify("Sync backups '{}'", FilePaths.BACKUPS_DIR);
            }

            if (!brokenCopies.isEmpty()) {
                UserNotification.notify("Copies of a broken save file ({})", brokenCopies.size());
            }
        }

        UserNotification.notify("");

        if (!confirm("Are you sure?")) {
            UserNotification.notify("Purge cancelled");

            return ExitCode.OK;
        }

        //A failure stops nothing else: the log is still purged if the save file couldn't be, and the other way round
        boolean failed = false;

        if (!excludeSave) {
            failed = !purgeSaveFile(brokenCopies);
        }

        if (!excludeLog) {
            try {
                LoggerUtil.detachFileAppender();

                IOTasks.deleteFile(FilePaths.LOG_FILE);

                UserNotification.notify("Successfully deleted log file '{}'", FilePaths.LOG_FILE);

            } catch (NoSuchFileException _) {
                //Already gone, which is what was asked for

            } catch (IOException e) {
                //Not logged: the log's appender is detached, and the log is what couldn't be deleted
                String reason = e instanceof FileSystemException fse
                        ? ExceptionUtil.getFileSystemExceptionReason(fse)
                        : e.getClass().getSimpleName();

                UserNotification.notifyFailure("Unable to delete log file '{}': {}", FilePaths.LOG_FILE, reason);

                failed = true;
            }
        }

        return failed ? ExitCode.SOFTWARE : ExitCode.OK;
    }

    /**
     * Deletes the sync snapshot and backups, then the save file, then the copies {@code pull --force} kept of a broken
     * one. The sync data goes first, and a failure there keeps the save file: an empty save file beside a stale
     * snapshot would make the next push upload nothing over the remote copy, while a save file with no snapshot is
     * only a first sync. The copies are only old dotfiles, so they come last and keep nothing else.
     *
     * @param brokenCopies the copies of a broken save file, as listed in the prompt.
     * @return whether everything was deleted. A failure has already been reported.
     */
    private boolean purgeSaveFile(@NotNull List<Path> brokenCopies) {
        try {
            deleteSyncData();

        } catch (IOException e) {
            notifyAndLogDeleteFailure(e);

            UserNotification.notifyFailure("The save file was kept, " +
                    "so the next sync can't mistake it for an empty one");

            return false;
        }

        try {
            IOTasks.deleteFile(FilePaths.SAVE_FILE);

            UserNotification.notify("Successfully deleted save file '{}'", FilePaths.SAVE_FILE);

        } catch (NoSuchFileException _) {
            //Already gone, which is what was asked for, so the rest still runs

        } catch (IOException e) {
            notifyAndLogDeleteFailure(e);

            return false;
        }

        Worker.clearAllDotfiles();

        Worker.disableSaving();

        deleteLeftoverTempFile(FilePaths.SAVE_FILE);

        boolean copiesDeleted = deleteBrokenCopies(brokenCopies);

        notifyOfLeftoverLogin();

        return copiesDeleted;
    }

    /**
     * Deletes the copies of a broken save file, stopping at the first that can't be deleted.
     *
     * @param brokenCopies the copies to delete.
     * @return whether every copy was deleted. A failure has already been reported.
     */
    private boolean deleteBrokenCopies(@NotNull List<Path> brokenCopies) {
        if (brokenCopies.isEmpty()) {
            return true;
        }

        try {
            for (Path copy : brokenCopies) {
                Files.deleteIfExists(copy);
            }

        } catch (IOException e) {
            notifyAndLogDeleteFailure(e);

            return false;
        }

        int count = brokenCopies.size();

        UserNotification.notify("Successfully deleted {} {} of a broken save file", count,
                (count == 1) ? "copy" : "copies");

        return true;
    }

    /**
     * Deletes the whole {@link FilePaths#APP_FOLDER_DIR}, having first stopped anything being saved on exit, so a
     * delete that fails partway leaves what's left as it is.
     * {@link FilePaths#SYNC_SECURE_DIR} is outside it and is never touched.
     *
     * @return {@link ExitCode#SOFTWARE} if anything could not be deleted, otherwise {@link ExitCode#OK}.
     */
    private int purgeEverything() {
        Path appFolder = FilePaths.APP_FOLDER_DIR;

        //Before deleting, so a delete that fails partway can't have .config or .files written back into what's left
        Worker.disableSaving();

        try {
            IOTasks.deleteFolder(appFolder);

            Worker.clearAllDotfiles();

            UserNotification.notify("Successfully deleted app folder '{}'", appFolder);

            notifyOfLeftoverLogin();

            return ExitCode.OK;

        } catch (IOException e) {
            notifyAndLogDeleteFailure(e);

            return ExitCode.SOFTWARE;
        }
    }

    /**
     * Reports and logs a failed delete, naming the file that couldn't be deleted when the exception says which.
     *
     * @param e why the delete failed.
     */
    private void notifyAndLogDeleteFailure(IOException e) {
        if (e instanceof FileSystemException fse) {

            String file = fse.getFile();

            String reason = ExceptionUtil.getFileSystemExceptionReason(fse);

            String message;

            if (file == null) {
                message = interpolate("Unable to delete one or more files: {}", reason);

            } else {
                message = interpolate("Unable to delete '{}': {}", file, reason);
            }

            notifyAndLogFailureWithException(message, e);

        } else {
            notifyAndLogFailureWithException("Failed to delete one or more files", e);
        }
    }

    /**
     * Points at {@code logout} when a sync folder exists, since {@code purge} never deletes
     * {@link FilePaths#SYNC_SECURE_DIR}. It only checks that the folder exists, so {@code purge} still runs no sync
     * code. The folder may hold only a {@code credentials.json}, hence "credentials" rather than "login".
     */
    private void notifyOfLeftoverLogin() {
        if (Files.exists(FilePaths.SYNC_SECURE_DIR)) {
            UserNotification.notify("Sync credentials in '{}' are kept. To sign out, use 'dotfiles logout'",
                    FilePaths.SYNC_SECURE_DIR);
        }
    }

    /**
     * Deletes the temporary file a crash mid-save may have left beside {@code file}. It holds a copy of the saved
     * dotfiles, so leaving it would keep what the user asked to purge. A failure is only logged, since the file
     * itself is already gone and the next save overwrites the temporary one.
     *
     * @param file the file whose temporary file to delete.
     */
    private void deleteLeftoverTempFile(Path file) {
        Path tempFile = IOTasks.tempFileFor(file);

        try {
            Files.deleteIfExists(tempFile);

        } catch (IOException e) {
            LOGGER.warn("Unable to delete leftover temporary file '{}'", tempFile, e);
        }
    }

    /**
     * Deletes the sync snapshot, a temporary file a crash may have left beside it, and the backups folder. Either may
     * be missing, as before a first sync.
     *
     * @throws IOException if the snapshot or the backups folder exists but could not be deleted.
     */
    private void deleteSyncData() throws IOException {
        try {
            IOTasks.deleteFile(FilePaths.SYNC_SNAPSHOT_FILE);

        } catch (NoSuchFileException _) {
            //Sync snapshot doesn't exist, don't throw
        }

        deleteLeftoverTempFile(FilePaths.SYNC_SNAPSHOT_FILE);

        try {
            IOTasks.deleteFolder(FilePaths.BACKUPS_DIR);

        } catch (NoSuchFileException _) {
            //Backups folder doesn't exist, don't throw
        }
    }
}
