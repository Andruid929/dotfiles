package net.druidlabs.dotfiles.sync.operation;

import static io.github.andruid929.leutils.stringutil.StringFormatter.interpolate;

import com.fasterxml.jackson.core.JsonProcessingException;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import net.druidlabs.dotfiles.Dotfile;
import net.druidlabs.dotfiles.backup.BackupStore;
import net.druidlabs.dotfiles.backup.UndoRecord;
import net.druidlabs.dotfiles.persistence.SyncSnapshotIO;
import net.druidlabs.dotfiles.sync.SyncProvider;
import net.druidlabs.dotfiles.sync.state.SyncSnapshot;
import net.druidlabs.dotfiles.util.ExceptionUtil;

/**
 * The {@code .sync} and backup handling push, pull, undo and {@code status} share: reading the record of the last sync,
 * writing a new one, recording that both sides already match, writing a backup and deleting one nothing refers to any
 * more.
 * <p>
 * The rule for backups lives here ({@link #replace}, {@link #deleteBackupUnless}): a backup is deleted only once the
 * {@code .sync} on disk no longer names it, so {@code .sync} is always true and its undo record always names a backup
 * that exists. Only backups this provider's record names are ever deleted; another provider's or a damaged record's
 * are left alone, since nothing is known about them.
 * <p>
 * It only reads and writes; the operations decide what a failure means and word the message, so the I/O methods throw
 * {@link IOException} as it is.
 */
final class SyncRecorder {

    private static final Logger logger = LoggerFactory.getLogger(SyncRecorder.class);

    /**
     * The {@code .sync} file.
     */
    private final Path snapshotPath;

    /**
     * Where the backups named by undo records are kept.
     */
    private final BackupStore backupStore;

    /**
     * @param snapshotPath the {@code .sync} file. It doesn't need to exist.
     * @param backupStore  where the backups named by undo records are kept.
     */
    SyncRecorder(@NotNull Path snapshotPath, @NotNull BackupStore backupStore) {
        this.snapshotPath = snapshotPath;
        this.backupStore = backupStore;

    }

    /**
     * Reads the record of the last sync, if it's usable for this provider. One taken with another provider counts as
     * none, silently, since switching providers is normal. One that can't be read, damaged or not, also counts as none,
     * and adds a warning saying this operation is treated as a first sync. With no snapshot the result is at worst a
     * conflict, never a silent overwrite.
     *
     * @param provider  the provider this operation syncs with.
     * @param operation the operation, as in "this push is treated as a first sync".
     * @param warnings  where to add the warning, if there is one.
     * @return the snapshot, or {@code null} if there's none, it's for another provider or it couldn't be read.
     */
    @Nullable SyncSnapshot readUsableSnapshot(@NotNull SyncProvider provider, @NotNull String operation,
                                              @NotNull List<String> warnings) {
        try {
            return readFor(provider).orElse(null);

        } catch (IOException e) {
            String warning = firstSyncWarning("this " + operation, e);

            warnings.add(warning);

            return null;
        }
    }

    /**
     * Reads the record of the last sync if it was taken with {@code provider}.
     *
     * @param provider the provider this operation syncs with.
     * @return the record, or an empty {@code Optional} if there's no {@code .sync} or it's another provider's.
     * @throws IOException if {@code .sync} exists but can't be read, a damaged one as a
     *                     {@link JsonProcessingException}.
     */
    @NotNull Optional<SyncSnapshot> readFor(@NotNull SyncProvider provider) throws IOException {
        return read().filter(snapshot -> provider.getId().equals(snapshot.providerId()));
    }

    /**
     * Words the warning for a {@code .sync} that can't be read, saying what goes ahead as a first sync. Push, pull and
     * {@code status} share it, so a damaged record reads the same wherever it's found.
     *
     * @param treatedAsFirstSync what is treated as a first sync, as in "this push" or "the next push or pull".
     * @param e                  why {@code .sync} couldn't be read.
     * @return the warning to show the user.
     */
    static @NotNull String firstSyncWarning(@NotNull String treatedAsFirstSync, @NotNull IOException e) {
        return unreadableRecord(e, interpolate(", so {} is treated as a first sync", treatedAsFirstSync));
    }

    /**
     * Words why {@code .sync} couldn't be read: damaged, for one that doesn't parse, or the file-system reason.
     * Every operation that reads it words this part the same way, and only what happens next differs.
     *
     * @param e    why {@code .sync} couldn't be read.
     * @param tail what follows, starting with its own punctuation, as in ", so nothing was undone".
     * @return the message to show the user.
     */
    static @NotNull String unreadableRecord(@NotNull IOException e, @NotNull String tail) {
        if (e instanceof JsonProcessingException) {
            return "Couldn't read the sync record because it is damaged" + tail;
        }

        return ExceptionUtil.withReason(e, "Couldn't read the sync record", tail);
    }

