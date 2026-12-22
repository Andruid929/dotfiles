package net.druidlabs.dotfiles.commands.sync;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;

import net.druidlabs.dotfiles.sync.LogoutResult;
import net.druidlabs.dotfiles.sync.RemoteStore;
import net.druidlabs.dotfiles.sync.SyncProvider;
import net.druidlabs.dotfiles.sync.SyncWorker;
import net.druidlabs.dotfiles.sync.exceptions.SyncException;
import net.druidlabs.dotfiles.util.ExceptionUtil;
import net.druidlabs.dotfiles.util.UserNotification;
import picocli.CommandLine.Command;
import picocli.CommandLine.ExitCode;
import picocli.CommandLine.Option;

/**
 * Command to log out of the sync provider set in the config, revoking the stored credential with the provider before
 * deleting it locally. If the revoke fails, the local credential is kept. {@code --force} deletes it without revoking,
 * for when the provider can't be reached or the stored credential can't be read, and warns that the login is still
 * active online. Never prompts. Failures are reported through {@link #reportSyncFailure}, so no provider set exits
 * {@code USAGE}, since that is for the user to fix.
 */
@Command(name = "logout", description = "Revoke dotfiles' access and forget the login")
public final class LogoutCommand extends SyncCommand {

    /**
     * {@code -f}: delete the local credential without revoking it with the provider.
     */
    @Option(names = {"-f", "--force"}, description = "Skip revoking the online credential and just clear the local one")
    boolean force;

    @Override
    public Integer call() {
        RemoteStore store;

        try {
            store = SyncWorker.getRemoteStore();

        } catch (SyncException e) {
            return reportSyncFailure("log out", e);
        }

        if (force) {
            // Only decides the warning, the delete always runs. An unreadable store may hold a live login, so warn
            boolean credentialStored = store.isLoggedIn() || !store.drainUnloggedErrors().isEmpty();

            try {
                store.discardLocalCredential();

            } catch (IOException e) {
                String message = ExceptionUtil.withReason(e, "Failed to delete local credential");

                notifyAndLogFailureWithException(message, e);

                return ExitCode.SOFTWARE;
            }

            if (!credentialStored) {
                UserNotification.notify("You are not logged in");

                return ExitCode.OK;
            }

            SyncProvider syncProvider = store.getSyncProvider();

            String warning = "Local credential deleted without revoking it. Your login is still active on {}, revoke "
                    + "it at {}";

            notifyAndLog(warning, syncProvider.getName(), syncProvider.getPermissionsUrl());

            return ExitCode.OK;
        }

        LogoutResult result;

        try {
            result = store.logout();

        } catch (SyncException e) {
            return reportSyncFailure("log out", e);
        }

        String message = getResultMessage(result);

        if (result.equals(LogoutResult.NOT_LOGGED_IN)) {
            UserNotification.notify(message);

        } else {
            notifyAndLog(message);
        }

        return ExitCode.OK;
    }

    /**
     * @param result what {@code logout()} did.
     * @return the message for it.
     */
    @Contract(pure = true)
    private @NotNull String getResultMessage(@NotNull LogoutResult result) {
        return switch (result) {
            case REVOKED -> "Successfully revoked online credential and deleted local credential";
            case DISCARDED_WITHOUT_REVOKE -> "Nothing to revoke found in local credential so it was removed";
            case NOT_LOGGED_IN -> "You are not logged in, there is nothing to revoke";
        };
    }
}
