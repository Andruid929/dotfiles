package io.druidlabs.dotfiles.sync.operation;

import static io.github.andruid929.leutils.stringutil.StringFormatter.interpolate;

import com.fasterxml.jackson.core.JsonProcessingException;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import io.druidlabs.dotfiles.Dotfile;
import io.druidlabs.dotfiles.backup.BackupStore;
import io.druidlabs.dotfiles.constants.FilePaths;
import io.druidlabs.dotfiles.exceptions.DuplicateKeysException;
import io.druidlabs.dotfiles.persistence.SyncSnapshotIO;
import io.druidlabs.dotfiles.sync.FetchResult;
import io.druidlabs.dotfiles.sync.RemoteStore;
import io.druidlabs.dotfiles.sync.SyncProvider;
import io.druidlabs.dotfiles.sync.exceptions.RemoteUnreadableException;
import io.druidlabs.dotfiles.sync.exceptions.SyncException;
import io.druidlabs.dotfiles.sync.state.SyncDifferences;
import io.druidlabs.dotfiles.sync.state.SyncSnapshot;
import io.druidlabs.dotfiles.sync.state.SyncState;
import io.druidlabs.dotfiles.transformer.HashHandler;
import io.druidlabs.dotfiles.transformer.JsonHandler;
import io.druidlabs.dotfiles.util.ExceptionUtil;

/**
 * Pushes this machine's dotfiles to a {@link RemoteStore}, in two steps so the command can ask the user in between:
 * {@link #prepare} only reads, and works out whether the push uploads, has nothing to do or needs the user to choose;
 * executing it then writes. Nothing here talks to the user: problems come back as exceptions or warnings for the
 * command to show.
 * <p>
 * The dotfiles, the {@code .sync} file and the backup store are all passed in, so tests run it against a fake store
 * and a temporary folder, never {@code Worker} or the real app folder.
 */
public final class PushOperation {

    /**
     * Where the remote save file is read from and uploaded to.
     */
    private final RemoteStore remoteStore;

    /**
     * Where the remote dotfiles a push replaces are kept for {@code undo}.
     */
    private final BackupStore backupStore;

    /**
     * The {@code .sync} file.
     */
    private final Path snapshotPath;

    /**
     * Reads and writes {@link #snapshotPath}.
     */
    private final SyncSnapshotIO snapshotIO;

    /**
     * Creates a push that uses the given backup store and {@code .sync} file, such as ones in a test's temporary
     * folder.
     *
     * @param remoteStore  the store to push to.
     * @param backupStore  where to back up the remote dotfiles a push replaces.
     * @param snapshotPath the {@code .sync} file. It doesn't need to exist.
     */
    public PushOperation(@NotNull RemoteStore remoteStore, @NotNull BackupStore backupStore, @NotNull Path snapshotPath) {
        this.remoteStore = remoteStore;
        this.backupStore = backupStore;
        this.snapshotPath = snapshotPath;

        this.snapshotIO = new SyncSnapshotIO();
    }

    /**
     * Creates a push that uses the app folder's backups and {@link FilePaths#SYNC_SNAPSHOT_FILE}.
     *
     * @param remoteStore the store to push to.
     */
    public PushOperation(@NotNull RemoteStore remoteStore) {
        this(remoteStore, new BackupStore(), FilePaths.SYNC_SNAPSHOT_FILE);
    }

