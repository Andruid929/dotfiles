package net.druidlabs.dotfiles.sync.state;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.core.JsonProcessingException;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.druidlabs.dotfiles.Dotfile;
import net.druidlabs.dotfiles.transformer.HashHandler;

class SyncDifferencesTest {

    private static final String BASHRC = "alias ll='ls -alF'\nexport EDITOR=vim\n";

    private static final String VIMRC = "set number\nsyntax on\n";

    private static Dotfile bashrc() {
        return new Dotfile("bashrc", BASHRC, "~", ".bashrc");
    }

    private static Dotfile vimrc() {
        return new Dotfile("vimrc", VIMRC, "~", ".vimrc");
    }

    private static Dotfile gitconfig() {
        return new Dotfile("gitconfig", "[user]\n\tname = Andrew\n", "~", ".gitconfig");
    }

    /**
     * The vimrc made a template and turned back, as {@code update --template} then {@code --no-template} leaves it.
     */
    private static Dotfile templateTurnedBack() {
        Dotfile dotfile = vimrc();
        dotfile.setTemplate(true);
        dotfile.setTemplate(false);
        return dotfile;
    }

    private static Set<Dotfile> setOf(Dotfile... dotfiles) {
        return new HashSet<>(List.of(dotfiles));
    }

    @Test
    void of_withSameDotfilesBuiltSeparately_shouldBeEmpty() {
        //Each side parsed from its own file, so equal fields but different objects, in a different order
        SyncDifferences differences = SyncDifferences.of(setOf(bashrc(), vimrc(), gitconfig()),
                setOf(gitconfig(), vimrc(), bashrc()));

        assertTrue(differences.isEmpty());
        assertEquals(List.of(), differences.getOnlyLocal());
        assertEquals(List.of(), differences.getOnlyRemote());
        assertEquals(List.of(), differences.getChanged());
    }

    @Test
    void of_withBothSidesEmpty_shouldBeEmpty() {
        assertTrue(SyncDifferences.of(Set.of(), Set.of()).isEmpty());
    }

    @Test
    void of_withDotfileSavedOnlyHere_shouldBeOnlyLocal() {
        SyncDifferences differences = SyncDifferences.of(setOf(bashrc(), vimrc()), setOf(bashrc()));

        assertEquals(List.of("vimrc"), differences.getOnlyLocal());
        assertEquals(List.of(), differences.getOnlyRemote());
        assertEquals(List.of(), differences.getChanged());
        assertFalse(differences.isEmpty());
    }

    @Test
    void of_withDotfileAddedOnAnotherMachine_shouldBeOnlyRemote() {
        SyncDifferences differences = SyncDifferences.of(setOf(bashrc()), setOf(bashrc(), vimrc()));

        assertEquals(List.of(), differences.getOnlyLocal());
        assertEquals(List.of("vimrc"), differences.getOnlyRemote());
        assertEquals(List.of(), differences.getChanged());
        assertFalse(differences.isEmpty());
    }

    @Test
    void of_withEmptyRemote_shouldListEveryLocalDotfile() {
        //A remote file holding [] after every dotfile was removed on another machine
        SyncDifferences differences = SyncDifferences.of(setOf(vimrc(), bashrc()), Set.of());

        assertEquals(List.of("bashrc", "vimrc"), differences.getOnlyLocal());
        assertEquals(List.of(), differences.getOnlyRemote());
    }

    @Test
    void of_withContentsEditedOnOneSide_shouldBeChanged() {
        Dotfile edited = new Dotfile("bashrc", BASHRC.replace("-alF", "-alh"), "~", ".bashrc");

        SyncDifferences differences = SyncDifferences.of(setOf(edited, vimrc()), setOf(bashrc(), vimrc()));

        assertEquals(List.of("bashrc"), differences.getChanged());
        assertEquals(List.of(), differences.getOnlyLocal());
        assertEquals(List.of(), differences.getOnlyRemote());
    }

