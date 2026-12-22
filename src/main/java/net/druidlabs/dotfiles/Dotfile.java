package net.druidlabs.dotfiles;

import static io.github.andruid929.leutils.stringutil.StringFormatter.interpolate;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;

import org.jetbrains.annotations.NotNull;

import java.nio.file.Path;
import java.util.Objects;

import net.druidlabs.dotfiles.exceptions.BlankValueException;
import net.druidlabs.dotfiles.util.KeyUtil;
import net.druidlabs.dotfiles.util.PathUtil;

/**
 * Represents a managed configuration file (dotfile).
 * Stores the file's content, its original path, and a unique key for identification.
 */
public final class Dotfile {

    /**
     * The messages for a missing or blank value, shared by the constructor and the setters so the same mistake reads
     * the same wherever it's caught. {@code save} shows them as "You left something blank: ...".
     */
    private static final String KEY_REQUIRED = "Key is required";

    /**
     * See {@link #KEY_REQUIRED}.
     */
    private static final String FILE_CONTENTS_REQUIRED = "File contents are required";

    /**
     * See {@link #KEY_REQUIRED}.
     */
    private static final String FILE_PATH_REQUIRED = "File path is required";

    /**
     * See {@link #KEY_REQUIRED}.
     */
    private static final String FILENAME_REQUIRED = "Filename is required";

    /**
     * Always in its saved form ({@code KeyUtil.normalise}), and the only field used for equality.
     */
    @NotNull
    private String key;

    /**
     * The saved text of the file.
     */
    @NotNull
    private String fileContents;

    /**
     * The file's folder in short form: the home folder is written as {@code ~}, and separators are always {@code /}.
     * {@link #getFilePath()} expands it for use on disk.
     */
    @NotNull
    private String shortFilePath;

    /**
     * The file's name, without its folder.
     */
    @NotNull
    private String filename;

    /**
     * Creates a new Dotfile entry.
     *
     * @param key          a unique identifier for the dotfile.
     * @param fileContents the text content of the file.
     * @param filePath     the directory path where the file is located.
     * @param filename     the name of the file.
     * @throws BlankValueException if key, fileContents or filename is missing or blank, or filePath is missing. A
     *                             blank filePath is the home folder. The key is put in its saved form first
     *                             ({@link KeyUtil#normalise}), so one that leaves nothing, such as {@code ...}, is
     *                             blank too.
     */
    @JsonCreator
    public Dotfile(
            @NotNull @JsonProperty("key") String key,
            @NotNull @JsonProperty("fileContents") String fileContents,
            @NotNull @JsonProperty("filePath") String filePath,
            @NotNull @JsonProperty("filename") String filename) {
        this.key = requireKey(key);
        this.fileContents = requireText(fileContents, FILE_CONTENTS_REQUIRED);
        this.shortFilePath = PathUtil.shortenPath(requireFolder(filePath)); //Shorten the path if necessary
        this.filename = requireText(filename, FILENAME_REQUIRED);
    }

    /**
     * Checks a value every dotfile needs. Its parameter isn't {@code @NotNull} on purpose: Jackson passes {@code null}
     * for a field missing from the JSON, such as one deleted in a hand edit, whatever the constructor declares.
     *
     * @param value   the value to check.
     * @param message the message if it's missing or blank.
     * @return {@code value}.
     * @throws BlankValueException if {@code value} is {@code null} or blank.
     */
    private static @NotNull String requireText(String value, @NotNull String message) {
        if (value == null || value.isBlank()) {
            throw new BlankValueException(message);
        }

        return value;
    }

    /**
     * Checks a key and puts it in its saved form ({@link KeyUtil#normalise}), the form every typed key is looked up in,
     * so a key an older version saved as typed ({@code Vim RC}, {@code tmux.conf}) is still found. Unannotated for the
     * same reason as {@link #requireText}.
     *
     * @param key the key to check.
     * @return the key in its saved form.
     * @throws BlankValueException if {@code key} is {@code null}, or blank in its saved form.
     */
    private static @NotNull String requireKey(String key) {
        return requireText(KeyUtil.normalise(requireText(key, KEY_REQUIRED)), KEY_REQUIRED);
    }

    /**
     * Checks the folder is there. Unlike the other values it may be blank, which means the home folder.
     *
     * @param folder the folder to check.
     * @return {@code folder}.
     * @throws BlankValueException if {@code folder} is {@code null}, such as when the field is missing from the JSON.
     */
    private static @NotNull String requireFolder(String folder) {
        if (folder == null) {
            throw new BlankValueException(FILE_PATH_REQUIRED);
        }

        return folder;
    }

