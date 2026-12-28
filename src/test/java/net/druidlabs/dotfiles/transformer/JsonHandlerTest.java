package net.druidlabs.dotfiles.transformer;

import static io.github.andruid929.leutils.stringutil.StringFormatter.interpolate;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;

import org.junit.jupiter.api.Test;

import java.io.File;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import io.github.andruid929.leutils.wora.PathFinder;
import net.druidlabs.dotfiles.Dotfile;
import net.druidlabs.dotfiles.exceptions.BlankValueException;
import net.druidlabs.dotfiles.exceptions.DuplicateKeysException;
import net.druidlabs.dotfiles.exceptions.NullDocumentException;

class JsonHandlerTest {

    @Test
    void roundTrip_shouldPreserveData() throws JsonProcessingException {
        String path = interpolate("name{}andrew", File.separator);

        var dotfile = new Dotfile("test file", "Hello world",
                path, "file.sql");

        Set<Dotfile> dotfilesSet = Set.of(dotfile);

        String jsonString = JsonHandler.serialiseToJsonString(dotfilesSet);

        Set<Dotfile> deserialisedSet = JsonHandler.deserialiseToSet(jsonString);

        assertEquals(dotfilesSet, deserialisedSet);

        Dotfile dotfileFromDeserialisedSet = deserialisedSet.stream().toList().getFirst();

        assertEquals("Hello world", dotfileFromDeserialisedSet.getFileContents());
        assertEquals(path, dotfileFromDeserialisedSet.getFilePath());
    }

    @Test
    void serialise_shouldStoreShortenedPath() throws JsonProcessingException {
        String path = Path.of(PathFinder.USER_HOME, ".config", "nvim").toString();

        var dotfile = new Dotfile("nvim", "Hello world", path, "init.lua");

        String jsonString = JsonHandler.serialiseToJsonString(Set.of(dotfile));

        JsonNode entry = JsonHandler.getMapper().readTree(jsonString).get(0);

        assertEquals("~/.config/nvim", entry.get("filePath").asText());
        assertEquals("init.lua", entry.get("filename").asText());
    }

    @Test
    void deserialise_shouldNormaliseBackslashTilde() throws JsonProcessingException {
        String jsonString = """
                [{"key": "nvim", "fileContents": "Hello world", "filePath": "~\\\\.config\\\\nvim", "filename": "init.lua"}]
                """;

        Dotfile dotfile = JsonHandler.deserialiseToSet(jsonString).stream().toList().getFirst();

        assertEquals("~/.config/nvim", dotfile.getShortFilePath());
        assertEquals(Path.of(PathFinder.USER_HOME, ".config", "nvim").toString(), dotfile.getFilePath());
    }

    @Test
    void roundTrip_shouldKeepAwkwardContentsExactly() throws JsonProcessingException {
        String contents = "# Windows line endings\r\n\tindented\r\n"
                + "PS1='\\[\\e[32m\\]\\u\\$ '\n"
                + "{\"editor.fontSize\": 14, \"path\": \"C:\\\\Users\"}\n"
                + "unicode: café ☕ 日本語\n"
                + "no newline at the end";

        var dotfile = new Dotfile("awkward", contents, "~", ".awkwardrc");

        String jsonString = JsonHandler.serialiseToJsonString(Set.of(dotfile));

        Dotfile reloaded = JsonHandler.deserialiseToSet(jsonString).stream().toList().getFirst();

        assertEquals(contents, reloaded.getFileContents());
    }

    @Test
    void deserialise_ofIndentedFileWrittenOnWindows_shouldLoad() throws JsonProcessingException {
        String jsonString = """
                [ {
                  "key" : "vimrc",
                  "fileContents" : "set number",
                  "filePath" : "~",
                  "filename" : ".vimrc"
                } ]
                """.replace("\n", "\r\n");

        Set<Dotfile> dotfiles = JsonHandler.deserialiseToSet(jsonString);

        assertEquals("set number", dotfiles.stream().toList().getFirst().getFileContents());
    }

