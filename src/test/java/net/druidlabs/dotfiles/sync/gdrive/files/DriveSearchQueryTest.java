package net.druidlabs.dotfiles.sync.gdrive.files;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class DriveSearchQueryTest {

    private final String fullFolderSearchQuery
            = "name = 'dotfiles' and mimeType = 'application/vnd.google-apps.folder' and 'root' in parents and trashed = false";

    @Test
    void andBuilders_buildQueryString() {
        DriveSearchQuery searchQuery = new DriveSearchQuery.Builder("name = 'dotfiles'")
                .and("mimeType = 'application/vnd.google-apps.folder'")
                .and("'root' in parents")
                .and("trashed = false")
                .build();

        assertEquals(fullFolderSearchQuery, searchQuery.getQueryString());
    }

    @Test
    void andTemplateBuilders_buildQueryString() {
        DriveSearchQuery searchQuery = new DriveSearchQuery.Builder("name = '{}'", "dotfiles")
                .and("mimeType = '{}'", "application/vnd.google-apps.folder")
                .and("'{}' in parents", "root")
                .and("trashed = {}", false)
                .build();

        assertEquals(fullFolderSearchQuery, searchQuery.getQueryString());
    }
}
