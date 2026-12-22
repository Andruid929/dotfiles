package net.druidlabs.dotfiles.persistence;

import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Path;
import java.util.Set;

import net.druidlabs.dotfiles.Dotfile;

/**
 * Loads and saves the full set of dotfiles to and from local storage.
 */
public interface Persistence {

    /**
     * Loads all previously saved dotfiles.
     *
     * @return the saved dotfiles, or an empty set if there is nothing saved yet.
     * @throws IOException if the save file could not be read or parsed.
     */
    Set<Dotfile> load() throws IOException;

    /**
     * Saves the given dotfiles, replacing whatever was previously saved.
     *
     * @param setOfDotfiles the dotfiles to save.
     * @throws IOException if the save file could not be written, including an
     *                     {@link java.nio.file.AccessDeniedException} when it exists but is read-only, which is refused
     *                     before anything is written and which {@code Worker} reports with the fix.
     */
    void save(Set<Dotfile> setOfDotfiles) throws IOException;

    /**
     * Copies the save file as it is, whatever it holds, to a new file beside it named after it with the suffix, keeping
     * its permissions, such as before replacing a save file that won't load. A symlinked save file is copied from the
     * file it points to, so the copy holds the contents rather than the link.
     *
     * @param suffix added to the save file's name, such as {@code .broken-20261218-101500}.
     * @return the copy.
     * @throws FileAlreadyExistsException if a file of that name exists, which is never replaced.
     * @throws IOException                if the copy can't be made.
     */
    @NotNull Path copyAside(@NotNull String suffix) throws IOException;

}
