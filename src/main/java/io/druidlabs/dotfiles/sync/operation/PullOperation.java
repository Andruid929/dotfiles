package io.druidlabs.dotfiles.sync.operation;

import com.fasterxml.jackson.core.JsonProcessingException;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.Set;

import io.druidlabs.dotfiles.Dotfile;
import io.druidlabs.dotfiles.backup.BackupStore;
import io.druidlabs.dotfiles.backup.SyncOperation;
import io.druidlabs.dotfiles.backup.UndoRecord;
import io.druidlabs.dotfiles.constants.FilePaths;
import io.druidlabs.dotfiles.persistence.JsonPersistence;
import io.druidlabs.dotfiles.persistence.Persistence;
import io.druidlabs.dotfiles.sync.RemoteStore;
import io.druidlabs.dotfiles.sync.SyncProvider;
import io.druidlabs.dotfiles.sync.exceptions.RemoteUnreadableException;
import io.druidlabs.dotfiles.sync.exceptions.SyncException;
import io.druidlabs.dotfiles.sync.exceptions.SyncRecordNotSavedException;
import io.druidlabs.dotfiles.sync.state.SyncSnapshot;
import io.druidlabs.dotfiles.sync.state.SyncState;
import io.druidlabs.dotfiles.transformer.HashHandler;
import io.druidlabs.dotfiles.util.ExceptionUtil;

/**
 * Pulls the remote dotfiles onto this machine from a {@link RemoteStore}, in two steps so the command can decide in
 * between whether a conflict stops it: {@link #prepare} only reads, and works out whether the pull replaces the local
 * dotfiles, has nothing to do or is a conflict; executing it then writes. Nothing here talks to the user: problems
 * come back as exceptions or warnings for the command to show. The comparison and the {@code .sync} handling are
 * shared with {@link PushOperation} ({@link SyncComparison}, {@link SyncRecorder}).
 * <p>
 * Executing writes the save file itself, through the {@link Persistence} it was given, before {@code .sync}, so
 * {@code .sync} never says the local dotfiles match the remote before they do (plan §3's order: backup, the
 * overwrite, then {@code .sync}). The command must therefore stop {@code Worker} saving its own copy when it exits
 * ({@code Worker.disableSaving()}) before executing, or the old dotfiles would be written back over the pulled ones.
 * <p>
 * The save file, the {@code .sync} file and the backup store are all passed in, so tests run it against a fake store
 * and a temporary folder, never {@code Worker} or the real app folder.
 */
public final class PullOperation {

    /**
     * The operation's name, for the messages shared with push.
     */
    private static final String OPERATION = "pull";

    /**
     * Where the remote save file is read from.
     */
    private final RemoteStore remoteStore;

    /**
     * The save file ({@code .files}) the remote dotfiles are written to.
     */
    private final Persistence persistence;

    /**
     * Where the local dotfiles a pull replaces are kept for {@code undo}.
     */
    private final BackupStore backupStore;

    /**
     * Reads and writes {@code .sync}, and deletes backups it no longer names.
     */
    private final SyncRecorder recorder;

    /**
     * Gives the time recorded in the undo record.
     */
    private final Clock clock;

    /**
     * Creates a pull that uses the given save file, backup store and {@code .sync} file, such as ones in a test's
     * temporary folder.
     *
     * @param remoteStore  the store to pull from.
     * @param persistence  the save file to write the remote dotfiles to.
     * @param backupStore  where to back up the local dotfiles a pull replaces.
     * @param snapshotPath the {@code .sync} file. It doesn't need to exist.
     * @param clock        where the undo record's time comes from, such as a fixed clock in tests.
     */
    public PullOperation(@NotNull RemoteStore remoteStore, @NotNull Persistence persistence,
                         @NotNull BackupStore backupStore, @NotNull Path snapshotPath, @NotNull Clock clock) {
        this.remoteStore = remoteStore;
        this.persistence = persistence;
        this.backupStore = backupStore;
        this.clock = clock;

        this.recorder = new SyncRecorder(snapshotPath, backupStore);
    }

