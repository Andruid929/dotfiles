package net.druidlabs.dotfiles.commands.sync;

import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;

import net.druidlabs.dotfiles.commands.CommandAction;
import net.druidlabs.dotfiles.sync.exceptions.MissingCredentialsException;
import net.druidlabs.dotfiles.sync.exceptions.MissingSyncProviderException;
import net.druidlabs.dotfiles.sync.exceptions.RemoteUnreadableException;
import net.druidlabs.dotfiles.sync.exceptions.SyncAuthenticationException;
import net.druidlabs.dotfiles.sync.exceptions.SyncException;
import picocli.CommandLine.ExitCode;

/**
 * Base class for the sync commands, holding how a failed sync is reported and which exit code it gets. {@code undo},
 * {@code status}, {@code login} and {@code logout} extend it directly; {@code push} and {@code pull} extend it through
 * {@link SyncOperationCommand}, which adds the conflict handling they share.
 */
public abstract class SyncCommand extends CommandAction {

    /**
     * Shows the user why a sync operation failed, logs it, and picks the exit code. Problems the user has to fix exit
     * {@code USAGE}: no provider set, no {@code credentials.json}, not logged in or a login that expired or was
     * revoked, and a remote save file that can't be read. Anything else exits {@code SOFTWARE}, with the stack trace in
     * the log.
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
     * Words a stored login that couldn't be read, with each of the store's reasons on its own line after the first.
     *
     * @param head   the line saying what failed, such as "Failed to verify login status".
     * @param errors why the stored login couldn't be read, from {@code drainUnloggedErrors()}.
     * @return the lines, joined with the system's line separator.
     */
    protected static @NotNull String withLoginErrors(@NotNull String head, @NotNull List<String> errors) {
        List<String> lines = new ArrayList<>();

        lines.add(head);
        lines.addAll(errors);

        return String.join(System.lineSeparator(), lines);
    }

}