    /**
     * Works out what pushing the given dotfiles would do, without writing anything here or on the remote. It reads
     * {@code .sync}, fetches the remote save file once, and compares the hashes of both sides with the last sync
     * ({@link SyncState}) and the dotfiles themselves ({@link SyncDifferences}).
     * <p>
     * Both sides are hashed in canonical form, so a remote file holding the same dotfiles in another order or layout,
     * such as one uploaded by hand or reformatted by an editor, counts as the same.
     * <p>
     * A {@code .sync} that can't be read, damaged or not, is a warning and counts as no snapshot, as does one taken
     * with another provider (silently, since switching providers is normal). With no snapshot the result is at worst
     * a conflict the user is asked about, never a silent overwrite.
     *
     * @param localDotfiles this machine's dotfiles.
     * @return what was found, for the command to act on and executing the push to use.
     * @throws IllegalArgumentException   if {@code localDotfiles} is {@code null}.
     * @throws JsonProcessingException    if the local dotfiles can't be serialised.
     * @throws RemoteUnreadableException  if the remote save file exists but can't be read as dotfiles. Its message
     *                                    never includes the file's contents, which may hold secrets.
     * @throws SyncException              if the remote save file can't be fetched, such as when offline or logged out.
     */
    @Contract("_ -> new")
    public @NotNull PreparedPush prepare(@NotNull Set<Dotfile> localDotfiles) throws JsonProcessingException, SyncException {
        //noinspection ConstantValue
        if (localDotfiles == null) {
            throw new IllegalArgumentException("Local dotfiles are required to push");
        }

        SyncProvider currentProvider = remoteStore.getSyncProvider();

        SyncSnapshot snapshot = null;

        List<String> warnings = new ArrayList<>();

        try {
            Optional<SyncSnapshot> optionalSnapshot = snapshotIO.readSnapshot(snapshotPath);

            if (optionalSnapshot.isPresent()) {
                SyncSnapshot savedSnapshot = optionalSnapshot.get();

                if (currentProvider.getId().equals(savedSnapshot.providerId())) {
                    snapshot = savedSnapshot;
                }
            }

        } catch (IOException e) {
            String warning;

            if (e instanceof JsonProcessingException) {
                warning = "Couldn't read the sync record because it is damaged, so this push is treated as a first sync";

            } else {
                warning = ExceptionUtil.describeIOFailure(e,
                        "Couldn't read the sync record because {}, so this push is treated as a first sync",
                        "Couldn't read the sync record, so this push is treated as a first sync");
            }

            warnings.add(warning);
        }

        String snapshotHash = (snapshot == null) ? null : snapshot.hash();

        String localDotfilesCanonical = JsonHandler.canonicalSerialiseToJsonString(localDotfiles);

        String localDotfilesHash = HashHandler.hash(localDotfilesCanonical);

        FetchResult remoteFetchResult = remoteStore.fetch().orElse(null);

        Set<Dotfile> remoteDotfiles;

        String remoteHash;

        if (remoteFetchResult == null) {
            remoteDotfiles = null;

            remoteHash = null;

        } else {
            String remoteContent = remoteFetchResult.content();

            try {
                remoteDotfiles = JsonHandler.deserialiseToSet(remoteContent);

            } catch (JsonProcessingException e) {
                throw new RemoteUnreadableException(remoteUnreadableMessage(e, currentProvider), e);
            }

            remoteHash = HashHandler.hashDotfiles(remoteDotfiles);
        }

        SyncState syncState = SyncState.of(localDotfilesHash, remoteHash, snapshotHash);

        SyncDifferences syncDifferences = SyncDifferences.of(localDotfiles,
                Objects.requireNonNullElse(remoteDotfiles, Set.of()));

        return new PreparedPush(syncState, syncDifferences, localDotfilesCanonical, localDotfilesHash,
                remoteDotfiles, snapshot, warnings);
    }

    /**
     * Builds the message for a remote save file that can't be read. Only a duplicate key is named: Jackson's own
     * messages quote the file (the mapper includes the source in locations), and the file can hold secrets such as a
     * saved {@code .netrc}.
     *
     * @param e        why the file couldn't be read.
     * @param provider the provider the file is on.
     * @return the message to show the user.
     */
    private static @NotNull String remoteUnreadableMessage(@NotNull JsonProcessingException e, @NotNull SyncProvider provider) {
        String providerName = provider.getName();

        if (e instanceof DuplicateKeysException) {
            return interpolate("Failed to read the dotfiles on {}. {}. Fix or delete the save file on {}, then push "
                    + "again", providerName, e.getMessage(), providerName);
        }

        return interpolate("Failed to read the dotfiles on {} because the save file isn't valid. Fix or delete it on "
                + "{}, then push again", providerName, providerName);
    }
}
