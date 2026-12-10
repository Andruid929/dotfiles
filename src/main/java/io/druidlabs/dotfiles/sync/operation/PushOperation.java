package io.druidlabs.dotfiles.sync.operation;

import static io.github.andruid929.leutils.stringutil.StringFormatter.interpolate;

import com.fasterxml.jackson.core.JsonProcessingException;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import io.druidlabs.dotfiles.Dotfile;
import io.druidlabs.dotfiles.backup.BackupStore;
import io.druidlabs.dotfiles.backup.SyncOperation;
import io.druidlabs.dotfiles.backup.UndoRecord;
import io.druidlabs.dotfiles.constants.FilePaths;
import io.druidlabs.dotfiles.persistence.SyncSnapshotIO;
import io.druidlabs.dotfiles.sync.FetchResult;
import io.druidlabs.dotfiles.sync.RemoteStore;
import io.druidlabs.dotfiles.sync.SyncProvider;
import io.druidlabs.dotfiles.sync.exceptions.RemoteUnreadableException;
import io.druidlabs.dotfiles.sync.exceptions.SyncException;
import io.druidlabs.dotfiles.sync.exceptions.SyncRecordNotSavedException;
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

    private static final Logger logger = LoggerFactory.getLogger(PushOperation.class);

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
     * Gives the time recorded in the undo record.
     */
    private final Clock clock;

    /**
     * Creates a push that uses the given backup store and {@code .sync} file, such as ones in a test's temporary
     * folder.
     *
     * @param remoteStore  the store to push to.
     * @param backupStore  where to back up the remote dotfiles a push replaces.
     * @param snapshotPath the {@code .sync} file. It doesn't need to exist.
     * @param clock        where the undo record's time comes from, such as a fixed clock in tests.
     */
    public PushOperation(@NotNull RemoteStore remoteStore, @NotNull BackupStore backupStore, @NotNull Path snapshotPath,
                         @NotNull Clock clock) {
        this.remoteStore = remoteStore;
        this.backupStore = backupStore;
        this.snapshotPath = snapshotPath;
        this.clock = clock;

        this.snapshotIO = new SyncSnapshotIO();
    }

    /**
     * Creates a push that uses the app folder's backups and {@link FilePaths#SYNC_SNAPSHOT_FILE}.
     *
     * @param remoteStore the store to push to.
     */
    public PushOperation(@NotNull RemoteStore remoteStore) {
        this(remoteStore, new BackupStore(), FilePaths.SYNC_SNAPSHOT_FILE, Clock.systemUTC());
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
     * @throws IllegalArgumentException  if {@code localDotfiles} is {@code null}.
     * @throws JsonProcessingException   if the local dotfiles can't be serialised.
     * @throws RemoteUnreadableException if the remote save file exists but can't be read as dotfiles. Its message
     *                                   never includes the file's contents, which may hold secrets.
     * @throws SyncException             if the remote save file can't be fetched, such as when offline or logged out.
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
                String message = remoteUnreadableMessage(e, currentProvider);

                throw new RemoteUnreadableException(message, e);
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
     * Carries out a prepared push, according to its state:
     * <ul>
     *     <li>{@code IN_SYNC}: nothing to do, and nothing is written.</li>
     *     <li>{@code UNRECORDED_MATCH}: both sides already hold the same dotfiles, so nothing is uploaded. {@code .sync}
     *     is written with no undo record, then the backup the old {@code .sync} named is deleted.</li>
     *     <li>Every other state: backs up the remote dotfiles if there's a remote file, uploads the local ones, writes
     *     {@code .sync} with an undo record, then deletes the backup the old {@code .sync} named, unless it's the same
     *     file as the new one.</li>
     * </ul>
     * Whether a conflict should be pushed at all, by asking the user or through {@code --force}, is the caller's
     * decision: this pushes whatever it's given.
     * <p>
     * The writes are ordered so a failure at any point leaves {@code .sync} true, with its undo record naming a backup
     * that exists: a backup is deleted only once the {@code .sync} on disk no longer names it. The worst a failure
     * leaves behind is a backup nothing uses.
     * <p>
     * The remote isn't fetched again. What's backed up is what {@code prepare} fetched, so a push from another machine
     * in between, such as while the user answers the prompt, is overwritten and kept in no backup.
     *
     * @param preparedPush what {@link #prepare} found.
     * @return what was done.
     * @throws IllegalArgumentException    if {@code preparedPush} is {@code null}.
     * @throws SyncRecordNotSavedException if {@code .sync} can't be written. The old one is kept, along with its
     *                                     backup. After an upload, the dotfiles are on the remote and the new backup
     *                                     is kept too; pushing again before changing anything records it.
     * @throws SyncException               if the backup can't be written or the upload fails, such as when offline or
     *                                     logged out. Nothing has changed on the remote, and no unused backup is left.
     */
    public @NotNull PushResult execute(@NotNull PreparedPush preparedPush) throws SyncException {
        //noinspection ConstantValue
        if (preparedPush == null) {
            throw new IllegalArgumentException("Prepared push is required");
        }

        SyncState syncState = preparedPush.getSyncState();

        if (syncState == SyncState.IN_SYNC) {
            return PushResult.ALREADY_IN_SYNC;
        }

        SyncProvider syncProvider = remoteStore.getSyncProvider();

        SyncSnapshot oldSnapshot = preparedPush.getSnapshot();

        //The backup the current .sync names, which must survive until a new .sync replaces it
        String oldBackupHash = backupHashOf(oldSnapshot);

        if (syncState == SyncState.UNRECORDED_MATCH) {
            var newSnapshot = new SyncSnapshot(syncProvider.getId(), preparedPush.getLocalDotfilesHash(), null);

            try {
                snapshotIO.saveSnapshot(snapshotPath, newSnapshot);

            } catch (IOException e) {
                String message = ExceptionUtil.describeIOFailure(e,
                        "Nothing needed uploading, but the sync record couldn't be saved because {}",
                        "Nothing needed uploading, but the sync record couldn't be saved");

                throw new SyncRecordNotSavedException(message, e);
            }

            //The new record has no undo, so nothing refers to the old backup any more
            if (oldBackupHash != null) {
                deleteBackupQuietly(oldBackupHash);
            }

            return PushResult.RECORDED;
        }

        //1. Back up what the upload is about to replace. No remote file means nothing to back up
        Set<Dotfile> remoteDotfiles = preparedPush.getRemoteDotfiles();

        String backupHash = (remoteDotfiles == null) ? null : writeBackup(remoteDotfiles, syncProvider.getName());

        //2. Upload the exact text prepare hashed, so what's recorded is what was sent
        String uploadTag;

        try {
            uploadTag = remoteStore.upload(preparedPush.getLocalDotfilesCanonical());

        } catch (SyncException e) {
            //The remote is unchanged, so the new backup is a leftover, unless it's the file the current .sync names
            if (backupHash != null && !backupHash.equals(oldBackupHash)) {
                deleteBackupQuietly(backupHash);
            }

            throw e;
        }

        //3. Record the upload. The undo record is built only now, since the upload tag only exists after step 2
        String previousSyncHash = (oldSnapshot == null) ? null : oldSnapshot.hash();

        var undo = new UndoRecord(SyncOperation.PUSH, Instant.now(clock), previousSyncHash, backupHash, uploadTag);

        var newSnapshot = new SyncSnapshot(syncProvider.getId(), preparedPush.getLocalDotfilesHash(), undo);

        try {
            snapshotIO.saveSnapshot(snapshotPath, newSnapshot);

        } catch (IOException e) {
            //The old .sync stays, so its backup stays too, and the new backup is kept as the only copy of what the
            //upload replaced
            String uploaded = "The dotfiles were uploaded to " + syncProvider.getName()
                    + ", but the sync record couldn't be saved";

            String message = ExceptionUtil.describeIOFailure(e,
                    uploaded + " because {}. Push again before changing any dotfiles to record it",
                    uploaded + ". Push again before changing any dotfiles to record it");

            throw new SyncRecordNotSavedException(message, e);
        }

        //4. Nothing refers to the old backup any more, unless it's the same file as the new one
        if (oldBackupHash != null && !oldBackupHash.equals(backupHash)) {
            deleteBackupQuietly(oldBackupHash);
        }

        return PushResult.UPLOADED;
    }

    /**
     * Gets the backup a snapshot's undo record names.
     *
     * @param snapshot the snapshot, or {@code null} if there's no usable one.
     * @return the backup's hash, or {@code null} if there's no snapshot, it has no undo record, or the record names no
     * backup (a first push).
     */
    private static @Nullable String backupHashOf(@Nullable SyncSnapshot snapshot) {
        if (snapshot == null) {
            return null;
        }

        UndoRecord undo = snapshot.undo();

        return (undo == null) ? null : undo.backupHash();
    }

    /**
     * Backs up the remote dotfiles an upload is about to replace.
     *
     * @param dotfiles     the remote dotfiles.
     * @param providerName the provider they're on, for the message.
     * @return the backup's hash.
     * @throws SyncException if the backup can't be written. Nothing has been uploaded at that point, and the backup
     *                       store leaves no partial file.
     */
    private @NotNull String writeBackup(@NotNull Set<Dotfile> dotfiles, @NotNull String providerName)
            throws SyncException {
        try {
            return backupStore.save(dotfiles);

        } catch (IOException e) {
            String couldNot = "Couldn't back up the dotfiles on " + providerName;

            String message = ExceptionUtil.describeIOFailure(e,
                    couldNot + " because {}, so nothing was pushed",
                    couldNot + ", so nothing was pushed");

            throw new SyncException(message, e);
        }
    }

    /**
     * Deletes a backup that nothing refers to any more. A failure is only logged: the file is a leftover, and nothing
     * the user needs depends on it.
     *
     * @param hash the backup's hash.
     */
    private void deleteBackupQuietly(@NotNull String hash) {
        try {
            backupStore.delete(hash);

        } catch (IOException e) {
            logger.error("Failed to delete the backup {}", hash, e);
        }
    }

    /**
     * Builds the message for a remote save file that can't be read, through
     * {@link ExceptionUtil#describeParseFailure}, so it says where the file breaks without quoting any of it: the file
     * can hold secrets such as a saved {@code .netrc}.
     *
     * @param e        why the file couldn't be read.
     * @param provider the provider the file is on.
     * @return the message to show the user.
     */
    private static @NotNull String remoteUnreadableMessage(@NotNull JsonProcessingException e, @NotNull SyncProvider provider) {
        String providerName = provider.getName();

        String reason = ExceptionUtil.describeParseFailure(e);

        if (reason != null) {
            return interpolate("Failed to read the dotfiles on {}. {}. Fix or delete the save file on {}, then push "
                    + "again", providerName, reason, providerName);
        }

        return interpolate("Failed to read the dotfiles on {} because the save file isn't valid. Fix or delete it on "
                + "{}, then push again", providerName, providerName);
    }
}