    /**
     * Also what lets a build from before templates (1.1.0 and earlier) load a {@code .files} or remote copy that holds
     * one: it skips {@code "template": true} and loads the template as an ordinary dotfile.
     */
    @Test
    void deserialise_withFieldFromNewerVersion_shouldLoad() throws JsonProcessingException {
        String jsonString = """
                [{"key": "vimrc", "fileContents": "set number", "filePath": "~", "filename": ".vimrc", "savedAt": "2027-01-01T10:00:00Z"}]
                """;

        Set<Dotfile> dotfiles = JsonHandler.deserialiseToSet(jsonString);

        assertEquals(1, dotfiles.size());
    }

    @Test
    void deserialise_ofSaveFileFromBeforeTemplates_shouldLoadNoTemplates() throws JsonProcessingException {
        String savedBy110 = """
                [{"key":"bashrc","fileContents":"alias ll='ls -alF'","filePath":"~","filename":".bashrc"},
                {"key":"gitignore","fileContents":"target/","filePath":"~/project","filename":".gitignore"}]
                """;

        Set<Dotfile> dotfiles = JsonHandler.deserialiseToSet(savedBy110);

        assertEquals(2, dotfiles.size());
        assertTrue(dotfiles.stream().noneMatch(Dotfile::isTemplate));
    }

    /**
     * Writing {@code "template": false} for every ordinary dotfile would change every {@code .files} on its next save,
     * and every hash with it, so each machine's next sync would report a false conflict.
     */
    @Test
    void serialise_ofDotfileThatIsNotATemplate_shouldLeaveTheFieldOut() throws JsonProcessingException {
        String json = JsonHandler.serialiseToJsonString(List.of(new Dotfile("vimrc", "set number", "~", ".vimrc")));

        assertEquals("[{\"key\":\"vimrc\",\"fileContents\":\"set number\",\"filePath\":\"~\",\"filename\":\".vimrc\"}]",
                json);
    }

    @Test
    void roundTrip_ofTemplateBesideOrdinaryDotfile_shouldKeepEachFlag() throws JsonProcessingException {
        Dotfile template = new Dotfile("gitignore", "target/\n", "~/project", ".gitignore", true);
        Dotfile ordinary = new Dotfile("vimrc", "set number", "~", ".vimrc");

        String json = JsonHandler.serialiseToJsonString(List.of(template, ordinary));
        Set<Dotfile> reloaded = JsonHandler.deserialiseToSet(json);

        assertTrue(json.contains("\"filename\":\".gitignore\",\"template\":true}"));
        assertEquals(1, json.split("\"template\"", -1).length - 1);
        assertTrue(find(reloaded, "gitignore").isTemplate());
        assertFalse(find(reloaded, "vimrc").isTemplate());
    }

    /**
     * Someone editing {@code .files} by hand may write the flag out as {@code false} rather than delete it. It has to
     * load, and be written back the way dotfiles writes it, without the field.
     */
    @Test
    void deserialise_withTemplateFalseTypedByHand_shouldLoadAndBeWrittenWithoutIt() throws JsonProcessingException {
        String handEdited = """
                [{"key": "vimrc", "fileContents": "set nu", "filePath": "~", "filename": ".vimrc", "template": false}]
                """;

        Set<Dotfile> dotfiles = JsonHandler.deserialiseToSet(handEdited);

        assertFalse(find(dotfiles, "vimrc").isTemplate());
        assertFalse(JsonHandler.serialiseToJsonString(dotfiles).contains("template"));
    }

    private static Dotfile find(Set<Dotfile> dotfiles, String key) {
        return dotfiles.stream().filter(dotfile -> dotfile.getKey().equals(key)).findFirst().orElseThrow();
    }