    /**
     * @return the full {@link Path} to the file.
     */
    @JsonIgnore
    public @NotNull Path getPathToFile() {
        return Path.of(getFilePath(), getFilename());
    }

    /**
     * @return the key, always lower-case.
     */
    @NotNull
    public String getKey() {
        return key;
    }

    /**
     * Sets the key, in its saved form ({@link KeyUtil#normalise}). A blank key is rejected, as in the constructor,
     * since a saved dotfile with one could not be loaded again.
     *
     * @param key the new key.
     * @throws BlankValueException if {@code key} is {@code null}, or blank in its saved form. The key is left
     *                             unchanged.
     */
    public void setKey(@NotNull String key) {
        this.key = requireKey(key);
    }

    /**
     * @return the file's name, without its folder.
     */
    @NotNull
    public String getFilename() {
        return filename;
    }

    /**
     * Renames the file, keeping its folder.
     *
     * @param filename the new file name, without a folder.
     * @throws BlankValueException if {@code filename} is {@code null} or blank. The name is left unchanged.
     */
    public void setFilename(@NotNull String filename) {
        this.filename = requireText(filename, FILENAME_REQUIRED);
    }

    /**
     * @return the saved text of the file.
     */
    @NotNull
    public String getFileContents() {
        return fileContents;
    }

    /**
     * Replaces the saved text of the file. Blank contents are rejected, as in the constructor, since a saved
     * dotfile with them could not be loaded again.
     *
     * @param fileContents the new contents.
     * @throws BlankValueException if {@code fileContents} is {@code null} or blank. The contents are left unchanged.
     */
    public void setFileContents(@NotNull String fileContents) {
        this.fileContents = requireText(fileContents, FILE_CONTENTS_REQUIRED);
    }

    /**
     * @return the folder holding the file, with a leading {@code ~} expanded to the home folder.
     */
    @NotNull
    @JsonIgnore
    public String getFilePath() {
        return PathUtil.expandPath(shortFilePath);
    }

    /**
     * @return the folder holding the file in short form, with the home folder as {@code ~} and {@code /} as the
     * separator. This is the form saved to the JSON.
     */
    @JsonProperty("filePath")
    public @NotNull String getShortFilePath() {
        return shortFilePath;
    }

    /**
     * Moves the file to another folder, keeping its name. The folder is stored shortened, with the home folder as
     * {@code ~}.
     *
     * @param filePath the new folder, or a blank string for the home folder.
     * @throws BlankValueException if {@code filePath} is {@code null}. The folder is left unchanged.
     */
    public void setFilePath(@NotNull String filePath) {
        this.shortFilePath = PathUtil.shortenPath(requireFolder(filePath));
    }

    /**
     * Moves the dotfile to another file, its folder and name together. Both are checked before either is set, so a
     * path that names no file never leaves the dotfile in a new folder under its old name. The folder is stored
     * shortened, as {@link #setFilePath} stores it.
     *
     * @param pathToFile the file, with its folder.
     * @throws BlankValueException if {@code pathToFile} names no file, such as a root, or has no folder. Nothing is
     *                             changed.
     */
    public void setPathToFile(@NotNull Path pathToFile) {
        Path name = pathToFile.getFileName();

        Path folder = pathToFile.getParent();

        String newFilename = requireText((name == null) ? null : name.toString(), FILENAME_REQUIRED);

        String newFolder = requireFolder((folder == null) ? null : folder.toString());

        this.shortFilePath = PathUtil.shortenPath(newFolder);
        this.filename = newFilename;
    }

    @Override
    public boolean equals(Object o) {
        if (o == null || getClass() != o.getClass()) return false;

        Dotfile dotFile = (Dotfile) o;
        return Objects.equals(key, dotFile.key);
    }

    @Override
    public int hashCode() {
        return Objects.hash(key);
    }

    /**
     * Describes the dotfile without its contents, which can be a secret (a saved {@code .netrc}), so a log line that
     * prints a dotfile never puts them in {@code events.log}. Only their length is shown.
     *
     * @return the key, where the file belongs and how long its contents are.
     */
    @Override
    public String toString() {
        return interpolate("Dotfile{key=\"{}\", filepath=\"{}/{}\", content={} characters}", key, shortFilePath,
                filename, fileContents.length());
    }
}
