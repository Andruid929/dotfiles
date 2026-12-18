package io.druidlabs.dotfiles.commands.sync;

import static io.github.andruid929.leutils.stringutil.StringFormatter.interpolate;

import com.fasterxml.jackson.core.JsonProcessingException;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Set;

import io.druidlabs.dotfiles.Dotfile;
import io.druidlabs.dotfiles.Worker;
import io.druidlabs.dotfiles.backup.SyncOperation;
import io.druidlabs.dotfiles.sync.RemoteStore;
import io.druidlabs.dotfiles.sync.SyncWorker;
import io.druidlabs.dotfiles.sync.exceptions.SyncException;
import io.druidlabs.dotfiles.sync.operation.PreparedPush;
import io.druidlabs.dotfiles.sync.operation.PushOperation;
import io.druidlabs.dotfiles.sync.operation.PushResult;
import io.druidlabs.dotfiles.sync.state.SyncState;
import io.druidlabs.dotfiles.util.UserNotification;
import picocli.CommandLine.Command;
import picocli.CommandLine.ExitCode;
import picocli.CommandLine.Option;

/**
 * Command to push the saved dotfiles to the sync provider set in the config, through {@link PushOperation}: it
 * prepares the push, stops at a conflict unless forced, then carries it out.
 * <p>
 * A push that loses nothing goes ahead on its own: no remote copy, only this machine's dotfiles changed, or both sides
 * already the same (which only records them as in sync). A conflict, where the remote copy changed or there's no
 * record of an earlier sync to tell, is refused the way git refuses a push: the command says why and what differs,
 * names {@code push --force} and {@code pull}, changes nothing and exits {@code USAGE}. With {@code --force} it's
 * reported and pushed anyway. It never prompts. Failures are reported by {@link #reportSyncFailure}. It never changes
 * the local dotfiles.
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

        SyncState state = preparedPush.getSyncState();

        if (refusesConflict(SyncOperation.PUSH, state, preparedPush.getDifferences(), providerName,
                localDotfiles.isEmpty(), force)) {
            return ExitCode.USAGE;
        }

        PushResult result;

        try {
            result = operation.execute(preparedPush);

        } catch (SyncException e) {
            return reportSyncFailure("push", e);
        }

        switch (result) {
            case ALREADY_IN_SYNC ->
                    UserNotification.notify("The dotfiles on this machine and on {} are already in sync",
                            providerName);

            case RECORDED -> notifyAndLog("The dotfiles on this machine already match the ones on {}, so nothing was "
                    + "uploaded. They're now recorded as in sync", providerName);

            case UPLOADED -> {
                int count = localDotfiles.size();

                String noun = (count == 1) ? "dotfile" : "dotfiles";

                notifyAndLog("Pushed {} {} to {}", count, noun, providerName);

                SyncMessages.describeDifferences(preparedPush.getDifferences(), providerName).forEach(LOGGER::info);
            }
        }

        return ExitCode.OK;
    }

    /**
     * A push loses something only when the remote has changes this machine doesn't have, or there's no record to tell.
     * {@code LOCAL_CHANGED} is the case push exists for.
     */
    @Override
    protected @Nullable String conflictReason(@NotNull SyncState state, @NotNull String providerName) {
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
}
