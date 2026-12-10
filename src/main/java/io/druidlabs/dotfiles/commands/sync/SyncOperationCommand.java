package io.druidlabs.dotfiles.commands.sync;

import org.jetbrains.annotations.NotNull;

import java.io.Console;

import io.druidlabs.dotfiles.commands.CommandAction;
import io.druidlabs.dotfiles.sync.exceptions.MissingCredentialsException;
import io.druidlabs.dotfiles.sync.exceptions.MissingSyncProviderException;
import io.druidlabs.dotfiles.sync.exceptions.RemoteUnreadableException;
import io.druidlabs.dotfiles.sync.exceptions.SyncAuthenticationException;
import io.druidlabs.dotfiles.sync.exceptions.SyncException;
import picocli.CommandLine.ExitCode;

/**
 * Base class for the commands that move dotfiles between this machine and the sync provider, such as {@code push},
 * holding what they share: how a failed sync is reported and which exit code it gets.
 */
public abstract class SyncOperationCommand extends CommandAction {

    /**
     * Whether the command can ask the user to settle a conflict. Sync commands only ask in a real terminal (plan §1),
     * so a script or a pipe gets the conflict flagged and nothing changed instead. {@code System.console()} alone
     * isn't enough: since JDK 22 it's non-null even when input or output is redirected.
     *
     * @return {@code true} if the program is attached to a terminal.
     */
    protected static boolean isInteractive() {
        Console console = System.console();

        return console != null && console.isTerminal();
    }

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
}
