package net.druidlabs.dotfiles.sync.operation;

/**
 * What {@link PullOperation#execute} did, for the command to pick its message.
 */
public enum PullResult {

    /**
     * The remote dotfiles replaced the local ones and were recorded in {@code .sync}, with an undo record naming the
     * backup of the local ones.
     */
    DOWNLOADED,

    /**
     * Both sides already held the same dotfiles but the last sync didn't say so, such as after a first push from
     * another machine of the same setup, so only {@code .sync} was written.
     */
    RECORDED,

    /**
     * Both sides matched the last sync, so nothing was written.
     */
    ALREADY_IN_SYNC,

    /**
     * There's no remote save file, so nothing was written.
     */
    NOTHING_TO_PULL,

    /**
     * The remote save file holds no dotfiles, so nothing was written rather than emptying this machine.
     */
    REMOTE_EMPTY

}
