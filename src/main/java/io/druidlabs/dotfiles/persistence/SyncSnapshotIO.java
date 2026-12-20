package io.druidlabs.dotfiles.persistence;

import com.fasterxml.jackson.core.JsonProcessingException;

import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Optional;

import io.druidlabs.dotfiles.exceptions.NullDocumentException;
import io.druidlabs.dotfiles.io.IOTasks;
import io.druidlabs.dotfiles.sync.state.SyncSnapshot;
import io.druidlabs.dotfiles.transformer.JsonHandler;

public final class SyncSnapshotIO {

    public SyncSnapshotIO() {
    }

    /**
     * Reads the sync snapshot, as stored: one from another provider is returned too, and the caller decides it doesn't
     * count.
     *
     * @param path the {@code .sync} file.
     * @return the snapshot, or empty if there's no file, which means nothing has been synced yet.
     * @throws JsonProcessingException if the file is damaged: cut off, not a snapshot, missing or invalid values, or
     *                                 only {@code null} ({@link NullDocumentException}).
     * @throws IOException             if the file exists but can't be read, such as a folder in its place.
     */
    public @NotNull Optional<SyncSnapshot> readSnapshot(@NotNull Path path) throws IOException {
        String jsonString;

        try {
            jsonString = Files.readString(path);

        } catch (NoSuchFileException e) {
            return Optional.empty();
        }

        SyncSnapshot snapshot = JsonHandler.getMapper().readValue(jsonString, SyncSnapshot.class);

        //Jackson reads a document of only null as null, not as a failure, so it counts as damaged like any other
        if (snapshot == null) {
            throw new NullDocumentException("a sync record");
        }

        return Optional.of(snapshot);
    }

    public void saveSnapshot(@NotNull Path outputPath, @NotNull SyncSnapshot snapshot) throws IOException {
        String jsonString = JsonHandler.getMapper().writeValueAsString(snapshot);

        IOTasks.atomicSave(outputPath, jsonString);
    }
}
