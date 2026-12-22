package net.druidlabs.dotfiles.transformer;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import net.druidlabs.dotfiles.Dotfile;
import net.druidlabs.dotfiles.exceptions.DuplicateKeysException;
import net.druidlabs.dotfiles.exceptions.NullDocumentException;
import net.druidlabs.dotfiles.exceptions.NullEntriesException;

/**
 * Utility class for converting between Dotfile objects and JSON strings.
 * Uses Jackson for JSON processing.
 */
public final class JsonHandler {

    /**
     * The Jackson type for reading a list of dotfiles. Dotfiles are read as a list, not a set, so duplicate keys can
     * still be found.
     */
    public static final TypeReference<List<Dotfile>> DOT_FILES_LIST_TYPE = new TypeReference<>() {
    };

    /**
     * The shared mapper: compact output (on one line), dates as ISO strings rather than timestamps, unknown properties
     * ignored, anything after the JSON value rejected (so a file with junk left after it, such as the end of a longer
     * earlier version, reads as corrupt), and the source left out of parse error locations. The JSON can hold secrets
     * (a saved {@code .netrc}), and a logged parse error would otherwise quote it; the line and column stay, which is
     * what someone fixing a hand edit needs (see
     * {@link net.druidlabs.dotfiles.util.ExceptionUtil#describeParseFailure}).
     */
    private static final JsonMapper mapper;

    static {
        mapper = JsonMapper.builder()
                .addModule(new JavaTimeModule())
                .disable(StreamReadFeature.INCLUDE_SOURCE_IN_LOCATION)
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .build();
    }

    private JsonHandler() {
        //Utility classes cannot be instantiated
    }

    /**
     * @return the shared mapper.
     */
    public static JsonMapper getMapper() {
        return mapper;
    }

    /**
     * @param collectionOfDotfiles the dotfiles to serialise. Never {@code null}: it would be written as the text
     *                             {@code null}, which every later load refuses. No check, since every caller passes a
     *                             collection it holds or has just built.
     * @return the dotfiles as a compact JSON array, in the collection's iteration order.
     * @throws JsonProcessingException if they could not be serialised.
     */
    public static String serialiseToJsonString(@NotNull Collection<Dotfile> collectionOfDotfiles)
            throws JsonProcessingException {
        return mapper.writeValueAsString(collectionOfDotfiles);
    }

    /**
     * Serialises the dotfiles in their canonical form: sorted by key, so the same dotfiles always give the same string
     * whatever order they came in. Sync hashes this form, so any change to it (the mapper's settings, or the
     * properties {@link Dotfile} serialises) changes every hash and makes the next sync report a conflict.
     *
     * @param dotfiles the dotfiles to serialise.
     * @return the dotfiles as a compact JSON array, sorted by key.
     * @throws JsonProcessingException if they could not be serialised.
     */
    public static String canonicalSerialiseToJsonString(@NotNull Collection<Dotfile> dotfiles) throws JsonProcessingException {
        List<Dotfile> sortedByKey = dotfiles.stream()
                .sorted(Comparator.comparing(Dotfile::getKey))
                .toList();

        return serialiseToJsonString(sortedByKey);
    }

    /**
     * Reads a JSON array of dotfiles, then checks what Jackson doesn't: the document isn't {@code null}, no entry is,
     * and no two share a key. The array is read as a list first, since reading it straight into a set would keep only
     * one dotfile per key and hide the duplicates.
     *
     * @param jsonString a JSON array of dotfiles.
     * @return a new, mutable set of the dotfiles.
     * @throws DuplicateKeysException  if more than one dotfile has the same key.
     * @throws NullEntriesException    if any entry is {@code null}, naming each by number.
     * @throws JsonProcessingException if {@code jsonString} is not a valid array of dotfiles, including when a
     *                                 dotfile has a blank key or blank contents, or the whole document is
     *                                 {@code null} ({@link NullDocumentException}).
     */
    public static @NotNull Set<Dotfile> deserialiseToSet(@NotNull String jsonString) throws JsonProcessingException {
        List<Dotfile> dotfiles = mapper.readValue(jsonString, DOT_FILES_LIST_TYPE);

        //Jackson reads a document of only null as null, not as a failure
        if (dotfiles == null) {
            throw new NullDocumentException("a list of dotfiles");
        }

        List<Integer> nullEntries = new ArrayList<>();

        for (int i = 0; i < dotfiles.size(); i++) {
            if (dotfiles.get(i) == null) {
                nullEntries.add(i + 1);
            }
        }

        //A null entry would otherwise fail later, outside any handling for a bad file
        if (!nullEntries.isEmpty()) {
            throw new NullEntriesException(nullEntries);
        }

        List<String> duplicateKeys = findDuplicateKeys(dotfiles);

        if (!duplicateKeys.isEmpty()) {
            throw new DuplicateKeysException(duplicateKeys);
        }

        return new HashSet<>(dotfiles);
    }

    /**
     * @param dotfiles the dotfiles to check, none of them {@code null}.
     * @return the keys that appear more than once, each listed once, in the order of their second appearance. Empty if
     * there are none.
     */
    private static @NotNull List<String> findDuplicateKeys(@NotNull List<Dotfile> dotfiles) {
        Set<String> seenKeys = new HashSet<>();

        Set<String> duplicateKeys = new LinkedHashSet<>();

        for (Dotfile dotfile : dotfiles) {
            String key = dotfile.getKey();

            if (!seenKeys.add(key)) {
                duplicateKeys.add(key);
            }
        }

        return List.copyOf(duplicateKeys);
    }

    /**
     * @param jsonString the JSON to read.
     * @param reference  the type to read it as.
     * @param <T>        the type to read it as.
     * @return the parsed value.
     * @throws JsonProcessingException if {@code jsonString} is not valid JSON for that type.
     */
    public static <T> T deserialise(String jsonString, TypeReference<T> reference) throws JsonProcessingException {
        return mapper.readValue(jsonString, reference);
    }

}
