package net.druidlabs.dotfiles.commands.sync;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import net.druidlabs.dotfiles.sync.operation.LocalSyncState;
import net.druidlabs.dotfiles.sync.operation.LocalSyncStatus;
import net.druidlabs.dotfiles.sync.operation.RemoteSyncStatus;
import net.druidlabs.dotfiles.sync.state.SyncDifferences;
import net.druidlabs.dotfiles.sync.state.SyncState;

/**
 * Checks what {@code status} says about the sync state and which command it recommends. The recommendations are
 * checked against push's and pull's own rules ({@code conflictReason}, and the empty sides each command refuses), so
 * following one never ends in a refusal, in any state with either side empty.
 */
class StatusCommandTest {

    private static final String DRIVE = "Google Drive";

    /**
     * A command named in a recommendation, as in "Use 'dotfiles pull --force' to ...".
     */
    private static final Pattern COMMAND = Pattern.compile("'dotfiles (push|pull)( --force)?'");

    private static final SyncDifferences NO_DIFFERENCES = SyncDifferences.of(Set.of(), Set.of());

    private final PushCommand push = new PushCommand();

    private final PullCommand pull = new PullCommand();

    private static RemoteSyncStatus status(SyncState state, boolean localEmpty, boolean remoteEmpty) {
        return new RemoteSyncStatus(state, NO_DIFFERENCES, localEmpty, remoteEmpty);
    }

    /**
     * Whether a state can come with these sides: two empty sides hash the same, matching sides are both empty or
     * neither, and a missing save file isn't an empty one.
     */
    private static boolean possible(SyncState state, boolean localEmpty, boolean remoteEmpty) {
        boolean sidesMatch = state == SyncState.IN_SYNC || state == SyncState.UNRECORDED_MATCH;

        if (sidesMatch) {
            return localEmpty == remoteEmpty;
        }

        if (state == SyncState.NO_REMOTE) {
            return !remoteEmpty;
        }

        return !(localEmpty && remoteEmpty);
    }

    /**
     * Whether push or pull would refuse what a recommendation names, by their own rules.
     */
    private boolean refuses(String command, boolean force, SyncState state, boolean localEmpty, boolean remoteEmpty) {
        if (command.equals("push")) {
            //"Nothing to push" comes before anything else
            return localEmpty || (!force && push.conflictReason(state, DRIVE) != null);
        }

        //"Nothing to pull", for no save file or one holding no dotfiles, comes before the conflict check
        return state == SyncState.NO_REMOTE || remoteEmpty || (!force && pull.conflictReason(state, DRIVE) != null);
    }

    /**
     * A command a recommendation names.
     *
     * @param name  {@code push} or {@code pull}.
     * @param force whether it's named with {@code --force}.
     */
    private record Recommended(String name, boolean force) {
    }

    private static List<Recommended> commandsIn(List<String> lines) {
        List<Recommended> commands = new ArrayList<>();

        for (String line : lines) {
            Matcher matcher = COMMAND.matcher(line);

            while (matcher.find()) {
                commands.add(new Recommended(matcher.group(1), matcher.group(2) != null));
            }
        }

        return commands;
    }

    @Test
    void recommend_shouldNeverNameACommandThatRefuses_inAnyStateWithEitherSideEmpty() {
        for (SyncState state : SyncState.values()) {
            for (boolean localEmpty : new boolean[]{false, true}) {
                for (boolean remoteEmpty : new boolean[]{false, true}) {
                    if (!possible(state, localEmpty, remoteEmpty)) {
                        continue;
                    }

                    String context = state + ", local empty " + localEmpty + ", remote empty " + remoteEmpty;

                    List<String> lines = StatusCommand.recommend(status(state, localEmpty, remoteEmpty), DRIVE);

                    for (Recommended command : commandsIn(lines)) {
                        assertFalse(refuses(command.name(), command.force(), state, localEmpty, remoteEmpty),
                                command + " would be refused: " + context);
                    }
                }
            }
        }
    }

    @Test
    void recommend_shouldNameACommandWheneverOneWouldDoSomething() {
        for (SyncState state : SyncState.values()) {
            for (boolean localEmpty : new boolean[]{false, true}) {
                for (boolean remoteEmpty : new boolean[]{false, true}) {
                    if (!possible(state, localEmpty, remoteEmpty)) {
                        continue;
                    }

                    String context = state + ", local empty " + localEmpty + ", remote empty " + remoteEmpty;

                    //In sync there's nothing to do, and with nothing on either side there's nothing to record
                    boolean somethingToDo = state != SyncState.IN_SYNC && !(localEmpty && (remoteEmpty
                            || state == SyncState.NO_REMOTE));

                    List<String> lines = StatusCommand.recommend(status(state, localEmpty, remoteEmpty), DRIVE);

                    assertEquals(somethingToDo, !commandsIn(lines).isEmpty(), context + ": " + lines);
                }
            }
        }
    }

