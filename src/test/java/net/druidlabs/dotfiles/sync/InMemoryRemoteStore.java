package net.druidlabs.dotfiles.sync;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import net.druidlabs.dotfiles.sync.exceptions.SyncException;
import net.druidlabs.dotfiles.sync.gdrive.files.DriveFileUtil;

/**
 * A {@link RemoteStore} that keeps the remote save file in memory, for testing the code that syncs through a store
 * without a provider or a network. It behaves like the real one where the sync code can tell: an upload changes what
 * the next fetch returns, a failed request changes nothing, and tags are the MD5 of the content in lower-case hex, as
 * Google Drive gives them, so a tag passed by mistake where a hash belongs is refused the same way.
 * <p>
 * Only {@link #fetch()}, {@link #upload(String)}, {@link #trash()} and {@link #getSyncProvider()} work. Everything
 * about credentials throws {@link UnsupportedOperationException}, since syncing must never call it, and a call is then
 * a test failure.
 * A store that isn't logged in is a {@code fetch()} or {@code upload()} failing with a
 * {@link net.druidlabs.dotfiles.sync.exceptions.SyncAuthenticationException}, set with {@link #failFetchWith},
 * {@link #failUploadWith} or {@link #failTrashWith}.
 */
public final class InMemoryRemoteStore implements RemoteStore {

    private @Nullable String content;

    private @Nullable String tag;

    private final List<String> uploads = new ArrayList<>();

    private final List<String> trashed = new ArrayList<>();

    private int fetchCount;

    private @Nullable SyncException fetchFailure;

    private @Nullable SyncException uploadFailure;

    private @Nullable SyncException trashFailure;

    /**
     * Creates a store with no remote save file, as on a new remote, or after the file or its folder was binned.
     */
    public InMemoryRemoteStore() {
    }

    /**
     * Replaces the remote save file as something other than this machine would, such as another machine's push or an
     * edit on a phone. It isn't counted as an upload.
     *
     * @param content the new contents, which don't have to be valid JSON, or {@code null} to delete the remote file.
     */
    public void setRemote(@Nullable String content) {
        this.content = content;
        this.tag = (content == null) ? null : tagFor(content);
    }

    /**
     * Makes every {@link #fetch()} throw until it's cleared, without changing anything.
     *
     * @param failure the exception to throw, or {@code null} to make fetching work again.
     */
    public void failFetchWith(@Nullable SyncException failure) {
        this.fetchFailure = failure;
    }

    /**
     * Makes every {@link #upload(String)} throw until it's cleared, without storing or recording anything.
     *
     * @param failure the exception to throw, or {@code null} to make uploading work again.
     */
    public void failUploadWith(@Nullable SyncException failure) {
        this.uploadFailure = failure;
    }

    /**
     * Makes every {@link #trash()} throw until it's cleared, without changing anything.
     *
     * @param failure the exception to throw, or {@code null} to make moving to the bin work again.
     */
    public void failTrashWith(@Nullable SyncException failure) {
        this.trashFailure = failure;
    }

    /**
     * @return the remote save file's contents, or {@code null} if there is none.
     */
    public @Nullable String getContent() {
        return content;
    }

    /**
     * @return the remote save file's tag, or {@code null} if there is none.
     */
    public @Nullable String getTag() {
        return tag;
    }

    /**
     * @return every content uploaded successfully, oldest first. Failed uploads and {@link #setRemote} aren't in it.
     */
    public @NotNull @Unmodifiable List<String> getUploads() {
        return List.copyOf(uploads);
    }

    /**
     * @return the contents of every save file moved to the bin, oldest first. Failed calls and
     * {@link #setRemote setRemote(null)} aren't in it.
     */
    public @NotNull @Unmodifiable List<String> getTrashed() {
        return List.copyOf(trashed);
    }

    /**
     * @return how many times {@link #fetch()} was called, including calls that failed.
     */
    public int getFetchCount() {
        return fetchCount;
    }

    /**
     * Gets the tag the store gives some contents: the MD5 of their UTF-8 bytes, in lower-case hex.
     *
     * @param content the contents.
     * @return their tag.
     */
    public static @NotNull String tagFor(@NotNull String content) {
        return DriveFileUtil.md5Hex(content.getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public @NotNull SyncProvider getSyncProvider() {
        return SyncProvider.GOOGLE_DRIVE;
    }

    @Override
    public @NotNull Optional<FetchResult> fetch() throws SyncException {
        fetchCount++;

        if (fetchFailure != null) {
            throw fetchFailure;
        }

        return (content == null) ? Optional.empty() : Optional.of(new FetchResult(tag, content));
    }

    @Override
    public @NotNull String upload(@NotNull String content) throws SyncException {
        if (uploadFailure != null) {
            throw uploadFailure;
        }

        setRemote(content);
        uploads.add(content);

        return tag;
    }

    @Override
    public void trash() throws SyncException {
        if (trashFailure != null) {
            throw trashFailure;
        }

        if (content == null) {
            throw new SyncException("Failed to move the save file to the bin, there is none");
        }

        trashed.add(content);
        setRemote(null);
    }

    @Override
    public void validateCredentials() {
        throw new UnsupportedOperationException("Syncing must not check the client credentials");
    }

    @Override
    public @NotNull CredentialImportResult importCredentials(@NotNull Path source, boolean replace) {
        throw new UnsupportedOperationException("Syncing must not import client credentials");
    }

    @Override
    public @NotNull List<String> drainUnloggedErrors() {
        throw new UnsupportedOperationException("Syncing must not drain the store's unlogged errors");
    }

    @Override
    public void login() {
        throw new UnsupportedOperationException("Syncing must not log in");
    }

    @Override
    public @NotNull LogoutResult logout() {
        throw new UnsupportedOperationException("Syncing must not log out");
    }

    @Override
    public boolean isLoggedIn() {
        throw new UnsupportedOperationException("Syncing must not check the login; fetch() and upload() fail instead");
    }

    @Override
    public void discardLocalCredential() {
        throw new UnsupportedOperationException("Syncing must not discard the login");
    }
}
