package net.druidlabs.dotfiles.sync.gdrive;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.api.client.auth.oauth2.TokenResponseException;
import com.google.api.client.googleapis.json.GoogleJsonResponseException;
import com.google.api.client.http.GenericUrl;
import com.google.api.client.http.HttpRequest;
import com.google.api.client.http.HttpResponse;
import com.google.api.client.json.Json;
import com.google.api.client.testing.http.MockHttpTransport;
import com.google.api.client.testing.http.MockLowLevelHttpResponse;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;

import net.druidlabs.dotfiles.sync.exceptions.SyncAuthenticationException;
import net.druidlabs.dotfiles.sync.exceptions.SyncException;

/**
 * The answers below are the error bodies Drive and Google's token endpoint send, turned into exceptions by the same
 * {@code from()} methods the Drive client and the login refresh use. So a library update that parses them
 * differently, such as no longer finding Drive's {@code reason}, fails here instead of showing users the wrong message.
 * <p>
 * Which exception comes back matters as much as the message: a {@link SyncAuthenticationException} tells the user to
 * log in again, so a full Drive or an outage must never be one, and an expired login must never be anything else.
 */
class DriveErrorsTest {

    private static final String ACTION = "upload dotfiles to Google Drive";

    private static final String FAILED = "Failed to " + ACTION;

    /**
     * @return Drive's error answer as the Drive client throws it.
     */
    private static GoogleJsonResponseException driveAnswer(int status, String contentType, String body)
            throws IOException {

        return GoogleJsonResponseException.from(GoogleDriveRemoteStore.GSON_FACTORY, answer(status, contentType, body));
    }

    private static GoogleJsonResponseException driveAnswer(int status, String body) throws IOException {
        return driveAnswer(status, Json.MEDIA_TYPE, body);
    }

    /**
     * @return the token endpoint's refusal as the login refresh throws it.
     */
    private static TokenResponseException tokenRefusal(int status, String body) throws IOException {
        return TokenResponseException.from(GoogleDriveRemoteStore.GSON_FACTORY, answer(status, Json.MEDIA_TYPE, body));
    }

    private static HttpResponse answer(int status, String contentType, String body) throws IOException {
        MockLowLevelHttpResponse lowLevelResponse = new MockLowLevelHttpResponse()
                .setStatusCode(status)
                .setContentType(contentType)
                .setContent(body);

        MockHttpTransport transport = new MockHttpTransport.Builder()
                .setLowLevelHttpResponse(lowLevelResponse)
                .build();

        HttpRequest request = transport.createRequestFactory()
                .buildGetRequest(new GenericUrl("https://www.googleapis.com/drive/v3/files"));

        request.setThrowExceptionOnExecuteError(false);

        return request.execute();
    }

    private static void assertNotLoginProblem(SyncException e) {
        assertFalse(e instanceof SyncAuthenticationException, () -> "Asks to log in again: " + e.getMessage());
    }

    @Test
    void requestFailure_expiredOrRevokedLogin_shouldAskToLogInAgain() throws IOException {
        // What Google answers for a revoked grant, or a refresh token past the 7-day limit in Testing mode
        TokenResponseException refusal = tokenRefusal(400,
                "{\"error\": \"invalid_grant\", \"error_description\": \"Token has been expired or revoked.\"}");

        SyncException e = DriveErrors.requestFailure(refusal, ACTION);

        assertInstanceOf(SyncAuthenticationException.class, e);
        assertEquals(FAILED + ", your login has expired or been revoked. Use 'dotfiles logout', then 'dotfiles login' to log in again",
                e.getMessage());
        assertSame(refusal, e.getCause());
    }

    @Test
    void requestFailure_otherTokenRefusal_shouldNotAskToLogInAgain() throws IOException {
        // The OAuth client was deleted in the Cloud console: logging in again with the same credentials.json can't help
        TokenResponseException refusal = tokenRefusal(401,
                "{\"error\": \"invalid_client\", \"error_description\": \"The OAuth client was not found.\"}");

        SyncException e = DriveErrors.requestFailure(refusal, ACTION);

        assertNotLoginProblem(e);
        assertEquals(FAILED + ", Google refused to renew the login", e.getMessage());
    }

