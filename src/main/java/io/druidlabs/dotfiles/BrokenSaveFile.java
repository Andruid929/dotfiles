package io.druidlabs.dotfiles;

import static io.github.andruid929.leutils.stringutil.StringFormatter.interpolate;

import com.fasterxml.jackson.core.JsonProcessingException;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;

import io.druidlabs.dotfiles.sync.SyncProvider;
import io.druidlabs.dotfiles.util.ExceptionUtil;
import picocli.CommandLine.ParseResult;

/**
 * What happens when {@code .files} won't load (plan §5). A file whose contents are broken (it doesn't parse, or isn't
 * UTF-8) is recorded by {@link Worker#start()}, which carries on with saving disabled, so that help and version still
 * work and the user is told the way out. A file the system won't let the program read (permissions, a folder in its
 * place) stays fatal, since replacing it would hide the real problem.
 */
final class BrokenSaveFile {

    private BrokenSaveFile() {
        //Utility classes cannot be instantiated
    }

    /**
     * Words a load failure caused by what's in the file, never quoting any of it, since it can hold secrets.
     *
     * @param e why {@code .files} couldn't be loaded.
     * @return the message, such as "Failed to process saved dotfiles. Check near line 5, column 5", or {@code null} if
     * the failure isn't about the file's contents, so the file can't be replaced.
     */
    static @Nullable String describeContents(@NotNull IOException e) {
        return switch (e) {
            case JsonProcessingException jpe -> {
                String reason = ExceptionUtil.describeParseFailure(jpe);

                yield (reason == null) ? "Failed to process saved dotfiles"
                        : interpolate("Failed to process saved dotfiles. {}", reason);
            }

            case CharacterCodingException _ -> "Failed to process saved dotfiles. It isn't valid UTF-8 text";

            default -> null;
        };
    }

    /**
     * Words a load failure that isn't about the file's contents, for the user.
     *
     * @param saveFile the save file that couldn't be read.
     * @param e        why it couldn't be read.
     * @return the message, such as "Couldn't read '/home/me/Documents/dotfiles/.files' because access has been denied".
     */
    static @NotNull String describeUnreadable(@NotNull Path saveFile, @NotNull IOException e) {
        //Checked first: reading a folder fails as a plain IOException on Linux, but as access denied on Windows
        if (Files.isDirectory(saveFile)) {
            return interpolate("Couldn't read '{}' because it is a folder", saveFile);
        }

        if (e instanceof FileSystemException fse) {
            return interpolate("Couldn't read '{}' because {}", saveFile,
                    ExceptionUtil.getFileSystemExceptionReason(fse).toLowerCase());
        }

        return interpolate("Couldn't read '{}'", saveFile);
    }

    /**
     * Says what the user can do about a broken save file.
     *
     * @param saveFile the broken save file.
     * @param provider the sync provider set in the config, or {@code null} if none is.
     * @return the hint, which names {@code pull --force} only when there's a provider to pull from.
     */
    static @NotNull String wayOut(@NotNull Path saveFile, @Nullable SyncProvider provider) {
        if (provider == null) {
            return interpolate("Fix '{}' by hand", saveFile);
        }

        return interpolate("Fix '{}' by hand, or replace it with the copy on {} with 'dotfiles pull --force'", saveFile,
                provider.getName());
    }

    /**
     * Decides whether a command line may run while the save file is broken: only one asking for help or the version,
     * on any command, since those read nothing. Every other command would see an empty set.
     *
     * @param parseResult the parsed command line, from the top-level command down.
     * @return {@code true} if it may run.
     */
    static boolean mayRun(@NotNull ParseResult parseResult) {
        for (ParseResult level = parseResult; level != null; level = level.subcommand()) {
            if (level.isUsageHelpRequested() || level.isVersionHelpRequested()) {
                return true;
            }
        }

        return false;
    }
}
