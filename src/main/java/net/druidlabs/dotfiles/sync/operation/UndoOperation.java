package net.druidlabs.dotfiles.sync.operation;

import com.fasterxml.jackson.core.JsonProcessingException;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

import net.druidlabs.dotfiles.Dotfile;
import net.druidlabs.dotfiles.backup.BackupStore;
import net.druidlabs.dotfiles.backup.SyncOperation;
import net.druidlabs.dotfiles.backup.UndoRecord;
import net.druidlabs.dotfiles.constants.FilePaths;
import net.druidlabs.dotfiles.exceptions.BackupDamagedException;
import net.druidlabs.dotfiles.persistence.JsonPersistence;
import net.druidlabs.dotfiles.persistence.Persistence;
import net.druidlabs.dotfiles.sync.FetchResult;
import net.druidlabs.dotfiles.sync.RemoteStore;
import net.druidlabs.dotfiles.sync.SyncProvider;
import net.druidlabs.dotfiles.sync.SyncWorker;
import net.druidlabs.dotfiles.sync.exceptions.MissingSyncProviderException;
import net.druidlabs.dotfiles.sync.exceptions.RemoteUnreadableException;
import net.druidlabs.dotfiles.sync.exceptions.SyncException;
import net.druidlabs.dotfiles.sync.exceptions.SyncRecordNotSavedException;
import net.druidlabs.dotfiles.sync.state.SyncDifferences;
import net.druidlabs.dotfiles.sync.state.SyncSnapshot;
import net.druidlabs.dotfiles.transformer.HashHandler;
import net.druidlabs.dotfiles.transformer.JsonHandler;
import net.druidlabs.dotfiles.util.ExceptionUtil;

/**
 * Undoes the last push or pull (plan §3), in two steps like them: {@link #prepare} only reads, and works out whether
 * the side that operation replaced is still as it left it; executing it then puts the backup back. Nothing here talks
 * to the user: problems come back as exceptions for the command to show.
 * <p>
 * Undoing a pull puts this machine's old dotfiles back, so it needs no store and no network, and works with no sync
 * provider set. Undoing a push puts the remote's old save file back, or for a first push, which replaced nothing, moves
 * the remote save file to the bin; only then is the store got, so it needs the provider the push went to.
 * <p>
 * Undo refuses rather than overwrite a side that changed since, and there's no way to force it: the backup stays, and
 * can be copied over {@code .files} by hand. Only the last push or pull can be undone, once.
 * <p>
 * The save file, the {@code .sync} file, the backup store and where the store comes from are all passed in, so tests
 * run it against a fake store and a temporary folder, never {@code Worker} or the real app folder.
 */
public final class UndoOperation {

    /**
     * The operation's name, for messages that complete "then ... again".
     */
    private static final String OPERATION = "undo";

    /**
     * Gives the store to undo a push on. Only asked when undoing a push, so undoing a pull works with no provider set.
     */
    private final RemoteStoreSource remoteStoreSource;

    /**
     * The save file ({@code .files}) undoing a pull writes the backup to.
     */
    private final Persistence persistence;

    /**
     * Where the backup the last push or pull named is kept.
     */
    private final BackupStore backupStore;

    /**
     * Reads and writes {@code .sync}, and deletes the backup once undo no longer needs it.
     */
    private final SyncRecorder recorder;

    /**
     * Creates an undo that uses the given store, save file, backup store and {@code .sync} file, such as ones in a
     * test's temporary folder.
     *
     * @param remoteStoreSource where the store comes from, asked only when undoing a push.
     * @param persistence       the save file undoing a pull writes to.
     * @param backupStore       where the backups are kept.
     * @param snapshotPath      the {@code .sync} file. It doesn't need to exist.
     */
    public UndoOperation(@NotNull RemoteStoreSource remoteStoreSource, @NotNull Persistence persistence,
                         @NotNull BackupStore backupStore, @NotNull Path snapshotPath) {
        this.remoteStoreSource = remoteStoreSource;
        this.persistence = persistence;
        this.backupStore = backupStore;

        this.recorder = new SyncRecorder(snapshotPath, backupStore);
    }

