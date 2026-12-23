package net.druidlabs.dotfiles.util;

import com.fasterxml.jackson.core.JsonProcessingException;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import net.druidlabs.dotfiles.Dotfile;
import net.druidlabs.dotfiles.exceptions.DuplicateKeysException;
import net.druidlabs.dotfiles.exceptions.NullEntriesException;

/**
 * Utility class for checks on a collection of dotfiles before it is used.
 */
public final class DotfilesUtil {

    private DotfilesUtil() {
        //Utility classes cannot be instantiated
    }

    /**
     * Checks that every entry is a dotfile and that no two share a key. A {@code null} entry (a {@code null} in the
     * JSON array) is rejected here, since it would otherwise fail later, outside any handling for a bad file.
     *
     * @param dotfileList the dotfiles to check, as read, before anything has dropped duplicates.
     * @return a new, mutable set of the dotfiles.
     * @throws DuplicateKeysException  if more than one dotfile has the same key.
     * @throws NullEntriesException   if any entry is {@code null}, naming each by number.
     */
    @Contract(value = "_ -> new", pure = true)
    public static @NotNull Set<Dotfile> validateDotfiles(@NotNull List<Dotfile> dotfileList) throws JsonProcessingException {
        List<Integer> nullEntries = new ArrayList<>();

        for (int i = 0; i < dotfileList.size(); i++) {
            if (dotfileList.get(i) == null) {
                nullEntries.add(i + 1);
            }
        }

        if (!nullEntries.isEmpty()) {
            throw new NullEntriesException(nullEntries);
        }

        List<String> duplicateKeys = findDuplicateKeys(dotfileList);

        if (duplicateKeys.isEmpty()) {
            return new HashSet<>(dotfileList);
        }

        throw new DuplicateKeysException(duplicateKeys);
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

}