    /**
     * Reads {@code .sync} as it is, whichever provider it was taken with. Unlike {@link #readUsableSnapshot}, a problem
     * isn't turned into a warning, since undo can't go by a record it can't read.
     *
     * @return the record of the last sync, or an empty {@code Optional} if there's no {@code .sync}.
     * @throws IOException if {@code .sync} exists but can't be read, a damaged one as a
     *                     {@link JsonProcessingException}.
     */
    @NotNull Optional<SyncSnapshot> read() throws IOException {
        return SyncSnapshotIO.readSnapshot(snapshotPath);
    }

    /**
     * Writes {@code .sync}, replacing it whole.
     *
     * @param snapshot the new record.
     * @throws IOException if it can't be written. The old {@code .sync} is left as it was.
     */
    void save(@NotNull SyncSnapshot snapshot) throws IOException {
        SyncSnapshotIO.saveSnapshot(snapshotPath, snapshot);
    }

    /**
     * Deletes {@code .sync}, along with the temporary file a crash while writing it may have left, for an undo that
     * returns this machine to having no record of a sync ({@link SyncSnapshotIO#deleteSnapshot}).
     *
     * @throws IOException if either exists but can't be deleted. {@code .sync} is left as it was then.
     */
    void delete() throws IOException {
        SyncSnapshotIO.deleteSnapshot(snapshotPath);
    }

    /**
     * Records that both sides already hold the same dotfiles: {@link #replace}s {@code .sync} with their hash and no
     * undo record, since the old one described a change from a state that's no longer the snapshot.
     *
     * @param provider    the provider both sides were compared on.
     * @param hash        the hash both sides share.
     * @param oldSnapshot the usable snapshot being replaced, or {@code null} if there was none.
     * @throws IOException if {@code .sync} can't be written. Nothing is deleted then.
     */
    void recordMatch(@NotNull SyncProvider provider, @NotNull String hash, @Nullable SyncSnapshot oldSnapshot)
            throws IOException {
        replace(new SyncSnapshot(provider.getId(), hash, null), backupHashOf(oldSnapshot));
    }

    /**
     * Writes {@code .sync}, then deletes the backup the old one named, which nothing refers to any more, unless the new
     * record names the same file (the remote was put back to what an earlier operation replaced). The backup is deleted
     * only after {@code .sync} is saved, so a failure leaves the old record naming a backup that still exists.
     *
     * @param newSnapshot   the new record.
     * @param oldBackupHash the backup this provider's old record named, or {@code null} if none.
     * @throws IOException if {@code .sync} can't be written. The old {@code .sync} and every backup are left as they
     *                     were.
     */
    void replace(@NotNull SyncSnapshot newSnapshot, @Nullable String oldBackupHash) throws IOException {
        save(newSnapshot);

        deleteBackupUnless(oldBackupHash, backupHashOf(newSnapshot));
    }

    /**
     * Backs up the dotfiles an operation is about to replace, for {@code undo}.
     *
     * @param dotfiles the dotfiles to back up, even none.
     * @return the backup's hash, for the undo record.
     * @throws IOException if the backup can't be written. The backup store leaves no partial file.
     */
    @NotNull String backUp(@NotNull Set<Dotfile> dotfiles) throws IOException {
        return backupStore.save(dotfiles);
    }

    /**
     * Deletes a backup that nothing refers to any more, unless it's the one still named: a backup made by an
     * operation that then failed is a leftover, unless the {@code .sync} on disk names that same file.
     *
     * @param hash the backup to delete, or {@code null} for none.
     * @param kept the backup {@code .sync} names, or {@code null} if none, which is never deleted.
     */
    void deleteBackupUnless(@Nullable String hash, @Nullable String kept) {
        if (hash != null && !hash.equals(kept)) {
            deleteBackupQuietly(hash);
        }
    }

    /**
     * Deletes a backup that nothing refers to any more. A failure is only logged: the file is a leftover, and nothing
     * the user needs depends on it.
     *
     * @param hash the backup's hash.
     */
    void deleteBackupQuietly(@NotNull String hash) {
        try {
            backupStore.delete(hash);

        } catch (IOException e) {
            logger.warn("Failed to delete the backup {}", hash, e);
        }
    }

    /**
     * @param snapshot the snapshot, or {@code null} if there's no usable one.
     * @return the snapshot's hash, or {@code null} if there's none, as an undo record's {@code previousSyncHash}.
     */
    static @Nullable String hashOf(@Nullable SyncSnapshot snapshot) {
        return (snapshot == null) ? null : snapshot.hash();
    }

    /**
     * Gets the backup a snapshot's undo record names.
     *
     * @param snapshot the snapshot, or {@code null} if there's no usable one.
     * @return the backup's hash, or {@code null} if there's no snapshot, it has no undo record, or the record names no
     * backup (a first push).
     */
    static @Nullable String backupHashOf(@Nullable SyncSnapshot snapshot) {
        if (snapshot == null) {
            return null;
        }

        UndoRecord undo = snapshot.undo();

        return (undo == null) ? null : undo.backupHash();
    }
}
