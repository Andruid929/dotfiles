package io.druidlabs.dotfiles;

import static io.github.andruid929.leutils.stringutil.StringFormatter.interpolate;

import com.fasterxml.jackson.core.JsonProcessingException;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.util.HashSet;
import java.util.Set;

import io.druidlabs.dotfiles.config.Configuration;
import io.druidlabs.dotfiles.constants.FilePaths;
import io.druidlabs.dotfiles.io.IOTasks;
import io.druidlabs.dotfiles.persistence.DotfilesFingerprint;
import io.druidlabs.dotfiles.persistence.JsonPersistence;
import io.druidlabs.dotfiles.persistence.Persistence;
import io.druidlabs.dotfiles.util.ExceptionUtil;
import io.druidlabs.dotfiles.util.UserNotification;
import picocli.CommandLine;

/**
 * The orchestrator for managing dotfiles in memory and coordinating persistence.
 * This class handles loading from and saving to the local storage.
 */
public final class Worker {

    private static final Logger logger = LoggerFactory.getLogger(Worker.class);

    /**
     * Where the dotfiles are loaded from by {@link #start()} and saved to by {@link #dismiss()}.
     */
    private static final Persistence persistence = new JsonPersistence();

    /**
     * The dotfiles for this run. {@link Dotfile} equality is on the key alone, so this never holds two entries with
     * the same key.
     */
    private static final Set<Dotfile> loadedDotFilesSet = new HashSet<>();

    /**
     * Whether {@link #dismiss()} saves, turned off by {@link #disableSaving()}.
     */
    private static boolean savingEnabled = true;

    /**
     * What the dotfiles held when {@link #start()} loaded them, so {@link #dismiss()} only saves when a command changed
     * something. {@code null} until they've loaded, which never happens with saving on.
     */
    private static @Nullable DotfilesFingerprint loadedFingerprint;

    /**
     * The configs for this run, loaded by {@link #start()}.
     */
    private static Configuration configuration;

    /**
     * Why the save file's contents couldn't be loaded, or {@code null} if they could. Set by {@link #start()}.
     */
    private static @Nullable String brokenSaveFileMessage;

    private Worker() {
    }

    /**
     * @param key the key to look up, matched case-insensitively.
     * @return the dotfile with that key, or {@code null} if none is saved.
     */
    public static @Nullable Dotfile getDotfile(@NotNull String key) {
        return loadedDotFilesSet.stream()
                .filter(dotfile -> dotfile.getKey().equalsIgnoreCase(key))
                .findFirst()
                .orElse(null);
    }

    /**
     * Adds a dotfile to this run's set. If one with the same key is already saved, the set keeps the existing one
     * and this does nothing.
     *
     * @param dotfile the dotfile to add.
     */
    public static void addDotfile(Dotfile dotfile) {
        loadedDotFilesSet.add(dotfile);
    }

    /**
     * @param key the key of the dotfile to remove, matched case-insensitively.
     * @return {@code true} if a dotfile was removed.
     */
    public static boolean removeDotfile(@NotNull String key) {
        return loadedDotFilesSet.removeIf(dotfile -> dotfile.getKey().equalsIgnoreCase(key));
    }

    /**
     * Loads the configs, creates any missing app files and loads the saved dotfiles. If the files can't be created or
     * the save file can't be read, reports it and exits rather than running with an empty set. A save file whose
     * contents are broken (it doesn't parse, or isn't UTF-8) is recorded instead, with saving disabled so nothing can
     * write over it, for {@code Main} to stop every command that would use the dotfiles ({@link #isSaveFileBroken()}).
     */
    public static void start() {
        configuration = Configuration.createInstance();

        try {
            IOTasks.validateAppPaths();

        } catch (IOException ioe) {
            String message;

            if (ioe instanceof FileSystemException fse) {
                String reason = ExceptionUtil.getFileSystemExceptionReason(fse);

                message = (fse.getFile() == null) ? reason
                        : interpolate("Unable to create '{}' because {}. Exiting", fse.getFile(), reason.toLowerCase());

            } else {
                message = "Error occurred initialising program";
            }

            UserNotification.notifyFailure(message);

            logger.error(message, ioe);

            System.exit(CommandLine.ExitCode.SOFTWARE);
        }

        try {
            loadedDotFilesSet.addAll(persistence.load());

            loadedFingerprint = DotfilesFingerprint.of(loadedDotFilesSet);

        } catch (IOException e) {
            String broken = BrokenSaveFile.describeContents(e);

            if (broken == null) {
                String message = BrokenSaveFile.describeUnreadable(FilePaths.SAVE_FILE, e);

                UserNotification.notifyFailure(message);

                logger.error(message, e);

                System.exit(CommandLine.ExitCode.SOFTWARE);
            }

            brokenSaveFileMessage = broken;

            disableSaving();

            logger.error(broken, e);
        }
    }

