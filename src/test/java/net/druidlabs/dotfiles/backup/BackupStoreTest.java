package net.druidlabs.dotfiles.backup;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import net.druidlabs.dotfiles.Dotfile;
import net.druidlabs.dotfiles.exceptions.BackupDamagedException;
import net.druidlabs.dotfiles.exceptions.BlankValueException;
import net.druidlabs.dotfiles.io.IOTasks;
import net.druidlabs.dotfiles.persistence.JsonPersistence;
import net.druidlabs.dotfiles.transformer.HashHandler;
import net.druidlabs.dotfiles.transformer.JsonHandler;

class BackupStoreTest {

    /**
     * The tag Drive gives a file, an MD5 of 32 hex characters, which is easy to pass by mistake for a hash.
     */
    private static final String DRIVE_TAG = "5e17a8a69172f4dd809dc821eed5759c";

    @TempDir
    Path appFolder;

    Path backupsFolder;

    BackupStore store;

    final Dotfile vimrc = new Dotfile("vimrc", "set number\nset expandtab\n", "~", ".vimrc");

    final Dotfile bashrc = new Dotfile("bashrc", "alias ll='ls -alF'\n", "~", ".bashrc");

    final Dotfile gitconfig = new Dotfile("gitconfig", "[user]\n\tname = Andrew\n", "~", ".gitconfig");

    @BeforeEach
    void setUp() {
        //Not created: the first save creates it, as on a real first push
        backupsFolder = appFolder.resolve("backups");

        store = new BackupStore(backupsFolder);
    }

    private static Set<Dotfile> setOf(Dotfile... dotfiles) {
        return new HashSet<>(List.of(dotfiles));
    }

    /**
     * The dotfiles in reverse key order, so writing them in the set's order instead of the canonical key order always
     * gives a different file. A small {@link HashSet} can happen to iterate in key order and hide that.
     */
    private Set<Dotfile> inReverseKeyOrder() {
        return new LinkedHashSet<>(List.of(vimrc, gitconfig, bashrc));
    }

    private List<String> filesInBackupsFolder() throws IOException {
        try (Stream<Path> files = Files.list(backupsFolder)) {
            return files.map(file -> file.getFileName().toString())
                    .sorted()
                    .toList();
        }
    }

    @Test
    void save_shouldNameTheBackupAfterTheHashOfItsBytes() throws IOException {
        //What undo checks before restoring: the name must match the bytes, without parsing them
        String hash = store.save(inReverseKeyOrder());

        byte[] bytes = Files.readAllBytes(backupsFolder.resolve(hash + ".json"));

        assertEquals(hash, HashHandler.hash(new String(bytes, StandardCharsets.UTF_8)));
        assertEquals(HashHandler.hashDotfiles(inReverseKeyOrder()), hash);
    }

    @Test
    void save_shouldWriteTheCanonicalForm() throws IOException {
        String hash = store.save(inReverseKeyOrder());

        assertEquals(JsonHandler.canonicalSerialiseToJsonString(List.of(bashrc, gitconfig, vimrc)),
                Files.readString(store.pathFor(hash)));
        assertNotEquals(JsonHandler.serialiseToJsonString(inReverseKeyOrder()), Files.readString(store.pathFor(hash)));
    }

    @Test
    void save_shouldCreateTheMissingBackupsFolder() throws IOException {
        assertFalse(Files.exists(backupsFolder));

        String hash = store.save(setOf(vimrc));

        assertTrue(Files.isRegularFile(backupsFolder.resolve(hash + ".json")));
    }

    @Test
    void save_withSameDotfilesInAnotherOrder_shouldLeaveOneFile() throws IOException {
        //The remote copy parsed on two runs, each giving its own HashSet order
        String first = store.save(new HashSet<>(List.of(vimrc, bashrc, gitconfig)));
        String second = store.save(new HashSet<>(List.of(gitconfig, bashrc, vimrc)));

        assertEquals(first, second);
        assertEquals(List.of(first + ".json"), filesInBackupsFolder());
    }

