package net.druidlabs.dotfiles.commands.sync;

import static io.github.andruid929.leutils.stringutil.StringFormatter.interpolate;

import com.fasterxml.jackson.core.JsonProcessingException;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import net.druidlabs.dotfiles.Dotfile;
import net.druidlabs.dotfiles.Worker;
import net.druidlabs.dotfiles.backup.BackupStore;
import net.druidlabs.dotfiles.backup.SyncOperation;
import net.druidlabs.dotfiles.backup.UndoRecord;
import net.druidlabs.dotfiles.constants.FilePaths;
import net.druidlabs.dotfiles.sync.SyncProvider;
import net.druidlabs.dotfiles.sync.exceptions.SyncException;
import net.druidlabs.dotfiles.sync.operation.PreparedUndo;
import net.druidlabs.dotfiles.sync.operation.UndoOperation;
import net.druidlabs.dotfiles.sync.operation.UndoResult;
import net.druidlabs.dotfiles.sync.operation.UndoState;
import net.druidlabs.dotfiles.sync.state.SyncDifferences;
import net.druidlabs.dotfiles.util.UserNotification;

import org.jetbrains.annotations.Unmodifiable;

import picocli.CommandLine.Command;
import picocli.CommandLine.ExitCode;

/**
 * Command to undo the last push or pull, through {@link UndoOperation}: it prepares the undo, stops if the side it
 * would put back changed since, then carries it out.
 * <p>
 * Undoing a pull puts this machine's old dotfiles back, and works offline and with no sync provider set. Undoing a
 * push puts the provider's old save file back, or for a first push, which replaced nothing, moves its save file to the
 * bin. Either way the sync record goes back to what it was before, so the next push or pull compares the same way it
 * would have then. Only the last push or pull can be undone, once.
 * <p>
 * There's no {@code --force}: when the side changed since, undoing would overwrite changes no backup holds, so it's
 * refused with what differs (left out when the save file is gone, since then everything would) and where the
 * backup is kept, changes nothing and exits {@code USAGE}. It never prompts. Nothing to undo exits {@code OK}.
 * Failures are reported by {@link #reportSyncFailure}.
 * <p>
 * Undoing a pull writes the save file itself, so saving is turned off before it runs; otherwise
 * {@link Worker#dismiss()} would write the dotfiles loaded at startup back over the ones put back.
 * <p>
 * Hidden from {@code -h} until sync is released, but still usable.
 */
@Command(name = "undo", description = "Undo the last push or pull")
public final class UndoCommand extends SyncCommand {

    /**
     * How the time of the push or pull being undone is shown: this machine's time, to the minute.
     */
    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
            .withZone(ZoneId.systemDefault());

    @Override
    public Integer call() {
        Set<Dotfile> localDotfiles = Worker.getLoadedDotfilesSet();

        UndoOperation undoOperation = new UndoOperation();

        PreparedUndo preparedUndo;

        try {
            preparedUndo = undoOperation.prepare(localDotfiles);

        } catch (JsonProcessingException e) {
            notifyAndLogFailureWithException("Failed to undo, the dotfiles on this machine couldn't be read for "
                    + "comparison", e);

            return ExitCode.SOFTWARE;

        } catch (SyncException e) {
            return reportSyncFailure("undo", e);
        }

        UndoRecord undo = preparedUndo.getUndoRecord();

        if (undo == null) {
            UserNotification.notify("Nothing to undo, there's no push or pull on this machine that can be undone");

            return ExitCode.OK;
        }

        SyncProvider syncProvider = preparedUndo.getSyncProvider();

        //The side undo puts back: this machine for a pull, the provider for a push
        String side = (syncProvider == null) ? "this machine" : syncProvider.getName();

        String undone = describeUndone(undo);

        String refusal = refusalReason(preparedUndo.getUndoState(), side);

        if (refusal != null) {
            notifyAndLogFailure("Failed to undo {}. {}", undone, refusal);

            SyncDifferences differences = preparedUndo.getDifferences();

            //A removed save file would list every dotfile in the backup, which says no more than the reason does
            if (differences != null && preparedUndo.getUndoState() != UndoState.REMOTE_MISSING) {
                describeDifferences(differences, side, false).forEach(UserNotification::notifyFailure);
            }

            refusalHint(preparedUndo.getUndoState(), undo).forEach(UserNotification::notifyFailure);

            return ExitCode.USAGE;
        }

        UndoResult result;

        Worker.disableSaving();

        try {
            result = undoOperation.execute(preparedUndo);

        } catch (SyncException e) {
            return reportSyncFailure("undo", e);
        }

        notifyAndLog(successMessage(result, undone, preparedUndo.getBackupDotfiles(), side));

        SyncDifferences differences = preparedUndo.getDifferences();

        if (differences != null) {
            describeDifferences(differences, side, true).forEach(LOGGER::info);
        }

        return ExitCode.OK;
    }

