package net.druidlabs.dotfiles.commands.sync;

import static io.github.andruid929.leutils.stringutil.StringFormatter.interpolate;

import com.fasterxml.jackson.core.JsonProcessingException;

import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Set;

import net.druidlabs.dotfiles.Dotfile;
import net.druidlabs.dotfiles.Worker;
import net.druidlabs.dotfiles.sync.RemoteStore;
import net.druidlabs.dotfiles.sync.SyncWorker;
import net.druidlabs.dotfiles.sync.exceptions.MissingCredentialsException;
import net.druidlabs.dotfiles.sync.exceptions.MissingSyncProviderException;
import net.druidlabs.dotfiles.sync.exceptions.SyncException;
import net.druidlabs.dotfiles.sync.operation.LocalSyncState;
import net.druidlabs.dotfiles.sync.operation.LocalSyncStatus;
import net.druidlabs.dotfiles.sync.operation.RemoteSyncStatus;
import net.druidlabs.dotfiles.sync.operation.SyncStatusCheck;
import net.druidlabs.dotfiles.util.UserNotification;
import picocli.CommandLine.Command;
import picocli.CommandLine.ExitCode;
import picocli.CommandLine.Option;

/**
 * Command to report the sync setup and state: the sync provider set in the config, whether a login is stored, whether
 * the client credentials are usable, and whether this machine's dotfiles changed since the last sync. Everything is
 * checked locally, so it never contacts the provider, never prompts and never changes anything on disk. A stored
 * login is not proof the login still works, since a login revoked on the provider's side only shows up at the next
 * sync.
 * <p>
 * With {@code --fetch} it also fetches the provider's save file once and compares the two sides, the way
 * {@code git status} compares with the remote: it says how they stand, what differs and which command to run, in the
 * words a refused push or pull uses, and still writes nothing. It skips the fetch, saying why, when the checks before
 * it already show it can't work.
 * <p>
 * Every check runs, and the most severe problem decides the exit code: {@code SOFTWARE} for a stored login or
 * credentials file that can't be used, or a fetch that failed for a reason the user can't fix, then {@code USAGE} for
 * a missing provider or credentials file, or a fetch the user has to fix (an expired login, a broken save file),
 * otherwise {@code OK}, including when simply logged out, and whatever state the two sides are in. Only the faults
 * and a failed fetch are logged.
 */
@Command(name = "status", description = "Check the sync setup, and how this machine's dotfiles stand")
public final class StatusCommand extends SyncCommand {

    /**
     * {@code --fetch}: also fetch the provider's copy once and compare it with this machine's.
     */
    @Option(names = "--fetch", description = "Also compare with the sync provider's copy, fetching it once")
    boolean fetch;

    /**
     * The exit code of the most severe problem the checks found so far, through {@link #evaluateExitCode}.
     */
    private int worstCheckCode = ExitCode.OK;

    @Override
    public Integer call() {
        RemoteStore store;

        try {
            store = SyncWorker.getRemoteStore();

            UserNotification.notify("Set sync provider: {}", store.getSyncProvider().getName());

        } catch (MissingSyncProviderException e) {
            UserNotification.notifyFailure(e.getMessage());

            return ExitCode.USAGE;
        }

        boolean isLoggedIn = store.isLoggedIn();

        checkForLoggedInIssues:
        {
            if (isLoggedIn) {
                UserNotification.notify("A login is stored on disk");

            } else {
                List<String> unloggedErrors = store.drainUnloggedErrors();

                if (unloggedErrors.isEmpty()) {
                    UserNotification.notify("You are not logged in. Use 'dotfiles login' to log in");

                    break checkForLoggedInIssues;
                }

                String toLog = buildErrorsString(unloggedErrors);

                notifyAndLogFailure(toLog);

                UserNotification.notifyFailure("Use 'dotfiles logout --force' to delete the stored login, then log in "
                        + "again with 'dotfiles login'");

                evaluateExitCode(ExitCode.SOFTWARE);
            }
        }

        boolean credentialsUsable = false;

        try {
            store.validateCredentials();

            UserNotification.notify("Local credentials are valid");

            credentialsUsable = true;

        } catch (MissingCredentialsException e) {
            UserNotification.notifyFailure(e.getMessage());

            evaluateExitCode(ExitCode.USAGE);

        } catch (SyncException e) {
            notifyAndLogFailureWithException(e.getMessage(), e);

            evaluateExitCode(ExitCode.SOFTWARE);
        }

        checkSyncState(store, isLoggedIn, credentialsUsable);

        return worstCheckCode;
    }

