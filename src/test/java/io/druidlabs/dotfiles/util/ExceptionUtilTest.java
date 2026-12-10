package io.druidlabs.dotfiles.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.core.JsonProcessingException;

import org.junit.jupiter.api.Test;

import io.druidlabs.dotfiles.transformer.JsonHandler;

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
    void describeParseFailure_withNoPositionAndNothingOfItsOwn_shouldBeNull() {
        //An empty entry is found after parsing, so Jackson gives no position
        JsonProcessingException e = assertThrows(JsonProcessingException.class,
                () -> JsonHandler.deserialiseToSet("[null]"));

        assertNull(ExceptionUtil.describeParseFailure(e));
    }

}