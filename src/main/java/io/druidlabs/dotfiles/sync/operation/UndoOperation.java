package io.druidlabs.dotfiles.sync.operation;

import com.fasterxml.jackson.core.JsonProcessingException;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Set;

import io.druidlabs.dotfiles.Dotfile;
import io.druidlabs.dotfiles.backup.BackupStore;
import io.druidlabs.dotfiles.backup.UndoRecord;
import io.druidlabs.dotfiles.constants.FilePaths;
import io.druidlabs.dotfiles.exceptions.BackupDamagedException;
import io.druidlabs.dotfiles.persistence.JsonPersistence;
import io.druidlabs.dotfiles.persistence.Persistence;
import io.druidlabs.dotfiles.sync.FetchResult;
import io.druidlabs.dotfiles.sync.RemoteStore;
import io.druidlabs.dotfiles.sync.SyncProvider;
import io.druidlabs.dotfiles.sync.SyncWorker;
import io.druidlabs.dotfiles.sync.exceptions.MissingSyncProviderException;
import io.druidlabs.dotfiles.sync.exceptions.RemoteUnreadableException;
import io.druidlabs.dotfiles.sync.exceptions.SyncException;
import io.druidlabs.dotfiles.sync.state.SyncDifferences;
import io.druidlabs.dotfiles.sync.state.SyncSnapshot;
import io.druidlabs.dotfiles.transformer.HashHandler;
import io.druidlabs.dotfiles.transformer.JsonHandler;
import io.druidlabs.dotfiles.util.ExceptionUtil;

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
            return new PreparedUndo(UndoState.NOTHING_TO_UNDO, snapshot, null, null, null);
        }

        return switch (undo.operation()) {
            case PULL -> preparePullUndo(snapshot, undo, localDotfiles);
            case PUSH -> preparePushUndo(snapshot, undo);
        };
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

        return new PreparedUndo(undoState, snapshot, backup.text(), backup.dotfiles(), differences);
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
            return new PreparedUndo(UndoState.OTHER_PROVIDER, snapshot, null, null, null);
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
                    SyncDifferences.of(Set.of(), undoneDotfiles));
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
                SyncDifferences.of(remoteDotfiles, undoneDotfiles));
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