    /**
     * Shuts down the worker: saves the configs, and the dotfiles if a command changed them since {@link #start()}
     * loaded them, unless saving was disabled. A run that changed nothing never writes the save file, so one the
     * system won't let dotfiles replace (read-only on Windows) only stops the runs that change it.
     *
     * @return whether everything that needed saving was saved. A failure has already been reported, and the run's
     * changes are lost, so the run must not exit {@code OK}.
     */
    public static boolean dismiss() {
        if (!savingEnabled) {
            return true;
        }

        configuration.saveConfigs();

        if (loadedFingerprint != null && loadedFingerprint.matches(loadedDotFilesSet)) {
            return true;
        }

        try {
            persistence.save(loadedDotFilesSet);

            return true;

        } catch (IOException e) {
            String message = describeSaveFailure(e);

            UserNotification.notifyFailure(message);

            logger.error(message, e);

            return false;
        }
    }

    /**
     * @param e why the dotfiles couldn't be saved.
     * @return the message for it, ending with what it means for this run.
     */
    private static @NotNull String describeSaveFailure(@NotNull IOException e) {
        String lost = ", so this run's changes weren't saved";

        if (e instanceof JsonProcessingException) {
            return "Failed to process dotfiles for saving" + lost;
        }

        //Only reached after a failed save, since Linux replaces a read-only file anyway and Windows refuses to
        if (Files.exists(FilePaths.SAVE_FILE) && !Files.isWritable(FilePaths.SAVE_FILE)) {
            return interpolate("Failed to save dotfiles because '{}' is read-only{}", FilePaths.SAVE_FILE, lost);
        }

        return ExceptionUtil.describeIOFailure(e, "Failed to save dotfiles because {}" + lost,
                "Failed to save dotfiles" + lost);
    }

    /**
     * Removes every dotfile from this run's set. The save file is not touched until {@link #dismiss()}.
     */
    public static void clearAllDotfiles() {
        loadedDotFilesSet.clear();
    }

    /**
     * Stops {@link #dismiss()} from saving dotfiles and configs, for when their files have just been deleted.
     */
    public static void disableSaving() {
        savingEnabled = false;
    }

    /**
     * @return {@code false} once {@link #disableSaving()} has been called.
     */
    public static boolean isSavingEnabled() {
        return savingEnabled;
    }

    /**
     * @return the live set of dotfiles for this run. Changes to it are saved by {@link #dismiss()}.
     */
    public static Set<Dotfile> getLoadedDotfilesSet() {
        return loadedDotFilesSet;
    }

    /**
     * @return {@code true} if {@link #start()} found the save file's contents broken, in which case the set is empty
     * and saving is disabled.
     */
    public static boolean isSaveFileBroken() {
        return brokenSaveFileMessage != null;
    }

    /**
     * @return why the save file's contents couldn't be loaded, such as "Failed to process saved dotfiles. Check near
     * line 5, column 5", or {@code null} if they could.
     */
    public static @Nullable String getBrokenSaveFileMessage() {
        return brokenSaveFileMessage;
    }

    /**
     * @return the configs loaded by {@link #start()}, or {@code null} before it has run.
     */
    public static Configuration getConfiguration() {
        return configuration;
    }
}
