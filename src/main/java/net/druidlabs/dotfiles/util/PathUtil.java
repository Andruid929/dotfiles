package net.druidlabs.dotfiles.util;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.nio.file.Path;
import java.util.regex.Matcher;

import io.github.andruid929.leutils.wora.PathFinder;

/**
 * Utility class for path manipulation.
 * Includes methods for expanding and shortening the home folder ({@code ~}) and handling file separators.
 */
public final class PathUtil {

    /**
     * The home folder, which {@code ~} stands for.
     */
    private static final String HOME_FOLDER = PathFinder.USER_HOME;

    private PathUtil() {
        //Utility classes cannot be instantiated
    }

    /**
     * Whether a path as typed ends in a separator, which names a folder the way it does for {@code cp}. Normalising
     * drops the separator, so this has to be asked of the typed text first.
     *
     * @param path        the path as typed. Surrounding whitespace is ignored.
     * @param osSeparator the system's separator, {@link File#separatorChar}: on Windows {@code \} counts as well as
     *                    {@code /}, while elsewhere only {@code /} does, since {@code \} is an ordinary filename
     *                    character there. A parameter so both can be tested on either system.
     * @return {@code true} if {@code path} ends in a separator.
     */
    @Contract(pure = true)
    public static boolean endsWithSeparator(@NotNull String path, char osSeparator) {
        String typed = path.strip();

        if (typed.isEmpty()) {
            return false;
        }

        char last = typed.charAt(typed.length() - 1);

        return last == '/' || last == osSeparator;
    }

    /**
     * {@link #endsWithSeparator(String, char)} for this system.
     *
     * @param path the path as typed.
     * @return {@code true} if {@code path} ends in a separator on this system.
     */
    @Contract(pure = true)
    public static boolean endsWithSeparator(@NotNull String path) {
        return endsWithSeparator(path, File.separatorChar);
    }

    /**
     * Turns a path the user typed into a full path: trims it, expands a leading {@code ~}, resolves anything still
     * relative against {@code baseDir} and normalises it. Commands pass the current folder, so the file a command
     * reads is the file another command writes, whichever folder each is run from.
     *
     * @param path    the path as typed.
     * @param baseDir the folder a relative path is resolved against, which must be absolute.
     * @return the full, normalised path.
     * @throws IllegalArgumentException if {@code baseDir} is not absolute.
     */
    public static @NotNull Path resolveUserPath(@NotNull String path, @NotNull Path baseDir)
            throws IllegalArgumentException {
        if (!baseDir.isAbsolute()) {
            throw new IllegalArgumentException("Base folder must be absolute: " + baseDir);
        }

        Path expanded = Path.of(expandPath(path.trim()));

        if (expanded.isAbsolute()) {
            return expanded.normalize();
        }

        return baseDir.resolve(expanded).normalize();
    }

    /**
     * Splits a path into its folder and filename.
     *
     * @param path the path to split, which must include a folder (every path from {@link #resolveUserPath} does).
     * @return a two-element array: the folder, then the filename.
     * @throws IllegalArgumentException if {@code path} has no filename, such as a root, or no folder.
     */
    @Contract("_ -> new")
    public static String @NotNull [] getPathAndFile(@NotNull Path path) throws IllegalArgumentException {
        Path filepath = path.getParent();
        Path filename = path.getFileName();

        if (filename == null) {
            throw new IllegalArgumentException("File is required");
        }

        if (filepath == null) {
            throw new IllegalArgumentException("Folder is required: " + path);
        }

        return new String[]{filepath.toString(), filename.toString()};
    }

    /**
     * Replaces a leading home folder with {@code ~}, using {@code /} for the rest of the path.
     *
     * @param pathString the path to shorten.
     * @return the shortened path, {@code ~} for a blank path, or {@code pathString} with {@code /} as its separator
     * if it is not in the home folder.
     */
    public static @NotNull String shortenPath(@NotNull String pathString) {
        if (pathString.isBlank()) {
            return "~";
        }

        Path path = Path.of(pathString).normalize();

        if (!path.startsWith(HOME_FOLDER)) {
            return pathString.replace("\\", "/");
        }

        Path relative = Path.of(HOME_FOLDER).relativize(path);

        return "~/" + relative.toString().replace("\\", "/");

    }

    /**
     * Replaces a leading {@code ~/} or {@code ~\} with the home folder, and uses the OS separator throughout.
     *
     * @param pathString the path to expand.
     * @return the expanded path, the home folder for a blank path or {@code ~} alone, or {@code pathString} with
     * the OS separator if it does not start with {@code ~/} or {@code ~\}.
     */
    public static @NotNull String expandPath(@NotNull String pathString) {
        if (pathString.isBlank() || pathString.equals("~")) {
            return PathFinder.USER_HOME;
        }

        if (pathString.startsWith("~/") || pathString.startsWith("~\\")) {
            String fromUserHome = pathString.substring(2); //Remove the tilde and first slash

            Path expandedPath = PathFinder.createPathFromHomeRoot(fromUserHome).normalize();

            return handleSeparators(expandedPath.toString());
        }

        return handleSeparators(pathString);
    }

    /**
     * @param pathString the path to fix.
     * @return the path with every run of {@code /} or {@code \} replaced by one OS separator.
     */
    @NotNull
    private static String handleSeparators(@NotNull String pathString) {
        return pathString.replaceAll("[/\\\\]+", Matcher.quoteReplacement(File.separator));
    }
}