    /**
     * Creates an undo that uses the configured provider's store ({@link SyncWorker#getRemoteStore()}),
     * {@link FilePaths#SAVE_FILE}, the app folder's backups and {@link FilePaths#SYNC_SNAPSHOT_FILE}.
     */
    public UndoOperation() {
        this(SyncWorker::getRemoteStore, new JsonPersistence(), new BackupStore(), FilePaths.SYNC_SNAPSHOT_FILE);
    }

    /**
     * Works out whether the last push or pull can be undone, without writing anything here or on the remote. It reads
     * {@code .sync} and the backup its undo record names, checking the backup still hashes to its name, then the side
     * the operation replaced:
     * <ul>
     *     <li>a pull: this machine's dotfiles must still hash to what the pull recorded;</li>
     *     <li>a push: the provider must be the one the push went to, and the remote save file must still have the
     *     tag the push's upload got back. It's fetched once.</li>
     * </ul>
     * When the side doesn't match but already holds what undo would put back, an earlier undo was cut short, and it's
     * {@link UndoState#ALREADY_UNDONE}.
     *
     * @param localDotfiles this machine's dotfiles.
     * @return what was found, for the command to act on and executing the undo to use.
     * @throws IllegalArgumentException     if {@code localDotfiles} is {@code null}.
     * @throws JsonProcessingException      if the dotfiles on either side can't be hashed.
     * @throws MissingSyncProviderException if undoing a push with no sync provider set.
     * @throws RemoteUnreadableException    if undoing a push whose remote save file changed into something that can't
     *                                      be read as dotfiles. Its message never includes the file's contents.
     * @throws SyncException                if {@code .sync} can't be read, the backup is missing, damaged or can't be
     *                                      read, or undoing a push and the remote can't be fetched. Its message says
     *                                      that nothing was undone.
     */
    @Contract("_ -> new")
    public @NotNull PreparedUndo prepare(@NotNull Set<Dotfile> localDotfiles) throws JsonProcessingException,
            SyncException {
        //noinspection ConstantValue
        if (localDotfiles == null) {
            throw new IllegalArgumentException("Local dotfiles are required to undo");
        }

        SyncSnapshot snapshot = readSnapshot();

        UndoRecord undo = (snapshot == null) ? null : snapshot.undo();

        if (undo == null) {
            return new PreparedUndo(UndoState.NOTHING_TO_UNDO, snapshot, null, null, null, null);
        }

        return switch (undo.operation()) {
            case PULL -> preparePullUndo(snapshot, undo, localDotfiles);
            case PUSH -> preparePushUndo(snapshot, undo);
        };
    }

