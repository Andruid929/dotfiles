package net.druidlabs.dotfiles.sync.gdrive;

import static io.github.andruid929.leutils.stringutil.StringFormatter.interpolate;

import com.google.api.client.auth.oauth2.TokenResponseException;
import com.google.api.client.googleapis.json.GoogleJsonError;
import com.google.api.client.googleapis.json.GoogleJsonResponseException;
import com.google.api.client.http.HttpResponseException;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Objects;

import net.druidlabs.dotfiles.sync.exceptions.SyncAuthenticationException;
import net.druidlabs.dotfiles.sync.exceptions.SyncException;

/**
 * Turns failed Google Drive requests into the exceptions shown to the user, in one place, so every Drive request
 * words the same failure the same way.
 */
final class DriveErrors {

    /**
     * What to do once the stored login stops working. {@code login} refuses while a login is stored, and
     * {@code logout} still clears one Google no longer accepts, since revoking a dead token counts as revoked.
     */
    private static final String LOGIN_AGAIN_HINT = "Use 'dotfiles logout', then 'dotfiles login' to log in again";

    private DriveErrors() {
        //Utility classes cannot be instantiated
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
    static @NotNull SyncException requestFailure(@NotNull IOException e, @NotNull String action) {
        String failed = interpolate("Failed to {}", action);

        return switch (e) {
            case TokenResponseException tokenException -> tokenRefreshFailure(tokenException, failed);

            case HttpResponseException responseException -> responseFailure(responseException, failed);

            default -> new SyncException(Objects.requireNonNullElse(connectionFailure(e, failed), failed), e);
        };
    }

    /**
     * Words a request that couldn't reach Google: offline, or on a network too slow to answer in time. Shared by every
     * request, logging in and revoking a login included, so they all say it the same way.
     *
     * @param e      why the request failed.
     * @param failed the start of the message, such as "Failed to revoke the login".
     * @return the message, or {@code null} if {@code e} is another kind of failure.
     */
    static @Nullable String connectionFailure(@NotNull IOException e, @NotNull String failed) {
        return switch (e) {
            case UnknownHostException _, ConnectException _ ->
                    failed + " because you are offline. Try again once you are connected";

            case SocketTimeoutException _ -> failed + ", you are on a slow network. Try again later";

            default -> null;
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
    private static @NotNull SyncException responseFailure(@NotNull HttpResponseException e,
                                                          @NotNull String failed) {
        int status = e.getStatusCode();

        String reason = errorReason(e);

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
    private static @Nullable String errorReason(@NotNull HttpResponseException e) {
        if (!(e instanceof GoogleJsonResponseException jsonException) || jsonException.getDetails() == null) {
            return null;
        }

        List<GoogleJsonError.ErrorInfo> errors = jsonException.getDetails().getErrors();

        return errors == null || errors.isEmpty() ? null : errors.getFirst().getReason();
    }
}
