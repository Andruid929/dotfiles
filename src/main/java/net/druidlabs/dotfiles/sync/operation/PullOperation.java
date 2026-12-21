package net.druidlabs.dotfiles.sync.operation;

import com.fasterxml.jackson.core.JsonProcessingException;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.Set;

import net.druidlabs.dotfiles.Dotfile;
import net.druidlabs.dotfiles.backup.BackupStore;
import net.druidlabs.dotfiles.backup.SyncOperation;
import net.druidlabs.dotfiles.backup.UndoRecord;
import net.druidlabs.dotfiles.constants.FilePaths;
import net.druidlabs.dotfiles.constants.Names;
import net.druidlabs.dotfiles.persistence.JsonPersistence;
import net.druidlabs.dotfiles.persistence.Persistence;
import net.druidlabs.dotfiles.sync.FetchResult;
import net.druidlabs.dotfiles.sync.RemoteStore;
import net.druidlabs.dotfiles.sync.SyncProvider;
import net.druidlabs.dotfiles.sync.exceptions.RemoteUnreadableException;
import net.druidlabs.dotfiles.sync.exceptions.SyncException;
import net.druidlabs.dotfiles.sync.exceptions.SyncRecordNotSavedException;
import net.druidlabs.dotfiles.sync.state.SyncSnapshot;
import net.druidlabs.dotfiles.sync.state.SyncState;
import net.druidlabs.dotfiles.transformer.HashHandler;
import net.druidlabs.dotfiles.util.ExceptionUtil;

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
     * How the time is written in the name of a broken save file's copy, as in {@code .files.broken-20261218-101500}:
     * no colons, so it's a valid name on Windows too, and in the clock's time zone, the machine's own by default.
     */
    private static final DateTimeFormatter COPY_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    /**
     * How many copies of a broken save file taken in the same second get a number of their own before giving up.
     */
    private static final int MAX_COPIES_PER_SECOND = 100;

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
     * @param clock        where the undo record's time and the time in a broken save file's copy come from, such as a
     *                     fixed clock in tests. Its time zone is the copy's.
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
     * Creates a pull that uses {@link FilePaths#SAVE_FILE}, the app folder's backups,
     * {@link FilePaths#SYNC_SNAPSHOT_FILE} and the machine's clock and time zone.
     *
     * @param remoteStore the store to pull from.
     */
    public PullOperation(@NotNull RemoteStore remoteStore) {
        this(remoteStore, new JsonPersistence(), new BackupStore(), FilePaths.SYNC_SNAPSHOT_FILE,
                Clock.systemDefaultZone());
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
     * Fetches the remote save file once, to replace a save file on this machine whose contents won't load (plan §5),
     * without writing anything. There's nothing on this machine to compare with, so this only parses and hashes the
     * remote, and reads which backup the current {@code .sync} names, for executing to delete. A {@code .sync} that
     * can't be read names none.
     *
     * @return what was found.
     * @throws JsonProcessingException   if the remote dotfiles can't be hashed.
     * @throws RemoteUnreadableException if the remote save file exists but can't be read as dotfiles. Its message
     *                                   never includes the file's contents, which may hold secrets.
     * @throws SyncException             if the remote save file can't be fetched, such as when offline or logged out.
     */
    @Contract(" -> new")
    public @NotNull PreparedRestore prepareRestore() throws JsonProcessingException, SyncException {
        String oldBackupHash;

        try {
            oldBackupHash = SyncRecorder.backupHashOf(recorder.read().orElse(null));

        } catch (IOException e) {
            //Replaced by the restore anyway, and nothing a damaged record names can be trusted
            oldBackupHash = null;
        }

        FetchResult fetched = remoteStore.fetch().orElse(null);

        if (fetched == null) {
            return new PreparedRestore(null, null, oldBackupHash);
        }

        Set<Dotfile> remoteDotfiles = RemoteDotfiles.parse(fetched.content(), remoteStore.getSyncProvider(), OPERATION);

        return new PreparedRestore(remoteDotfiles, HashHandler.hashDotfiles(remoteDotfiles), oldBackupHash);
    }

    /**
     * Replaces a save file on this machine whose contents won't load with the remote dotfiles {@link #prepareRestore}
     * found: (1) copies the broken file beside it as {@code .files.broken-<time>}, keeping its permissions and never
     * over an existing file, (2) saves the remote dotfiles in its place, (3) writes {@code .sync} with the remote hash
     * and no undo record, since a broken file can't be a backup, so the copy is the way back, then (4) deletes the
     * backup the old {@code .sync} named, which nothing names any more.
     * <p>
     * The broken file is copied rather than moved, so a failure at any later step leaves it in place.
     *
     * @param preparedRestore what {@link #prepareRestore} found.
     * @return the copy of the broken save file.
     * @throws IllegalArgumentException    if {@code preparedRestore} is {@code null}.
     * @throws IllegalStateException       if there are no remote dotfiles to restore from
     *                                     ({@link PreparedRestore#canRestore()}), which the caller checks first.
     * @throws SyncRecordNotSavedException if {@code .sync} can't be written. The dotfiles are already saved here, and
     *                                     pulling again before changing anything records it.
     * @throws SyncException               if the copy or the save fails. The broken save file is unchanged.
     */
    public @NotNull Path executeRestore(@NotNull PreparedRestore preparedRestore) throws SyncException {
        //noinspection ConstantValue
        if (preparedRestore == null) {
            throw new IllegalArgumentException("Prepared restore is required");
        }

        Set<Dotfile> remoteDotfiles = preparedRestore.requireRemoteDotfiles();

        SyncProvider syncProvider = remoteStore.getSyncProvider();

        //1. Keep the broken file, so even a forced restore can be undone by hand
        Path copy = keepBrokenCopy();

        //2. Save the remote dotfiles over it
        try {
            persistence.save(remoteDotfiles);

        } catch (IOException e) {
            String couldNot = "Couldn't save the dotfiles from " + syncProvider.getName();

            String unchanged = ", so the broken save file is unchanged. A copy of it was kept as " + copy;

            String message = ExceptionUtil.describeIOFailure(e, couldNot + " because {}" + unchanged,
                    couldNot + unchanged);

            throw new SyncException(message, e);
        }

        //3. Record it, with no undo record: the copy is the way back
        var newSnapshot = new SyncSnapshot(syncProvider.getId(), preparedRestore.getRemoteDotfilesHash(), null);

        try {
            recorder.save(newSnapshot);

        } catch (IOException e) {
            String saved = "The dotfiles from " + syncProvider.getName()
                    + " were saved on this machine, but the sync record couldn't be saved";

            String pullAgain = ". Pull again before changing any dotfiles to record it. The broken save file was "
                    + "kept as " + copy;

            String message = ExceptionUtil.describeIOFailure(e, saved + " because {}" + pullAgain, saved + pullAgain);

            throw new SyncRecordNotSavedException(message, e);
        }

        //4. The new .sync names no backup, so the old one is unused
        String oldBackupHash = preparedRestore.getOldBackupHash();

        if (oldBackupHash != null) {
            recorder.deleteBackupQuietly(oldBackupHash);
        }

        return copy;
    }

    /**
     * Copies the broken save file beside it, named with the time, adding a number when a copy from the same second is
     * already there.
     *
     * @return the copy.
     * @throws SyncException if it can't be copied. Nothing has changed at that point.
     */
    private @NotNull Path keepBrokenCopy() throws SyncException {
        String time = COPY_TIME.withZone(clock.getZone()).format(Instant.now(clock));

        try {
            for (int number = 1; number <= MAX_COPIES_PER_SECOND; number++) {
                String suffix = Names.BROKEN_COPY_SUFFIX + time + (number == 1 ? "" : "-" + number);

                try {
                    return persistence.copyAside(suffix);

                } catch (FileAlreadyExistsException _) {
                    //Taken by an earlier copy in the same second, so try the next number
                }
            }

            throw new FileAlreadyExistsException(Names.BROKEN_COPY_SUFFIX + time);

        } catch (IOException e) {
            String message = ExceptionUtil.describeIOFailure(e,
                    "Couldn't keep a copy of the broken save file because {}, so nothing was changed",
                    "Couldn't keep a copy of the broken save file, so nothing was changed");

            throw new SyncException(message, e);
        }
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
