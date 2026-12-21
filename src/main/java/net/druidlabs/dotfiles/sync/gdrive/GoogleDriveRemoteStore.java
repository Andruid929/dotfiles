package net.druidlabs.dotfiles.sync.gdrive;

import static io.github.andruid929.leutils.stringutil.StringFormatter.interpolate;

import com.google.api.client.auth.oauth2.Credential;
import com.google.api.client.auth.oauth2.StoredCredential;
import com.google.api.client.extensions.java6.auth.oauth2.AuthorizationCodeInstalledApp;
import com.google.api.client.extensions.jetty.auth.oauth2.LocalServerReceiver;
import com.google.api.client.googleapis.auth.oauth2.GoogleAuthorizationCodeFlow;
import com.google.api.client.googleapis.auth.oauth2.GoogleClientSecrets;
import com.google.api.client.http.GenericUrl;
import com.google.api.client.http.HttpRequest;
import com.google.api.client.http.HttpResponse;
import com.google.api.client.http.UrlEncodedContent;
import com.google.api.client.http.javanet.NetHttpTransport;
import com.google.api.client.json.GenericJson;
import com.google.api.client.json.JsonFactory;
import com.google.api.client.json.gson.GsonFactory;
import com.google.api.client.util.store.DataStore;
import com.google.api.client.util.store.FileDataStoreFactory;
import com.google.api.services.drive.Drive;
import com.google.api.services.drive.DriveScopes;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import io.github.andruid929.leutils.wora.OperatingSystem;
import net.druidlabs.dotfiles.constants.Names;
import net.druidlabs.dotfiles.io.IOTasks;
import net.druidlabs.dotfiles.sync.CredentialImportResult;
import net.druidlabs.dotfiles.sync.FetchResult;
import net.druidlabs.dotfiles.sync.LogoutResult;
import net.druidlabs.dotfiles.sync.RemoteStore;
import net.druidlabs.dotfiles.sync.SyncProvider;
import net.druidlabs.dotfiles.sync.exceptions.MissingCredentialsException;
import net.druidlabs.dotfiles.sync.exceptions.SyncAuthenticationException;
import net.druidlabs.dotfiles.sync.exceptions.SyncException;
import net.druidlabs.dotfiles.sync.gdrive.DriveSaveFileClient.SaveFileDownload;
import net.druidlabs.dotfiles.util.ExceptionUtil;
import net.druidlabs.dotfiles.util.UserNotification;

/**
 * {@link RemoteStore} backed by Google Drive, using the {@code drive.file} scope so the app only sees files it created.
 * The client credentials come from the user's own {@code credentials.json}, loaded by {@link CredentialLoader}.
 */
public final class GoogleDriveRemoteStore implements RemoteStore {

    /**
     * The JSON factory shared by every Google client call in this package, including {@link CredentialLoader}.
     */
    public static final JsonFactory GSON_FACTORY = GsonFactory.getDefaultInstance();

    /**
     * Only {@code drive.file}, so the app can only see files it created.
     */
    private static final List<String> SCOPES = Collections.singletonList(DriveScopes.DRIVE_FILE);

    /**
     * The key the credential is stored under in {@link #tokensPath()}. There is only ever one account per
     * machine, so it is fixed.
     */
    private static final String USER_ID = "user";

    private static final Logger logger = LoggerFactory.getLogger(GoogleDriveRemoteStore.class);

    /**
     * Used for the OAuth flow and the revoke request alike, so every network failure surfaces as the same
     * exceptions.
     */
    private final NetHttpTransport httpTransport = new NetHttpTransport();

    /**
     * Errors from methods that can't throw, returned by {@link #drainUnloggedErrors()}.
     */
    private final List<String> unloggedErrors = new ArrayList<>();

    /**
     * Built by the first {@link #login()} and reused after that.
     */
    private GoogleAuthorizationCodeFlow authFlow;

    /**
     * Creates a store. Nothing is read from disk or the network until a method needs it.
     */
    public GoogleDriveRemoteStore() {
    }

