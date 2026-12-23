package net.druidlabs.dotfiles;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import java.nio.file.Path;

import io.github.andruid929.leutils.wora.PathFinder;
import net.druidlabs.dotfiles.exceptions.BlankValueException;

class DotfileTest {

    @Test
    void constructor_shouldSetFields() {
        String path = Path.of("/path/to").toString();

        Dotfile dotfile = new Dotfile("mykey", "content", path, "file.txt");
        assertEquals("mykey", dotfile.getKey());
        assertEquals("content", dotfile.getFileContents());
        assertEquals("file.txt", dotfile.getFilename());
        assertEquals(path, dotfile.getFilePath());
    }

    @Test
    void constructor_withBlankKey_shouldThrowBlankValueException() {
        assertThrows(BlankValueException.class, () -> new Dotfile("", "content", "/path/to", "file.txt"));
        assertThrows(BlankValueException.class, () -> new Dotfile("  ", "content", "/path/to", "file.txt"));
    }

    @Test
    void constructor_withBlankContents_shouldThrowBlankValueException() {
        assertThrows(BlankValueException.class, () -> new Dotfile("key", "", "/path/to", "file.txt"));
        assertThrows(BlankValueException.class, () -> new Dotfile("key", "  ", "/path/to", "file.txt"));
    }

    @Test
    void constructor_withBlankFilename_shouldThrowBlankValueException() {
        assertThrows(BlankValueException.class, () -> new Dotfile("key", "content", "/path/to", ""));
        assertThrows(BlankValueException.class, () -> new Dotfile("key", "content", "/path/to", "  "));
    }

    @Test
    void constructor_shouldStoreHomePathShortened() {
        String path = Path.of(PathFinder.USER_HOME, ".config", "nvim").toString();

        Dotfile dotfile = new Dotfile("key", "content", path, "init.lua");
        assertEquals("~/.config/nvim", dotfile.getShortFilePath());
        assertEquals(path, dotfile.getFilePath());
        assertEquals(Path.of(PathFinder.USER_HOME, ".config", "nvim", "init.lua"), dotfile.getPathToFile());
    }

    @Test
    void constructor_shouldAcceptBackslashTilde() {
        Dotfile dotfile = new Dotfile("key", "content", "~\\.config\\nvim", "init.lua");
        assertEquals("~/.config/nvim", dotfile.getShortFilePath());
        assertEquals(Path.of(PathFinder.USER_HOME, ".config", "nvim").toString(), dotfile.getFilePath());
    }

    @Test
    void setFilePath_shouldStoreHomePathShortened() {
        Dotfile dotfile = new Dotfile("key", "content", "/old/path", "file.txt");

        dotfile.setFilePath(Path.of(PathFinder.USER_HOME, "dots").toString());
        assertEquals("~/dots", dotfile.getShortFilePath());
        assertEquals("file.txt", dotfile.getFilename());
    }

    @Test
    void setFilePath_shouldUpdatePath() {
        Dotfile dotfile = new Dotfile("key", "content", Path.of("/old/path").toString(), "file.txt");

        String newPath = Path.of("/new/path").toString();

        dotfile.setFilePath(newPath);
        assertEquals(newPath, dotfile.getFilePath());
        assertEquals("file.txt", dotfile.getFilename());
    }

    @Test
    void setFilePath_withBlank_shouldBeTheHomeFolder() {
        Dotfile dotfile = new Dotfile("key", "content", "/old/path", "file.txt");
        dotfile.setFilePath("");
        assertEquals(PathFinder.USER_HOME, dotfile.getFilePath());
        assertEquals("file.txt", dotfile.getFilename());
    }

    @Test
    void setPathToFile_shouldMoveFolderAndNameTogether_andShortenTheHomeFolder() {
        Dotfile dotfile = new Dotfile("nvim", "set number", "~", ".vimrc");

        dotfile.setPathToFile(Path.of(PathFinder.USER_HOME, ".config", "nvim", "init.vim"));

        assertEquals("~/.config/nvim", dotfile.getShortFilePath());
        assertEquals("init.vim", dotfile.getFilename());
        assertEquals(Path.of(PathFinder.USER_HOME, ".config", "nvim", "init.vim"), dotfile.getPathToFile());
    }

    @Test
    void setPathToFile_withARoot_shouldChangeNothing() {
        //A root names no file: on Windows a missing drive's 'Z:' isn't a folder, so update can be given one
        Path root = Path.of(PathFinder.USER_HOME).getRoot();

        Dotfile dotfile = new Dotfile("bashrc", "alias ll='ls -l'", "~", ".bashrc");

        assertThrows(BlankValueException.class, () -> dotfile.setPathToFile(root));

        assertEquals("~", dotfile.getShortFilePath());
        assertEquals(".bashrc", dotfile.getFilename());
    }

    @Test
    void setFilename_shouldUpdateFilename() {
        String path = Path.of("/path").toString();

        Dotfile dotfile = new Dotfile("key", "content", path, "oldfile.txt");
        dotfile.setFilename("newfile.txt");
        assertEquals("newfile.txt", dotfile.getFilename());
        assertEquals(path, dotfile.getFilePath());
    }

