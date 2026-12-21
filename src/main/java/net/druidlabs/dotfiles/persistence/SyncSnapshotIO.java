package net.druidlabs.dotfiles.persistence;

import com.fasterxml.jackson.core.JsonProcessingException;

import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Optional;

import net.druidlabs.dotfiles.exceptions.NullDocumentException;
import net.druidlabs.dotfiles.io.IOTasks;
import net.druidlabs.dotfiles.sync.state.SyncSnapshot;
import net.druidlabs.dotfiles.transformer.JsonHandler;

/**
 * Reads and writes the sync snapshot, {@code .sync} ({@link SyncSnapshot}): the provider, the hash of the dotfiles at
 * the last successful push or pull, and the undo record. It holds no state, so one instance can serve any path; the
 * operations take theirs so tests can use a {@code @TempDir}.
 */
public final class SyncSnapshotIO {

    /**
     * Creates a reader and writer for sync snapshots. It holds nothing, since every method takes the path.
     */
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

    /**
     * Saves the snapshot through {@link IOTasks#atomicSave(Path, String)}, so a crash mid-save leaves the old snapshot
     * or the new one, never part of each.
     *
     * @param outputPath the {@code .sync} file. Its folder must exist.
     * @param snapshot   the snapshot to save.
     * @throws IOException if it couldn't be serialised or saved, including when the file is read-only. The file on
     *                     disk is unchanged.
     */
    public void saveSnapshot(@NotNull Path outputPath, @NotNull SyncSnapshot snapshot) throws IOException {
        String jsonString = JsonHandler.getMapper().writeValueAsString(snapshot);

        IOTasks.atomicSave(outputPath, jsonString);
    }
}
