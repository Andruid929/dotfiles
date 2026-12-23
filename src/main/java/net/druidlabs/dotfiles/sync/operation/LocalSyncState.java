package net.druidlabs.dotfiles.sync.operation;

/**
 * What {@link SyncStatusCheck#local} found by comparing this machine's dotfiles with the record of the last sync,
 * without contacting the provider. It says nothing about the provider's side, which only {@code status --fetch} can
 * tell.
 */
public enum LocalSyncState {

    /**
     * There's no {@code .sync}: this machine has never pushed or pulled, or its record was removed (by {@code purge},
     * or by undoing a first sync). The next push or pull is a first sync.
     */
    NOT_SYNCED,

    /**
     * This machine's dotfiles are the ones the last push or pull left.
     */
    UNCHANGED,

    /**
     * This machine's dotfiles changed since the last push or pull.
     */
    CHANGED,

    /**
     * The last push or pull was with another provider than the one set now, so the next one with this provider is a
     * first sync.
     */
    OTHER_PROVIDER,

    /**
     * {@code .sync} exists but can't be read, such as one damaged by a hand edit or a cut-off write. Push and pull
     * treat it as no record, so the next one is a first sync.
     */
    UNREADABLE
}