    /**
     * Carries out a prepared undo, according to its state:
     * <ul>
     *     <li>{@code READY}: puts the backup back (saved here for a pull, uploaded as it is for a push, or for a first
     *     push, the remote save file moved to the bin), returns {@code .sync} to what it was before the push or pull,
     *     then deletes the backup.</li>
     *     <li>{@code ALREADY_UNDONE}: what undo puts back is already there, so only {@code .sync} is returned and the
     *     backup deleted.</li>
     *     <li>{@code NOTHING_TO_UNDO} and every refusal: nothing is written, and the backup is kept.</li>
     * </ul>
     * {@code .sync} goes back to the hash it held before the push or pull, with no undo record, so the next push or
     * pull compares the same way as before it; if there was no {@code .sync} before, it's deleted. Only one push or
     * pull can be undone: the one before it left no backup behind.
     * <p>
     * The writes are ordered so a failure at any point can be finished by undoing again: {@code .sync} is written only
     * after the backup is back, and the backup is deleted only once the {@code .sync} on disk no longer names it. If
     * {@code .sync} can't be written, the old one still names the backup, and the next {@code prepare} sees that what
     * it would put back is already there ({@link UndoState#ALREADY_UNDONE}).
     * <p>
     * The remote isn't fetched again, so a push from another machine between {@code prepare}'s fetch and the upload is
     * overwritten and in no backup, as with a push.
     * <p>
     * Undoing a pull writes the save file itself, through the {@link Persistence} it was given, so the command must
     * stop {@code Worker} saving its own copy when it exits ({@code Worker.disableSaving()}) before executing, as for a
     * pull.
     *
     * @param preparedUndo what {@link #prepare} found.
     * @return what was done.
     * @throws IllegalArgumentException    if {@code preparedUndo} is {@code null}.
     * @throws SyncRecordNotSavedException if {@code .sync} can't be written or deleted after the backup was put back.
     *                                     The backup is kept, and undoing again finishes it.
     * @throws SyncException               if the backup can't be put back: the save file can't be written, or the
     *                                     store's upload or move to the bin failed. Nothing has changed.
     */
    public @NotNull UndoResult execute(@NotNull PreparedUndo preparedUndo) throws SyncException {
        //noinspection ConstantValue
        if (preparedUndo == null) {
            throw new IllegalArgumentException("Prepared undo is required");
        }

        SyncSnapshot snapshot = preparedUndo.getSnapshot();

        UndoRecord undo = preparedUndo.getUndoRecord();

        UndoState undoState = preparedUndo.getUndoState();

        switch (undoState) {
            case NOTHING_TO_UNDO -> {
                return UndoResult.NOTHING_TO_UNDO;
            }

            case LOCAL_CHANGED, REMOTE_CHANGED, REMOTE_MISSING, OTHER_PROVIDER -> {
                return UndoResult.REFUSED;
            }

            case READY, ALREADY_UNDONE -> {
                //Undone below
            }
        }

        //Both states come from a snapshot with an undo record
        if (snapshot == null || undo == null) {
            throw new IllegalStateException("Only a snapshot with an undo record can be undone");
        }

        //1. Put back what the push or pull replaced, unless it's already there
        UndoResult result = (undoState == UndoState.ALREADY_UNDONE)
                ? UndoResult.FINISHED
                : putBack(preparedUndo, undo);

        //2. Return .sync to what it was before the push or pull
        try {
            String previousSyncHash = undo.previousSyncHash();

            if (previousSyncHash == null) {
                recorder.delete();

            } else {
                recorder.save(new SyncSnapshot(snapshot.providerId(), previousSyncHash, null));
            }

        } catch (IOException e) {
            throw new SyncRecordNotSavedException(recordNotSavedMessage(e, result, undo.operation()), e);
        }

        //3. Nothing refers to the backup any more
        String backupHash = undo.backupHash();

        if (backupHash != null) {
            recorder.deleteBackupQuietly(backupHash);
        }

        return result;
    }

    /**
     * Puts back what the last push or pull replaced.
     *
     * @param preparedUndo what {@link #prepare} found, ready to undo.
     * @param undo         the push or pull's undo record.
     * @return what was done.
     * @throws SyncException if it couldn't be put back. Nothing has changed: the save file is written atomically, and
     *                       a failed upload or move to the bin changes nothing on the remote.
     */
    private @NotNull UndoResult putBack(@NotNull PreparedUndo preparedUndo, @NotNull UndoRecord undo)
            throws SyncException {

        return switch (undo.operation()) {
            case PULL -> {
                Set<Dotfile> backupDotfiles = preparedUndo.getBackupDotfiles();

                if (backupDotfiles == null) {
                    throw new IllegalStateException("A pull's undo reads its backup");
                }

                try {
                    persistence.save(backupDotfiles);

                } catch (IOException e) {
                    String message = ExceptionUtil.describeIOFailure(e,
                            "Couldn't put back the dotfiles this machine had before the pull because {}, so nothing "
                                    + "was undone",
                            "Couldn't put back the dotfiles this machine had before the pull, so nothing was undone");

                    throw new SyncException(message, e);
                }

                yield UndoResult.RESTORED_LOCAL;
            }

            case PUSH -> {
                RemoteStore remoteStore = preparedUndo.getRemoteStore();

                if (remoteStore == null) {
                    throw new IllegalStateException("A push's undo gets its store");
                }

                String backupText = preparedUndo.getBackupText();

                if (backupText == null) {
                    //A first push replaced nothing, so undoing it takes its file away
                    remoteStore.trash();

                    yield UndoResult.TRASHED_REMOTE;
                }

                remoteStore.upload(backupText);

                yield UndoResult.RESTORED_REMOTE;
            }
        };
    }