    @Test
    void requestFailure_401FromDrive_shouldAskToLogInAgain() throws IOException {
        // What Drive answers when the refresh failed some other way and the request went out without a token
        GoogleJsonResponseException answer = driveAnswer(401, """
                {"error": {"code": 401,
                  "message": "Request had invalid authentication credentials. Expected OAuth 2 access token.",
                  "errors": [{"message": "Invalid Credentials", "domain": "global", "reason": "authError",
                    "location": "Authorization", "locationType": "header"}],
                  "status": "UNAUTHENTICATED"}}""");

        SyncException e = DriveErrors.requestFailure(answer, ACTION);

        assertInstanceOf(SyncAuthenticationException.class, e);
        assertTrue(e.getMessage().startsWith(FAILED + ", your login has expired or been revoked"), e.getMessage());
    }

    @Test
    void requestFailure_driveApiNotEnabled_shouldPointAtTheSetupGuide() throws IOException {
        // A user who skipped enabling the Drive API in their own Cloud project, as Drive answers it today
        GoogleJsonResponseException answer = driveAnswer(403, """
                {"error": {"code": 403,
                  "message": "Google Drive API has not been used in project 123456789012 before or it is disabled.",
                  "errors": [{"message": "Google Drive API has not been used in project 123456789012 before or it is \
                disabled.", "domain": "usageLimits", "reason": "accessNotConfigured",
                    "extendedHelp": "https://console.developers.google.com"}],
                  "status": "PERMISSION_DENIED",
                  "details": [{"@type": "type.googleapis.com/google.rpc.ErrorInfo", "reason": "SERVICE_DISABLED",
                    "domain": "googleapis.com",
                    "metadata": {"service": "drive.googleapis.com", "consumer": "projects/123456789012"}}]}}""");

        SyncException e = DriveErrors.requestFailure(answer, ACTION);

        assertNotLoginProblem(e);
        assertTrue(e.getMessage().startsWith(FAILED + " because the Google Drive API isn't enabled"), e.getMessage());
        assertTrue(e.getMessage().endsWith(CredentialLoader.SETUP_GUIDE_URL), e.getMessage());
    }

    @Test
    void requestFailure_driveFull_shouldSaySo() throws IOException {
        GoogleJsonResponseException answer = driveAnswer(403, """
                {"error": {"code": 403, "message": "The user's Drive storage quota has been exceeded.",
                  "errors": [{"message": "The user's Drive storage quota has been exceeded.",
                    "domain": "usageLimits", "reason": "storageQuotaExceeded"}]}}""");

        SyncException e = DriveErrors.requestFailure(answer, ACTION);

        assertNotLoginProblem(e);
        assertEquals(FAILED + " because your Google Drive is full. Free up space and try again", e.getMessage());
    }

    @Test
    void requestFailure_rateLimitedAs403_shouldSayToTryLater() throws IOException {
        // Drive reports most rate limits as a 403, so the reason has to be read, not just the status
        GoogleJsonResponseException answer = driveAnswer(403, """
                {"error": {"code": 403, "message": "User Rate Limit Exceeded",
                  "errors": [{"message": "User Rate Limit Exceeded", "domain": "usageLimits",
                    "reason": "userRateLimitExceeded"}]}}""");

        SyncException e = DriveErrors.requestFailure(answer, ACTION);

        assertNotLoginProblem(e);
        assertEquals(FAILED + ", Google Drive is limiting requests. Try again later", e.getMessage());
    }

    @Test
    void requestFailure_429PageWithNoReason_shouldSayToTryLater() throws IOException {
        // Google's "unusual traffic" page comes back as HTML, so only the status says it's a rate limit
        GoogleJsonResponseException answer = driveAnswer(429, "text/html; charset=UTF-8",
                "<html><head><title>Sorry...</title></head><body>Our systems have detected unusual traffic from your "
                        + "computer network.</body></html>");

        SyncException e = DriveErrors.requestFailure(answer, ACTION);

        assertNotLoginProblem(e);
        assertEquals(FAILED + ", Google Drive is limiting requests. Try again later", e.getMessage());
    }

