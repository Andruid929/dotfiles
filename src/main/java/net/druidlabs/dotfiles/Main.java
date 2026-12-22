package net.druidlabs.dotfiles;

import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.Callable;

import net.druidlabs.dotfiles.commands.ConfigCommand;
import net.druidlabs.dotfiles.commands.ListCommand;
import net.druidlabs.dotfiles.commands.LogCommand;
import net.druidlabs.dotfiles.commands.PlaceCommand;
import net.druidlabs.dotfiles.commands.PurgeCommand;
import net.druidlabs.dotfiles.commands.RemoveCommand;
import net.druidlabs.dotfiles.commands.SaveCommand;
import net.druidlabs.dotfiles.commands.UpdateCommand;
import net.druidlabs.dotfiles.commands.ViewCommand;
import net.druidlabs.dotfiles.commands.sync.LoginCommand;
import net.druidlabs.dotfiles.commands.sync.LogoutCommand;
import net.druidlabs.dotfiles.commands.sync.PullCommand;
import net.druidlabs.dotfiles.commands.sync.PushCommand;
import net.druidlabs.dotfiles.commands.sync.StatusCommand;
import net.druidlabs.dotfiles.commands.sync.UndoCommand;
import net.druidlabs.dotfiles.constants.FilePaths;
import net.druidlabs.dotfiles.sync.SyncProvider;
import net.druidlabs.dotfiles.util.ManifestVersionProvider;
import net.druidlabs.dotfiles.util.UserNotification;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.ExitCode;
import picocli.CommandLine.IExecutionExceptionHandler;
import picocli.CommandLine.Option;
import picocli.CommandLine.ParseResult;
import picocli.CommandLine.RunLast;

/**
 * The main entry point for the Dotfiles application.
 * This class handles command-line argument parsing using picocli and initialises the application worker.
 */
@Command(
        name = "dotfiles",
        description = "Save and restore config files",
        versionProvider = ManifestVersionProvider.class,
        subcommands = {
                SaveCommand.class,
                PurgeCommand.class,
                ListCommand.class,
                RemoveCommand.class,
                UpdateCommand.class,
                ViewCommand.class,
                PlaceCommand.class,
                LogCommand.class,
                ConfigCommand.class,
                LoginCommand.class,
                LogoutCommand.class,
                StatusCommand.class,
                PushCommand.class,
                PullCommand.class,
                UndoCommand.class
        }
)
public class Main implements Callable<Integer> {

    // Must run before any logger is created, since logback.xml reads these properties when it starts
    static {
        final var LOG_FILE_PATH_STRING = FilePaths.LOG_FILE.toString();

        final var LOG_PATTERN = "%d{yyyy-MM-dd HH:mm:ss} [%thread] %-5level %logger{36} - %msg%n";
        final var CONSOLE_LOG_PATTERN = "%msg%n";

        System.setProperty("LOG_FILE_PATH", LOG_FILE_PATH_STRING);
        System.setProperty("LOG_PATTERN", LOG_PATTERN);
        System.setProperty("CONSOLE_LOG_PATTERN", CONSOLE_LOG_PATTERN);
    }

    /**
     * {@code -V}, {@code -v} or {@code --version}: picocli prints the version from the jar manifest and exits.
     */
    @Option(names = {"-V", "-v", "--version"}, description = "Show Dotfiles app version", versionHelp = true)
    boolean version = false;

    /**
     * {@code -h} or {@code --help}: picocli prints the usage and exits.
     */
    @Option(names = {"-h", "--help"}, description = "Show this help message and exit", usageHelp = true)
    boolean help = false;

    /**
     * Entry point of the application.
     * Initialises the {@link Worker}, executes the command, and ensures a graceful shutdown.
     *
     * @param args command-line arguments.
     */
    static void main(String[] args) {
        Logger unhandledExceptionLogger = LoggerFactory.getLogger("UnhandledExceptionReporter");

        int exitCode;

        try {
            Worker.start();

            IExecutionExceptionHandler exceptionHandler = executionExceptionHandler(unhandledExceptionLogger);

            var commandLine = new CommandLine(new Main())
                    .setExecutionExceptionHandler(exceptionHandler)
                    .setExecutionStrategy(Main::executeUnlessSaveFileBroken);

            exitCode = commandLine.execute(args);

            //A save that failed lost the command's changes, so the run failed whatever the command returned
            int saveExitCode = Worker.dismiss();

            if (saveExitCode != ExitCode.OK) {
                exitCode = saveExitCode;
            }

        } catch (Exception e) {
            exitCode = reportUnexpected(unhandledExceptionLogger, e);
        }

        System.exit(exitCode);
    }

    /**
     * Runs the parsed command, unless the save file's contents are broken and the command would use the dotfiles
     * ({@link BrokenSaveFile#mayRun}): then it says why the file can't be loaded and what to do, and exits
     * {@link ExitCode#USAGE} before the command runs, since fixing or replacing the file is the user's call.
     *
     * @param parseResult the parsed command line.
     * @return the exit code.
     */
    private static int executeUnlessSaveFileBroken(@NotNull ParseResult parseResult) {
        String brokenSaveFileMessage = Worker.getBrokenSaveFileMessage();

        if (brokenSaveFileMessage != null && !BrokenSaveFile.mayRun(parseResult)) {
            SyncProvider provider = Worker.getConfiguration().getSyncProvider();

            UserNotification.notifyFailure(brokenSaveFileMessage);
            UserNotification.notifyFailure(BrokenSaveFile.wayOut(FilePaths.SAVE_FILE, provider));

            return ExitCode.USAGE;
        }

        return new RunLast().execute(parseResult);
    }

    /**
     * Builds the handler for exceptions a command doesn't catch itself. picocli's {@code execute()} catches those (and
     * anything a handler rethrows), so they never reach {@code main}'s {@code catch}. The handler disables saving,
     * since the command may have left its changes half done, reports the error and logs it.
     *
     * @param unhandledExceptionLogger the logger the exception is written to.
     * @return the handler, which always returns {@link ExitCode#SOFTWARE}.
     */
    private static @NotNull IExecutionExceptionHandler executionExceptionHandler(Logger unhandledExceptionLogger) {
        return (e, _, _) -> {
            Worker.disableSaving();

            return reportUnexpected(unhandledExceptionLogger, e);
        };
    }

    /**
     * Reports a failure nothing expected, the same way whether a command threw it or it happened outside one: a
     * fixed line for the user and the exception in the log.
     *
     * @param unhandledExceptionLogger the logger the exception is written to.
     * @param e                        the failure.
     * @return {@link ExitCode#SOFTWARE}.
     */
    private static int reportUnexpected(@NotNull Logger unhandledExceptionLogger, @NotNull Exception e) {
        UserNotification.notifyFailure("Unexpected error occurred");

        unhandledExceptionLogger.error("Unhandled exception thrown", e);

        return ExitCode.SOFTWARE;
    }

    /**
     * Runs when {@code dotfiles} is called without a subcommand, pointing the user to the help. A missing command is
     * the user's mistake, so it goes to stderr and exits {@code USAGE}, as git exits non-zero when given none.
     *
     * @return {@link ExitCode#USAGE}.
     */
    @Override
    public Integer call() {
        UserNotification.notifyFailure("Missing command action, run 'dotfiles --help' to see available actions");

        return ExitCode.USAGE;
    }
}
