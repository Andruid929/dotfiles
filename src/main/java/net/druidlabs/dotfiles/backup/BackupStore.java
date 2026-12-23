package net.druidlabs.dotfiles.backup;

import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Set;

import net.druidlabs.dotfiles.Dotfile;
import net.druidlabs.dotfiles.constants.FilePaths;
import net.druidlabs.dotfiles.exceptions.BackupDamagedException;
import net.druidlabs.dotfiles.exceptions.BlankValueException;
import net.druidlabs.dotfiles.io.IOTasks;
import net.druidlabs.dotfiles.transformer.HashHandler;
import net.druidlabs.dotfiles.transformer.JsonHandler;

/**
 * Keeps the dotfiles a push or pull replaces, so the {@code undo} command can put them back (plan §3).
 * <p>
 * Each backup is named after the hash of what it holds, {@code <hash>.json}, and holds exactly the canonical form that
 * hash was taken from ({@link JsonHandler#canonicalSerialiseToJsonString}), so the SHA-256 of a backup's bytes equals
 * its name unless it was damaged or edited. That form is also what {@code .files} is written as, apart from the order
 * of the entries, so copying a backup over {@code .files} gives a save file that loads.
 * <p>
 * The undo record in {@code .sync} stores the hash and never a path, and every hash goes through
 * {@link HashHandler#requireHash} before it's turned into one, so a hand-edited {@code .sync} can't point outside the
 * backups folder. The folder is created by the first save, never by {@code IOTasks.validateAppPaths()}.
 * <p>
 * Which backup to keep is up to the caller: only the last push or pull can be undone, so it deletes the previous
 * backup once a new one is recorded, unless both have the same hash, since they are then the same file.
 */
public final class BackupStore {

    /**
     * What a backup's hash is called in the message when it's malformed.
     */
    private static final String HASH_NAME = "Backup hash";

    /**
     * The folder the backups are kept in.
     */
    private final Path backupDir;

    /**
     * Creates a store that keeps its backups in the given folder, such as one in a test's temporary folder.
     *
     * @param backupDir the folder to keep the backups in. It doesn't need to exist yet.
     */
    public BackupStore(@NotNull Path backupDir) {
        this.backupDir = backupDir;
    }

    /**
     * Creates a store that keeps its backups in {@link FilePaths#BACKUPS_DIR}.
     */
    public BackupStore() {
        this(FilePaths.BACKUPS_DIR);
    }

    /**
     * Writes a backup of the given dotfiles, creating the backups folder if it's missing. The file is written
     * atomically, so a crash leaves either no backup or a complete one, never part of one. Saving dotfiles that already
     * have a backup writes the same file again, which also repairs one that was damaged.
     *
     * @param dotfiles the dotfiles to back up, such as the remote copy a push is about to replace.
     * @return the backup's hash, which is also its name and what the undo record stores.
     * @throws IllegalArgumentException if {@code dotfiles} is {@code null}.
     * @throws IOException              if the dotfiles can't be serialised, or the folder or file can't be written.
     */
    public @NotNull String save(@NotNull Set<Dotfile> dotfiles) throws IOException {
        //noinspection ConstantValue
        if (dotfiles == null) {
            throw new IllegalArgumentException("Dotfiles set required to save backup");
        }

        String canonical = JsonHandler.canonicalSerialiseToJsonString(dotfiles);

        String hash = HashHandler.hash(canonical);

        Files.createDirectories(backupDir);

        IOTasks.atomicSave(pathFor(hash), canonical);

        return hash;
    }

    /**
     * Reads a backup back and checks it's what was backed up: its bytes must be UTF-8 and hash to its name (plan §3).
     * Any change fails, even one that leaves the same dotfiles, such as a reformat or a newline an editor added, since
     * the file was written as exactly the canonical text the hash was taken from. Nothing is parsed here, so the text
     * returned is exactly what was checked, ready to upload as it is or to parse with
     * {@link JsonHandler#deserialiseToSet}.
     *
     * @param hash the hash of the backup to read.
     * @return the backup's canonical text.
     * @throws BlankValueException      if the hash is blank.
     * @throws IllegalArgumentException if it isn't 64 lower-case hex characters.
     * @throws NoSuchFileException      if there's no backup with that hash.
     * @throws BackupDamagedException   if the backup isn't UTF-8 or doesn't hash to its name.
     * @throws IOException              if the backup can't be read.
     */
    public @NotNull String read(@NotNull String hash) throws IOException {
        Path backupFile = pathFor(hash);

        String canonical;

        try {
            canonical = Files.readString(backupFile);

        } catch (CharacterCodingException e) {
            throw new BackupDamagedException(hash, e);
        }

        if (!HashHandler.hash(canonical).equals(hash)) {
            throw new BackupDamagedException(hash, null);
        }

        return canonical;
    }

    /**
     * Deletes a backup, along with the temporary file a crash while writing it may have left. A backup that doesn't
     * exist is not an error, since deleting is only ever cleanup.
     *
     * @param hash the hash of the backup to delete.
     * @throws BlankValueException      if the hash is blank.
     * @throws IllegalArgumentException if it isn't 64 lower-case hex characters.
     * @throws IOException              if the backup or its temporary file exists but can't be deleted.
     */
    public void delete(@NotNull String hash) throws IOException {
        Path backupFile = pathFor(hash);
        Path tempBackupFile = IOTasks.tempFileFor(backupFile);

        Files.deleteIfExists(backupFile);
        Files.deleteIfExists(tempBackupFile);
    }

    /**
     * Gets where the backup with the given hash is kept, whether it exists or not.
     *
     * @param hash the backup's hash.
     * @return the backup's file, {@code <hash>.json} in the backups folder.
     * @throws BlankValueException      if the hash is blank.
     * @throws IllegalArgumentException if it isn't 64 lower-case hex characters, which also refuses anything that would
     *                                  resolve outside the backups folder.
     */
    public @NotNull Path pathFor(@NotNull String hash) {
        HashHandler.requireHash(hash, HASH_NAME);

        return backupDir.resolve(hash + ".json");
    }

}