    @Test
    void setKey_shouldUpdateKey() {
        Dotfile dotfile = new Dotfile("key1", "content", "/path", "file.txt");
        dotfile.setKey("key2");
        assertEquals("key2", dotfile.getKey());
    }

    @Test
    void setKey_withBlank_shouldThrowAndKeepTheKey() {
        Dotfile dotfile = new Dotfile("key", "content", "/path", "file.txt");
        assertThrows(BlankValueException.class, () -> dotfile.setKey(""));
        assertThrows(BlankValueException.class, () -> dotfile.setKey("  "));
        assertEquals("key", dotfile.getKey());
    }

    @Test
    void setFileContents_shouldUpdateContent() {
        Dotfile dotfile = new Dotfile("key", "content1", "/path", "file.txt");
        dotfile.setFileContents("content2");
        assertEquals("content2", dotfile.getFileContents());
    }

    @Test
    void setFileContents_withBlank_shouldThrowAndKeepTheContents() {
        Dotfile dotfile = new Dotfile("key", "content", "/path", "file.txt");
        assertThrows(BlankValueException.class, () -> dotfile.setFileContents(""));
        assertThrows(BlankValueException.class, () -> dotfile.setFileContents("  "));
        assertEquals("content", dotfile.getFileContents());
    }

    @Test
    void equalsAndHashCode_shouldBeBasedOnKey() {
        Dotfile dotfile1 = new Dotfile("key1", "content1", "/path1", "file1.txt");
        Dotfile dotfile2 = new Dotfile("key1", "content2", "/path2", "file2.txt");
        Dotfile dotfile3 = new Dotfile("key2", "content1", "/path1", "file1.txt");

        assertEquals(dotfile1, dotfile2);
        assertNotEquals(dotfile1, dotfile3);
        assertEquals(dotfile1.hashCode(), dotfile2.hashCode());
        assertNotEquals(dotfile1.hashCode(), dotfile3.hashCode());
    }

    /**
     * A saved {@code .netrc}: a log line that printed the dotfile would otherwise put the password in the log.
     */
    @Test
    void toString_shouldNameTheDotfileButLeaveItsContentsOut() {
        String contents = "machine api.example.com login me password s3cr3t-t0ken\n";
        Dotfile dotfile = new Dotfile("netrc", contents, "~", ".netrc");

        String toString = dotfile.toString();

        assertTrue(toString.contains("netrc"));
        assertTrue(toString.contains(".netrc"));
        assertTrue(toString.contains(contents.length() + " characters"));
        assertFalse(toString.contains("s3cr3t-t0ken"), toString);
    }

    @Test
    void setFilename_withBlank_shouldThrowAndKeepTheFilename() {
        Dotfile dotfile = new Dotfile("key", "content", "/path", "file.txt");
        assertThrows(BlankValueException.class, () -> dotfile.setFilename(""));
        assertThrows(BlankValueException.class, () -> dotfile.setFilename("  "));
        assertEquals("file.txt", dotfile.getFilename());
    }

    @Test
    void setters_withNull_shouldThrowTheNamedExceptionAndChangeNothing() {
        Dotfile dotfile = new Dotfile("key", "content", "/path", "file.txt");

        //noinspection DataFlowIssue
        assertEquals("Key is required",
                assertThrows(BlankValueException.class, () -> dotfile.setKey(null)).getMessage());
        //noinspection DataFlowIssue
        assertEquals("File contents are required",
                assertThrows(BlankValueException.class, () -> dotfile.setFileContents(null)).getMessage());
        //noinspection DataFlowIssue
        assertEquals("File path is required",
                assertThrows(BlankValueException.class, () -> dotfile.setFilePath(null)).getMessage());
        //noinspection DataFlowIssue
        assertEquals("Filename is required",
                assertThrows(BlankValueException.class, () -> dotfile.setFilename(null)).getMessage());

        assertEquals("key", dotfile.getKey());
        assertEquals("content", dotfile.getFileContents());
        assertEquals("/path", dotfile.getShortFilePath());
        assertEquals("file.txt", dotfile.getFilename());
    }

    @Test
    void constructorAndSetters_shouldDescribeTheSameMistakeTheSameWay() {
        Dotfile dotfile = new Dotfile("key", "content", "/path", "file.txt");

        assertSameMessage(() -> new Dotfile(" ", "content", "/path", "file.txt"), () -> dotfile.setKey(" "));
        assertSameMessage(() -> new Dotfile("key", " ", "/path", "file.txt"), () -> dotfile.setFileContents(" "));
        assertSameMessage(() -> new Dotfile("key", "content", "/path", " "), () -> dotfile.setFilename(" "));
    }

    private static void assertSameMessage(Executable constructor, Executable setter) {
        String fromConstructor = assertThrows(BlankValueException.class, constructor).getMessage();
        String fromSetter = assertThrows(BlankValueException.class, setter).getMessage();

        assertEquals(fromConstructor, fromSetter);
    }
}