    /**
     * Creates a pull that uses {@link FilePaths#SAVE_FILE}, the app folder's backups and
     * {@link FilePaths#SYNC_SNAPSHOT_FILE}.
     *
     * @param remoteStore the store to pull from.
     */
    public PullOperation(@NotNull RemoteStore remoteStore) {
        this(remoteStore, new JsonPersistence(), new BackupStore(), FilePaths.SYNC_SNAPSHOT_FILE, Clock.systemUTC());
    }

    /**
     * Works out what pulling onto the given dotfiles would do, without writing anything here or on the remote, the
     * same way as a push does ({@link SyncComparison#compare}): it reads {@code .sync}, fetches the remote save file
     * once, and compares both sides with the last sync. A damaged {@code .sync} is a warning ("... so this pull is
     * treated as a first sync").
     *
     * @param localDotfiles this machine's dotfiles.
     * @return what was found, for the command to act on and executing the pull to use.
     * @throws IllegalArgumentException  if {@code localDotfiles} is {@code null}.
     * @throws JsonProcessingException   if the dotfiles on either side can't be hashed.
     * @throws RemoteUnreadableException if the remote save file exists but can't be read as dotfiles. Its message
     *                                   never includes the file's contents, which may hold secrets.
     * @throws SyncException             if the remote save file can't be fetched, such as when offline or logged out.
     */
    @Contract("_ -> new")
    public @NotNull PreparedPull prepare(@NotNull Set<Dotfile> localDotfiles) throws JsonProcessingException,
            SyncException {
        //noinspection ConstantValue
        if (localDotfiles == null) {
            throw new IllegalArgumentException("Local dotfiles are required to pull");
        }

        String localDotfilesHash = HashHandler.hashDotfiles(localDotfiles);

        SyncComparison comparison = SyncComparison.compare(remoteStore, recorder, localDotfiles, localDotfilesHash,
                OPERATION);

        return new PreparedPull(comparison, localDotfiles, localDotfilesHash);
    }

