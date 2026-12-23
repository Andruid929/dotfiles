package net.druidlabs.dotfiles.sync.operation;

/**
 * What {@link PushOperation#execute} did, for the command to pick its message.
 */
public enum PushResult {

    /**
     * The local dotfiles were uploaded and recorded in {@code .sync}, with an undo record.
     */
    UPLOADED,

    /**
     * Both sides already held the same dotfiles but the last sync didn't say so, such as after a first upload by hand,
     * so only {@code .sync} was written.
     */
    RECORDED,

    /**
     * Both sides matched the last sync, so nothing was written.
     */
    ALREADY_IN_SYNC

}
