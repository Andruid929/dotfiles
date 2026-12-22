package net.druidlabs.dotfiles.constants;

/**
 * Default names used to build the application's folder and file paths.
 */
public final class Names {

    /**
     * The app's name. It also names the app's folders, both in Documents and in the local app data folder, and the
     * folder and save file sync keeps on Drive, so changing it would make every existing save, login and synced copy
     * look missing. Never change it.
     */
    public static final String APP_NAME = "dotfiles";

    /**
     * The name of the folder for the backups push and pull take before replacing anything.
     */
    public static final String BACKUPS_FOLDER_NAME = "backups";

    /**
     * The name of the JSON save file.
     */
    public static final String SAVE_FILENAME = ".files";

    /**
     * What a copy of a broken save file adds to the save file's name, before the time it was taken, as in
     * {@code .files.broken-20261218-101500}. {@code pull --force} makes them and {@code purge} deletes them, so
     * changing it would leave earlier copies behind.
     */
    public static final String BROKEN_COPY_SUFFIX = ".broken-";

    /**
     * The name of the log file.
     */
    public static final String LOG_FILENAME = "events.log";

    /**
     * The name of the config file.
     */
    public static final String CONFIG_FILENAME = ".config";

    /**
     * The name of the sync snapshot file.
     */
    public static final String SYNC_SNAPSHOT_FILENAME = ".sync";

    /**
     * The name of the client credentials file the user supplies, in the provider's folder in the local app data
     * folder. Changing it would make every machine's credentials look missing.
     */
    public static final String CREDENTIALS_FILENAME = "credentials.json";

    /**
     * The name of the folder holding the stored login, beside {@link #CREDENTIALS_FILENAME}. Changing it would log
     * every machine out without revoking anything.
     */
    public static final String TOKENS_FOLDER_NAME = "tokens";

    private Names() {
        //Utility classes cannot be instantiated
    }

}
