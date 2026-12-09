package io.druidlabs.dotfiles.transformer;

import static io.github.andruid929.leutils.stringutil.StringFormatter.interpolate;

import com.fasterxml.jackson.core.JsonLocation;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

import io.druidlabs.dotfiles.Dotfile;
import io.druidlabs.dotfiles.exceptions.BlankValueException;
import io.druidlabs.dotfiles.exceptions.DuplicateKeysException;
import io.druidlabs.dotfiles.util.DotfilesUtil;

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
     * The shared mapper: compact output (on one line), dates as ISO strings rather than timestamps, unknown
     * properties ignored, anything after the JSON value rejected (so a file with junk left after it, such as the end
     * of a longer earlier version, reads as corrupt), and the source left out of parse error locations. The JSON
     * can hold secrets (a saved {@code .netrc}), and a logged parse error would otherwise quote it; the line and
     * column stay, which is what someone fixing a hand edit needs (see {@link #describeParseFailure}).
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
     * @param collectionOfDotfiles the dotfiles to serialise.
     * @return the dotfiles as a compact JSON array, in the collection's iteration order.
     * @throws JsonProcessingException if they could not be serialised.
     */
    public static String serialiseToJsonString(Collection<Dotfile> collectionOfDotfiles) throws JsonProcessingException {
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
     * Reads a JSON array of dotfiles, checked with {@link DotfilesUtil#validateDotfiles(List)}. The array is read as a
     * list first, since reading it straight into a set would keep only one dotfile per key and hide the duplicates.
     *
     * @param jsonString a JSON array of dotfiles.
     * @return a new, mutable set of the dotfiles.
     * @throws DuplicateKeysException  if more than one dotfile has the same key.
     * @throws JsonProcessingException if {@code jsonString} is not a valid array of dotfiles, including when a
     *                                 dotfile has a blank key or blank contents, or an entry is {@code null}.
     */
    public static @NotNull Set<Dotfile> deserialiseToSet(@NotNull String jsonString) throws JsonProcessingException {
        List<Dotfile> dotfiles = mapper.readValue(jsonString, DOT_FILES_LIST_TYPE);

        return DotfilesUtil.validateDotfiles(dotfiles);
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

    /**
     * Describes why some JSON couldn't be read as dotfiles, for the user, without quoting any of it: the JSON can hold
     * secrets, and Jackson's own messages can quote the token they stopped at (a value that lost its quotes in a hand
     * edit, say). Only messages this program writes are used, with the line and column Jackson reports.
     *
     * @param e the failure from {@link #deserialiseToSet}.
     * @return the duplicate keys ("Duplicate key: vimrc"), a missing or blank value with where it is ("File contents
     * are required (near line 6, column 3)"), or where the JSON breaks ("Check near line 5, column 5"); {@code null} if
     * Jackson gave no position and there's no message of this program's own to show.
     */
    public static @Nullable String describeParseFailure(@NotNull JsonProcessingException e) {
        if (e instanceof DuplicateKeysException) {
            return e.getMessage();
        }

        String position = describePosition(e.getLocation());

        if (e.getCause() instanceof BlankValueException blank) {
            return (position == null) ? blank.getMessage() : interpolate("{} ({})", blank.getMessage(), position);
        }

        return (position == null) ? null : "Check " + position;
    }

    /**
     * @param location where Jackson stopped, or {@code null}.
     * @return {@code near line N, column M}, or {@code null} if the location is missing or unknown. "Near", because
     * Jackson reports where it stopped reading, which can be just past the mistake: a missing comma is reported at the
     * start of the next field.
     */
    private static @Nullable String describePosition(@Nullable JsonLocation location) {
        if (location == null || location.getLineNr() < 1) {
            return null;
        }

        return interpolate("near line {}, column {}", location.getLineNr(), location.getColumnNr());
    }
}
