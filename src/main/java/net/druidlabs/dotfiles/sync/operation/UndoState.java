package net.druidlabs.dotfiles.sync.operation;

/**
 * What {@link UndoOperation#prepare} found: whether the last push or pull can be undone, has already been, or is
 * refused because the side it would put back has changed since. A refusal changes nothing, and the backup is kept.
 */
public enum UndoState {

    /**
     * No push or pull is recorded on this machine, or the last one was already undone, or it changed nothing (such as
     * recording that both sides already matched), so there's no undo record.
     */
    NOTHING_TO_UNDO,

    /**
     * The side the last push or pull replaced is still as it left it, so the backup can be put back: written to this
     * machine for a pull, uploaded for a push, or for a first push, which replaced nothing, the remote save file moved
     * to the bin.
     */
    READY,

    /**
     * What undo would put back is already there, from an undo cut short after putting it back but before the sync
     * record was saved, so undo only has to finish recording it.
     */
    ALREADY_UNDONE,

    /**
     * Undoing a pull: this machine's dotfiles changed since the pull, and putting the backup back would lose that.
     */
    LOCAL_CHANGED,

    /**
     * Undoing a push: the remote save file changed since the push, such as another machine's push, and putting the
     * backup back would lose that.
     */
    REMOTE_CHANGED,

    /**
     * Undoing a push that replaced a remote save file: the file has gone since, such as moved to the bin by hand.
     */
    REMOTE_MISSING,

    /**
     * Undoing a push: it went to another provider than the one set now, so the backup belongs to a copy this machine no
     * longer syncs with.
     */
    OTHER_PROVIDER

}