    /**
     * Carries out a prepared pull, according to its state:
     * <ul>
     *     <li>{@code IN_SYNC}: nothing to do, and nothing is written.</li>
     *     <li>{@code NO_REMOTE}: nothing to pull, and nothing is written.</li>
     *     <li>{@code UNRECORDED_MATCH}: both sides already hold the same dotfiles, so nothing is replaced.
     *     {@code .sync} is written with no undo record, then the backup the old {@code .sync} named is deleted.</li>
     *     <li>A remote save file holding no dotfiles, in any other state: nothing is written, since it would empty this
     *     machine.</li>
     *     <li>Every other state: backs up the local dotfiles (always, even none, so the undo record always has a
     *     backup), saves the remote ones in their place, writes {@code .sync} with an undo record, then deletes the
     *     backup the old {@code .sync} named, unless it's the same file as the new one.</li>
     * </ul>
     * Whether a conflict should be pulled at all ({@code --force}) is the caller's decision: this pulls whatever it's
     * given.
     * <p>
     * The writes are ordered so a failure at any point leaves {@code .sync} true, with its undo record naming a backup
     * that exists: a backup is deleted only once the {@code .sync} on disk no longer names it. The worst a failure
     * leaves behind is a backup nothing uses.
     * <p>
     * The remote isn't fetched again, so what's saved is what {@code prepare} fetched. A push from another machine
     * between that fetch and the save isn't pulled, but nothing is lost: it's still on the remote, and the next pull
     * sees it as {@code REMOTE_CHANGED}.
     *
     * @param preparedPull what {@link #prepare} found.
     * @return what was done.
     * @throws IllegalArgumentException    if {@code preparedPull} is {@code null}.
     * @throws SyncRecordNotSavedException if {@code .sync} can't be written. The old one is kept, along with its
     *                                     backup. When the dotfiles were already saved here, the new backup is kept
     *                                     too; pulling again before changing anything records it.
     * @throws SyncException               if the backup or the save file can't be written. Nothing has changed on this
     *                                     machine, and no unused backup is left.
     */
    public @NotNull PullResult execute(@NotNull PreparedPull preparedPull) throws SyncException {
        //noinspection ConstantValue
        if (preparedPull == null) {
            throw new IllegalArgumentException("Prepared pull is required");
        }

        SyncState syncState = preparedPull.getSyncState();

        if (syncState == SyncState.IN_SYNC) {
            return PullResult.ALREADY_IN_SYNC;
        }

        Set<Dotfile> remoteDotfiles = preparedPull.getRemoteDotfiles();

        String remoteDotfilesHash = preparedPull.getRemoteDotfilesHash();

        //No remote file is NO_REMOTE, the only state either can be null in
        if (remoteDotfiles == null || remoteDotfilesHash == null) {
            return PullResult.NOTHING_TO_PULL;
        }

        SyncProvider syncProvider = remoteStore.getSyncProvider();

        SyncSnapshot oldSnapshot = preparedPull.getSnapshot();

        if (syncState == SyncState.UNRECORDED_MATCH) {
            try {
                recorder.recordMatch(syncProvider, remoteDotfilesHash, oldSnapshot);

            } catch (IOException e) {
                String message = ExceptionUtil.describeIOFailure(e,
                        "Nothing needed pulling, but the sync record couldn't be saved because {}",
                        "Nothing needed pulling, but the sync record couldn't be saved");

                throw new SyncRecordNotSavedException(message, e);
            }

            return PullResult.RECORDED;
        }

        if (remoteDotfiles.isEmpty()) {
            return PullResult.REMOTE_EMPTY;
        }

        //The backup the current .sync names, which must survive until a new .sync replaces it
        String oldBackupHash = SyncRecorder.backupHashOf(oldSnapshot);

        //1. Back up what the pull is about to replace, even nothing, so the undo record always has a backup
        String backupHash = writeBackup(preparedPull.getLocalDotfiles());

        //2. Save the remote dotfiles in place of the local ones, before .sync can say they're here
        try {
            persistence.save(remoteDotfiles);

        } catch (IOException e) {
            //The save file is unchanged, so the new backup is a leftover, unless it's the file the current .sync names
            if (!backupHash.equals(oldBackupHash)) {
                recorder.deleteBackupQuietly(backupHash);
            }

            String couldNot = "Couldn't save the dotfiles from " + syncProvider.getName();

            String message = ExceptionUtil.describeIOFailure(e,
                    couldNot + " because {}, so nothing was changed",
                    couldNot + ", so nothing was changed");

            throw new SyncException(message, e);
        }

        //3. Record the pull
        String previousSyncHash = (oldSnapshot == null) ? null : oldSnapshot.hash();

        var undo = new UndoRecord(SyncOperation.PULL, Instant.now(clock), previousSyncHash, backupHash, null);

        var newSnapshot = new SyncSnapshot(syncProvider.getId(), remoteDotfilesHash, undo);

        try {
            recorder.save(newSnapshot);

        } catch (IOException e) {
            //The old .sync stays, so its backup stays too, and the new backup is kept as the only copy of what the
            //pull replaced
            String saved = "The dotfiles from " + syncProvider.getName()
                    + " were saved on this machine, but the sync record couldn't be saved";

            String message = ExceptionUtil.describeIOFailure(e,
                    saved + " because {}. Pull again before changing any dotfiles to record it",
                    saved + ". Pull again before changing any dotfiles to record it");

            throw new SyncRecordNotSavedException(message, e);
        }

        //4. Nothing refers to the old backup any more, unless it's the same file as the new one
        if (oldBackupHash != null && !oldBackupHash.equals(backupHash)) {
            recorder.deleteBackupQuietly(oldBackupHash);
        }

        return PullResult.DOWNLOADED;
    }

    /**
     * Backs up the local dotfiles a pull is about to replace.
     *
     * @param dotfiles the local dotfiles.
     * @return the backup's hash.
     * @throws SyncException if the backup can't be written. Nothing has been replaced at that point, and the backup
     *                       store leaves no partial file.
     */
    private @NotNull String writeBackup(@NotNull Set<Dotfile> dotfiles) throws SyncException {
        try {
            return backupStore.save(dotfiles);

        } catch (IOException e) {
            String message = ExceptionUtil.describeIOFailure(e,
                    "Couldn't back up the dotfiles on this machine because {}, so nothing was pulled",
                    "Couldn't back up the dotfiles on this machine, so nothing was pulled");

            throw new SyncException(message, e);
        }
    }
}