    @Test
    void of_withOnlyFolderChanged_shouldBeChanged() {
        //Same contents and filename, saved again from a new folder: placing it would write somewhere else
        Dotfile moved = new Dotfile("nvim", VIMRC, "~/.config/nvim", "init.vim");
        Dotfile original = new Dotfile("nvim", VIMRC, "~/.vim", "init.vim");

        assertEquals(List.of("nvim"), SyncDifferences.of(setOf(moved), setOf(original)).getChanged());
    }

    @Test
    void of_withOnlyFilenameChanged_shouldBeChanged() {
        Dotfile renamed = new Dotfile("vimrc", VIMRC, "~", "_vimrc");

        assertEquals(List.of("vimrc"), SyncDifferences.of(setOf(renamed), setOf(vimrc())).getChanged());
    }

    @Test
    void of_withDotfileMadeATemplateOnAnotherMachine_shouldBeChanged() {
        //Same contents, folder and filename, but here 'place' puts it back and there it needs -p, so pushing or
        //pulling changes how it's placed
        Dotfile template = new Dotfile("vimrc", VIMRC, "~", ".vimrc", true);

        SyncDifferences differences = SyncDifferences.of(setOf(vimrc(), bashrc()), setOf(template, bashrc()));

        assertEquals(List.of("vimrc"), differences.getChanged());
        assertEquals(List.of(), differences.getOnlyLocal());
        assertEquals(List.of(), differences.getOnlyRemote());
    }

    @Test
    void of_withTemplateOnBothSides_shouldBeEmpty() {
        Dotfile here = new Dotfile("gitignore", "target/\n", "~/project", ".gitignore", true);
        Dotfile there = new Dotfile("gitignore", "target/\n", "~\\project", ".gitignore", true);

        assertTrue(SyncDifferences.of(setOf(here), setOf(there)).isEmpty());
    }

    @Test
    void of_withWindowsLineEndingsOnOneSide_shouldBeChanged() {
        //Placing either one writes different bytes, so the line endings are a real difference
        Dotfile savedOnWindows = new Dotfile("vimrc", VIMRC.replace("\n", "\r\n"), "~", ".vimrc");

        assertEquals(List.of("vimrc"), SyncDifferences.of(setOf(savedOnWindows), setOf(vimrc())).getChanged());
    }

    @Test
    void of_withFolderSavedOnWindows_shouldMatchLinux() {
        Dotfile onLinux = new Dotfile("nvim", VIMRC, "~/.config/nvim", "init.vim");
        Dotfile onWindows = new Dotfile("nvim", VIMRC, "~\\.config\\nvim", "init.vim");

        assertTrue(SyncDifferences.of(setOf(onLinux), setOf(onWindows)).isEmpty());
    }

    @Test
    void of_withKeyTypedInDifferentCase_shouldMatchByKey() {
        //Builds from before keys were lower-cased kept them as typed
        Dotfile typedUpper = new Dotfile("Bashrc", BASHRC, "~", ".bashrc");

        assertTrue(SyncDifferences.of(setOf(typedUpper), setOf(bashrc())).isEmpty());
    }

    @Test
    void of_withEveryKindOfDifference_shouldSortEachList() {
        Set<Dotfile> local = new HashSet<>();
        Set<Dotfile> remote = new HashSet<>();

        for (String key : List.of("zshrc", "alacritty", "nanorc", "bashrc", "tmux")) {
            local.add(new Dotfile(key, "local " + key, "~", "." + key));
            remote.add(new Dotfile(key, "remote " + key, "~", "." + key));
        }

        for (String key : List.of("wezterm", "curlrc", "inputrc")) {
            local.add(new Dotfile(key, key, "~", "." + key));
        }

        for (String key : List.of("starship", "gitconfig", "profile")) {
            remote.add(new Dotfile(key, key, "~", "." + key));
        }

        SyncDifferences differences = SyncDifferences.of(local, remote);

        assertEquals(List.of("alacritty", "bashrc", "nanorc", "tmux", "zshrc"), differences.getChanged());
        assertEquals(List.of("curlrc", "inputrc", "wezterm"), differences.getOnlyLocal());
        assertEquals(List.of("gitconfig", "profile", "starship"), differences.getOnlyRemote());
    }