    /**
     * Words the failure to write {@code .sync} after the backup was put back, saying what was put back and that
     * undoing again finishes it.
     *
     * @param e         why {@code .sync} couldn't be written.
     * @param result    what was put back.
     * @param operation the push or pull being undone.
     * @return the message to show the user.
     */
    private static @NotNull String recordNotSavedMessage(@NotNull IOException e, @NotNull UndoResult result,
                                                         @NotNull SyncOperation operation) {
        String done = switch (result) {
            case RESTORED_LOCAL -> "The dotfiles this machine had before the pull were put back";
            case RESTORED_REMOTE -> "The save file the remote had before the push was put back";
            case TRASHED_REMOTE -> "The save file the push created was moved to the bin";
            case FINISHED, NOTHING_TO_UNDO, REFUSED -> "Undoing the last " + operation.name().toLowerCase(Locale.ROOT)
                    + " was already done";
        };

        String notSaved = done + ", but the sync record couldn't be saved";

        return ExceptionUtil.describeIOFailure(e,
                notSaved + " because {}. Run undo again to finish",
                notSaved + ". Run undo again to finish");
    }

    /**
     * Works out whether the last pull can be undone, from this machine's dotfiles alone.
     *
     * @param snapshot      the record of the pull.
     * @param undo          its undo record, which always names a backup.
     * @param localDotfiles this machine's dotfiles.
     * @return what was found.
     * @throws JsonProcessingException if the local dotfiles can't be hashed.
     * @throws SyncException           if the backup is missing, damaged or can't be read.
     */
    private @NotNull PreparedUndo preparePullUndo(@NotNull SyncSnapshot snapshot, @NotNull UndoRecord undo,
                                                  @NotNull Set<Dotfile> localDotfiles)
            throws JsonProcessingException, SyncException {

        String backupHash = undo.backupHash();

        if (backupHash == null) {
            throw new IllegalStateException("A pull's undo record always names a backup");
        }

        Backup backup = readBackup(backupHash, "pull");

        String localDotfilesHash = HashHandler.hashDotfiles(localDotfiles);

        UndoState undoState;

        if (localDotfilesHash.equals(snapshot.hash())) {
            undoState = UndoState.READY;

        } else if (localDotfilesHash.equals(backupHash)) {
            undoState = UndoState.ALREADY_UNDONE;

        } else {
            undoState = UndoState.LOCAL_CHANGED;
        }

        SyncDifferences differences = SyncDifferences.of(localDotfiles, backup.dotfiles());

        return new PreparedUndo(undoState, snapshot, backup.text(), backup.dotfiles(), differences, null);
    }

    /**
     * Works out whether the last push can be undone: checks the provider, reads the backup if there is one, then
     * fetches the remote save file once.
     *
     * @param snapshot the record of the push.
     * @param undo     its undo record, which always has the upload's tag, and a backup unless it was a first push.
     * @return what was found.
     * @throws JsonProcessingException   if the remote dotfiles can't be hashed.
     * @throws RemoteUnreadableException if the remote save file can't be read as dotfiles.
     * @throws SyncException             if there's no provider set, the backup is missing, damaged or can't be read,
     *                                   or the remote can't be fetched.
     */
    private @NotNull PreparedUndo preparePushUndo(@NotNull SyncSnapshot snapshot, @NotNull UndoRecord undo)
            throws JsonProcessingException, SyncException {

        RemoteStore remoteStore = remoteStoreSource.get();

        SyncProvider syncProvider = remoteStore.getSyncProvider();

        if (!syncProvider.getId().equals(snapshot.providerId())) {
            return new PreparedUndo(UndoState.OTHER_PROVIDER, snapshot, null, null, null, null);
        }

        String backupHash = undo.backupHash();

        //A first push replaced nothing, so it has no backup, and undoing it leaves no dotfiles on the remote
        Backup backup = (backupHash == null) ? null : readBackup(backupHash, "push");

        Set<Dotfile> undoneDotfiles = (backup == null) ? Set.of() : backup.dotfiles();

        Set<Dotfile> backupDotfiles = (backup == null) ? null : backup.dotfiles();

        String backupText = (backup == null) ? null : backup.text();

        Optional<FetchResult> fetched = remoteStore.fetch();

        if (fetched.isEmpty()) {
            //Without a backup, no remote file is what undo leaves
            UndoState undoState = (backup == null) ? UndoState.ALREADY_UNDONE : UndoState.REMOTE_MISSING;

            return new PreparedUndo(undoState, snapshot, backupText, backupDotfiles,
                    SyncDifferences.of(Set.of(), undoneDotfiles), remoteStore);
        }

        FetchResult remote = fetched.get();

        Set<Dotfile> remoteDotfiles = RemoteDotfiles.parse(remote.content(), syncProvider, OPERATION);

        UndoState undoState;

        if (remote.tag().equals(undo.uploadTag())) {
            undoState = UndoState.READY;

        } else if (backupHash != null && HashHandler.hashDotfiles(remoteDotfiles).equals(backupHash)) {
            undoState = UndoState.ALREADY_UNDONE;

        } else {
            undoState = UndoState.REMOTE_CHANGED;
        }

        return new PreparedUndo(undoState, snapshot, backupText, backupDotfiles,
                SyncDifferences.of(remoteDotfiles, undoneDotfiles), remoteStore);
    }