    /**
     * A power cut while {@code .files} is written can leave it cut off. {@code Worker.start()} only reports
     * {@code IOException}s, so anything else would surface as "Unexpected error occurred".
     */
    @Test
    void deserialise_ofFileCutOffMidWrite_shouldThrowJsonProcessingException() throws JsonProcessingException {
        var dotfile = new Dotfile("vimrc", "set number\nset expandtab", "~", ".vimrc");

        String jsonString = JsonHandler.serialiseToJsonString(Set.of(dotfile));

        String cutOff = jsonString.substring(0, jsonString.length() / 2);

        assertThrows(JsonProcessingException.class, () -> JsonHandler.deserialiseToSet(cutOff));
    }

    /**
     * What an in-place write that didn't truncate leaves behind: the new, shorter save followed by the end of the old
     * one. Jackson stops after the first complete value by default, so without rejecting trailing tokens this would
     * load and silently drop the tail.
     */
    @Test
    void deserialise_withEndOfOlderSaveLeftAfterIt_shouldThrowJsonProcessingException() {
        String jsonString = """
                [{"key": "vimrc", "fileContents": "set number", "filePath": "~", "filename": ".vimrc"}]ilename": ".bashrc"}]""";

        assertThrows(JsonProcessingException.class, () -> JsonHandler.deserialiseToSet(jsonString));
    }

    @Test
    void deserialise_withTwoSavesPastedOneAfterTheOther_shouldThrowJsonProcessingException() {
        String jsonString = """
                [{"key": "vimrc", "fileContents": "set number", "filePath": "~", "filename": ".vimrc"}]
                [{"key": "bashrc", "fileContents": "alias ll='ls -l'", "filePath": "~", "filename": ".bashrc"}]
                """;

        assertThrows(JsonProcessingException.class, () -> JsonHandler.deserialiseToSet(jsonString));
    }

    @Test
    void deserialise_withNewlinesAnEditorAddedAtTheEnd_shouldLoad() throws JsonProcessingException {
        String jsonString = "[{\"key\": \"vimrc\", \"fileContents\": \"set number\", \"filePath\": \"~\", \"filename\": \".vimrc\"}]\r\n\r\n  \n";

        assertEquals(1, JsonHandler.deserialiseToSet(jsonString).size());
    }

    @Test
    void deserialise_withContentsEmptiedByHand_shouldThrowJsonProcessingException() {
        String jsonString = """
                [{"key": "vimrc", "fileContents": "", "filePath": "~", "filename": ".vimrc"}]
                """;

        assertThrows(JsonProcessingException.class, () -> JsonHandler.deserialiseToSet(jsonString));
    }

    @Test
    void deserialise_withKeyMissingAfterHandEdit_shouldThrowJsonProcessingException() {
        String jsonString = """
                [{"fileContents": "set number", "filePath": "~", "filename": ".vimrc"}]
                """;

        assertThrows(JsonProcessingException.class, () -> JsonHandler.deserialiseToSet(jsonString));
    }

    /**
     * Jackson passes {@code null} for a field missing from the JSON, so each one must fail with the field named rather
     * than a {@code NullPointerException} from inside the constructor.
     */
    @Test
    void deserialise_withAFieldDeletedInAHandEdit_shouldNameTheField() {
        assertMissingFieldNamed("""
                [{"fileContents": "set number", "filePath": "~", "filename": ".vimrc"}]
                """, "Key is required");
        assertMissingFieldNamed("""
                [{"key": "vimrc", "filePath": "~", "filename": ".vimrc"}]
                """, "File contents are required");
        assertMissingFieldNamed("""
                [{"key": "vimrc", "fileContents": "set number", "filename": ".vimrc"}]
                """, "File path is required");
        assertMissingFieldNamed("""
                [{"key": "vimrc", "fileContents": "set number", "filePath": "~"}]
                """, "Filename is required");
    }

    @Test
    void deserialise_withNullTypedByHand_shouldNameTheField() {
        assertMissingFieldNamed("""
                [{"key": "vimrc", "fileContents": "set number", "filePath": "~", "filename": null}]
                """, "Filename is required");
        assertMissingFieldNamed("""
                [{"key": "vimrc", "fileContents": "set number", "filePath": null, "filename": ".vimrc"}]
                """, "File path is required");
    }

