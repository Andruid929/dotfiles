package io.druidlabs.dotfiles.commands;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

import io.druidlabs.dotfiles.Worker;
import io.druidlabs.dotfiles.config.ConfigOption;
import io.druidlabs.dotfiles.config.Configuration;
import io.druidlabs.dotfiles.config.InvalidConfigException;
import io.druidlabs.dotfiles.constants.FilePaths;
import io.druidlabs.dotfiles.sync.SyncProvider;
import io.druidlabs.dotfiles.util.UserNotification;
import picocli.CommandLine.ArgGroup;
import picocli.CommandLine.Command;
import picocli.CommandLine.ExitCode;
import picocli.CommandLine.Option;

/**
 * Command to view and change the application's configs.
 * With no flags, lists every config; otherwise resets or sets a single one.
 */
@Command(name = "config", description = "Set and view configs")
public final class ConfigCommand extends CommandAction {

    @ArgGroup(exclusive = true)
    Action action;

    @Override
    public Integer call() {
        Configuration configuration = Worker.getConfiguration();

        reportConfigMessages(configuration);

        if (action == null) {
            listConfigs(configuration);

            return ExitCode.OK;
        }

        if (configuration.isSavingBlocked()) {
            //The user's file to fix, like a broken save file
            UserNotification.notifyFailure("The config file '{}' could not be read, so configs can't be changed. "
                    + "Fix or remove it and try again", FilePaths.CONFIG_FILE);

            return ExitCode.USAGE;
        }

        if (action.reset != null) {
            return handleReset(configuration, action.reset.trim());
        }

        return handleSet(configuration, action.set);
    }

    /**
     * Shows any problems found while loading the config file, before the command's own output.
     */
    private void reportConfigMessages(@NotNull Configuration configuration) {
        List<String> messages = configuration.getConfigMessages();

        if (messages.isEmpty()) {
            return;
        }

        String noun = messages.size() == 1 ? "Issue" : "Issues";

        UserNotification.notify("{} with loading configs", noun);

        messages.forEach(UserNotification::notify);

        UserNotification.notify("");
    }

    /**
     * Prints every config with its current value and description. A hidden config is only listed once it's set
     * away from its default, so a value that's in use is never invisible.
     */
    private void listConfigs(@NotNull Configuration configuration) {
        UserNotification.notify("Dotfiles configs");
        UserNotification.notify("");

        for (ConfigOption option : ConfigOption.values()) {
            String value = configuration.getConfig(option);

            if (option.isHidden() && option.getDefaultValue().equals(value)) {
                continue;
            }

            UserNotification.notify("{} -> {}: {}", option.getConfigKey(), value, option.getDescription());
        }
    }

    /**
     * Resets the config named by {@code resetKey}, or every config for {@code all}, then warns if that changed the
     * sync provider.
     *
     * @param resetKey the config key or {@code all}, already trimmed.
     * @return {@link ExitCode#USAGE} for a blank or unknown key, otherwise {@link ExitCode#OK}.
     */
    private int handleReset(@NotNull Configuration configuration, @NotNull String resetKey) {
        if (resetKey.isBlank()) {
            UserNotification.notifyFailure("--reset needs a config key, or 'all' to reset everything");

            return ExitCode.USAGE;
        }

        String previousProvider = configuration.getConfig(ConfigOption.SYNC_PROVIDER);

        if (resetKey.equalsIgnoreCase("all")) {
            Map<String, String> before = configuration.getAllConfigs();

            configuration.resetToDefault();

            if (before.equals(configuration.getAllConfigs())) {
                UserNotification.notify("All configs are already using their defaults");

            } else {
                notifyAndLog("Reset all configs to their defaults");
            }

            warnIfProviderChanged(configuration, previousProvider);

            return ExitCode.OK;
        }

        ConfigOption option = ConfigOption.fromInput(resetKey);

        if (option == null) {
            reportUnknownConfig(resetKey);

            return ExitCode.USAGE;
        }

        String configKey = option.getConfigKey();
        String defaultValue = option.getDefaultValue();

        if (defaultValue.equals(configuration.getConfig(option))) {
            UserNotification.notify("Config {} is already using its default", configKey);

            return ExitCode.OK;
        }

        configuration.resetToDefault(option);

        notifyAndLog("Set config {} to its default: {}", configKey, defaultValue);

        warnIfProviderChanged(configuration, previousProvider);

        return ExitCode.OK;
    }

