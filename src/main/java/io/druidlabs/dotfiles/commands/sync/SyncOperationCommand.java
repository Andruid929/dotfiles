package io.druidlabs.dotfiles.commands.sync;

import static io.github.andruid929.leutils.stringutil.StringFormatter.interpolate;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import io.druidlabs.dotfiles.backup.SyncOperation;
import io.druidlabs.dotfiles.commands.CommandAction;
import io.druidlabs.dotfiles.sync.exceptions.MissingCredentialsException;
import io.druidlabs.dotfiles.sync.exceptions.MissingSyncProviderException;
import io.druidlabs.dotfiles.sync.exceptions.RemoteUnreadableException;
import io.druidlabs.dotfiles.sync.exceptions.SyncAuthenticationException;
import io.druidlabs.dotfiles.sync.exceptions.SyncException;
import io.druidlabs.dotfiles.sync.state.SyncDifferences;
import io.druidlabs.dotfiles.sync.state.SyncState;
import io.druidlabs.dotfiles.util.UserNotification;
import picocli.CommandLine.ExitCode;

/**
 * Base class for the commands that move dotfiles between this machine and the sync provider, such as {@code push},
 * holding what they share: how a failed sync is reported and which exit code it gets, and how a conflict is handled.
 * <p>
 * Conflicts follow git's model (plan §1): a conflict stops the command, which says why and what differs, and only
 * {@code --force} goes through. Sync commands never prompt, so they behave the same in a terminal and in a script.
 * Which states are conflicts depends on the direction, so each command says so through {@link #conflictReason}.
 */
public abstract class SyncOperationCommand extends CommandAction {

    /**
     * Shows the user why a sync operation failed, logs it, and picks the exit code. Problems the user has to fix exit
     * {@code USAGE}: no provider set, no {@code credentials.json}, not logged in or a login that expired or was revoked,
     * and a remote save file that can't be read. Anything else exits {@code SOFTWARE}, with the stack trace in the log.
     * <p>
     * The messages of {@link RemoteUnreadableException} and the store's request failures are complete sentences
     * ("Failed to ..."), so they're shown as they are. A remote that can't be read is logged without its cause, since
     * Jackson's message can quote the token it stopped at, which could be part of a secret.
     *
     * @param operation the operation that failed, completing "Failed to ...", such as {@code push}.
     * @param e         the failure.
     * @return the exit code to return.
     */
    protected final int reportSyncFailure(@NotNull String operation, @NotNull SyncException e) {
        return switch (e) {
            case MissingSyncProviderException _, MissingCredentialsException _, SyncAuthenticationException _ -> {
                notifyAndLogFailure("Failed to {}. {}", operation, e.getMessage());

                yield ExitCode.USAGE;
            }

            case RemoteUnreadableException _ -> {
                notifyAndLogFailure(e.getMessage());

                yield ExitCode.USAGE;
            }

            default -> {
                notifyAndLogFailureWithException(e.getMessage(), e);

                yield ExitCode.SOFTWARE;
            }
        };
    }

    /**
     * Decides whether a conflict stops the command. A state that isn't a conflict for this command
     * ({@link #conflictReason} gives {@code null}) never does. With {@code --force}, a conflict is reported and logged
     * but doesn't stop it. Without, the command is refused: the user is told why, what differs and how to go on
     * ({@link #conflictHint}), and the command should exit {@code USAGE} without changing anything.
     *
     * @param operation          the command's operation, for "Failed to push" and the hint.
     * @param state              the state {@code prepare} worked out.
     * @param differences        what differs between the two sides, as {@code prepare} found.
     * @param providerName       the provider's display name.
     * @param localDotfilesEmpty whether this machine has no dotfiles, so the hint doesn't suggest a push, which refuses
     *                           an empty set.
     * @param force              whether {@code --force} was given.
     * @return {@code true} if the command must stop, {@code false} if it goes ahead.
     */
    protected final boolean refusesConflict(@NotNull SyncOperation operation, @NotNull SyncState state,
                                            @NotNull SyncDifferences differences, @NotNull String providerName,
                                            boolean localDotfilesEmpty, boolean force) {
        String conflict = conflictReason(state, providerName);

        if (conflict == null) {
            return false;
        }

        if (force) {
            notifyAndLog("{}. Going ahead anyway, since --force was given", conflict);

            return false;
        }

        notifyAndLogFailure("Failed to {}. {}", operation.name().toLowerCase(Locale.ROOT), conflict);

        describeDifferences(differences, providerName).forEach(UserNotification::notifyFailure);

        conflictHint(operation, state, providerName, localDotfilesEmpty).forEach(UserNotification::notifyFailure);

        return true;
    }

    /**
     * Says why this command would lose something in the given state, or that it wouldn't. Implemented as a
     * {@code switch} with no {@code default}, so a new state doesn't compile until each command has decided it.
     *
     * @param state        the state {@code prepare} worked out.
     * @param providerName the provider's display name.
     * @return the reason, as a sentence without a full stop, or {@code null} if going ahead in this state loses
     * nothing, so it needs no {@code --force}.
     */
    protected abstract @Nullable String conflictReason(@NotNull SyncState state, @NotNull String providerName);

    /**
     * Tells the user how to go on after a refused conflict, one command per line the way {@code git status} does:
     * the refused command with {@code --force} first, then the other one. Both lines say what gets replaced, so push
     * and pull describe the same choice in the same words.
     * <p>
     * The other command gets {@code --force} too when it would also be refused, so following the hint never ends in a
     * second refusal; and a pull on a machine with no dotfiles names only {@code pull --force}, since push refuses to
     * upload an empty set.
     *
     * @param refused            the operation that was refused.
     * @param state              the state that was refused.
     * @param providerName       the provider's display name.
     * @param localDotfilesEmpty whether this machine has no dotfiles.
     * @return the lines, as sentences without a full stop.
     */
    private static @NotNull List<String> conflictHint(@NotNull SyncOperation refused, @NotNull SyncState state,
                                                      @NotNull String providerName, boolean localDotfilesEmpty) {
        String replaceRemote = interpolate("to replace the dotfiles on {} with the ones on this machine", providerName);

        String replaceLocal = interpolate("to replace the dotfiles on this machine with the ones on {}", providerName);

        String otherCommandForce = refusedBothWays(state) ? " --force" : "";

        return switch (refused) {
            case PUSH -> List.of("Use 'dotfiles push --force' " + replaceRemote,
                    "Use 'dotfiles pull" + otherCommandForce + "' " + replaceLocal);

            case PULL -> {
                String pullLine = "Use 'dotfiles pull --force' " + replaceLocal;

                yield localDotfilesEmpty
                        ? List.of(pullLine)
                        : List.of(pullLine, "Use 'dotfiles push" + otherCommandForce + "' " + replaceRemote);
            }
        };
    }

    /**
     * Tells whether both push and pull refuse a state. {@code LOCAL_CHANGED} and {@code REMOTE_CHANGED} are each a
     * conflict for one direction only and the case the other exists for, so only a state where both sides changed, or
     * there's no record to tell, is refused both ways. A {@code switch} with no {@code default}, like
     * {@link #conflictReason}, so a new state has to be decided here too.
     *
     * @param state the state that was refused.
     * @return {@code true} if the other command would be refused too.
     */
    private static boolean refusedBothWays(@NotNull SyncState state) {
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
    protected static @NotNull List<String> describeDifferences(@NotNull SyncDifferences differences,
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