    @Test
    void of_calledTwice_shouldKeepEachResultSeparate() {
        //Push builds its differences, and nothing built later may change what its prompt shows
        SyncDifferences first = SyncDifferences.of(setOf(bashrc(), vimrc()), setOf(bashrc()));
        SyncDifferences second = SyncDifferences.of(setOf(bashrc()), setOf(gitconfig()));

        assertEquals(List.of("vimrc"), first.getOnlyLocal());
        assertEquals(List.of(), first.getOnlyRemote());

        assertEquals(List.of("bashrc"), second.getOnlyLocal());
        assertEquals(List.of("gitconfig"), second.getOnlyRemote());
    }

    @Test
    void of_shouldNotChangeTheSetsGiven() {
        Set<Dotfile> local = setOf(bashrc(), vimrc());
        Set<Dotfile> remote = setOf(bashrc(), gitconfig());

        SyncDifferences.of(local, remote);

        assertEquals(setOf(bashrc(), vimrc()), local);
        assertEquals(setOf(bashrc(), gitconfig()), remote);
    }

    @Test
    void of_withNullSet_shouldThrowIllegalArgument() {
        assertThrows(IllegalArgumentException.class, () -> SyncDifferences.of(null, Set.of()));
        assertThrows(IllegalArgumentException.class, () -> SyncDifferences.of(Set.of(), null));
    }

    @Test
    void lists_shouldBeUnmodifiable() {
        SyncDifferences differences = SyncDifferences.of(setOf(vimrc()), setOf(bashrc()));

        assertThrows(UnsupportedOperationException.class, () -> differences.getOnlyLocal().add("gitconfig"));
        assertThrows(UnsupportedOperationException.class, () -> differences.getOnlyRemote().clear());
        assertThrows(UnsupportedOperationException.class, () -> differences.getChanged().add("gitconfig"));
    }

    @Test
    void isEmpty_shouldMatchWhetherBothSidesHashTheSame() throws JsonProcessingException {
        //A prompt must never say "no differences" for a conflict, nor list any when both sides agree
        Dotfile nvimOnLinux = new Dotfile("nvim", VIMRC, "~/.config/nvim", "init.vim");

        Map<String, List<Set<Dotfile>>> cases = new HashMap<>(Map.of(
                "same", List.of(setOf(bashrc(), vimrc()), setOf(vimrc(), bashrc())),
                "both empty", List.of(Set.of(), Set.of()),
                "only local", List.of(setOf(bashrc(), vimrc()), setOf(bashrc())),
                "only remote", List.of(Set.of(), setOf(gitconfig())),
                "contents", List.of(setOf(bashrc()), setOf(new Dotfile("bashrc", BASHRC + "\n", "~", ".bashrc"))),
                "line endings", List.of(setOf(vimrc()),
                        setOf(new Dotfile("vimrc", VIMRC.replace("\n", "\r\n"), "~", ".vimrc"))),
                "folder", List.of(setOf(nvimOnLinux), setOf(new Dotfile("nvim", VIMRC, "~/.vim", "init.vim"))),
                "filename", List.of(setOf(vimrc()), setOf(new Dotfile("vimrc", VIMRC, "~", "_vimrc"))),
                "windows folder", List.of(setOf(nvimOnLinux),
                        setOf(new Dotfile("nvim", VIMRC, "~\\.config\\nvim", "init.vim"))),
                "key case", List.of(setOf(bashrc()), setOf(new Dotfile("BASHRC", BASHRC, "~", ".bashrc")))));

        //Past Map.of's ten pairs
        cases.put("template flag", List.of(setOf(vimrc()), setOf(new Dotfile("vimrc", VIMRC, "~", ".vimrc", true))));
        cases.put("template flag turned off", List.of(setOf(vimrc()), setOf(templateTurnedBack())));

        for (Map.Entry<String, List<Set<Dotfile>>> entry : cases.entrySet()) {
            Set<Dotfile> local = entry.getValue().get(0);
            Set<Dotfile> remote = entry.getValue().get(1);

            boolean sameHash = HashHandler.hashDotfiles(local).equals(HashHandler.hashDotfiles(remote));

            assertEquals(sameHash, SyncDifferences.of(local, remote).isEmpty(), entry.getKey());
        }
    }
}
