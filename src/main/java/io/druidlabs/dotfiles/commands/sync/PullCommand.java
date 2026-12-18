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
import io.druidlabs.dotfiles.sync.operation.PreparedPull;
import io.druidlabs.dotfiles.sync.operation.PullOperation;
import io.druidlabs.dotfiles.sync.operation.PullResult;
import io.druidlabs.dotfiles.sync.state.SyncState;
import io.druidlabs.dotfiles.util.UserNotification;
import picocli.CommandLine.Command;
import picocli.CommandLine.ExitCode;
import picocli.CommandLine.Option;

/**
 * Command to pull the dotfiles from the sync provider set in the config, through {@link PullOperation}: it prepares
 * the pull, stops at a conflict unless forced, then carries it out.
 * <p>
 * A pull that loses nothing goes ahead on its own: only the remote copy changed, or both sides already the same (which
 * only records them as in sync). No remote copy, or one holding no dotfiles, changes nothing and exits {@code OK},
 * even with {@code --force}, since pulling an empty set would empty this machine. A conflict, where this machine's
 * dotfiles changed or there's no record of an earlier sync to tell, is refused the way git refuses a push: the command
 * says why and what differs, names {@code pull --force} and {@code push}, changes nothing and exits {@code USAGE}.
 * With {@code --force} it's reported and pulled anyway. It never prompts. Failures are reported by
 * {@link #reportSyncFailure}. It never changes the remote copy.
 * <p>
 * The pull writes the save file itself, so saving is turned off before it runs; otherwise {@link Worker#dismiss()}
 * would write the dotfiles loaded at startup back over the pulled ones.
 * <p>
 * Hidden from {@code -h} until sync is released, but still usable.
 */
@Command(name = "pull", description = "Pull dotfiles from the sync provider", hidden = true)
public final class PullCommand extends SyncOperationCommand {

    @Option(names = {"-f", "--force"}, description = "Ignore conflicts and replace local dotfiles with remote ones")
    boolean force;

    @Override
    public Integer call() {
        Set<Dotfile> localDotfiles = Worker.getLoadedDotfilesSet();

        RemoteStore store;

        PullOperation pullOperation;

        PreparedPull preparedPull;

        try {
            store = SyncWorker.getRemoteStore();

            pullOperation = new PullOperation(store);

            preparedPull = pullOperation.prepare(localDotfiles);

        } catch (JsonProcessingException e) {
            notifyAndLogFailureWithException("Failed to pull, the dotfiles on this machine couldn't be read for "
                    + "comparison", e);

            return ExitCode.SOFTWARE;

        } catch (SyncException e) {
            return reportSyncFailure("pull", e);
        }

        preparedPull.getWarnings().forEach(this::notifyAndLog);

        String providerName = store.getSyncProvider().getName();

        SyncState state = preparedPull.getSyncState();

        if (state.equals(SyncState.NO_REMOTE)) {
            notifyAndLog("Nothing to pull, there's no save file on {}", providerName);
            UserNotification.notify("Use 'dotfiles push' to create one");

            return ExitCode.OK;

        } else if (preparedPull.isRemoteEmpty()) {
            notifyAndLog("Nothing to pull, the save file on {} holds no dotfiles", providerName);

            return ExitCode.OK;
        }

        if (refusesConflict(SyncOperation.PULL, state, preparedPull.getDifferences(), providerName,
                localDotfiles.isEmpty(), force)) {
            return ExitCode.USAGE;
        }

        PullResult result;

        Worker.disableSaving();

        try {
            result = pullOperation.execute(preparedPull);

        } catch (SyncException e) {
            return reportSyncFailure("pull", e);
        }

        switch (result) {
            case ALREADY_IN_SYNC ->
                    UserNotification.notify("The dotfiles on this machine and on {} are already in sync",
                            providerName);

            case RECORDED -> notifyAndLog("The dotfiles on this machine already match the ones on {}, so nothing was "
                    + "pulled. They're now recorded as in sync", providerName);

            case DOWNLOADED -> {
                int count = preparedPull.getRemoteDotfiles().size();

                String noun = (count == 1) ? "dotfile" : "dotfiles";

                notifyAndLog("Pulled {} {} from {}", count, noun, providerName);

                SyncMessages.describeDifferences(preparedPull.getDifferences(), providerName).forEach(LOGGER::info);
            }

            case NOTHING_TO_PULL ->
                    UserNotification.notify("Nothing to pull, there's no save file on {}", providerName);

            case REMOTE_EMPTY ->
                    UserNotification.notify("Nothing to pull, the save file on {} holds no dotfiles", providerName);
        }

        return ExitCode.OK;
    }

    @Override
    protected @Nullable String conflictReason(@NotNull SyncState state, @NotNull String providerName) {
        return switch (state) {
            case IN_SYNC, UNRECORDED_MATCH, NO_REMOTE, REMOTE_CHANGED -> null;
            case LOCAL_CHANGED ->
                    "The dotfiles on this machine changed since the last sync, and pulling would replace " +
                            "those changes";
            case BOTH_CHANGED -> interpolate("The dotfiles on this machine and on {} both changed since the last sync",
                    providerName);
            case FIRST_SYNC -> interpolate("There's no record of an earlier sync on this machine, and its dotfiles "
                    + "differ from the ones on {}", providerName);
        };
    }
}