    /**
     * Builds the OAuth flow from the user's client credentials, storing tokens in {@link #tokensPath()} and asking
     * for offline access so Google returns a refresh token. Opening the token store creates {@code tokens/} if it
     * is missing.
     *
     * @return the flow, ready to authorise.
     * @throws MissingCredentialsException if {@code credentials.json} is missing.
     * @throws SyncException               if {@code credentials.json} is invalid.
     * @throws IOException                 if the token store could not be opened.
     */
    private GoogleAuthorizationCodeFlow getAuthCodeFlow() throws IOException, SyncException {
        GoogleClientSecrets secrets = CredentialLoader.load(secureFilesPath());

        var dataStoreFactory = new FileDataStoreFactory(tokensPath().toFile());

        return new GoogleAuthorizationCodeFlow.Builder(
                httpTransport, GSON_FACTORY, secrets, SCOPES)
                .setDataStoreFactory(dataStoreFactory)
                .setAccessType("offline")
                .build();
    }

    /**
     * Reads the stored credential straight from {@link #tokensPath()}, so it works without {@code credentials.json}.
     * Opening the token store creates its file when missing, so a missing file is checked first, keeping this
     * read-only for {@link #isLoggedIn()} and {@code status}.
     *
     * @return the stored credential, or {@code null} if the token store does not exist or holds none.
     * @throws IOException if the token store could not be read.
     */
    private @Nullable StoredCredential loadStoredCredential() throws IOException {
        if (Files.notExists(tokensPath().resolve(StoredCredential.DEFAULT_DATA_STORE_ID))) {
            return null;
        }

        var dataStoreFactory = new FileDataStoreFactory(tokensPath().toFile());

        DataStore<StoredCredential> credentialDataStore = StoredCredential.getDefaultDataStore(dataStoreFactory);

        return credentialDataStore.get(USER_ID);
    }

    /**
     * Asks Google to revoke {@code token}. A 200 response, or a 400 with {@code invalid_token} for a token that is
     * already invalid, counts as revoked.
     *
     * @throws SyncException if Google answered with anything else.
     * @throws IOException   if the request failed, for example while offline.
     */
    private void revokeToken(String token) throws SyncException, IOException {
        GenericUrl revokeUrl = new GenericUrl("https://oauth2.googleapis.com/revoke");

        UrlEncodedContent content = new UrlEncodedContent(Map.of("token", token));

        HttpRequest request = httpTransport.createRequestFactory()
                .buildPostRequest(revokeUrl, content);

        int timeoutInMs = 10_000;

        request.setConnectTimeout(timeoutInMs);
        request.setReadTimeout(timeoutInMs);
        request.setThrowExceptionOnExecuteError(false);

        HttpResponse response = request.execute();

        try {
            int responseCode = response.getStatusCode();

            boolean revoked = false;

            if (responseCode == 200) {
                revoked = true;

            } else if (responseCode == 400) {
                String body = response.parseAsString();

                String error = null;

                if (!body.isBlank()) {
                    Object value = GSON_FACTORY.fromString(body, GenericJson.class).get("error");

                    error = (value == null) ? null : value.toString();
                }

                if ("invalid_token".equals(error)) {
                    revoked = true;
                }
            }

            if (!revoked) {
                throw new SyncException(interpolate("Login revocation failed with code {}", responseCode));
            }

        } finally {
            response.disconnect();
        }
    }

    /**
     * Replaces the OAuth library's default browser, which starts the browser with this process's output streams, so
     * the browser's own logs printed into the app's output and an IDE run didn't end until the browser was closed.
     * This one prints the authorisation URL first, then starts the system opener ({@code rundll32} on Windows,
     * {@code open} on macOS, {@code xdg-open} elsewhere, including systems {@link OperatingSystem} doesn't recognise)
     * with its output discarded and without waiting for it.
     * <p>
     * Failing to start the opener is only logged, since the user can still open the printed URL themselves and
     * {@link AuthorizationCodeInstalledApp#authorize(String)} keeps waiting for the redirect either way.
     *
     * @return the browser to pass to {@link AuthorizationCodeInstalledApp}.
     */
    @NotNull
    private AuthorizationCodeInstalledApp.Browser detachedBrowser() {
        return url -> {
            UserNotification.notify("Attempting to open browser to login");
            UserNotification.notify("If the browser does not automatically open, visit {}",
                    url);

            ProcessBuilder commandRunner = switch (OperatingSystem.current()) {
                case WINDOWS -> new ProcessBuilder("rundll32", "url.dll,FileProtocolHandler", url);
                case MAC_OS -> new ProcessBuilder("open", url);
                case null, default -> new ProcessBuilder("xdg-open", url);
            };

            commandRunner.redirectOutput(ProcessBuilder.Redirect.DISCARD);
            commandRunner.redirectError(ProcessBuilder.Redirect.DISCARD);

            try {
                commandRunner.start();

            } catch (IOException e) {
                logger.error("Error opening browser", e);
            }
        };
    }