    /**
     * Reads {@code .sync} as it is.
     *
     * @return the record of the last sync, or {@code null} if there's no {@code .sync}.
     * @throws SyncException if {@code .sync} exists but can't be read, since undo can't go by a record it can't
     *                       trust.
     */
    private @Nullable SyncSnapshot readSnapshot() throws SyncException {
        try {
            return recorder.read().orElse(null);

        } catch (JsonProcessingException e) {
            throw new SyncException("Couldn't read the sync record because it is damaged, so nothing was undone", e);

        } catch (IOException e) {
            String message = ExceptionUtil.describeIOFailure(e,
                    "Couldn't read the sync record because {}, so nothing was undone",
                    "Couldn't read the sync record, so nothing was undone");

            throw new SyncException(message, e);
        }
    }

    /**
     * Reads the backup an undo record names, checked against its name, and parses it.
     *
     * @param hash      the backup's hash.
     * @param operation the operation that wrote it, as in "the backup of the last pull".
     * @return the backup's text and dotfiles.
     * @throws SyncException if the backup is missing, damaged, can't be read or can't be parsed.
     */
    private @NotNull Backup readBackup(@NotNull String hash, @NotNull String operation) throws SyncException {
        String theBackup = "The backup of the last " + operation;

        try {
            String text = backupStore.read(hash);

            return new Backup(text, JsonHandler.deserialiseToSet(text));

        } catch (NoSuchFileException e) {
            throw new SyncException(theBackup + " is missing, so there's nothing to put back", e);

        } catch (BackupDamagedException e) {
            throw new SyncException(theBackup + " doesn't match its name, so it was damaged or edited, and nothing was "
                    + "undone", e);

        } catch (JsonProcessingException e) {
            //Only possible if a later version reads dotfiles more strictly than the one that wrote it
            throw new SyncException(theBackup + " can't be read as dotfiles, so nothing was undone", e);

        } catch (IOException e) {
            String message = ExceptionUtil.describeIOFailure(e,
                    "Couldn't read the backup of the last " + operation + " because {}, so nothing was undone",
                    "Couldn't read the backup of the last " + operation + ", so nothing was undone");

            throw new SyncException(message, e);
        }
    }

    /**
     * Where undo gets the store to undo a push on, such as the configured provider's.
     */
    @FunctionalInterface
    public interface RemoteStoreSource {

        /**
         * @return the store to undo a push on.
         * @throws SyncException if there's no store to give, such as with no sync provider set.
         */
        @NotNull RemoteStore get() throws SyncException;
    }

    /**
     * A backup read back and checked against its name.
     *
     * @param text     its canonical text, exactly as checked.
     * @param dotfiles the dotfiles in it.
     */
    private record Backup(@NotNull String text, @NotNull Set<Dotfile> dotfiles) {
    }
}
