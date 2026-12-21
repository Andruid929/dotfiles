package net.druidlabs.dotfiles.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonMappingException;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileSystemException;

import net.druidlabs.dotfiles.transformer.JsonHandler;

class ExceptionUtilTest {

    /**
     * A saved {@code .netrc}, hand-edited and left without a comma. The exception goes into {@code events.log}, so it
     * must not quote the file, and what the user is shown says where to look.
     */
    @Test
    void deserialise_ofHandEditMissingAComma_shouldPointNearItWithoutQuotingTheFile() {
        String jsonString = """
                [
                  {
                    "key": "netrc",
                    "fileContents": "machine example.com password hunter2"
                    "filePath": "~",
                    "filename": ".netrc"
                  }
                ]
                """;

        JsonProcessingException e = assertThrows(JsonProcessingException.class,
                () -> JsonHandler.deserialiseToSet(jsonString));

        assertEquals("Check near line 5, column 5", ExceptionUtil.describeParseFailure(e));
        assertFalse(e.getMessage().contains("hunter2"));
        assertFalse(e.getMessage().contains("example.com"));
    }

    /**
     * Jackson's own message quotes a token it can't read, so only the position may reach the user.
     */
    @Test
    void describeParseFailure_forAValueThatLostItsQuotes_shouldNotRepeatIt() {
        String jsonString = """
                [
                  {
                    "key": "netrc",
                    "fileContents": hunter2,
                    "filePath": "~",
                    "filename": ".netrc"
                  }
                ]
                """;

        JsonProcessingException e = assertThrows(JsonProcessingException.class,
                () -> JsonHandler.deserialiseToSet(jsonString));

        assertEquals("Check near line 4, column 21", ExceptionUtil.describeParseFailure(e));
    }

    @Test
    void describeParseFailure_forAFieldDeletedInAHandEdit_shouldNameItAndWhereItIs() {
        String jsonString = """
                [
                  {
                    "key": "vimrc",
                    "filePath": "~",
                    "filename": ".vimrc"
                  }
                ]
                """;

        JsonProcessingException e = assertThrows(JsonProcessingException.class,
                () -> JsonHandler.deserialiseToSet(jsonString));

        assertEquals("File contents are required (near line 6, column 3)", ExceptionUtil.describeParseFailure(e));
    }

    @Test
    void describeParseFailure_forDuplicateKeys_shouldNameThem() {
        String jsonString = """
                [{"key": "vimrc", "fileContents": "set number", "filePath": "~", "filename": ".vimrc"},
                 {"key": "Vimrc", "fileContents": "set number", "filePath": "~", "filename": ".vimrc"}]
                """;

        JsonProcessingException e = assertThrows(JsonProcessingException.class,
                () -> JsonHandler.deserialiseToSet(jsonString));

        assertEquals("Duplicate key: vimrc", ExceptionUtil.describeParseFailure(e));
    }

    @Test
    void describeParseFailure_forAnEntryDeletedDownToNull_shouldNameIt() {
        String jsonString = """
                [{"key": "vimrc", "fileContents": "set number", "filePath": "~", "filename": ".vimrc"},
                 null,
                 {"key": "bashrc", "fileContents": "alias ll='ls -l'", "filePath": "~", "filename": ".bashrc"}]
                """;

        JsonProcessingException e = assertThrows(JsonProcessingException.class,
                () -> JsonHandler.deserialiseToSet(jsonString));

        assertEquals("Entry 2 is null", ExceptionUtil.describeParseFailure(e));
    }

    @Test
    void describeParseFailure_forSeveralNullEntries_shouldNameEach() {
        String jsonString = """
                [null, {"key": "vimrc", "fileContents": "set number", "filePath": "~", "filename": ".vimrc"}, null]
                """;

        JsonProcessingException e = assertThrows(JsonProcessingException.class,
                () -> JsonHandler.deserialiseToSet(jsonString));

        assertEquals("Entries 1, 3 are null", ExceptionUtil.describeParseFailure(e));
    }

    @Test
    void describeParseFailure_withNoPositionAndNothingOfItsOwn_shouldBeNull() {
        //Nothing reading a save file throws one of these now, but a Jackson failure with no location could
        JsonProcessingException e = new JsonMappingException(null, "Something Jackson found");

        assertNull(ExceptionUtil.describeParseFailure(e));
    }

    /**
     * A save that failed because a folder was in the temporary file's place, which Java reports as a plain
     * {@link FileSystemException} with the OS's reason: it used to read "because filesystem error".
     */
    @Test
    void describeIOFailure_forAFileSystemFailureItDoesntRecognise_shouldUseTheFallback() {
        var e = new FileSystemException("/home/me/Documents/dotfiles/.files.tmp", null, "Is a directory");

        assertEquals("Failed to save dotfiles", ExceptionUtil.describeIOFailure(e, "Failed to save dotfiles because {}",
                "Failed to save dotfiles"));
        assertEquals("Filesystem error", ExceptionUtil.getFileSystemExceptionReason(e));
    }

    @Test
    void describeIOFailure_forAFileSystemFailureItRecognises_shouldGiveTheReason() {
        var e = new AccessDeniedException("/home/me/Documents/dotfiles/.files");

        assertEquals("Failed to save dotfiles because access has been denied",
                ExceptionUtil.describeIOFailure(e, "Failed to save dotfiles because {}", "Failed to save dotfiles"));
    }

    @Test
    void describeIOFailure_forAnIOExceptionThatIsntAboutTheFileSystem_shouldUseTheFallback() {
        assertEquals("Failed to save dotfiles", ExceptionUtil.describeIOFailure(new IOException("Disk quota exceeded"),
                "Failed to save dotfiles because {}", "Failed to save dotfiles"));
    }
}