    /**
     * Reports how this machine's dotfiles stand: offline against the record of the last sync, or with
     * {@code --fetch}, against the provider's save file too. Saves the exit code of any failure through
     * {@link #evaluateExitCode}.
     *
     * @param store             the store for the provider set now.
     * @param isLoggedIn        whether a readable login is stored.
     * @param credentialsUsable whether the client credentials passed their check.
     */
    private void checkSyncState(@NotNull RemoteStore store, boolean isLoggedIn, boolean credentialsUsable) {
        String providerName = store.getSyncProvider().getName();

        Set<Dotfile> localDotfiles = Worker.getLoadedDotfilesSet();

        SyncStatusCheck check = new SyncStatusCheck(store);

        boolean canFetch = isLoggedIn && credentialsUsable;

        try {
            LocalSyncStatus localStatus = check.local(localDotfiles);

            if (!fetch) {
                UserNotification.notify(describeLocalState(localStatus, providerName));

                if (canFetch) {
                    UserNotification.notify("Use 'dotfiles status --fetch' to compare with {}", providerName);
                }

                return;
            }

            //A record that doesn't count explains why the comparison below is a first sync
            LocalSyncState localState = localStatus.state();

            if (localState == LocalSyncState.UNREADABLE || localState == LocalSyncState.OTHER_PROVIDER) {
                UserNotification.notify(describeLocalState(localStatus, providerName));
            }

            if (!canFetch) {
                String reason = isLoggedIn ? "the client credentials can't be used" : "there's no usable login";

                UserNotification.notify("Skipped comparing with {}, since {}", providerName, reason);

                return;
            }

            RemoteSyncStatus remoteStatus = check.remote(localDotfiles);

            UserNotification.notify(describeRemoteState(remoteStatus, providerName));

            SyncMessages.describeDifferences(remoteStatus.differences(), providerName)
                    .forEach(UserNotification::notify);

            recommend(remoteStatus, providerName).forEach(UserNotification::notify);

        } catch (JsonProcessingException e) {
            notifyAndLogFailureWithException("Failed to check the sync state, the dotfiles on this machine couldn't "
                    + "be read for comparison", e);

            evaluateExitCode(ExitCode.SOFTWARE);

        } catch (SyncException e) {
            evaluateExitCode(reportSyncFailure(interpolate("compare with {}", providerName), e));
        }
    }

    /**
     * Words how this machine's dotfiles stand against the record of the last sync.
     *
     * @param status       what {@link SyncStatusCheck#local} found.
     * @param providerName the provider's display name.
     * @return the line, such as "This machine's dotfiles changed since the last sync".
     */
    static @NotNull String describeLocalState(@NotNull LocalSyncStatus status, @NotNull String providerName) {
        return switch (status.state()) {
            case NOT_SYNCED -> interpolate("This machine's dotfiles haven't been synced with {} yet", providerName);
            case UNCHANGED -> "This machine's dotfiles haven't changed since the last sync";
            case CHANGED -> "This machine's dotfiles changed since the last sync";
            case OTHER_PROVIDER -> interpolate("This machine last synced with another provider, so the next push or "
                    + "pull with {} is treated as a first sync", providerName);
            case UNREADABLE -> requireProblem(status);
        };
    }

    /**
     * Gets the problem of a record that can't be read, which {@link LocalSyncStatus} always has for that state.
     *
     * @param status a status whose state is {@link LocalSyncState#UNREADABLE}.
     * @return the problem, worded for the user.
     * @throws IllegalStateException if it has none, which {@link LocalSyncStatus} doesn't allow.
     */
    private static @NotNull String requireProblem(@NotNull LocalSyncStatus status) {
        String problem = status.problem();

        if (problem == null) {
            throw new IllegalStateException("An unreadable sync record always has a problem");
        }

        return problem;
    }

