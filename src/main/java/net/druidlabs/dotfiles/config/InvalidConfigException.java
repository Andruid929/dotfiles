package net.druidlabs.dotfiles.config;

import static io.github.andruid929.leutils.stringutil.StringFormatter.interpolate;

import org.jetbrains.annotations.NotNull;

/**
 * Thrown when a config value is missing, blank or not one the config accepts. The message is shown to the user.
 */
public class InvalidConfigException extends IllegalArgumentException {

    /**
     * @param message the message to show the user.
     */
    public InvalidConfigException(@NotNull String message) {
        super(message);
    }

    /**
     * @param placeholder the message to show the user, with {@code {}} placeholders for {@code args}.
     * @param args        the values for the placeholders.
     */
    public InvalidConfigException(@NotNull String placeholder, Object... args) {
        super(interpolate(placeholder, args));
    }

}
