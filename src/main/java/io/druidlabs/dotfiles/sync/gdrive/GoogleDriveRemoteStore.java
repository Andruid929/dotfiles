package io.druidlabs.dotfiles.sync.gdrive;

import static io.github.andruid929.leutils.stringutil.StringFormatter.interpolate;

import com.google.api.client.auth.oauth2.Credential;
import com.google.api.client.auth.oauth2.StoredCredential;
import com.google.api.client.auth.oauth2.TokenResponseException;
import com.google.api.client.extensions.java6.auth.oauth2.AuthorizationCodeInstalledApp;
import com.google.api.client.extensions.jetty.auth.oauth2.LocalServerReceiver;
import com.google.api.client.googleapis.auth.oauth2.GoogleAuthorizationCodeFlow;
import com.google.api.client.googleapis.auth.oauth2.GoogleClientSecrets;
import com.google.api.client.googleapis.json.GoogleJsonError;
import com.google.api.client.googleapis.json.GoogleJsonResponseException;
import com.google.api.client.http.GenericUrl;
import com.google.api.client.http.HttpRequest;
import com.google.api.client.http.HttpResponse;
import com.google.api.client.http.HttpResponseException;
import com.google.api.client.http.UrlEncodedContent;
import com.google.api.client.http.javanet.NetHttpTransport;
import com.google.api.client.json.GenericJson;
import com.google.api.client.json.JsonFactory;
import com.google.api.client.json.gson.GsonFactory;
import com.google.api.client.util.store.DataStore;
import com.google.api.client.util.store.FileDataStoreFactory;
import com.google.api.services.drive.Drive;
import com.google.api.services.drive.DriveScopes;
import com.google.api.services.drive.model.File;
import com.google.api.services.drive.model.FileList;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import io.druidlabs.dotfiles.constants.Names;
import io.druidlabs.dotfiles.io.IOTasks;
import io.druidlabs.dotfiles.sync.CredentialImportResult;
import io.druidlabs.dotfiles.sync.FetchResult;
import io.druidlabs.dotfiles.sync.LogoutResult;
import io.druidlabs.dotfiles.sync.RemoteStore;
import io.druidlabs.dotfiles.sync.SyncProvider;
import io.druidlabs.dotfiles.sync.exceptions.MissingCredentialsException;
import io.druidlabs.dotfiles.sync.exceptions.SyncAuthenticationException;
import io.druidlabs.dotfiles.sync.exceptions.SyncException;
import io.druidlabs.dotfiles.sync.gdrive.files.DriveFileUtil;
import io.druidlabs.dotfiles.sync.gdrive.files.DriveSearchQuery;
import io.druidlabs.dotfiles.util.ExceptionUtil;
import io.druidlabs.dotfiles.util.UserNotification;
import io.github.andruid929.leutils.wora.OperatingSystem;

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

    /**
     * What to do once the stored login stops working. {@code login} refuses while a login is stored, and
     * {@code logout} still clears one Google no longer accepts, since revoking a dead token counts as revoked.
     */
    private static final String LOGIN_AGAIN_HINT = "Run 'dotfiles logout', then 'dotfiles login'";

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

    private @Nullable File getResultFromSearch(@Nullable List<File> results, @NotNull String errorMessage) throws SyncException {
        if (results == null || results.isEmpty()) {
            return null;
        }

        if (results.size() > 1) {
            throw new SyncException(errorMessage);
        }

        return results.getFirst();
    }

    /**
     * Lists the files on Drive matching a query.
     *
     * @param driveService the client to send the request with.
     * @param searchQuery  the files to look for.
     * @param fields       the fields to return for each file, as a Drive fields mask such as {@code files(id)}.
     * @param action       what the search is for, completing "Failed to ..." in the error message.
     * @return the matching files, or {@code null} if Drive left the list out of its answer.
     * @throws SyncException if the request failed, as described by {@link #driveRequestFailure(IOException, String)}.
     */
    private @Nullable List<File> searchDrive(@NotNull Drive driveService, @NotNull DriveSearchQuery searchQuery,
                                             @NotNull String fields, @NotNull String action) throws SyncException {
        try {
            FileList results = driveService.files().list()
                    .setQ(searchQuery.getQueryString())
                    .setSpaces("drive")
                    .setFields(fields)
                    .execute();

            return results.getFiles();

        } catch (IOException e) {
            throw driveRequestFailure(e, action);
        }
    }

    /**
     * Finds the save file: the app's folder at the top of the user's Drive, then the save file in it.
     *
     * @param driveService the client to send the requests with.
     * @return the save file with its ID and checksum, or {@code null} if the folder or the file doesn't exist.
     * @throws SyncException if a search failed, the folder or the file was found more than once, or the file has no
     *                       checksum.
     */
    private @Nullable File findSaveFile(@NotNull Drive driveService) throws SyncException {
        List<File> folders = searchDrive(driveService, DriveFileUtil.dotfilesFolderQuery(), "files(id)",
                "search Google Drive");

        File dotfilesFolder = getResultFromSearch(folders,
                "Found multiple dotfiles folders on Drive, merge or delete the extra one");

        if (dotfilesFolder == null) {
            return null;
        }

        List<File> saveFiles = searchDrive(driveService, DriveFileUtil.saveFileQuery(dotfilesFolder.getId()),
                "files(id, md5Checksum)", "search the dotfiles folder on Google Drive");

        File saveFile = getResultFromSearch(saveFiles,
                "Found multiple dotfiles files on Drive, merge or delete the extra one");

        if (saveFile == null) {
            return null;
        }

        if (saveFile.getMd5Checksum() == null) {
            throw new SyncException("Saved file on Drive does not have a checksum");
        }

        return saveFile;
    }

    /**
     * Finds and downloads the save file.
     *
     * @param driveService the client to send the requests with.
     * @return the checksum Drive listed for the file and the bytes downloaded, or {@code null} if there is no save
     * file. They come from separate requests, so check {@link SaveFileDownload#isIntact()} before using them.
     * @throws SyncException if finding or downloading the file failed.
     */
    private @Nullable SaveFileDownload downloadSaveFile(@NotNull Drive driveService) throws SyncException {
        File saveFile = findSaveFile(driveService);

        if (saveFile == null) {
            return null;
        }

        Drive.Files files = driveService.files();

        try (InputStream downloadStream = files.get(saveFile.getId()).executeMediaAsInputStream()) {
            byte[] contents = DriveFileUtil.readSaveFile(downloadStream);

            return new SaveFileDownload(saveFile.getMd5Checksum(), contents);

        } catch (IOException e) {
            throw driveRequestFailure(e, "download dotfiles from Google Drive");
        }
    }

    /**
     * Turns a failed Drive request into the exception to show the user. Failures only surface from the request
     * itself, including an expired or revoked login: the login is refreshed during the first request, and a refused
     * refresh shows up as a {@link TokenResponseException}, or as a 401 from Drive when the refresh failed some other
     * way.
     *
     * @param e      the failure.
     * @param action what was being done, completing "Failed to ..." in the message.
     * @return a {@link SyncAuthenticationException} if the user has to log in again, otherwise a
     * {@link SyncException}. Either keeps {@code e} as its cause, for the log.
     */
    private static @NotNull SyncException driveRequestFailure(@NotNull IOException e, @NotNull String action) {
        String failed = interpolate("Failed to {}", action);

        return switch (e) {
            case TokenResponseException tokenException -> tokenRefreshFailure(tokenException, failed);

            case HttpResponseException responseException -> driveResponseFailure(responseException, failed);

            case UnknownHostException _, ConnectException _ -> new SyncException(
                    interpolate("{} because you are offline. Try again once you are connected", failed), e);

            case SocketTimeoutException _ -> new SyncException(
                    interpolate("{}, you are on a slow network. Try again later", failed), e);

            default -> new SyncException(failed, e);
        };
    }

    /**
     * @param e      Google's refusal to refresh the login.
     * @param failed the start of the message, such as "Failed to search Google Drive".
     * @return a {@link SyncAuthenticationException} for {@code invalid_grant}, which is what Google answers once the
     * login has expired or been revoked, otherwise a {@link SyncException}.
     */
    private static @NotNull SyncException tokenRefreshFailure(@NotNull TokenResponseException e,
                                                              @NotNull String failed) {
        String error = (e.getDetails() == null)
                ? null
                : e.getDetails().getError();

        String message;

        if ("invalid_grant".equals(error)) {
            message = interpolate("{}, your login has expired or been revoked. {}",
                    failed, LOGIN_AGAIN_HINT);

            return new SyncAuthenticationException(message, e);

        } else {
            message = interpolate("{}, Google refused to renew the login", failed);

            return new SyncException(message, e);
        }
    }

    /**
     * @param e      Drive's error answer.
     * @param failed the start of the message, such as "Failed to search Google Drive".
     * @return a {@link SyncAuthenticationException} for a 401, otherwise a {@link SyncException} saying what went
     * wrong, as far as the status and Drive's reason tell.
     */
    private static @NotNull SyncException driveResponseFailure(@NotNull HttpResponseException e,
                                                               @NotNull String failed) {
        int status = e.getStatusCode();

        String reason = driveErrorReason(e);

        if (status == 401) {
            return new SyncAuthenticationException(interpolate("{}, your login has expired or been revoked. {}",
                    failed, LOGIN_AGAIN_HINT), e);
        }

        if ("accessNotConfigured".equals(reason)) {
            return new SyncException(interpolate("{} because the Google Drive API isn't enabled in your Google Cloud "
                    + "project. Enable it, see the setup guide:{}{}", failed, System.lineSeparator(),
                    CredentialLoader.SETUP_GUIDE_URL), e);
        }

        if ("storageQuotaExceeded".equals(reason)) {
            return new SyncException(interpolate("{} because your Google Drive is full. Free up space and try again",
                    failed), e);
        }

        if (status == 429 || "rateLimitExceeded".equals(reason) || "userRateLimitExceeded".equals(reason)
                || "dailyLimitExceeded".equals(reason)) {
            return new SyncException(interpolate("{}, Google Drive is limiting requests. Try again later", failed), e);
        }

        if (status == 404) {
            return new SyncException(interpolate("{} because the file was removed from Google Drive in the meantime. "
                    + "Try again", failed), e);
        }

        if (status >= 500) {
            return new SyncException(interpolate("{}, Google Drive is having problems. Try again later", failed), e);
        }

        return new SyncException(interpolate("{}, Google Drive refused the request ({})", failed, status), e);
    }

    /**
     * @param e Drive's error answer.
     * @return the reason Drive gave for the first error, such as {@code storageQuotaExceeded}, or {@code null} if the
     * answer had none.
     */
    private static @Nullable String driveErrorReason(@NotNull HttpResponseException e) {
        if (!(e instanceof GoogleJsonResponseException jsonException) || jsonException.getDetails() == null) {
            return null;
        }

        List<GoogleJsonError.ErrorInfo> errors = jsonException.getDetails().getErrors();

        return errors == null || errors.isEmpty() ? null : errors.getFirst().getReason();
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
        Drive driveService = getDriveService();

        SaveFileDownload download = downloadSaveFile(driveService);

        if (download == null) {
            return Optional.empty();
        }

        if (!download.isIntact()) {
            logger.warn("The save file downloaded from Drive didn't match its checksum, downloading it again");

            download = downloadSaveFile(driveService);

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
        return "";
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

    /**
     * A downloaded save file, with the checksum Drive listed for it.
     *
     * @param tag      the file's {@code md5Checksum} from the search.
     * @param contents the bytes downloaded.
     */
    private record SaveFileDownload(@NotNull String tag, byte[] contents) {

        /**
         * @return whether the bytes match the listed checksum. They don't if another machine uploaded between the
         * search and the download, or if the download arrived damaged.
         */
        boolean isIntact() {
            return DriveFileUtil.md5Hex(contents).equals(tag);
        }

        /**
         * @return the download as a fetch result, with the contents read as UTF-8.
         */
        @NotNull FetchResult toFetchResult() {
            return new FetchResult(tag, new String(contents, StandardCharsets.UTF_8));
        }
    }
}
