package net.druidlabs.dotfiles.persistence;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import net.druidlabs.dotfiles.Dotfile;

/**
 * Checks that a run is told to save exactly when a command changed the dotfiles, on sets loaded from real save files
 * the way {@code Worker.start()} loads them. Saving when nothing changed made every command fail on a read-only save
 * file on Windows; not saving after a change would lose it.
 */
class DotfilesFingerprintTest {

    @TempDir
    Path folder;

    private Set<Dotfile> loaded(String contents) throws IOException {
        Path saveFile = folder.resolve(".files");

        Files.writeString(saveFile, contents);

        return new JsonPersistence(saveFile).load();
    }

    private Set<Dotfile> savedSet() throws IOException {
        return loaded("""
                [{"key":"bashrc","fileContents":"alias ll='ls -l'\\n","filePath":"~","filename":".bashrc"},
                 {"key":"vimrc","fileContents":"set number\\n","filePath":"~","filename":".vimrc"}]""");
    }

    private static Dotfile find(Set<Dotfile> dotfiles, String key) {
        return dotfiles.stream().filter(dotfile -> dotfile.getKey().equals(key)).findFirst().orElseThrow();
    }

    /**
     * So a command that changes nothing, such as {@code list} or {@code view}, never writes the save file.
     */
    @Test
    void matches_whenNothingChanged_shouldMatch() throws IOException {
        Set<Dotfile> dotfiles = savedSet();

        assertTrue(DotfilesFingerprint.of(dotfiles).matches(dotfiles));
    }

    @Test
    void matches_shouldNotMatch_afterUpdateChangesAFileInPlace() throws IOException {
        Set<Dotfile> dotfiles = savedSet();

        DotfilesFingerprint loaded = DotfilesFingerprint.of(dotfiles);

        //update changes the dotfile held in the set, never the set itself
        find(dotfiles, "vimrc").setFileContents("set nonumber\n");

        assertFalse(loaded.matches(dotfiles));
    }

    @Test
    void matches_shouldNotMatch_afterUpdateMovesRenamesOrRekeysAFile() throws IOException {
        Set<Dotfile> moved = savedSet();

        DotfilesFingerprint beforeMove = DotfilesFingerprint.of(moved);

        find(moved, "vimrc").setFilePath("~/.config/vim");

        assertFalse(beforeMove.matches(moved));

        Set<Dotfile> renamed = savedSet();

        DotfilesFingerprint beforeRename = DotfilesFingerprint.of(renamed);

        find(renamed, "vimrc").setFilename("vimrc");

        assertFalse(beforeRename.matches(renamed));

        Set<Dotfile> rekeyed = savedSet();

        DotfilesFingerprint beforeRekey = DotfilesFingerprint.of(rekeyed);

        find(rekeyed, "vimrc").setKey("vim");

        assertFalse(beforeRekey.matches(rekeyed));
    }

    @Test
    void matches_shouldNotMatch_afterSaveOrRemove() throws IOException {
        Set<Dotfile> saved = savedSet();

        DotfilesFingerprint beforeSave = DotfilesFingerprint.of(saved);

        saved.add(new Dotfile("gitconfig", "[user]\n\tname = Andrew\n", "~", ".gitconfig"));

        assertFalse(beforeSave.matches(saved));

        Set<Dotfile> removed = savedSet();

        DotfilesFingerprint beforeRemove = DotfilesFingerprint.of(removed);

        removed.remove(find(removed, "bashrc"));

        assertFalse(beforeRemove.matches(removed));
    }

    @Test
    void matches_whenRemovedThenSavedBackAsItWas_shouldMatch() throws IOException {
        Set<Dotfile> dotfiles = savedSet();

        DotfilesFingerprint loaded = DotfilesFingerprint.of(dotfiles);

        Dotfile vimrc = find(dotfiles, "vimrc");

        dotfiles.remove(vimrc);
        dotfiles.add(new Dotfile("vimrc", "set number\n", "~", ".vimrc"));

        assertTrue(loaded.matches(dotfiles), "Nothing on disk would change, so there's nothing to save");
    }

    /**
     * A save file formatted by hand, or written in another order, loads the same dotfiles, so a run that changes
     * nothing leaves it as it is, even when it's read-only.
     */
    @Test
    void matches_forAHandFormattedSaveFile_shouldMatch() throws IOException {
        Set<Dotfile> dotfiles = loaded("""
                [
                  {
                    "filename": ".vimrc",
                    "filePath": "~",
                    "fileContents": "set number\\n",
                    "key": "vimrc"
                  }
                ]
                """);

        assertTrue(DotfilesFingerprint.of(dotfiles).matches(dotfiles));
    }

    @Test
    void matches_forAFirstRunsEmptySaveFile_shouldMatch() throws IOException {
        Set<Dotfile> dotfiles = loaded("");

        assertTrue(DotfilesFingerprint.of(dotfiles).matches(dotfiles));
    }
}