    @Test
    void save_withDifferentDotfiles_shouldKeepBothBackups() throws IOException {
        //A push writes its new backup while the previous one is still there; deleting that is the caller's job
        String previous = store.save(setOf(vimrc));
        String next = store.save(setOf(vimrc, bashrc));

        assertNotEquals(previous, next);
        assertEquals(Stream.of(previous + ".json", next + ".json").sorted().toList(), filesInBackupsFolder());
    }

    @Test
    void save_overDamagedBackup_shouldRepairIt() throws IOException {
        String hash = store.save(setOf(vimrc));
        Path backup = store.pathFor(hash);

        Files.writeString(backup, "[{\"key\":\"vimrc\",\"fileCont");

        assertEquals(hash, store.save(setOf(vimrc)));
        assertEquals(hash, HashHandler.hash(Files.readString(backup)));
    }

    @Test
    void save_withLeftoverTemporaryFile_shouldReplaceIt() throws IOException {
        //A crash between writing and moving left a longer temporary file behind
        String hash = HashHandler.hashDotfiles(setOf(vimrc));
        Files.createDirectories(backupsFolder);
        Files.writeString(backupsFolder.resolve(hash + ".json.tmp"), "x".repeat(10_000));

        store.save(setOf(vimrc));

        assertEquals(List.of(hash + ".json"), filesInBackupsFolder());
        assertEquals(hash, HashHandler.hash(Files.readString(store.pathFor(hash))));
    }

    @Test
    void save_ofEmptySet_shouldWriteEmptyArray() throws IOException {
        //A remote copy holding [] after every dotfile was removed on another machine
        String hash = store.save(Set.of());

        assertEquals("[]", Files.readString(store.pathFor(hash)));
        assertEquals(HashHandler.hashDotfiles(Set.of()), hash);
    }

    @Test
    void save_withNonAsciiContents_shouldKeepThemThroughTheDisk() throws IOException {
        Dotfile notes = new Dotfile("notes", "café, naïve, 日本語, 🚀\n", "~", ".notes");

        String hash = store.save(setOf(notes));

        byte[] bytes = Files.readAllBytes(store.pathFor(hash));

        assertArrayEquals(JsonHandler.canonicalSerialiseToJsonString(List.of(notes)).getBytes(StandardCharsets.UTF_8),
                bytes);
        assertEquals(hash, HashHandler.hash(new String(bytes, StandardCharsets.UTF_8)));
        assertEquals("café, naïve, 日本語, 🚀\n",
                JsonHandler.deserialiseToSet(new String(bytes, StandardCharsets.UTF_8)).iterator().next()
                        .getFileContents());
    }

    @Test
    void backup_copiedOverSaveFile_shouldLoad() throws IOException {
        //Recovery by hand when undo can't be used: copy backups/<hash>.json over .files
        Set<Dotfile> dotfiles = setOf(vimrc, bashrc, gitconfig);
        String hash = store.save(dotfiles);

        Path saveFile = appFolder.resolve(".files");
        Files.copy(store.pathFor(hash), saveFile);

        Set<Dotfile> loaded = new JsonPersistence(saveFile).load();

        assertEquals(HashHandler.hashDotfiles(dotfiles), HashHandler.hashDotfiles(loaded));
    }

    @Test
    void save_whenBackupsIsAFile_shouldThrowAndWriteNothingElsewhere() throws IOException {
        Files.writeString(backupsFolder, "not a folder");

        assertThrows(IOException.class, () -> store.save(setOf(vimrc)));

        assertEquals("not a folder", Files.readString(backupsFolder));

        try (Stream<Path> files = Files.list(appFolder)) {
            assertEquals(List.of(backupsFolder), files.toList());
        }
    }

    @Test
    void save_withNullSet_shouldThrowIllegalArgument() {
        assertThrows(IllegalArgumentException.class, () -> store.save(null));
    }

    @Test
    void read_shouldGiveBackExactlyWhatSaveWrote() throws IOException {
        String hash = store.save(inReverseKeyOrder());

        String canonical = store.read(hash);

        assertEquals(JsonHandler.canonicalSerialiseToJsonString(List.of(bashrc, gitconfig, vimrc)), canonical);
        assertEquals(hash, HashHandler.hashDotfiles(JsonHandler.deserialiseToSet(canonical)));
    }

