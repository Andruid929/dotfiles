package net.druidlabs.dotfiles.commands;

import static io.github.andruid929.leutils.stringutil.StringFormatter.interpolate;

import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import net.druidlabs.dotfiles.Worker;
import net.druidlabs.dotfiles.constants.FilePaths;
import net.druidlabs.dotfiles.io.IOTasks;
import net.druidlabs.dotfiles.persistence.SyncSnapshotIO;
import net.druidlabs.dotfiles.util.ExceptionUtil;
import net.druidlabs.dotfiles.util.LoggerUtil;
import net.druidlabs.dotfiles.util.UserNotification;
import picocli.CommandLine.Command;
import picocli.CommandLine.ExitCode;
import picocli.CommandLine.Option;

/**
 * Command to delete application data: the save file with its sync snapshot, backups and broken copies, and the log.
 * {@code -l} and {@code -s} keep the log or the save file, and {@code --all} deletes everything in the app folder.
 */
@Command(name = "purge", description = "Delete this program's save and log files or exclude either")
public final class PurgeCommand extends CommandAction {

    /**
     * {@code -l}: keep the log file.
     */
    @Option(names = {"-l", "--log"}, description = "Don't delete the log file")
    boolean excludeLog = false;

    /**
     * {@code -s}: keep the save file, with its sync snapshot, backups and broken copies.
     */
    @Option(names = {"-s", "--save"}, description = "Don't delete the save file, or its sync snapshot and backups")
    boolean excludeSave = false;

    /**
     * {@code -a}: delete everything in the app folder, the folder included.
     */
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
                UserNotification.notify("Purge cancelled, nothing was deleted");

                return ExitCode.OK;
            }

            return purgeEverything();
        }

        List<Path> brokenCopies = List.of();

        if (!excludeSave) {
            try {
                brokenCopies = IOTasks.brokenCopiesOf(FilePaths.SAVE_FILE);

            } catch (IOException e) {
                String message = ExceptionUtil.withReason(e,
                        "Failed to read the app folder '" + FilePaths.APP_FOLDER_DIR + "'", ", so nothing was purged");

                notifyAndLogFailureWithException(message, e);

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
            UserNotification.notify("Purge cancelled, nothing was deleted");

            return ExitCode.OK;
        }

        //A failure stops nothing else: the log is still purged if the save file couldn't be, and the other way round
        boolean failed = false;

        if (!excludeSave) {
            failed = !purgeSaveFile(brokenCopies);
        }

        if (!excludeLog) {
            //Windows refuses to delete a file that's open. Nothing is logged to the file after this
            LoggerUtil.detachFileAppender();

            try {
                //Already gone is what was asked for
                if (Files.deleteIfExists(FilePaths.LOG_FILE)) {
                    UserNotification.notify("Successfully deleted log file '{}'", FilePaths.LOG_FILE);
                }

            } catch (IOException e) {
                notifyAndLogDeleteFailure(e);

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
            //Already gone is what was asked for, so the rest still runs
            if (Files.deleteIfExists(FilePaths.SAVE_FILE)) {
                UserNotification.notify("Successfully deleted save file '{}'", FilePaths.SAVE_FILE);
            }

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

        //Windows refuses to delete the log while it's open. Nothing is logged to the file after this
        LoggerUtil.detachFileAppender();

        try {
            boolean _ = IOTasks.deleteFolderIfExists(appFolder);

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
     * Reports and logs a failed delete, naming the file that couldn't be deleted when the exception says which, and
     * why when {@link ExceptionUtil#withReason} recognises the reason. Once the log's file appender is
     * detached, the log line goes nowhere, which is fine: the log is being deleted.
     *
     * @param e why the delete failed.
     */
    private void notifyAndLogDeleteFailure(@NotNull IOException e) {
        String file = (e instanceof FileSystemException fse) ? fse.getFile() : null;

        String failed = (file == null) ? "Failed to delete one or more files" : "Failed to delete '" + file + "'";

        notifyAndLogFailureWithException(ExceptionUtil.withReason(e, failed), e);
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
            LOGGER.warn("Failed to delete leftover temporary file '{}'", tempFile, e);
        }
    }

    /**
     * Deletes the sync snapshot, a temporary file a crash may have left beside it, and the backups folder. Either may
     * be missing, as before a first sync.
     *
     * @throws IOException if the snapshot, its temporary file or the backups folder exists but could not be deleted.
     */
    private void deleteSyncData() throws IOException {
        SyncSnapshotIO.deleteSnapshot(FilePaths.SYNC_SNAPSHOT_FILE);

        boolean _ = IOTasks.deleteFolderIfExists(FilePaths.BACKUPS_DIR);
    }
}
