package io.druidlabs.dotfiles.commands.sync;

import static io.github.andruid929.leutils.stringutil.StringFormatter.interpolate;

import com.fasterxml.jackson.core.JsonProcessingException;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import io.druidlabs.dotfiles.Dotfile;
import io.druidlabs.dotfiles.Worker;
import io.druidlabs.dotfiles.sync.RemoteStore;
import io.druidlabs.dotfiles.sync.SyncWorker;
import io.druidlabs.dotfiles.sync.exceptions.SyncException;
import io.druidlabs.dotfiles.sync.operation.PreparedPush;
import io.druidlabs.dotfiles.sync.operation.PushOperation;
import io.druidlabs.dotfiles.sync.operation.PushResult;
import io.druidlabs.dotfiles.sync.state.SyncDifferences;
import io.druidlabs.dotfiles.sync.state.SyncState;
import io.druidlabs.dotfiles.util.UserNotification;
import picocli.CommandLine.Command;
import picocli.CommandLine.ExitCode;
import picocli.CommandLine.Option;

/**
 * Command to push the saved dotfiles to the sync provider set in the config, through {@link PushOperation}: it
 * prepares the push, settles a conflict, then carries it out.
 * <p>
 * A push that loses nothing goes ahead without asking: no remote copy, only this machine's dotfiles changed, or both
 * sides already the same (which only records them as in sync). A conflict, where the remote copy changed or there's
 * no record of an earlier sync to tell, is pushed with {@code --force}; otherwise, in a terminal, the user is shown
 * why and what differs and asked, and anywhere else nothing is changed and the command exits {@code USAGE}, naming
 * {@code push --force} and {@code pull}. Cancelling at the prompt exits {@code OK}. Failures are reported by
 * {@link #reportSyncFailure}. It never changes the local dotfiles.
 * <p>
 * Hidden from {@code -h} until sync is released, but still usable.
 */
@Command(name = "push", description = "Push locally saved dotfiles to the sync provider", hidden = true)
public final class PushCommand extends SyncOperationCommand {

    @Option(names = {"-f", "--force"}, description = "Ignore conflicts and replace remote dotfiles with local ones")
    boolean force;

    @Override
    public Integer call() {
        Set<Dotfile> localDotfiles = Worker.getLoadedDotfilesSet();

        if (localDotfiles.isEmpty()) {
            UserNotification.notify("Nothing to push, no dotfiles are saved");

            return ExitCode.OK;
        }

        RemoteStore store;

        PushOperation operation;

        PreparedPush preparedPush;

        try {
            store = SyncWorker.getRemoteStore();

            operation = new PushOperation(store);

            preparedPush = operation.prepare(localDotfiles);

        } catch (JsonProcessingException e) {
            notifyAndLogFailureWithException("Failed to push, the saved dotfiles couldn't be prepared for upload", e);

            return ExitCode.SOFTWARE;

        } catch (SyncException e) {
            return reportSyncFailure("push", e);
        }

        preparedPush.getWarnings().forEach(this::notifyAndLog);

        String providerName = store.getSyncProvider().getName();

        String conflict = conflictReason(preparedPush.getSyncState(), providerName);

        if (conflict != null) {
            List<String> differences = describeDifferences(preparedPush.getDifferences(), providerName);

            if (force) {
                notifyAndLog("{}. Pushing anyway, since --force was given", conflict);

            } else if (!isInteractive()) {
                notifyAndLogFailure("Failed to push. {}", conflict);

                differences.forEach(UserNotification::notifyFailure);

                UserNotification.notifyFailure("Use 'dotfiles push --force' to replace the dotfiles on {} with the ones "
                        + "on this machine, or 'dotfiles pull' to keep the ones on {}", providerName, providerName);

                return ExitCode.USAGE;

            } else {
                UserNotification.notify(conflict);

                differences.forEach(UserNotification::notify);

                String confirmation = interpolate("Replace the dotfiles on {} with the ones on this machine?", providerName);

                if (!confirm(confirmation)) {
                    notifyAndLog("Push cancelled, nothing was changed");

                    return ExitCode.OK;
                }
            }
        }

        PushResult result;

        try {
            result = operation.execute(preparedPush);

        } catch (SyncException e) {
            return reportSyncFailure("push", e);
        }

        switch (result) {
            case ALREADY_IN_SYNC -> UserNotification.notify("The dotfiles on this machine and on {} are already in sync",
                    providerName);

            case RECORDED -> notifyAndLog("The dotfiles on this machine already match the ones on {}, so nothing was "
                    + "uploaded. They're now recorded as in sync", providerName);

            case UPLOADED -> {
                int count = localDotfiles.size();

                String noun = (count == 1) ? "dotfile" : "dotfiles";

                notifyAndLog("Pushed {} {} to {}", count, noun, providerName);

                describeDifferences(preparedPush.getDifferences(), providerName).forEach(LOGGER::info);
            }
        }

        return ExitCode.OK;
    }

    /**
     * Says why a push in this state would be a conflict, so the user can decide. A switch with no {@code default}, so
     * a new state doesn't compile until it's decided here.
     *
     * @param state        the state {@code prepare} worked out.
     * @param providerName the provider's display name.
     * @return the reason, as a sentence without a full stop, or {@code null} if pushing in this state loses nothing
     * that isn't already on this machine, so it goes ahead without asking.
     */
    private static @Nullable String conflictReason(@NotNull SyncState state, @NotNull String providerName) {
        return switch (state) {
            case IN_SYNC, UNRECORDED_MATCH, NO_REMOTE, LOCAL_CHANGED -> null;

            case REMOTE_CHANGED -> interpolate("The dotfiles on {} changed since the last sync, and pushing would "
                    + "replace those changes", providerName);

            case BOTH_CHANGED -> interpolate("The dotfiles on this machine and on {} both changed since the last sync",
                    providerName);

            case FIRST_SYNC -> interpolate("There's no record of an earlier sync on this machine, and its dotfiles "
                    + "differ from the ones on {}", providerName);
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
    private static @NotNull List<String> describeDifferences(@NotNull SyncDifferences differences,
                                                             @NotNull String providerName) {
        List<String> lines = new ArrayList<>();

        if (!differences.getOnlyLocal().isEmpty()) {
            lines.add("Only on this machine: " + String.join(", ", differences.getOnlyLocal()));
        }

        if (!differences.getOnlyRemote().isEmpty()) {
            lines.add(interpolate("Only on {}: {}", providerName, String.join(", ", differences.getOnlyRemote())));
        }

        if (!differences.getChanged().isEmpty()) {
            lines.add("Different on each: " + String.join(", ", differences.getChanged()));
        }

        return lines;
    }
}
