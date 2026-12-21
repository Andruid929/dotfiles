package net.druidlabs.dotfiles.commands.sync;

import static io.github.andruid929.leutils.stringutil.StringFormatter.interpolate;

import com.fasterxml.jackson.core.JsonProcessingException;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.Set;

import net.druidlabs.dotfiles.BrokenSaveFile;
import net.druidlabs.dotfiles.Dotfile;
import net.druidlabs.dotfiles.Worker;
import net.druidlabs.dotfiles.backup.SyncOperation;
import net.druidlabs.dotfiles.constants.FilePaths;
import net.druidlabs.dotfiles.sync.RemoteStore;
import net.druidlabs.dotfiles.sync.SyncWorker;
import net.druidlabs.dotfiles.sync.exceptions.MissingSyncProviderException;
import net.druidlabs.dotfiles.sync.exceptions.SyncException;
import net.druidlabs.dotfiles.sync.operation.PreparedPull;
import net.druidlabs.dotfiles.sync.operation.PreparedRestore;
import net.druidlabs.dotfiles.sync.operation.PullOperation;
import net.druidlabs.dotfiles.sync.operation.PullResult;
import net.druidlabs.dotfiles.sync.state.SyncState;
import net.druidlabs.dotfiles.util.UserNotification;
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
 * It's the one sync operation that runs on a save file whose contents won't load ({@link Worker#isSaveFileBroken()}, plan
 * §5), since there's then nothing on this machine to compare with: it refuses, showing what the remote holds and
 * naming {@code --force}, and with {@code --force} replaces the broken file with the remote dotfiles, keeping it as
 * {@code .files.broken-<time>}. With no remote dotfiles to restore from it refuses even then, since replacing a broken
 * file with none only loses what's still in it.
 * <p>
 * Hidden from {@code -h} until sync is released, but still usable.
 */
@Command(name = "pull", description = "Pull dotfiles from the sync provider")
public final class PullCommand extends SyncOperationCommand {

    @Option(names = {"-f", "--force"}, description = "Ignore conflicts and replace local dotfiles with remote ones")
    boolean force;

    @Override
    public Integer call() {
        String brokenSaveFileMessage = Worker.getBrokenSaveFileMessage();

        if (brokenSaveFileMessage != null) {
            return restoreBrokenSaveFile(brokenSaveFileMessage);
        }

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
            UserNotification.notify(nothingToPull(providerName, true));
            UserNotification.notify("Use 'dotfiles push' to create one");

            return ExitCode.OK;

        } else if (preparedPull.isRemoteEmpty()) {
            UserNotification.notify(nothingToPull(providerName, false));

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

            case NOTHING_TO_PULL -> UserNotification.notify(nothingToPull(providerName, true));

            case REMOTE_EMPTY -> UserNotification.notify(nothingToPull(providerName, false));
        }

        return ExitCode.OK;
    }

    /**
     * Replaces a save file whose contents won't load with the remote dotfiles, only with {@code --force}. Every
     * refusal starts with why the save file can't be loaded, as every other command does, and exits {@code USAGE}.
     *
     * @param brokenSaveFileMessage why the save file can't be loaded, from {@link Worker#getBrokenSaveFileMessage()}.
     * @return the exit code.
     */
    private int restoreBrokenSaveFile(@NotNull String brokenSaveFileMessage) {
        String fixByHand = BrokenSaveFile.wayOut(FilePaths.SAVE_FILE, null);

        RemoteStore store;

        PullOperation pullOperation;

        PreparedRestore preparedRestore;

        try {
            store = SyncWorker.getRemoteStore();

            pullOperation = new PullOperation(store);

            preparedRestore = pullOperation.prepareRestore();

        } catch (MissingSyncProviderException e) {
            //Setting one needs config, which can't run on a broken save file either, so the only way is by hand
            UserNotification.notifyFailure(brokenSaveFileMessage);
            UserNotification.notifyFailure(fixByHand);

            return ExitCode.USAGE;

        } catch (JsonProcessingException e) {
            UserNotification.notifyFailure(brokenSaveFileMessage);

            notifyAndLogFailureWithException("Failed to pull, the dotfiles on the sync provider couldn't be "
                    + "processed", e);

            return ExitCode.SOFTWARE;

        } catch (SyncException e) {
            UserNotification.notifyFailure(brokenSaveFileMessage);

            return reportSyncFailure("pull", e);
        }

        String providerName = store.getSyncProvider().getName();

        if (!preparedRestore.canRestore()) {
            UserNotification.notifyFailure(brokenSaveFileMessage);
            UserNotification.notifyFailure(nothingToPull(providerName, !preparedRestore.hasRemote()));
            UserNotification.notifyFailure(fixByHand);

            return ExitCode.USAGE;
        }

        Set<Dotfile> remoteDotfiles = preparedRestore.requireRemoteDotfiles();

        String holds = interpolate("{} holds {}: {}", providerName, countOf(remoteDotfiles),
                String.join(", ", remoteDotfiles.stream().map(Dotfile::getKey).sorted().toList()));

        if (!force) {
            UserNotification.notifyFailure(brokenSaveFileMessage);
            UserNotification.notifyFailure(holds);
            UserNotification.notifyFailure("Use 'dotfiles pull --force' to replace '{}' with them. The broken file is "
                    + "kept beside it", FilePaths.SAVE_FILE);

            return ExitCode.USAGE;
        }

        //Already off, since the file didn't load, but the pull writes the save file itself either way
        Worker.disableSaving();

        Path copy;

        try {
            copy = pullOperation.executeRestore(preparedRestore);

        } catch (SyncException e) {
            return reportSyncFailure("pull", e);
        }

        notifyAndLog("Replaced the broken save file with the {} from {}. The broken file was kept as {}",
                countOf(remoteDotfiles), providerName, copy);

        return ExitCode.OK;
    }

    /**
     * Says there's nothing to pull. It's shown, never logged, since nothing changed, as push's "Nothing to push" and
     * "already in sync" are.
     *
     * @param providerName the provider's display name.
     * @param fileMissing  {@code true} if there's no save file on the provider, {@code false} if it holds no dotfiles.
     * @return the message.
     */
    private static @NotNull String nothingToPull(@NotNull String providerName, boolean fileMissing) {
        return fileMissing
                ? interpolate("Nothing to pull, there's no save file on {}", providerName)
                : interpolate("Nothing to pull, the save file on {} holds no dotfiles", providerName);
    }

    /**
     * @param dotfiles the dotfiles to count.
     * @return the count with the right noun, such as "1 dotfile" or "11 dotfiles".
     */
    private static @NotNull String countOf(@NotNull Set<Dotfile> dotfiles) {
        int count = dotfiles.size();

        return count + ((count == 1) ? " dotfile" : " dotfiles");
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