    @Test
    void read_ofEmptySetBackup_shouldGiveEmptyArray() throws IOException {
        //What a fresh machine's forced pull backs up, and what undoing it puts back
        String hash = store.save(Set.of());

        assertEquals("[]", store.read(hash));
    }

    @Test
    void read_withNonAsciiContents_shouldKeepThem() throws IOException {
        Dotfile notes = new Dotfile("notes", "café, naïve, 日本語, 🚀\n", "~", ".notes");

        String hash = store.save(setOf(notes));

        assertEquals("café, naïve, 日本語, 🚀\n",
                JsonHandler.deserialiseToSet(store.read(hash)).iterator().next().getFileContents());
    }

    @Test
    void read_afterHandEditOfContents_shouldThrowDamagedWithoutQuotingIt() throws IOException {
        //Someone "fixed" a value in the backup instead of in .files
        String hash = store.save(setOf(vimrc, bashrc));
        Path backup = store.pathFor(hash);
        Files.writeString(backup, Files.readString(backup).replace("set number", "set nonumber"));

        BackupDamagedException e = assertThrows(BackupDamagedException.class, () -> store.read(hash));

        assertEquals(hash, e.getHash());
        assertTrue(e.getMessage().contains(hash));
        assertFalse(e.getMessage().contains("number"));
        assertFalse(e.getMessage().contains("alias"));
    }

    @Test
    void read_afterEditorAddedFinalNewline_shouldThrowDamaged() throws IOException {
        //Opened and saved in an editor that ends every file with a newline: same dotfiles, different bytes
        String hash = store.save(setOf(vimrc));
        Path backup = store.pathFor(hash);
        Files.writeString(backup, Files.readString(backup) + "\n");

        assertThrows(BackupDamagedException.class, () -> store.read(hash));
    }

    @Test
    void read_ofSameDotfilesInAnotherLayout_shouldThrowDamaged() throws IOException {
        //Reformatted, or written in the set's own order: it still parses to the same dotfiles, but it isn't the
        //file that was backed up, and undoing a push uploads the text as it is
        String hash = store.save(inReverseKeyOrder());
        Path backup = store.pathFor(hash);

        Files.writeString(backup, JsonHandler.serialiseToJsonString(inReverseKeyOrder()));
        assertThrows(BackupDamagedException.class, () -> store.read(hash));

        Files.writeString(backup, JsonHandler.getMapper().writerWithDefaultPrettyPrinter()
                .writeValueAsString(List.of(bashrc, gitconfig, vimrc)));
        assertThrows(BackupDamagedException.class, () -> store.read(hash));
    }

    @Test
    void read_ofAnotherBackupCopiedOverIt_shouldThrowDamaged() throws IOException {
        //A valid backup, but of other dotfiles: copied over by hand while sorting out the folder
        String hash = store.save(setOf(vimrc));
        String other = store.save(setOf(vimrc, bashrc));
        Files.copy(store.pathFor(other), store.pathFor(hash), StandardCopyOption.REPLACE_EXISTING);

        assertThrows(BackupDamagedException.class, () -> store.read(hash));
        assertEquals(store.read(other), Files.readString(store.pathFor(hash)));
    }

    @Test
    void read_ofCutOffBackup_shouldThrowDamaged() throws IOException {
        //Copied by hand onto a disk that filled up
        String hash = store.save(setOf(vimrc, bashrc));
        Path backup = store.pathFor(hash);
        String canonical = Files.readString(backup);
        Files.writeString(backup, canonical.substring(0, canonical.length() / 2));

        assertThrows(BackupDamagedException.class, () -> store.read(hash));
    }

    @Test
    void read_ofBytesThatArentUtf8_shouldThrowDamaged() throws IOException {
        //Re-saved by an editor in Windows-1252: é becomes a single byte that isn't valid UTF-8
        Dotfile notes = new Dotfile("notes", "café\n", "~", ".notes");
        String hash = store.save(setOf(notes));
        Path backup = store.pathFor(hash);
        Files.write(backup, Files.readString(backup).getBytes(StandardCharsets.ISO_8859_1));

        BackupDamagedException e = assertThrows(BackupDamagedException.class, () -> store.read(hash));

        assertEquals(hash, e.getHash());
    }