    @Test
    void deserialise_withBlankFilePath_shouldLoadInTheHomeFolder() throws JsonProcessingException {
        String jsonString = """
                [{"key": "vimrc", "fileContents": "set number", "filePath": "", "filename": ".vimrc"}]
                """;

        Dotfile vimrc = JsonHandler.deserialiseToSet(jsonString).iterator().next();

        assertEquals("~", vimrc.getShortFilePath());
    }

    private static void assertMissingFieldNamed(String jsonString, String message) {
        JsonProcessingException e = assertThrows(JsonProcessingException.class,
                () -> JsonHandler.deserialiseToSet(jsonString));

        BlankValueException cause = assertInstanceOf(BlankValueException.class, e.getCause());
        assertEquals(message, cause.getMessage());
    }

    /**
     * Builds before 2026-07-28 kept keys as typed, so their {@code .files} could hold {@code Bashrc} and
     * {@code bashrc} as two dotfiles. Keys are now lower-cased, which makes them the same key.
     */
    @Test
    void deserialise_ofEarlyV1FileWithKeysDifferingInCase_shouldNameTheKey() {
        String jsonString = """
                [ {
                  "key" : "Bashrc",
                  "fileContents" : "alias ll='ls -l'",
                  "filePath" : "~",
                  "filename" : ".bashrc"
                }, {
                  "key" : "bashrc",
                  "fileContents" : "export EDITOR=vim",
                  "filePath" : "~/backup",
                  "filename" : ".bashrc"
                } ]
                """;

        var e = assertThrows(DuplicateKeysException.class, () -> JsonHandler.deserialiseToSet(jsonString));

        assertEquals(List.of("bashrc"), e.getDuplicateKeys());
        assertTrue(e.getMessage().contains("bashrc"), e.getMessage());
    }

    /**
     * Keys used to be saved much as typed, spaces and dots included, while every command now looks a typed key up in
     * its saved form ({@code view "Vim RC"} looks for {@code vim_rc}). Older files must load with their keys in that
     * form, or those dotfiles could never be viewed, placed or removed again.
     */
    @Test
    void deserialise_ofOlderFileWithKeysTypedFreely_shouldGiveEachItsSavedForm() throws JsonProcessingException {
        String jsonString = """
                [{"key": "Vim RC", "fileContents": "set number", "filePath": "~", "filename": ".vimrc"},
                 {"key": "tmux.conf", "fileContents": "set -g mouse on", "filePath": "~", "filename": ".tmux.conf"},
                 {"key": ".gitconfig", "fileContents": "[user]", "filePath": "~", "filename": ".gitconfig"}]
                """;

        List<String> keys = JsonHandler.deserialiseToSet(jsonString).stream().map(Dotfile::getKey).sorted().toList();

        assertEquals(List.of("gitconfig", "tmux_conf", "vim_rc"), keys);
    }

    /**
     * A file merged from two older ones can hold {@code tmux.conf} and {@code tmux_conf}, which are now the same key,
     * so it must fail to load with that key named rather than keep one of them.
     */
    @Test
    void deserialise_withKeysDifferingOnlyByDotOrUnderscore_shouldNameTheKey() {
        String jsonString = """
                [{"key": "tmux.conf", "fileContents": "set -g mouse on", "filePath": "~", "filename": ".tmux.conf"},
                 {"key": "tmux_conf", "fileContents": "set -g mouse off", "filePath": "~/old", "filename": ".tmux.conf"}]
                """;

        var e = assertThrows(DuplicateKeysException.class, () -> JsonHandler.deserialiseToSet(jsonString));

        assertEquals(List.of("tmux_conf"), e.getDuplicateKeys());
    }

    @Test
    void deserialise_withKeyOfOnlyDotsTypedByHand_shouldSayTheKeyIsRequired() {
        assertMissingFieldNamed("""
                [{"key": "...", "fileContents": "set number", "filePath": "~", "filename": ".vimrc"}]
                """, "Key is required");
    }