    @Test
    void recommend_shouldOfferBothCommandsWithForce_whenBothSidesChanged() {
        for (SyncState state : List.of(SyncState.BOTH_CHANGED, SyncState.FIRST_SYNC)) {
            assertEquals(List.of(SyncMessages.pushLine(DRIVE, true), SyncMessages.pullLine(DRIVE, true)),
                    StatusCommand.recommend(status(state, false, false), DRIVE), state.name());
        }
    }

    @Test
    void recommend_shouldUsePushsAndPullsOwnWords_whereOneSideChanged() {
        assertEquals(List.of(SyncMessages.pushLine(DRIVE, false)),
                StatusCommand.recommend(status(SyncState.LOCAL_CHANGED, false, false), DRIVE));

        assertEquals(List.of(SyncMessages.pullLine(DRIVE, false)),
                StatusCommand.recommend(status(SyncState.REMOTE_CHANGED, false, false), DRIVE));

        assertEquals(List.of("Use 'dotfiles push' to create it on Google Drive with the dotfiles on this machine"),
                StatusCommand.recommend(status(SyncState.NO_REMOTE, false, false), DRIVE));
    }

    @Test
    void recommend_shouldSayWhyACommandIsMissing_whenASideWasEmptied() {
        //Every dotfile removed on this machine since the last push
        List<String> emptiedHere = StatusCommand.recommend(status(SyncState.LOCAL_CHANGED, true, false), DRIVE);

        assertEquals(List.of("This machine has no dotfiles, which push won't upload",
                SyncMessages.pullLine(DRIVE, true)), emptiedHere);

        //Every entry deleted from the save file on another machine or a phone
        List<String> emptiedThere = StatusCommand.recommend(status(SyncState.REMOTE_CHANGED, false, true), DRIVE);

        assertEquals(List.of("The save file on Google Drive holds no dotfiles, which pull won't bring in",
                SyncMessages.pushLine(DRIVE, true)), emptiedThere);
    }

    @Test
    void recommend_inSync_shouldSayNothingMore() {
        assertTrue(StatusCommand.recommend(status(SyncState.IN_SYNC, false, false), DRIVE).isEmpty());
        assertTrue(StatusCommand.recommend(status(SyncState.IN_SYNC, true, true), DRIVE).isEmpty());
    }

    @Test
    void describeRemoteState_shouldNameTheProviderInEveryState() {
        for (SyncState state : SyncState.values()) {
            String line = StatusCommand.describeRemoteState(status(state, false, false), DRIVE);

            assertTrue(line.contains(DRIVE), state + ": " + line);
        }
    }

    @Test
    void describeRemoteState_withNothingOnEitherSide_shouldSaySo_withNothingToRun() {
        //A new machine checking a save file emptied elsewhere: same hash, but "the same dotfiles" would read oddly
        for (SyncState state : List.of(SyncState.UNRECORDED_MATCH, SyncState.IN_SYNC)) {
            RemoteSyncStatus bothEmpty = status(state, true, true);

            assertEquals("There are no dotfiles on this machine or on Google Drive",
                    StatusCommand.describeRemoteState(bothEmpty, DRIVE), state.name());

            assertEquals(List.of(), StatusCommand.recommend(bothEmpty, DRIVE), state.name());
        }

        //With no save file at all, the state line says so and the recommendation says there's nothing to sync
        assertEquals(List.of("Nothing to sync, there are no dotfiles on this machine or on Google Drive"),
                StatusCommand.recommend(status(SyncState.NO_REMOTE, true, false), DRIVE));
    }

    @Test
    void describeLocalState_shouldShowAnUnreadableRecordAsPushAndPullDo() {
        String warning = "Couldn't read the sync record because it is damaged, so the next push or pull is treated "
                + "as a first sync";

        assertEquals(warning, StatusCommand.describeLocalState(new LocalSyncStatus(LocalSyncState.UNREADABLE,
                warning), DRIVE));
    }

    @Test
    void describeLocalState_shouldWordEveryOtherState() {
        assertEquals("This machine's dotfiles changed since the last sync",
                StatusCommand.describeLocalState(new LocalSyncStatus(LocalSyncState.CHANGED, null), DRIVE));

        assertEquals("This machine's dotfiles haven't changed since the last sync",
                StatusCommand.describeLocalState(new LocalSyncStatus(LocalSyncState.UNCHANGED, null), DRIVE));

        assertEquals("This machine's dotfiles haven't been synced with Google Drive yet",
                StatusCommand.describeLocalState(new LocalSyncStatus(LocalSyncState.NOT_SYNCED, null), DRIVE));

        String otherProvider = StatusCommand.describeLocalState(new LocalSyncStatus(LocalSyncState.OTHER_PROVIDER,
                null), DRIVE);

        assertTrue(otherProvider.endsWith("so the next push or pull with Google Drive is treated as a first sync"),
                otherProvider);
    }
}
