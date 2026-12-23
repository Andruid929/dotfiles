package net.druidlabs.dotfiles.sync.state;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

import net.druidlabs.dotfiles.exceptions.BlankValueException;
import net.druidlabs.dotfiles.transformer.HashHandler;

/**
 * Each test is a situation a user can actually be in. A wrong state here means push uploads over a change it should
 * have asked about, or asks about one it could have handled, so the order the checks run in matters as much as each
 * check.
 */
class SyncStateTest {

    private static final String SYNCED = HashHandler.hash("[{\"key\":\"bashrc\"}]");

    private static final String EDITED_HERE = HashHandler.hash("[{\"key\":\"bashrc\",\"edited\":\"here\"}]");

    private static final String EDITED_ON_PHONE = HashHandler.hash("[{\"key\":\"bashrc\",\"edited\":\"phone\"}]");

    /**
     * Drive's tag for a file: an MD5, which can never equal a SHA-256 of the dotfiles.
     */
    private static final String DRIVE_TAG = "5e17a8a69172f4dd809dc821eed5759c";

    @Test
    void nothingChangedSinceTheLastSync_shouldBeInSync() {
        assertEquals(SyncState.IN_SYNC, SyncState.of(SYNCED, SYNCED, SYNCED));
    }

    @Test
    void sameDotfilesOnBothSidesWithNoSnapshot_shouldBeAnUnrecordedMatch_notAFirstSync() {
        // A machine whose dotfiles were uploaded before it had a .sync, as the real setup was on 2026-12-02
        assertEquals(SyncState.UNRECORDED_MATCH, SyncState.of(SYNCED, SYNCED, null));
    }

    @Test
    void sameChangeMadeOnBothSides_shouldBeAnUnrecordedMatch() {
        // Also what a push whose .sync couldn't be saved leaves behind: the upload went through, the snapshot is old
        assertEquals(SyncState.UNRECORDED_MATCH, SyncState.of(EDITED_HERE, EDITED_HERE, SYNCED));
    }

    @Test
    void firstSyncToAnEmptyRemote_shouldFindNoRemote() {
        assertEquals(SyncState.NO_REMOTE, SyncState.of(SYNCED, null, null));
    }

    @Test
    void remoteFileBinnedSinceTheLastSync_shouldFindNoRemote() {
        assertEquals(SyncState.NO_REMOTE, SyncState.of(EDITED_HERE, null, SYNCED));
    }

    @Test
    void editedHereOnly_shouldBeLocalChanged() {
        assertEquals(SyncState.LOCAL_CHANGED, SyncState.of(EDITED_HERE, SYNCED, SYNCED));
    }

    @Test
    void editedOnThePhoneOnly_shouldBeRemoteChanged() {
        assertEquals(SyncState.REMOTE_CHANGED, SyncState.of(SYNCED, EDITED_ON_PHONE, SYNCED));
    }

    @Test
    void editedOnBothSidesDifferently_shouldBeBothChanged() {
        assertEquals(SyncState.BOTH_CHANGED, SyncState.of(EDITED_HERE, EDITED_ON_PHONE, SYNCED));
    }

    @Test
    void newMachineWithDifferentDotfilesFromTheRemote_shouldBeAFirstSync() {
        assertEquals(SyncState.FIRST_SYNC, SyncState.of(EDITED_HERE, EDITED_ON_PHONE, null));
    }

    @Test
    void driveTagPassedAsTheRemoteHash_shouldBeRefused() {
        // Otherwise it never matches anything, and every push is a conflict with nothing pointing at why
        assertThrows(IllegalArgumentException.class, () -> SyncState.of(SYNCED, DRIVE_TAG, SYNCED));
        assertThrows(IllegalArgumentException.class, () -> SyncState.of(SYNCED, DRIVE_TAG, null));
    }

    @Test
    void driveTagPassedAsTheSnapshotHash_shouldBeRefusedWhicheverStateItWouldDecide() {
        assertThrows(IllegalArgumentException.class, () -> SyncState.of(EDITED_HERE, SYNCED, DRIVE_TAG));
        assertThrows(IllegalArgumentException.class, () -> SyncState.of(SYNCED, SYNCED, DRIVE_TAG),
                "With both sides the same");
        assertThrows(IllegalArgumentException.class, () -> SyncState.of(SYNCED, null, DRIVE_TAG),
                "With no remote copy");
    }

    @Test
    void blankRemoteOrSnapshotHash_shouldBeRefusedRatherThanReadAsMissing() {
        // Only null means "none"; a blank one is a caller passing something it never checked
        assertThrows(BlankValueException.class, () -> SyncState.of(SYNCED, " ", SYNCED));
        assertThrows(BlankValueException.class, () -> SyncState.of(SYNCED, SYNCED, ""));
    }

    @Test
    void missingLocalHash_shouldBeRefused() {
        assertThrows(BlankValueException.class, () -> SyncState.of(null, SYNCED, SYNCED));
        assertThrows(BlankValueException.class, () -> SyncState.of(" ", SYNCED, SYNCED));
    }
}
