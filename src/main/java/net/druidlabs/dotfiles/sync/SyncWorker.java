package net.druidlabs.dotfiles.sync;

import static io.github.andruid929.leutils.stringutil.StringFormatter.interpolate;

import org.jetbrains.annotations.NotNull;

import net.druidlabs.dotfiles.Worker;
import net.druidlabs.dotfiles.config.ConfigOption;
import net.druidlabs.dotfiles.sync.exceptions.MissingSyncProviderException;
import net.druidlabs.dotfiles.sync.gdrive.GoogleDriveRemoteStore;

/**
 * Picks the {@link RemoteStore} for the sync provider set in the config. Unlike {@link Worker}, this holds no state:
 * each call builds a new store.
 */
public final class SyncWorker {

    private SyncWorker() {
        //Utility classes cannot be instantiated
    }

    /**
     * Builds the store for the provider in {@link ConfigOption#SYNC_PROVIDER}. Nothing is read from disk or the
     * network until a method of the store needs it.
     *
     * @return a new store for the configured provider.
     * @throws MissingSyncProviderException if no provider is set.
     */
    public static @NotNull RemoteStore getRemoteStore() throws MissingSyncProviderException {
        SyncProvider provider = Worker.getConfiguration().getSyncProvider();

        if (provider == null) {
            //Named from the provider, so its id and name can't drift from what config accepts and shows
            SyncProvider example = SyncProvider.GOOGLE_DRIVE;

            throw new MissingSyncProviderException(interpolate("No sync provider set. Use 'dotfiles config --set "
                    + "SyncProvider:{}' to use {}", example.getId(), example.getName()));
        }

        return switch (provider) {
            case GOOGLE_DRIVE -> new GoogleDriveRemoteStore();
        };
    }
}