    /**
     * Names the push or pull being undone, with when it happened.
     *
     * @param undo its undo record.
     * @return the description, such as "the pull of 2026-12-17 13:09".
     */
    private static @NotNull String describeUndone(@NotNull UndoRecord undo) {
        String operation = undo.operation().name().toLowerCase(Locale.ROOT);

        return interpolate("the {} of {}", operation, TIME_FORMAT.format(undo.performedAt()));
    }

    /**
     * Says why undoing is refused in the given state, or that it isn't. A {@code switch} with no {@code default}, so a
     * new state doesn't compile until it's decided here.
     *
     * @param state what {@code prepare} found.
     * @param side  the side undo would put back, such as "this machine" or "Google Drive".
     * @return the reason, as a sentence without a full stop, or {@code null} if undo can go ahead.
     */
    private static @Nullable String refusalReason(@NotNull UndoState state, @NotNull String side) {
        return switch (state) {
            case NOTHING_TO_UNDO, READY, ALREADY_UNDONE -> null;
            case LOCAL_CHANGED, REMOTE_CHANGED -> interpolate("The dotfiles on {} changed since, and undoing it would "
                    + "replace those changes", side);
            case REMOTE_MISSING -> interpolate("The save file on {} was removed since", side);
            case OTHER_PROVIDER -> "It went to another sync provider than the one set now";
        };
    }

    /**
     * Tells the user how to go on after a refusal: where the backup is kept, and for a pull, how to put it back by
     * hand.
     *
     * @param state the state that was refused.
     * @param undo  the undo record of the push or pull.
     * @return the lines, possibly none.
     */
    private static @NotNull @Unmodifiable List<String> refusalHint(@NotNull UndoState state, @NotNull UndoRecord undo) {
        if (state == UndoState.OTHER_PROVIDER) {
            return List.of("Set the sync provider back to the one the push went to, then undo again");
        }

        String backupHash = undo.backupHash();

        if (backupHash == null) {
            return List.of();
        }

        String backupPath = new BackupStore().pathFor(backupHash).toString();

        if (undo.operation() == SyncOperation.PULL) {
            return List.of("The dotfiles from before the pull are kept in " + backupPath,
                    "To put them back anyway, copy that file over " + FilePaths.SAVE_FILE);
        }

        return List.of(interpolate("The dotfiles from before the push are kept in {}", backupPath));
    }

    /**
     * Words what undo did.
     *
     * @param result         what was done.
     * @param undone         the push or pull, as {@link #describeUndone} names it.
     * @param backupDotfiles the dotfiles put back, or {@code null} for a first push.
     * @param side           the side that was put back.
     * @return the message.
     * @throws IllegalStateException if undo did nothing, which it only does in states that never reach it.
     */
    private static @NotNull String successMessage(@NotNull UndoResult result, @NotNull String undone,
                                                  @Nullable Set<Dotfile> backupDotfiles, @NotNull String side) {
        int count = (backupDotfiles == null) ? 0 : backupDotfiles.size();

        String noun = (count == 1) ? "dotfile" : "dotfiles";

        return switch (result) {
            case RESTORED_LOCAL -> (count == 0)
                    ? interpolate("Undid {}: this machine has no dotfiles again, as before it", undone)
                    : interpolate("Undid {}: put back the {} {} this machine had before it", undone, count, noun);
            case RESTORED_REMOTE -> interpolate("Undid {}: put back the {} {} {} had before it", undone, count, noun,
                    side);
            case TRASHED_REMOTE -> interpolate("Undid {}: moved the save file it created on {} to the bin", undone,
                    side);
            case FINISHED -> interpolate("Finished undoing {}", undone);
            case NOTHING_TO_UNDO, REFUSED -> throw new IllegalStateException("Undo was ready, but did nothing");
        };
    }

    /**
     * Lists how the side undo puts back compares with the backup, one line per kind of difference, leaving out the
     * kinds with no keys: before undoing, what differs, and once undone, what changed.
     *
     * @param differences what {@code prepare} found, with that side first and the backup second.
     * @param side        the side, such as "this machine" or "Google Drive".
     * @param undone      whether undo has put the backup back.
     * @return the lines, such as "Only in the backup: gitconfig" or "Put back on this machine: gitconfig".
     */
    private static @NotNull List<String> describeDifferences(@NotNull SyncDifferences differences,
                                                             @NotNull String side, boolean undone) {
        List<String> lines = new ArrayList<>();

        String onlyLocal = String.join(", ", differences.getOnlyLocal());
        String onlyBackup = String.join(", ", differences.getOnlyRemote());
        String changed = String.join(", ", differences.getChanged());

        if (!onlyLocal.isEmpty()) {
            lines.add(undone
                    ? interpolate("Removed from {}: {}", side, onlyLocal)
                    : interpolate("Only on {} now: {}", side, onlyLocal));
        }

        if (!onlyBackup.isEmpty()) {
            lines.add(undone
                    ? interpolate("Put back on {}: {}", side, onlyBackup)
                    : "Only in the backup: " + onlyBackup);
        }

        if (!changed.isEmpty()) {
            lines.add(undone
                    ? interpolate("Changed back on {}: {}", side, changed)
                    : "Different from the backup: " + changed);
        }

        return lines;
    }

}