    /**
     * Words how this machine and the provider stand. A {@code switch} with no {@code default}, so a new state doesn't
     * compile until it's worded here. With no dotfiles on either side it says just that, since "in sync" or "the
     * same dotfiles" reads oddly about nothing.
     *
     * @param status       what {@link SyncStatusCheck#remote} found.
     * @param providerName the provider's display name.
     * @return the line, such as "This machine changed since the last sync, Google Drive didn't".
     */
    static @NotNull String describeRemoteState(@NotNull RemoteSyncStatus status, @NotNull String providerName) {
        if (status.localEmpty() && status.remoteEmpty()) {
            return interpolate("There are no dotfiles on this machine or on {}", providerName);
        }

        return switch (status.state()) {
            case IN_SYNC -> interpolate("This machine and {} are in sync", providerName);
            case UNRECORDED_MATCH -> interpolate("This machine and {} hold the same dotfiles, but they aren't recorded "
                    + "as synced", providerName);
            case NO_REMOTE -> interpolate("There's no save file on {}", providerName);
            case LOCAL_CHANGED -> interpolate("This machine changed since the last sync, {} didn't", providerName);
            case REMOTE_CHANGED -> interpolate("{} changed since the last sync, this machine didn't", providerName);
            case BOTH_CHANGED -> interpolate("This machine and {} both changed since the last sync", providerName);
            case FIRST_SYNC -> SyncMessages.firstSyncReason(providerName);
        };
    }

    /**
     * Says which command to run, the way {@code git status} does, in the words a refused push or pull uses
     * ({@link SyncMessages}). Never names a command that would refuse: push refuses an empty set, pull a save file
     * holding no dotfiles, and each refuses without {@code --force} where the other side changed.
     *
     * @param status       what {@link SyncStatusCheck#remote} found.
     * @param providerName the provider's display name.
     * @return the lines, possibly none, when there's nothing to do.
     */
    static @NotNull List<String> recommend(@NotNull RemoteSyncStatus status, @NotNull String providerName) {
        boolean localEmpty = status.localEmpty();

        boolean remoteEmpty = status.remoteEmpty();

        return switch (status.state()) {
            case IN_SYNC -> List.of();

            //Both empty: push refuses an empty set and pull a save file holding none, so neither would record it,
            //and the state line already says there's nothing on either side
            case UNRECORDED_MATCH -> localEmpty
                    ? List.of()
                    : List.of("Use 'dotfiles push' or 'dotfiles pull' to record it, which changes no dotfiles");

            case NO_REMOTE -> localEmpty
                    ? List.of(nothingToSync(providerName))
                    : List.of(interpolate("Use 'dotfiles push' to create it on {} with the dotfiles on this machine",
                    providerName));

            case LOCAL_CHANGED -> localEmpty
                    ? List.of("This machine has no dotfiles, which push won't upload",
                    SyncMessages.pullLine(providerName, true))
                    : List.of(SyncMessages.pushLine(providerName, false));

            case REMOTE_CHANGED -> remoteEmpty
                    ? List.of(interpolate("The save file on {} holds no dotfiles, which pull won't bring in",
                    providerName), SyncMessages.pushLine(providerName, true))
                    : List.of(SyncMessages.pullLine(providerName, false));

            case BOTH_CHANGED, FIRST_SYNC -> {
                if (localEmpty) {
                    yield List.of(SyncMessages.pullLine(providerName, true));
                }

                if (remoteEmpty) {
                    yield List.of(SyncMessages.pushLine(providerName, true));
                }

                yield List.of(SyncMessages.pushLine(providerName, true), SyncMessages.pullLine(providerName, true));
            }
        };
    }

    /**
     * The line for when this machine has no dotfiles and the provider no save file, so neither push nor pull has
     * anything to do.
     *
     * @param providerName the provider's display name.
     * @return the line.
     */
    private static @NotNull String nothingToSync(@NotNull String providerName) {
        return interpolate("Nothing to sync, there are no dotfiles on this machine or on {}", providerName);
    }

    /**
     * @param errors why the stored login couldn't be read, from {@code drainUnloggedErrors()}.
     * @return a "Failed to verify login status" line with each error on its own line after it.
     */
    private @NotNull String buildErrorsString(@NotNull List<String> errors) {
        String lineSeparator = System.lineSeparator();

        String errorsString = String.join(lineSeparator, errors);

        return interpolate("{}{}{}", "Failed to verify login status", lineSeparator, errorsString);
    }

    /**
     * Keeps the more severe of {@link #worstCheckCode} and a check's exit code. Severity isn't numeric order, since
     * {@code SOFTWARE} is 1 and {@code USAGE} is 2: {@code SOFTWARE} beats {@code USAGE}, which beats {@code OK}.
     *
     * @param newExitCode the exit code a check would give on its own.
     */
    private void evaluateExitCode(int newExitCode) {
        if (worstCheckCode == ExitCode.SOFTWARE) {
            return;
        }

        if (worstCheckCode == ExitCode.USAGE && newExitCode == ExitCode.OK) {
            return;
        }

        worstCheckCode = newExitCode;
    }
}
