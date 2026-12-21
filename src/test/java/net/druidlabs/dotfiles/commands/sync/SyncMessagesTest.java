package net.druidlabs.dotfiles.commands.sync;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import net.druidlabs.dotfiles.Dotfile;
import net.druidlabs.dotfiles.sync.state.SyncDifferences;
import net.druidlabs.dotfiles.sync.state.SyncState;

/**
 * Pins the words push, pull and {@code status} share. The expected lines are the ones push's and pull's hand tests
 * against the real Drive printed, so a change here changes what users see in three commands.
 */
class SyncMessagesTest {

    private static final String DRIVE = "Google Drive";

    private static Dotfile dotfile(String key, String contents) {
        return new Dotfile(key, contents, "~", "." + key);
    }

    @Test
    void pushLine_shouldSayWhatAPushReplaces() {
        assertEquals("Use 'dotfiles push' to replace the dotfiles on Google Drive with the ones on this machine",
                SyncMessages.pushLine(DRIVE, false));

        assertEquals("Use 'dotfiles push --force' to replace the dotfiles on Google Drive with the ones on this "
                + "machine", SyncMessages.pushLine(DRIVE, true));
    }

    @Test
    void pullLine_shouldSayWhatAPullReplaces() {
        assertEquals("Use 'dotfiles pull' to replace the dotfiles on this machine with the ones on Google Drive",
                SyncMessages.pullLine(DRIVE, false));

        assertEquals("Use 'dotfiles pull --force' to replace the dotfiles on this machine with the ones on Google "
                + "Drive", SyncMessages.pullLine(DRIVE, true));
    }

    @Test
    void countOf_shouldUseTheSingularForOneDotfileOnly() {
        assertEquals("0 dotfiles", SyncMessages.countOf(0));
        assertEquals("1 dotfile", SyncMessages.countOf(1));
        assertEquals("11 dotfiles", SyncMessages.countOf(11));
    }

    @Test
    void sharedLines_shouldBeTheOnesPushAndPullPrint() {
        assertEquals("The dotfiles on this machine and on Google Drive are already in sync",
                SyncMessages.alreadyInSync(DRIVE));

        assertEquals("The dotfiles on this machine and on Google Drive both changed since the last sync",
                SyncMessages.bothChangedReason(DRIVE));

        assertEquals("There's no record of an earlier sync on this machine, and its dotfiles differ from the ones on "
                + "Google Drive", SyncMessages.firstSyncReason(DRIVE));
    }

    @Test
    void refusedBothWays_shouldOnlyBeTrueWhereNeitherSideIsSafe() {
        Set<SyncState> bothWays = EnumSet.of(SyncState.BOTH_CHANGED, SyncState.FIRST_SYNC);

        for (SyncState state : SyncState.values()) {
            assertEquals(bothWays.contains(state), SyncMessages.refusedBothWays(state), state.name());
        }
    }

    @Test
    void describeDifferences_shouldListEachKindOnItsOwnLine_inAFixedOrder() {
        Set<Dotfile> local = Set.of(dotfile("vimrc", "set number\n"), dotfile("bashrc", "alias ll='ls -l'\n"),
                dotfile("profile", "export X=1\n"));

        Set<Dotfile> remote = Set.of(dotfile("vimrc", "set nonumber\n"), dotfile("bashrc", "alias ll='ls -l'\n"),
                dotfile("gitconfig", "[user]\n"), dotfile("aliases", "alias g=git\n"));

        List<String> lines = SyncMessages.describeDifferences(SyncDifferences.of(local, remote), DRIVE);

        assertEquals(List.of("Only on this machine: profile", "Only on Google Drive: aliases, gitconfig",
                "Different on each: vimrc"), lines);
    }

    @Test
    void describeDifferences_shouldLeaveOutKindsWithNoKeys() {
        Set<Dotfile> local = Set.of(dotfile("bashrc", "alias ll='ls -l'\n"));

        Set<Dotfile> remote = Set.of(dotfile("bashrc", "alias ll='ls -l'\n"), dotfile("logback", "<configuration/>\n"));

        assertEquals(List.of("Only on Google Drive: logback"),
                SyncMessages.describeDifferences(SyncDifferences.of(local, remote), DRIVE));
    }

    @Test
    void describeDifferences_shouldGiveNoLines_whenBothSidesAreTheSame() {
        Set<Dotfile> dotfiles = Set.of(dotfile("bashrc", "alias ll='ls -l'\n"));

        SyncDifferences none = SyncDifferences.of(dotfiles, Set.copyOf(dotfiles));

        List<String> lines = SyncMessages.describeDifferences(none, DRIVE);

        assertTrue(lines.isEmpty());

        assertFalse(SyncMessages.describeDifferences(SyncDifferences.of(dotfiles, Set.of()), DRIVE).isEmpty());
    }
}
