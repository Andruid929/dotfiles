package net.druidlabs.dotfiles.sync.operation;

import static io.github.andruid929.leutils.stringutil.StringFormatter.interpolate;

import com.fasterxml.jackson.core.JsonProcessingException;

import org.jetbrains.annotations.NotNull;

import java.util.Set;

import net.druidlabs.dotfiles.Dotfile;
import net.druidlabs.dotfiles.sync.SyncProvider;
import net.druidlabs.dotfiles.sync.exceptions.RemoteUnreadableException;
import net.druidlabs.dotfiles.transformer.JsonHandler;
import net.druidlabs.dotfiles.util.ExceptionUtil;

/**
 * Reads the remote save file as dotfiles, the same way for push and pull: through
 * {@link JsonHandler#deserialiseToSet}, so duplicate keys and empty entries are refused as they are for {@code .files}.
 */
final class RemoteDotfiles {

    private RemoteDotfiles() {
        //Utility classes cannot be instantiated
    }

    /**
     * Parses the remote save file.
     *
     * @param content   the file's contents, as fetched.
     * @param provider  the provider the file is on, for the message.
     * @param operation what to run again once the file is fixed, as in "then push again".
     * @return the remote dotfiles.
     * @throws RemoteUnreadableException if the file can't be read as dotfiles. Its message says where the file breaks
     *                                   without quoting any of it, since the file can hold secrets such as a saved
     *                                   {@code .netrc}.
     */
    static @NotNull Set<Dotfile> parse(@NotNull String content, @NotNull SyncProvider provider,
                                       @NotNull String operation) throws RemoteUnreadableException {
        try {
            return JsonHandler.deserialiseToSet(content);

        } catch (JsonProcessingException e) {
            throw new RemoteUnreadableException(unreadableMessage(e, provider.getName(), operation), e);
        }
    }

    /**
     * Builds the message for a remote save file that can't be read, through
     * {@link ExceptionUtil#describeParseFailure}, so it says where the file breaks without quoting any of it.
     *
     * @param e            why the file couldn't be read.
     * @param providerName the provider's display name.
     * @param operation    the operation to run again once it's fixed.
     * @return the message to show the user.
     */
    private static @NotNull String unreadableMessage(@NotNull JsonProcessingException e, @NotNull String providerName,
                                                     @NotNull String operation) {
        String reason = ExceptionUtil.describeParseFailure(e);

        if (reason != null) {
            return interpolate("Failed to read the dotfiles on {}. {}. Fix or delete the save file on {}, then {} "
                    + "again", providerName, reason, providerName, operation);
        }

        return interpolate("Failed to read the dotfiles on {} because the save file isn't valid. Fix or delete it on "
                + "{}, then {} again", providerName, providerName, operation);
    }
}
