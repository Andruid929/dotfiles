package net.druidlabs.dotfiles.sync.operation;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.util.Set;

import net.druidlabs.dotfiles.Dotfile;
import net.druidlabs.dotfiles.backup.UndoRecord;
import net.druidlabs.dotfiles.sync.RemoteStore;
import net.druidlabs.dotfiles.sync.SyncProvider;
import net.druidlabs.dotfiles.sync.state.SyncDifferences;
import net.druidlabs.dotfiles.sync.state.SyncSnapshot;

/**
 * What {@link UndoOperation#prepare} found: whether the last push or pull can be undone, and everything undoing it
 * needs, so nothing is read twice. Only {@code prepare} creates one, so every instance comes from what was really on
 * disk and on the remote.
 */
public final class PreparedUndo {

    /**
     * Whether the last push or pull can be undone.
     */
    private final @NotNull UndoState undoState;

    /**
     * The record of the last sync, as it is on disk, or {@code null} if there's no {@code .sync}.
     */
    private final @Nullable SyncSnapshot snapshot;

    /**
     * The backup undo puts back, or {@code null} if it wasn't read: a first push has none, and it isn't needed when
     * there's nothing to undo or the provider changed.
     */
    private final @Nullable Backup backup;

    /**
     * How the side undo would change compares with what it would put back, or {@code null} if that side wasn't read.
     */
    private final @Nullable SyncDifferences differences;

    /**
     * The store the push being undone went to, or {@code null} when undoing a pull, which needs none.
     */
    private final @Nullable RemoteStore remoteStore;

    /**
     * @param undoState      whether the last push or pull can be undone.
     * @param snapshot       the record of the last sync, or {@code null} if there's none.
     * @param backup      the backup undo puts back, or {@code null} if it wasn't read.
     * @param differences how the side undo would change compares with the backup, or {@code null}.
     * @param remoteStore the store the push went to, or {@code null} when undoing a pull.
     */
    PreparedUndo(@NotNull UndoState undoState, @Nullable SyncSnapshot snapshot, @Nullable Backup backup,
                 @Nullable SyncDifferences differences, @Nullable RemoteStore remoteStore) {
        this.undoState = undoState;
        this.snapshot = snapshot;
        this.backup = backup;
        this.differences = differences;
        this.remoteStore = remoteStore;
    }

    /**
     * For a state found before anything but {@code .sync} was read: nothing to undo, or a push to another provider.
     *
     * @param undoState the state.
     * @param snapshot  the record of the last sync, or {@code null} if there's none.
     * @return a prepared undo with no backup, differences or store.
     */
    static @NotNull PreparedUndo withNothingRead(@NotNull UndoState undoState, @Nullable SyncSnapshot snapshot) {
        return new PreparedUndo(undoState, snapshot, null, null, null);
    }

    /**
     * @return whether the last push or pull can be undone, has been already, or is refused, and why.
     */
    public @NotNull UndoState getUndoState() {
        return undoState;
    }

    /**
     * @return what the last push or pull recorded for undoing it: which it was, when, and its backup, or {@code null}
     * when there's {@link UndoState#NOTHING_TO_UNDO nothing to undo}.
     */
    public @Nullable UndoRecord getUndoRecord() {
        return (snapshot == null) ? null : snapshot.undo();
    }

    /**
     * @return the dotfiles undo puts back, or {@code null} if the backup wasn't read: a first push has none, since it
     * replaced nothing, and the backup isn't read when there's nothing to undo or the provider changed.
     */
    public @Nullable @Unmodifiable Set<Dotfile> getBackupDotfiles() {
        return (backup == null) ? null : backup.dotfiles();
    }

    /**
     * Gets how the side undo would change compares with what it would put back, for the user and the log: for a pull,
     * this machine's dotfiles are the "local" side of the differences and the backup the "remote" one; for a push, the
     * remote save file as it is now is the "local" side, and the backup (none, for a first push) the "remote" one.
     *
     * @return the differences, or {@code null} when that side wasn't read: nothing to undo, or another provider.
     */
    public @Nullable SyncDifferences getDifferences() {
        return differences;
    }

    /**
     * @return the provider the push being undone went to, already checked to be the one set now, or {@code null} when
     * undoing a pull, when there's nothing to undo, or when the push went to another provider.
     */
    public @Nullable SyncProvider getSyncProvider() {
        return (remoteStore == null) ? null : remoteStore.getSyncProvider();
    }

    /**
     * @return the record of the last sync, as it is on disk, or {@code null} if there's no {@code .sync}.
     */
    @Nullable SyncSnapshot getSnapshot() {
        return snapshot;
    }

    /**
     * @return the store the push being undone went to, already checked to be the configured provider's, or
     * {@code null} when undoing a pull.
     */
    @Nullable RemoteStore getRemoteStore() {
        return remoteStore;
    }

    /**
     * @return the backup's text, exactly as checked against its name, for undoing a push to upload as it is, or
     * {@code null} if it wasn't read.
     */
    @Nullable String getBackupText() {
        return (backup == null) ? null : backup.text();
    }

    /**
     * A backup read back and checked against its name. Its text and dotfiles are read together, so they're either both
     * there or, with no backup, both missing.
     *
     * @param text     its canonical text, exactly as checked.
     * @param dotfiles the dotfiles in it. Copied.
     */
    record Backup(@NotNull String text, @NotNull @Unmodifiable Set<Dotfile> dotfiles) {

        Backup {
            dotfiles = Set.copyOf(dotfiles);
        }
    }
}
