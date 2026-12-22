package net.druidlabs.dotfiles.backup;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.time.Instant;

import net.druidlabs.dotfiles.exceptions.BlankValueException;
import net.druidlabs.dotfiles.transformer.HashHandler;

/**
 * What the last push or pull replaced, kept in the sync snapshot so {@code undo} can put it back. Only the last
 * overwrite is kept.
 * <p>
 * The backup itself is a file in the backups folder named after its hash, so this stores the hash and never a path.
 * Undo checks the file still hashes to its name before restoring it.
 *
 * @param operation        the operation that ran.
 * @param performedAt      when it ran.
 * @param previousSyncHash the hash the sync snapshot held before it, which undo puts back, or {@code null} if it was
 *                         the first sync. Often the same as {@code backupHash}, but not after a conflict, where the
 *                         side it replaced had changed since the last sync.
 * @param backupHash       the hash of the dotfiles it replaced, which is also the backup's file name: the local
 *                         dotfiles for a pull, the remote ones for a push. {@code null} only for a first push, which
 *                         replaced nothing, and undoing it moves the remote file to the trash.
 * @param uploadTag        for a push, the tag the remote gave back for its upload, which undo checks the remote file
 *                         still has. Not used for a pull.
 */
public record UndoRecord(@NotNull SyncOperation operation, @NotNull Instant performedAt,
                         @Nullable String previousSyncHash, @Nullable String backupHash, @Nullable String uploadTag) {

    /**
     * @throws IllegalArgumentException if the operation or the time is missing, a hash is malformed, a pull has no
     *                                  backup, or a push has no upload tag.
     */
    public UndoRecord {
        //Jackson passes null for a missing field, whatever the components declare
        //noinspection ConstantValue
        if (operation == null) {
            throw new IllegalArgumentException("An undo record's operation is required");
        }

        //Jackson passes null for a missing field, whatever the components declare
        //noinspection ConstantValue
        if (performedAt == null) {
            throw new IllegalArgumentException("An undo record's time is required");
        }

        if (previousSyncHash != null) {
            HashHandler.requireHash(previousSyncHash, "Previous sync hash");
        }

        if (backupHash != null) {
            HashHandler.requireHash(backupHash, BackupStore.HASH_NAME);

        } else if (operation == SyncOperation.PULL) {
            throw new IllegalArgumentException("A pull always replaces the local dotfiles, so it needs a backup");
        }

        if (operation == SyncOperation.PUSH && (uploadTag == null || uploadTag.isBlank())) {
            throw new BlankValueException("A push needs the tag its upload got back");
        }
    }
}
