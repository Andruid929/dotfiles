package net.druidlabs.dotfiles.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;

import io.github.andruid929.leutils.wora.PathFinder;

class PathUtilTest {

    @Test
    void getPathAndFile_shouldSplitPathCorrectly() {
        Path path = Path.of("home", "andrew", ".ssh", "id_rsa");

        String[] pathAndFile = PathUtil.getPathAndFile(path);

        assertEquals(2, pathAndFile.length);

        assertEquals(Path.of("home", "andrew", ".ssh").toString(), pathAndFile[0]);
        assertEquals(Path.of("id_rsa").toString(), pathAndFile[1]);

    }

    @Test
    void getPathAndFile_withoutFolder_shouldThrow() {
        assertThrows(IllegalArgumentException.class, () -> PathUtil.getPathAndFile(Path.of(".gitignore")));
    }

    // Running 'dotfiles save -k gitignore -f .gitignore' inside a project folder must save that project's file

    @Test
    void resolveUserPath_withBareName_shouldResolveAgainstBaseFolder(@TempDir Path project) {
        assertEquals(project.resolve(".gitignore"), PathUtil.resolveUserPath(".gitignore", project));
        assertEquals(project.resolve(".gitignore"), PathUtil.resolveUserPath("  .gitignore ", project));
    }

    @Test
    void resolveUserPath_withSubfolder_shouldResolveAgainstBaseFolder(@TempDir Path project) {
        Path expected = project.resolve(Path.of(".idea", "workspace.xml"));

        assertEquals(expected, PathUtil.resolveUserPath(".idea/workspace.xml", project));
        assertEquals(expected, PathUtil.resolveUserPath("./.idea\\workspace.xml", project));
    }

    @Test
    void resolveUserPath_withParent_shouldResolveAgainstBaseFolderParent(@TempDir Path workspace) {
        Path project = workspace.resolve("project");

        assertEquals(workspace.resolve(".editorconfig"), PathUtil.resolveUserPath("../.editorconfig", project));
    }

    @Test
    void resolveUserPath_withTilde_shouldIgnoreBaseFolder(@TempDir Path project) {
        Path expected = Path.of(PathFinder.USER_HOME, ".bashrc");

        assertEquals(expected, PathUtil.resolveUserPath("~/.bashrc", project));
        assertEquals(expected, PathUtil.resolveUserPath("~\\.bashrc", project));
        assertEquals(Path.of(PathFinder.USER_HOME), PathUtil.resolveUserPath("~", project));
    }

    @Test
    void resolveUserPath_withAbsolutePath_shouldIgnoreBaseFolder(@TempDir Path project, @TempDir Path elsewhere) {
        Path absolute = elsewhere.resolve("settings.json");

        assertEquals(absolute, PathUtil.resolveUserPath(absolute.toString(), project));
        assertEquals(absolute, PathUtil.resolveUserPath(elsewhere + "/sub/../settings.json", project));
    }

    @Test
    void resolveUserPath_withRelativeBaseFolder_shouldThrow() {
        assertThrows(IllegalArgumentException.class, () -> PathUtil.resolveUserPath(".gitignore", Path.of("project")));
    }

    @Test
    void shortenPath_shouldUseTildeForHomeDir() {
        String path = Path.of("name/is/andruid929").toString();

        String absolutePath = Path.of(PathFinder.USER_HOME, "name/is/andruid929").toString();

        assertEquals("name/is/andruid929", PathUtil.shortenPath(path));

        assertEquals("~/name/is/andruid929", PathUtil.shortenPath(absolutePath));
    }

    @Test
    void shortenPath_shouldUseForwardSlashOutsideHomeDir() {
        assertEquals("C:/temp/configs", PathUtil.shortenPath("C:\\temp\\configs"));
        assertEquals("/etc/configs", PathUtil.shortenPath("/etc/configs"));
    }

    @Test
    void shortenPath_shouldNotShortenFolderSharingHomePrefix() {
        String path = Path.of(PathFinder.USER_HOME + "x", "configs").toString();

        assertEquals(path.replace("\\", "/"), PathUtil.shortenPath(path));
    }

    @Test
    void shortenPath_withBlank_shouldReturnTilde() {
        assertEquals("~", PathUtil.shortenPath(""));
        assertEquals("~", PathUtil.shortenPath("  "));
    }

    @Test
    void expandPath_shouldResolveTildeToHomeDir() {
        String path = "~/name/is/andruid929";

        String fullPath = Path.of(PathFinder.USER_HOME, "name", "is", "andruid929").toString();

        String expandedPath = PathUtil.expandPath(path);

        assertEquals(fullPath, expandedPath);
    }

    @Test
    void expandPath_shouldResolveBackslashTildeToHomeDir() {
        String fullPath = Path.of(PathFinder.USER_HOME, "name", "is", "andruid929").toString();

        assertEquals(fullPath, PathUtil.expandPath("~\\name\\is\\andruid929"));
    }

    @Test
    void expandPath_withBlankOrTildeAlone_shouldReturnHomeDir() {
        assertEquals(PathFinder.USER_HOME, PathUtil.expandPath(""));
        assertEquals(PathFinder.USER_HOME, PathUtil.expandPath("~"));
    }

    @Test
    void expandPath_withoutTilde_shouldUseOsSeparator() {
        String expected = String.join(File.separator, "name", "is", "andruid929");

        assertEquals(expected, PathUtil.expandPath("name/is\\andruid929"));
    }

    /**
     * {@code place -p ~/missing/} meant a folder, but normalising dropped the slash, so it wrote a file named
     * {@code missing}. Typed paths are checked before that.
     */
    @Test
    void endsWithSeparator_withATrailingSlash_shouldNameAFolderOnEverySystem() {
        assertTrue(PathUtil.endsWithSeparator("~/missing/", '/'));
        assertTrue(PathUtil.endsWithSeparator("~/missing/", '\\'));
        assertTrue(PathUtil.endsWithSeparator("C:/Users/me/out/", '\\'));
        assertTrue(PathUtil.endsWithSeparator("/", '/'));
    }

    @Test
    void endsWithSeparator_withATrailingBackslash_shouldNameAFolderOnlyOnWindows() {
        assertTrue(PathUtil.endsWithSeparator("C:\\Users\\me\\out\\", '\\'));
        //An ordinary filename character on Linux and macOS
        assertFalse(PathUtil.endsWithSeparator("odd\\", '/'));
    }

    @Test
    void endsWithSeparator_withSpacesAroundIt_shouldStillSeeTheSeparator() {
        assertTrue(PathUtil.endsWithSeparator("  ~/out/  ", '/'));
    }

    @Test
    void endsWithSeparator_withAFileOrTheCurrentFolder_shouldBeFalse() {
        assertFalse(PathUtil.endsWithSeparator("~/out", '/'));
        assertFalse(PathUtil.endsWithSeparator(".", '/'));
        assertFalse(PathUtil.endsWithSeparator("init.vim", '\\'));
        assertFalse(PathUtil.endsWithSeparator("   ", '/'));
    }
}
