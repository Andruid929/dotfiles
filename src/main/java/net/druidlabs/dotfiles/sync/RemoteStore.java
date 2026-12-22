package net.druidlabs.dotfiles.sync;

import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import net.druidlabs.dotfiles.constants.FilePaths;
import net.druidlabs.dotfiles.constants.Names;
import net.druidlabs.dotfiles.io.IOTasks;
import net.druidlabs.dotfiles.sync.exceptions.CredentialImportException;
import net.druidlabs.dotfiles.sync.exceptions.MissingCredentialsException;
import net.druidlabs.dotfiles.sync.exceptions.RemoteUnreadableException;
import net.druidlabs.dotfiles.sync.exceptions.SyncAuthenticationException;
import net.druidlabs.dotfiles.sync.exceptions.SyncException;

/**
 * A remote location that holds a single copy of the dotfiles save file.
 * Implementations only move the file to and from the remote and manage their own credentials,
 * comparing and resolving the two sides is left to the caller.
 * <p>
 * Only {@link #login()} may start an interactive authentication flow. {@link #fetch()}, {@link #upload(String)} and
 * {@link #trash()} must fail with a {@link SyncAuthenticationException} when no usable credential is stored, rather
 * than prompting the user.
 */
public interface RemoteStore {

    /**
     * @return the provider this store syncs with.
     */
    @NotNull SyncProvider getSyncProvider();

    /**
     * Deletes the stored credential from {@link #tokensPath()} without revoking it with the remote first, so a copy
     * made before deletion would still work. Meant for {@code logout --force}, when the remote can't be reached or
     * the stored credential can't be read. The client credentials in {@link #secureFilesPath()} are kept.
     * Does nothing if no credential is stored.
     *
     * @throws IOException if the credential folder exists but could not be deleted.
     */
    default void discardLocalCredential() throws IOException {
        boolean _ = IOTasks.deleteFolderIfExists(tokensPath());
    }

    /**
     * @return the folder holding the credential stored by {@link #login()}, inside {@link #secureFilesPath()}.
     * This is the only folder that {@link #logout()} and {@link #discardLocalCredential()} delete.
     */
    default @NotNull Path tokensPath() {
        return secureFilesPath().resolve(Names.TOKENS_FOLDER_NAME);
    }

    /**
     * @return this provider's folder in {@link FilePaths#SYNC_SECURE_DIR}, holding its client credentials and the
     * {@link #tokensPath()} folder. It is restricted to the current user and never deleted by the app.
     */
    default @NotNull Path secureFilesPath() {
        return FilePaths.SYNC_SECURE_DIR.resolve(getSyncProvider().getId());
    }

    /**
     * Checks that the client credentials in {@link #secureFilesPath()} are present and usable by this provider.
     * This is a local check only, it never contacts the remote, starts the authentication flow or creates any folders.
     *
     * @throws MissingCredentialsException if the client credentials are not in {@link #secureFilesPath()}.
     * @throws SyncException               if the client credentials could not be read or are not valid for this
     *                                     provider.
     */
    void validateCredentials() throws SyncException;

    /**
     * Copies a client credentials file the user downloaded from the provider into {@link #secureFilesPath()},
     * creating and restricting that folder if needed, after the same checks {@link #validateCredentials()} runs.
     * This is a local copy only, it never contacts the remote. The original is left in place.
     * <p>
     * The caller must make sure no login is stored first, since a stored login belongs to the client credentials it
     * was made with.
     *
     * @param source  the downloaded file, or a folder holding exactly one file the provider recognises.
     * @param replace whether a different credentials file already in place may be overwritten, which can't be undone.
     * @return what was done, for the command to report.
     * @throws CredentialImportException if {@code source} can't be used, for a reason the user can fix.
     * @throws SyncException             if the credentials file in place could not be read or written.
     */
    @NotNull CredentialImportResult importCredentials(@NotNull Path source, boolean replace) throws SyncException;

    /**
     * Returns the errors from checks that can't throw, such as {@link #isLoggedIn()}, and clears them, so a second
     * call only returns errors raised since the first.
     *
     * @return the errors collected since the last call, oldest first.
     */
    @NotNull List<String> drainUnloggedErrors();

    /**
     * Downloads the remote save file.
     *
     * @return the file's contents with its version tag, or an empty {@code Optional} if no remote file exists yet.
     * @throws SyncAuthenticationException if there is no stored credential, or it has expired or been revoked.
     * @throws RemoteUnreadableException   if the remote file isn't UTF-8 text.
     * @throws SyncException               if the remote could not be reached or rejected the request.
     */
    @NotNull Optional<FetchResult> fetch() throws SyncException;

    /**
     * Uploads the given contents, replacing the remote save file.
     * The first upload creates the remote file, along with any folder it lives in.
     *
     * @param content the full contents of the save file.
     * @return the version tag of the newly uploaded file.
     * @throws SyncAuthenticationException if there is no stored credential, or it has expired or been revoked.
     * @throws SyncException               if the remote could not be reached or rejected the request.
     */
    @NotNull String upload(@NotNull String content) throws SyncException;

    /**
     * Moves the remote save file to the provider's bin, where it can still be restored by hand for as long as the
     * provider keeps binned files. Only the file goes, never a folder it lives in, so the next {@link #upload(String)}
     * creates a new file. Meant for undoing a first push, which replaced nothing, so it has no backup to put back.
     * <p>
     * It doesn't check whether another machine uploaded since the last fetch; that is up to the caller.
     *
     * @throws SyncAuthenticationException if there is no stored credential, or it has expired or been revoked.
     * @throws SyncException               if there is no remote save file, the remote could not be reached, or it
     *                                     rejected the request.
     */
    void trash() throws SyncException;

    /**
     * Authenticates with the remote and stores the resulting credential locally.
     * This is the only method allowed to open a browser or otherwise involve the user.
     *
     * @throws MissingCredentialsException if the client credentials are not in {@link #secureFilesPath()}.
     * @throws SyncException               if a stored credential exists but can't be read, the client credentials
     *                                     are invalid, the user declines access, or the flow fails.
     */
    void login() throws SyncException;

    /**
     * Revokes the stored credential with the remote, then deletes it locally from {@link #tokensPath()}.
     * The revoke comes first so that any copy of the credential made before deletion stops working too, and the
     * local credential is kept if the revoke fails. A credential the remote reports as already invalid counts as
     * revoked. The client credentials are never deleted. If no credential is stored, nothing is revoked, but an
     * empty {@link #tokensPath()} folder is still deleted. A stored credential that holds no token is deleted without
     * contacting the remote.
     *
     * @return what was done, for the command to report.
     * @throws SyncException if the credential could not be revoked, for example while offline, or could not be
     *                       deleted after being revoked.
     */
    @NotNull LogoutResult logout() throws SyncException;

    /**
     * Checks whether a credential stored by {@link #login()} is present locally. The client credentials are not
     * checked, a missing or invalid client credentials file is reported by the operations that need it.
     * <p>
     * This is a local check only, it never contacts the remote, starts the authentication flow or writes anything.
     * A stored credential that has expired or been revoked remotely still counts as logged in, until the next
     * {@link #fetch()} or {@link #upload(String)} fails with a {@link SyncAuthenticationException}.
     * <p>
     * This never throws. If the stored credential can't be read, it returns {@code false} and the reason is kept
     * for {@link #drainUnloggedErrors()}.
     *
     * @return {@code true} if a stored credential is present locally, {@code false} if none is or it could not be
     * read.
     */
    boolean isLoggedIn();
}
