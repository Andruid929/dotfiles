package net.druidlabs.dotfiles.commands;

import java.io.IOException;
import java.util.List;

import net.druidlabs.dotfiles.constants.FilePaths;
import net.druidlabs.dotfiles.io.IOTasks;
import net.druidlabs.dotfiles.util.ExceptionUtil;
import net.druidlabs.dotfiles.util.UserNotification;
import picocli.CommandLine.Command;
import picocli.CommandLine.ExitCode;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/**
 * Command to locate and optionally read the application log file.
 */
@Command(name = "log", description = "Show where the log file is, or read its end with -r")
public final class LogCommand extends CommandAction {

    /**
     * The most lines {@code -r} prints, and how many it prints without {@code -n}.
     */
    private static final int MAX_READABLE_LINES = 200;

    /**
     * Injected by picocli, to tell whether {@code -n} was given at all.
     */
    @Spec
    CommandSpec spec;

    /**
     * {@code -r}: print the end of the log after its location.
     */
    @Option(names = {"-r", "--read"}, description = "Display the location and then read it")
    boolean readLogs;

    /**
     * {@code -n}: how many lines {@code -r} prints from the end, from 1 to {@link #MAX_READABLE_LINES}.
     */
    @Option(names = {"-n", "--lines"}, paramLabel = "<lines>",
            description = "How many lines to read from the end of the log, with -r: 1 to " + MAX_READABLE_LINES
                    + ", default " + MAX_READABLE_LINES)
    int numberOfLines = MAX_READABLE_LINES;

    @Override
    public Integer call() {
        boolean isNumberSpecified = spec.commandLine()
                .getParseResult()
                .hasMatchedOption("-n");

        if (!readLogs && isNumberSpecified) {
            UserNotification.notifyFailure("-n only works with -r, as in 'dotfiles log -r -n 50'");

            return ExitCode.USAGE;
        }

        if (!readLogs) {
            UserNotification.notify("You can find the log file at '{}'", FilePaths.LOG_FILE);

            return ExitCode.OK;
        }

        List<String> logContents;

        if (numberOfLines > MAX_READABLE_LINES || numberOfLines < 1) {

            if (numberOfLines == 0) {
                UserNotification.notifyFailure("Number of lines to read cannot be zero");

            } else if (numberOfLines < 0) {
                UserNotification.notifyFailure("Number of lines to read cannot be negative");

            } else {
                UserNotification.notifyFailure("I can only read a max of {} lines from the log file",
                        MAX_READABLE_LINES);
            }

            return ExitCode.USAGE;
        }

        UserNotification.notify("You can find the log file at '{}'", FilePaths.LOG_FILE);

        try {
            logContents = IOTasks.readLastLines(FilePaths.LOG_FILE, numberOfLines);

        } catch (IOException e) {
            String message = ExceptionUtil.withReason(e, "Failed to read log file");

            notifyAndLogFailureWithException(message, e);

            return ExitCode.SOFTWARE;
        }

        if (logContents.isEmpty()) {
            UserNotification.notify("Wow, such empty");

            return ExitCode.OK;
        }

        int linesRead = logContents.size();

        String noun = (linesRead == 1) ? "line" : "lines";

        UserNotification.notify("");
        UserNotification.notify("Reading {} latest {} from the log file", linesRead, noun);
        UserNotification.notify("---");

        logContents.forEach(UserNotification::notify);

        UserNotification.notify("---");

        return ExitCode.OK;
    }

}
