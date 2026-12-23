package net.druidlabs.dotfiles.sync;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import net.druidlabs.dotfiles.sync.exceptions.SyncAuthenticationException;
import net.druidlabs.dotfiles.sync.exceptions.SyncException;

/**
 * Checks the fake the sync tests run against, so they can't pass because the fake is wrong.
 */
class InMemoryRemoteStoreTest {

    private static final String SAVE_FILE = "[{\"key\":\"vimrc\",\"fileContents\":\"set number\","
            + "\"filePath\":\"~\",\"filename\":\".vimrc\"}]";

    private final InMemoryRemoteStore store = new InMemoryRemoteStore();

    @Test
    void fetch_withNoRemoteFile_shouldBeEmpty() throws SyncException {
        assertTrue(store.fetch().isEmpty());
        assertNull(store.getContent());
        assertNull(store.getTag());
    }

    @Test
    void upload_thenFetch_shouldReturnWhatWasUploadedWithItsTag() throws SyncException {
        String tag = store.upload(SAVE_FILE);

        FetchResult fetched = store.fetch().orElseThrow();

        assertEquals(SAVE_FILE, fetched.content());
        assertEquals(tag, fetched.tag());
        assertEquals(List.of(SAVE_FILE), store.getUploads());
    }

    @Test
    void upload_shouldReturnTheMd5OfTheContentLikeDrive() throws SyncException {
        //MD5 of the UTF-8 bytes of "café", as Drive's md5Checksum gives it
        assertEquals("07117fe4a1ebd544965dc19573183da2", store.upload("café"));
    }

    @Test
    void setRemote_shouldChangeTheRemoteWithoutCountingAsAnUpload() throws SyncException {
        store.upload(SAVE_FILE);

        //Edited on a phone, which left it broken
        store.setRemote("[{\"key\":\"vimrc\"");

        assertEquals("[{\"key\":\"vimrc\"", store.fetch().orElseThrow().content());
        assertEquals(InMemoryRemoteStore.tagFor("[{\"key\":\"vimrc\""), store.getTag());
        assertEquals(List.of(SAVE_FILE), store.getUploads());
    }

    @Test
    void setRemote_withNull_shouldRemoveTheRemoteFile() throws SyncException {
        store.upload(SAVE_FILE);

        store.setRemote(null);

        assertTrue(store.fetch().isEmpty());
        assertNull(store.getTag());
    }

    @Test
    void failedUpload_shouldLeaveEverythingAsItWas() throws SyncException {
        store.setRemote(SAVE_FILE);
        String tagBefore = store.getTag();

        SyncException offline = new SyncException("Failed to upload dotfiles because you are offline");
        store.failUploadWith(offline);

        assertSame(offline, assertThrows(SyncException.class, () -> store.upload("[]")));
        assertEquals(SAVE_FILE, store.getContent());
        assertEquals(tagBefore, store.getTag());
        assertEquals(List.of(), store.getUploads());

        store.failUploadWith(null);

        assertEquals(InMemoryRemoteStore.tagFor("[]"), store.upload("[]"));
    }

    @Test
    void failedFetch_shouldThrowUntilCleared() throws SyncException {
        store.setRemote(SAVE_FILE);

        SyncAuthenticationException loggedOut = new SyncAuthenticationException("Your login has expired");
        store.failFetchWith(loggedOut);

        assertSame(loggedOut, assertThrows(SyncException.class, store::fetch));
        assertSame(loggedOut, assertThrows(SyncException.class, store::fetch));

        store.failFetchWith(null);

        assertEquals(SAVE_FILE, store.fetch().orElseThrow().content());
        assertEquals(3, store.getFetchCount());
    }

    @Test
    void trash_shouldRemoveTheRemoteFileAndRecordIt() throws SyncException {
        store.upload(SAVE_FILE);

        store.trash();

        assertTrue(store.fetch().isEmpty());
        assertNull(store.getTag());
        assertEquals(List.of(SAVE_FILE), store.getTrashed());
    }

    @Test
    void trash_withNoRemoteFile_shouldThrow() {
        //Like Drive, where there's no file to move to the bin
        assertThrows(SyncException.class, store::trash);
        assertEquals(List.of(), store.getTrashed());
    }

    @Test
    void failedTrash_shouldLeaveEverythingAsItWas() throws SyncException {
        store.setRemote(SAVE_FILE);
        String tagBefore = store.getTag();

        SyncException offline = new SyncException("Failed to move the save file to the bin because you are offline");
        store.failTrashWith(offline);

        assertSame(offline, assertThrows(SyncException.class, store::trash));
        assertEquals(SAVE_FILE, store.getContent());
        assertEquals(tagBefore, store.getTag());
        assertEquals(List.of(), store.getTrashed());

        store.failTrashWith(null);
        store.trash();

        assertNull(store.getContent());
    }

    @Test
    void getUploads_shouldBeUnmodifiable() throws SyncException {
        store.upload(SAVE_FILE);

        assertThrows(UnsupportedOperationException.class, () -> store.getUploads().clear());
    }

    @Test
    void credentialMethods_shouldNeverBeCalledBySyncing() {
        assertThrows(UnsupportedOperationException.class, store::login);
        assertThrows(UnsupportedOperationException.class, store::logout);
        assertThrows(UnsupportedOperationException.class, store::isLoggedIn);
        assertThrows(UnsupportedOperationException.class, store::validateCredentials);
        assertThrows(UnsupportedOperationException.class, store::drainUnloggedErrors);
        assertThrows(UnsupportedOperationException.class, store::discardLocalCredential);
        assertThrows(UnsupportedOperationException.class,
                () -> store.importCredentials(Path.of("client_secret.json"), false));
    }
}
