package net.druidlabs.dotfiles.util;

import org.jetbrains.annotations.NotNull;

import java.util.Locale;

/**
 * The one rule for what a key looks like, shared by every key a user types ({@code CommandAction.sanitiseKey}) and
 * every key a dotfile holds ({@link net.druidlabs.dotfiles.Dotfile}'s constructor and {@code setKey}), so a key typed
 * in any form finds the dotfile, and a key saved by an older version in another form is still found.
 */
public final class KeyUtil {

    private KeyUtil() {
        //Utility classes cannot be instantiated
    }

    /**
     * Puts a key in its saved form: without whitespace or dots at either end, with each run of them inside it as one
     * {@code _}, and lower-cased with {@link Locale#ROOT}, so it's the same whatever the machine's language (under
     * Turkish, {@code IGNORE} would otherwise become {@code ıgnore}, with a dotless i). A filename is a key this way:
     * {@code .bashrc} is {@code bashrc} and {@code .tmux.conf} is {@code tmux_conf}.
     *
     * @param key the key, or a filename to make one from.
     * @return the key in its saved form, blank if nothing is left, such as for {@code ...} or only whitespace.
     */
    public static @NotNull String normalise(@NotNull String key) {
        return key.replaceAll("^[\\s.]+|[\\s.]+$", "")
                .replaceAll("[\\s.]+", "_")
                .toLowerCase(Locale.ROOT);
    }
}