    @Test
    void requestFailure_fileGoneBetweenSearchAndRequest_shouldSayToTryAgain() throws IOException {
        // Another machine replaced the file, or it was deleted by hand, between the search and the download
        GoogleJsonResponseException answer = driveAnswer(404, """
                {"error": {"code": 404, "message": "File not found: 1AbC-x_9.",
                  "errors": [{"message": "File not found: 1AbC-x_9.", "domain": "global", "reason": "notFound",
                    "location": "fileId", "locationType": "parameter"}]}}""");

        SyncException e = DriveErrors.requestFailure(answer, ACTION);

        assertNotLoginProblem(e);
        assertEquals(FAILED + " because the file was removed from Google Drive in the meantime. Try again",
                e.getMessage());
    }

    @Test
    void requestFailure_driveOutage_shouldSayToTryLater() throws IOException {
        GoogleJsonResponseException answer = driveAnswer(503, """
                {"error": {"code": 503, "message": "The service is currently unavailable.",
                  "errors": [{"message": "The service is currently unavailable.", "domain": "global",
                    "reason": "backendError"}]}}""");

        SyncException e = DriveErrors.requestFailure(answer, ACTION);

        assertNotLoginProblem(e);
        assertEquals(FAILED + ", Google Drive is having problems. Try again later", e.getMessage());
    }

    @Test
    void requestFailure_htmlErrorPageFromGooglesFrontEnd_shouldStillUseTheStatus() throws IOException {
        // A 502 from Google's front end comes back as an HTML page, so there is no reason to read
        GoogleJsonResponseException answer = driveAnswer(502, "text/html; charset=UTF-8",
                "<!DOCTYPE html><html lang=en><title>Error 502 (Server Error)!!1</title><p>That's an error.</html>");

        SyncException e = DriveErrors.requestFailure(answer, ACTION);

        assertNotLoginProblem(e);
        assertEquals(FAILED + ", Google Drive is having problems. Try again later", e.getMessage());
    }

    @Test
    void requestFailure_otherRefusal_shouldNameTheStatus() throws IOException {
        // Drive refuses a file the app can't write, such as one shared with the user rather than created by dotfiles
        GoogleJsonResponseException answer = driveAnswer(403, """
                {"error": {"code": 403, "message": "The user does not have sufficient permissions for this file.",
                  "errors": [{"message": "The user does not have sufficient permissions for this file.",
                    "domain": "global", "reason": "insufficientFilePermissions"}]}}""");

        SyncException e = DriveErrors.requestFailure(answer, ACTION);

        assertNotLoginProblem(e);
        assertEquals(FAILED + ", Google Drive refused the request (403)", e.getMessage());
    }

    @Test
    void requestFailure_offline_shouldSaySo() {
        for (IOException offline : new IOException[]{
                new UnknownHostException("www.googleapis.com"), new ConnectException("Connection refused")}) {

            SyncException e = DriveErrors.requestFailure(offline, ACTION);

            assertNotLoginProblem(e);
            assertEquals(FAILED + " because you are offline. Try again once you are connected", e.getMessage());
            assertSame(offline, e.getCause());
        }
    }

    @Test
    void requestFailure_timeout_shouldBlameTheNetwork() {
        SyncException e = DriveErrors.requestFailure(new SocketTimeoutException("Read timed out"), ACTION);

        assertNotLoginProblem(e);
        assertEquals(FAILED + ", you are on a slow network. Try again later", e.getMessage());
    }

    @Test
    void requestFailure_anythingElse_shouldKeepTheCauseForTheLog() {
        IOException failure = new IOException("Connection reset");

        SyncException e = DriveErrors.requestFailure(failure, ACTION);

        assertNotLoginProblem(e);
        assertEquals(FAILED, e.getMessage());
        assertSame(failure, e.getCause());
    }
}
