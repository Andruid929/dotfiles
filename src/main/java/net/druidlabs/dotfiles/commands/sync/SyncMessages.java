package net.druidlabs.dotfiles.commands.sync;

import static io.github.andruid929.leutils.stringutil.StringFormatter.interpolate;

import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;

import net.druidlabs.dotfiles.sync.state.SyncDifferences;
import net.druidlabs.dotfiles.sync.state.SyncState;

/**
 * The words the sync commands share for telling the user what differs and which command to run, so a refused push,
 * a refused pull and {@code status} describe the same thing in the same way.
 */
final class SyncMessages {

    private SyncMessages() {
        //Utility classes cannot be instantiated
    }

    /**
     * Words the line naming {@code push}, saying what it replaces.
     *
     * @param providerName the provider's display name.
     * @param force        whether the line names {@code --force}.
     * @return the line, such as "Use 'dotfiles push' to replace the dotfiles on Google Drive with the ones on this
     * machine".
     */
    static @NotNull String pushLine(@NotNull String providerName, boolean force) {
        return interpolate("Use 'dotfiles push{}' to replace the dotfiles on {} with the ones on this machine",
                force ? " --force" : "", providerName);
    }

    /**
     * Words the line naming {@code pull}, saying what it replaces.
     *
     * @param providerName the provider's display name.
     * @param force        whether the line names {@code --force}.
     * @return the line, such as "Use 'dotfiles pull' to replace the dotfiles on this machine with the ones on Google
     * Drive".
     */
    static @NotNull String pullLine(@NotNull String providerName, boolean force) {
        return interpolate("Use 'dotfiles pull{}' to replace the dotfiles on this machine with the ones on {}",
                force ? " --force" : "", providerName);
    }

    /**
     * Tells whether both push and pull refuse a state. {@code LOCAL_CHANGED} and {@code REMOTE_CHANGED} are each a
     * conflict for one direction only and the case the other exists for, so only a state where both sides changed, or
     * there's no record to tell, is refused both ways. A {@code switch} with no {@code default}, so a new state has to
     * be decided here too.
     *
     * @param state the state to check.
     * @return {@code true} if push and pull both refuse it without {@code --force}.
     */
    static boolean refusedBothWays(@NotNull SyncState state) {
        return switch (state) {
            case BOTH_CHANGED, FIRST_SYNC -> true;
            case IN_SYNC, UNRECORDED_MATCH, NO_REMOTE, LOCAL_CHANGED, REMOTE_CHANGED -> false;
        };
    }

    /**
     * Lists what differs between the two sides, one line per kind of difference, leaving out the kinds with no keys.
     * In a conflict there's always at least one line, since the hashes differ exactly when the differences do.
     *
     * @param differences  what {@code prepare} found.
     * @param providerName the provider's display name.
     * @return the lines, such as "Only on Google Drive: gitconfig".
     */
    static @NotNull List<String> describeDifferences(@NotNull SyncDifferences differences,
                                                     @NotNull String providerName) {
        List<String> lines = new ArrayList<>();

        if (!differences.getOnlyLocal().isEmpty()) {
            lines.add("Only on this machine: " + String.join(", ", differences.getOnlyLocal()));
        }

        if (!differences.getOnlyRemote().isEmpty()) {
            String onlyRemote = interpolate("Only on {}: {}",
                    providerName, String.join(", ", differences.getOnlyRemote()));

            lines.add(onlyRemote);
        }

        if (!differences.getChanged().isEmpty()) {
            lines.add("Different on each: " + String.join(", ", differences.getChanged()));
        }

        return lines;
    }
}