    /**
     * Sets a config from a {@code key:value} pair, then warns if that changed the sync provider. Only the first
     * colon splits the pair, so the value may contain colons.
     *
     * @param keyValue the pair as typed.
     * @return {@link ExitCode#USAGE} for a malformed pair, an unknown key or an invalid value, otherwise
     * {@link ExitCode#OK}.
     */
    private int handleSet(@NotNull Configuration configuration, @NotNull String keyValue) {
        String[] keyAndValue = keyValue.split(":", 2);

        if (keyAndValue.length != 2 || keyAndValue[0].isBlank()) {
            UserNotification.notifyFailure("--set needs a key:value pair, for example LogConfigErrors:on");

            return ExitCode.USAGE;
        }

        String key = keyAndValue[0].trim();

        ConfigOption option = ConfigOption.fromInput(key);

        if (option == null) {
            reportUnknownConfig(key);

            return ExitCode.USAGE;
        }

        String configKey = option.getConfigKey();

        String previousValue = configuration.getConfig(option);
        String previousProvider = configuration.getConfig(ConfigOption.SYNC_PROVIDER);

        try {
            configuration.setConfig(option, keyAndValue[1]);

        } catch (InvalidConfigException e) {
            UserNotification.notifyFailure(e.getMessage());

            return ExitCode.USAGE;
        }

        String newValue = configuration.getConfig(option);

        if (Objects.equals(previousValue, newValue)) {
            UserNotification.notify("Config {} is already set to '{}'", configKey, newValue);

            return ExitCode.OK;
        }

        notifyAndLog("Set config {} to '{}'", configKey, newValue);

        warnIfProviderChanged(configuration, previousProvider);

        return ExitCode.OK;
    }

    /**
     * Tells the user {@code key} is not a config and lists the supported ones.
     */
    private void reportUnknownConfig(@NotNull String key) {
        String supportedKeys = Arrays.stream(ConfigOption.values())
                .filter(option -> !option.isHidden())
                .map(ConfigOption::getConfigKey)
                .collect(Collectors.joining(", "));

        UserNotification.notifyFailure("'{}' is not a supported config. Supported configs: {}", key, supportedKeys);
    }

    /**
     * Tells the user how to sign out of the previous provider, when the sync provider has just changed away from a real
     * one. Nothing revokes that login on its own, and {@code logout} works on the provider that's set, so it has to be
     * set back first. It doesn't check for a stored login, so {@code config} still runs no sync code.
     */
    private void warnIfProviderChanged(@NotNull Configuration configuration, @Nullable String previousProvider) {
        String currentProvider = configuration.getConfig(ConfigOption.SYNC_PROVIDER);

        if (Objects.equals(previousProvider, currentProvider)) {
            return;
        }

        SyncProvider oldProvider = previousProvider == null ? null : SyncProvider.fromString(previousProvider);

        if (oldProvider == null) {
            return;
        }

        UserNotification.notify("Any login to {} is kept. To sign out, set it back with "
                + "'dotfiles config --set {}:{}' and run 'dotfiles logout'", oldProvider.getName(),
                ConfigOption.SYNC_PROVIDER.getConfigKey(), oldProvider.getId());
    }

    /**
     * The mutually exclusive {@code --reset} and {@code --set} options. picocli leaves this {@code null} when
     * neither is given.
     */
    static final class Action {

        @Option(names = {"-r", "--reset"}, paramLabel = "<key|all>",
                description = "Reset a specific config, or 'all' to reset everything")
        String reset;

        @Option(names = {"-s", "--set"}, paramLabel = "<key:value>", description = "Set a config as key:value")
        String set;
    }

}