    @Test
    void deserialise_withEntryCopiedAndKeyLeftUnchanged_shouldThrow() {
        String jsonString = """
                [{"key": "vimrc", "fileContents": "set number", "filePath": "~", "filename": ".vimrc"},
                 {"key": "vimrc", "fileContents": "set number", "filePath": "~/.config/nvim", "filename": "init.vim"}]
                """;

        var e = assertThrows(DuplicateKeysException.class, () -> JsonHandler.deserialiseToSet(jsonString));

        assertEquals(List.of("vimrc"), e.getDuplicateKeys());
    }

    /**
     * Three machines' {@code .files} pasted into one array, each with its own {@code bashrc}.
     */
    @Test
    void deserialise_ofFilesMergedByHand_shouldNameEachDuplicateOnce() {
        String jsonString = """
                [{"key": "bashrc", "fileContents": "laptop", "filePath": "~", "filename": ".bashrc"},
                 {"key": "vimrc", "fileContents": "laptop", "filePath": "~", "filename": ".vimrc"},
                 {"key": "bashrc", "fileContents": "desktop", "filePath": "~", "filename": ".bashrc"},
                 {"key": "vimrc", "fileContents": "desktop", "filePath": "~", "filename": ".vimrc"},
                 {"key": "tmux", "fileContents": "desktop", "filePath": "~", "filename": ".tmux.conf"},
                 {"key": "bashrc", "fileContents": "server", "filePath": "~", "filename": ".bashrc"}]
                """;

        var e = assertThrows(DuplicateKeysException.class, () -> JsonHandler.deserialiseToSet(jsonString));

        assertEquals(2, e.getDuplicateKeys().size(), e.getDuplicateKeys().toString());
        assertEquals(Set.of("bashrc", "vimrc"), Set.copyOf(e.getDuplicateKeys()));
    }

    /**
     * Duplicates are by key, so dotfiles that share a filename in different folders are fine.
     */
    @Test
    void deserialise_withSameFilenameInDifferentFolders_shouldLoad() throws JsonProcessingException {
        String jsonString = """
                [{"key": "nvim", "fileContents": "vim.opt.number = true", "filePath": "~/.config/nvim", "filename": "init.lua"},
                 {"key": "lvim", "fileContents": "lvim.colorscheme = 'tokyonight'", "filePath": "~/.config/lvim", "filename": "init.lua"}]
                """;

        assertEquals(2, JsonHandler.deserialiseToSet(jsonString).size());
    }

    /**
     * A {@code null} left where an entry was removed. It used to load as a {@code null} dotfile and fail later,
     * outside {@code Worker.start()}'s handling.
     */
    /**
     * A whole file of {@code null}, as a script writing an empty value can leave it, which Jackson reads as a
     * {@code null} list rather than a failure.
     */
    @Test
    void deserialise_ofFileHoldingOnlyNull_shouldThrowNullDocumentException() {
        var e = assertThrows(NullDocumentException.class, () -> JsonHandler.deserialiseToSet("null\n"));

        assertEquals("It holds null rather than a list of dotfiles", e.getOriginalMessage());
    }

    @Test
    void deserialise_withNullLeftByHandEdit_shouldThrowJsonProcessingException() {
        String jsonString = """
                [{"key": "vimrc", "fileContents": "set number", "filePath": "~", "filename": ".vimrc"}, null]
                """;

        assertThrows(JsonProcessingException.class, () -> JsonHandler.deserialiseToSet(jsonString));
    }

    /**
     * Two {@code null}s used to throw a {@link NullPointerException} while looking for duplicates, which ends in
     * "Unexpected error occurred" rather than the message for a bad file.
     */
    @Test
    void deserialise_withTwoNullsLeftByHandEdit_shouldThrowJsonProcessingException() {
        String jsonString = """
                [null, {"key": "vimrc", "fileContents": "set number", "filePath": "~", "filename": ".vimrc"}, null]
                """;

        assertThrows(JsonProcessingException.class, () -> JsonHandler.deserialiseToSet(jsonString));
    }

}