    @Contract(" -> new")
    private @NotNull SyncAuthenticationException notLoggedInException() {
        return new SyncAuthenticationException("You are not logged in. Run 'dotfiles login' to login");
    }

    /**
     * @return a client for the save file's requests, on an authorised Drive client.
     * @throws SyncException as {@link #getDriveService()} does.
     */
    private @NotNull DriveSaveFileClient saveFileClient() throws SyncException {
        return new DriveSaveFileClient(getDriveService());
    }

    private @NotNull Drive getDriveService() throws SyncException {
        Credential credential;

        try {
            StoredCredential storedCredential = loadStoredCredential();

            if (storedCredential == null || storedCredential.getRefreshToken() == null) {
                throw notLoggedInException();
            }

            if (authFlow == null) {
                authFlow = getAuthCodeFlow();
            }

            credential = authFlow.loadCredential(USER_ID);

            if (credential == null) {
                throw notLoggedInException();
            }

        } catch (IOException e) {
            String errorMessage = ExceptionUtil.describeIOFailure(e,
                    "The stored login could not be read because {}",
                    "The stored login could not be read");

            String message = interpolate("{}. Run 'dotfiles logout --force'", errorMessage);

            throw new SyncException(message, e);
        }

        return new Drive.Builder(httpTransport, GSON_FACTORY, credential)
                .setApplicationName(Names.APP_NAME)
                .build();
    }

    @Override
    public @NotNull @Unmodifiable List<String> drainUnloggedErrors() {
        List<String> copy = List.copyOf(unloggedErrors);

        unloggedErrors.clear();

        return copy;
    }

    @Override
    public SyncProvider getSyncProvider() {
        return SyncProvider.GOOGLE_DRIVE;
    }

    @Override
    public void validateCredentials() throws SyncException {
        CredentialLoader.load(secureFilesPath());
    }

    @Override
    public @NotNull CredentialImportResult importCredentials(@NotNull Path source, boolean replace) throws SyncException {
        return CredentialImporter.importFrom(secureFilesPath(), source, replace);
    }

    /**
     * {@inheritDoc}
     * <p>
     * The checksum comes from the search and the contents from a separate download, so another machine uploading in
     * between gives contents that don't match the tag. A mismatch is retried once, starting again from the search so
     * the retry gets the new tag, and only a second mismatch fails.
     */
    @Override
    public @NotNull Optional<FetchResult> fetch() throws SyncException {
        DriveSaveFileClient saveFileClient = saveFileClient();

        SaveFileDownload download = saveFileClient.download();

        if (download == null) {
            return Optional.empty();
        }

        if (!download.isIntact()) {
            logger.warn("The save file downloaded from Drive didn't match its checksum, downloading it again");

            download = saveFileClient.download();

            if (download == null) {
                return Optional.empty();
            }

            if (!download.isIntact()) {
                throw new SyncException("Failed to download dotfiles from Google Drive, the file changed during the "
                        + "download or arrived damaged. Try again");
            }
        }

        return Optional.of(download.toFetchResult());
    }

    @Override
    public @NotNull String upload(@NotNull String content) throws SyncException {
        return saveFileClient().uploadSaveFile(content);
    }

    @Override
    public void trash() throws SyncException {
        saveFileClient().trashSaveFile();
    }