    @Test
    void read_ofMissingBackup_shouldThrowNoSuchFile() throws IOException {
        //Deleted by hand while .sync still names it
        String hash = HashHandler.hashDotfiles(setOf(vimrc));

        assertThrows(NoSuchFileException.class, () -> store.read(hash));

        store.save(setOf(bashrc));

        assertThrows(NoSuchFileException.class, () -> store.read(hash));
    }

    @Test
    void read_withHashPointingOutsideTheBackupsFolder_shouldThrowBeforeReading() throws IOException {
        //A hand-edited .sync: "../.files" would resolve to this file beside the backups folder
        Files.createDirectories(backupsFolder);
        Files.writeString(appFolder.resolve(".files.json"), "[]");

        assertThrows(IllegalArgumentException.class, () -> store.read("../.files"));
        assertThrows(IllegalArgumentException.class, () -> store.read(DRIVE_TAG));
        assertThrows(BlankValueException.class, () -> store.read(""));
    }

    @Test
    void delete_shouldRemoveOnlyThatBackup() throws IOException {
        String previous = store.save(setOf(vimrc));
        String next = store.save(setOf(vimrc, bashrc));

        store.delete(previous);

        assertEquals(List.of(next + ".json"), filesInBackupsFolder());
    }

    @Test
    void delete_ofMissingBackup_shouldDoNothing() throws IOException {
        //Already deleted by hand, or the folder was never created
        String hash = HashHandler.hashDotfiles(setOf(vimrc));

        assertDoesNotThrow(() -> store.delete(hash));

        store.save(setOf(bashrc));

        assertDoesNotThrow(() -> store.delete(hash));
        assertEquals(1, filesInBackupsFolder().size());
    }

    @Test
    void delete_shouldAlsoRemoveLeftoverTemporaryFile() throws IOException {
        String hash = store.save(setOf(vimrc));
        Files.writeString(IOTasks.tempFileFor(store.pathFor(hash)), "cut off");

        store.delete(hash);

        assertEquals(List.of(), filesInBackupsFolder());
    }

    @Test
    void delete_withOnlyLeftoverTemporaryFile_shouldRemoveIt() throws IOException {
        //A crash before the move: there's no backup, only its temporary file
        String hash = HashHandler.hashDotfiles(setOf(vimrc));
        Files.createDirectories(backupsFolder);
        Files.writeString(IOTasks.tempFileFor(store.pathFor(hash)), "cut off");

        store.delete(hash);

        assertEquals(List.of(), filesInBackupsFolder());
    }

    @Test
    void pathFor_shouldBeTheHashInTheBackupsFolder() {
        String hash = HashHandler.hash("anything");

        assertEquals(backupsFolder.resolve(hash + ".json"), store.pathFor(hash));
    }

    @Test
    void pathFor_withMalformedHash_shouldThrow() {
        //What a hand-edited .sync could hold
        String hash = HashHandler.hash("anything");

        for (String malformed : List.of("../.files", "../../.ssh/id_ed25519", DRIVE_TAG, hash.toUpperCase(),
                hash + ".json", hash.substring(1), " " + hash)) {
            assertThrows(IllegalArgumentException.class, () -> store.pathFor(malformed), malformed);
        }

        assertThrows(BlankValueException.class, () -> store.pathFor(""));
        assertThrows(BlankValueException.class, () -> store.pathFor("   "));
        assertThrows(BlankValueException.class, () -> store.pathFor(null));
    }

    @Test
    void delete_withHashPointingOutsideTheBackupsFolder_shouldThrowAndDeleteNothing() throws IOException {
        //Without the check, "../.files" would resolve to this file beside the backups folder
        Path saveFile = appFolder.resolve(".files.json");
        Files.writeString(saveFile, "[]");

        assertThrows(IllegalArgumentException.class, () -> store.delete("../.files"));
        assertThrows(IllegalArgumentException.class, () -> store.delete(DRIVE_TAG));
        assertThrows(BlankValueException.class, () -> store.delete(""));

        assertTrue(Files.exists(saveFile));
    }
}
