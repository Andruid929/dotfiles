package net.druidlabs.dotfiles.sync.operation;

/**
 * What {@link UndoOperation#execute} did.
 */
public enum UndoResult {

    /**
     * The dotfiles this machine had before the last pull were put back, and {@code .sync} returned to what it was
     * before the pull.
     */
    RESTORED_LOCAL,

    /**
     * The save file the remote had before the last push was uploaded again, and {@code .sync} returned to what it was
     * before the push.
     */
    RESTORED_REMOTE,

    /**
     * The last push was a first push, which replaced nothing, so its remote save file was moved to the bin, and
     * {@code .sync} returned to what it was before the push.
     */
    TRASHED_REMOTE,

    /**
     * What undo puts back was already there, from an undo cut short, so only {@code .sync} was returned to what it was
     * before the push or pull.
     */
    FINISHED,

    /**
     * There was nothing to undo, so nothing was written.
     */
    NOTHING_TO_UNDO,

    /**
     * The side undo would put back changed since the push or pull, or the push went to another provider, so nothing
     * was written and the backup was kept.
     */
    REFUSED

}