    @Override
    public void login() throws SyncException {
        try {

            IOTasks.createSyncAuthFolder(secureFilesPath());
        } catch (IOException e) {

            String message = ExceptionUtil.describeIOFailure(e,
                    "Failed to create sync folder because {}",
                    "Failed to create sync folder");

            throw new SyncException(message, e);
        }

        try {
            loadStoredCredential();

        } catch (IOException e) {
            String message = ExceptionUtil.describeIOFailure(e,
                    "Failed to login, the stored login could not be read because {}. Use 'dotfiles logout --force' to delete it, then login again",
                    "Failed to login, the stored login could not be read. Use 'dotfiles logout --force' to delete it, then login again");

            throw new SyncException(message, e);
        }

        try {
            if (authFlow == null) {

                authFlow = getAuthCodeFlow();
            }

        } catch (IOException e) {
            String message = ExceptionUtil.describeIOFailure(e,
                    "Failed to establish OAuth flow because {}",
                    "Failed to establish OAuth flow");

            throw new SyncException(message, e);
        }

        LocalServerReceiver receiver = new LocalServerReceiver.Builder()
                .build();

        try {
            new AuthorizationCodeInstalledApp(authFlow, receiver, detachedBrowser())
                    .authorize(USER_ID);

        } catch (IOException e) {
            String message = getLoginErrorMessage(e);

            throw new SyncException(message, e);
        }
    }

    /**
     * Turns a failure while waiting for or completing the login into a message for the user. The token exchange that
     * follows the user's approval is the only request to Google here, so an unreachable or refused host means they
     * are offline and a timeout means the network is too slow.
     *
     * @param e the failure from {@link AuthorizationCodeInstalledApp#authorize(String)}.
     * @return the message to show the user.
     */
    private static @NotNull String getLoginErrorMessage(IOException e) {
        if (e instanceof UnknownHostException || e instanceof ConnectException) {
            return "Failed to authorise login because you are offline. Try again once you are connected";

        } else if (e instanceof SocketTimeoutException) {
            return "Failed to authorise login, you are on a slow network. Try again later";

        } else {
            return ExceptionUtil.describeIOFailure(e,
                    "Failed to authorise login because {}",
                    "Failed to authorise login");
        }
    }

    @Override
    public LogoutResult logout() throws SyncException {
        if (Files.notExists(tokensPath())) {
            return LogoutResult.NOT_LOGGED_IN;
        }

        StoredCredential credential;

        try {
            credential = loadStoredCredential();

        } catch (IOException e) {
            throw new SyncException("Failed to logout, error occurred loading local credential. Use --force to delete local credential without revoking the online credential", e);
        }

        if (credential == null) {
            try {

                discardLocalCredential();
            } catch (IOException e) {

                String message = ExceptionUtil.describeIOFailure(e,
                        "Failed to delete local credential because {}",
                        "Failed to delete local credential");

                throw new SyncException(message, e);
            }

            return LogoutResult.NOT_LOGGED_IN;
        }

        String token;

        if (credential.getRefreshToken() == null) {

            if (credential.getAccessToken() == null) {
                try {

                    discardLocalCredential();
                } catch (IOException e) {

                    String message = ExceptionUtil.describeIOFailure(e,
                            "Failed to delete local credential because {}",
                            "Failed to delete local credential");

                    throw new SyncException(message, e);
                }

                return LogoutResult.DISCARDED_WITHOUT_REVOKE;
            }

            token = credential.getAccessToken();

        } else {
            token = credential.getRefreshToken();
        }

        try {
            revokeToken(token);

        } catch (IOException e) {
            String message = "Could not revoke login";

            if (e instanceof UnknownHostException || e instanceof ConnectException) {
                message = "Could not revoke login because you are offline. Use --force to delete local credential without revoking the online credential";

            } else if (e instanceof SocketTimeoutException) {
                message = "Could not revoke login, you are on a slow network. Try again later";
            }

            throw new SyncException(message, e);
        }

        try {
            discardLocalCredential();

        } catch (IOException e) {
            String message = ExceptionUtil.describeIOFailure(e,
                    "Login revoked but failed to delete local credential because {}",
                    "Login revoked but failed to delete local credential");

            throw new SyncException(message, e);
        }

        return LogoutResult.REVOKED;
    }

    @Override
    public boolean isLoggedIn() {
        try {

            return loadStoredCredential() != null;
        } catch (IOException e) {

            String message = ExceptionUtil.describeIOFailure(e,
                    "Failed to load stored credential checking for login because {}",
                    "Failed to load stored credential checking for login");

            unloggedErrors.add(message);

            return false;
        }
    }
}
