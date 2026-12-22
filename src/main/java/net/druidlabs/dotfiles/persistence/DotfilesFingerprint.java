package net.druidlabs.dotfiles.persistence;

import com.fasterxml.jackson.core.JsonProcessingException;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Set;

import net.druidlabs.dotfiles.Dotfile;
import net.druidlabs.dotfiles.transformer.HashHandler;

/**
 * What a set of dotfiles held when it was taken, to tell at the end of a run whether anything changed, so a run that
 * changed nothing never writes the save file. It's the {@link HashHandler} hash of the set, so it sees every change,
 * including one made in place on a dotfile in the set (as {@code update} does), but not the file's layout: a save file
 * formatted by hand, or in an older form, matches what loaded from it and is only rewritten once something changes.
 */
public final class DotfilesFingerprint {

    /**
     * The hash of the dotfiles when taken, or {@code null} if they couldn't be hashed, which never matches.
     */
    private final @Nullable String hash;

    /**
     * @param hash the hash of the dotfiles, or {@code null} if they couldn't be hashed.
     */
    private DotfilesFingerprint(@Nullable String hash) {
        this.hash = hash;
    }

    /**
     * Takes the fingerprint of the dotfiles as they are now.
     *
     * @param dotfiles the dotfiles, such as the ones just loaded.
     * @return the fingerprint.
     */
    @Contract("_ -> new")
    public static @NotNull DotfilesFingerprint of(@NotNull Set<Dotfile> dotfiles) {
        return new DotfilesFingerprint(hashOf(dotfiles));
    }

    /**
     * @param dotfiles the dotfiles as they are now.
     * @return whether they hold exactly what they held when the fingerprint was taken. {@code false} if either can't
     * be hashed, so saving is tried and reports the real problem.
     */
    public boolean matches(@NotNull Set<Dotfile> dotfiles) {
        return hash != null && hash.equals(hashOf(dotfiles));
    }

    /**
     * @param dotfiles the dotfiles to hash.
     * @return their {@link HashHandler} hash, or {@code null} if they couldn't be serialised.
     */
    private static @Nullable String hashOf(@NotNull Set<Dotfile> dotfiles) {
        try {
            return HashHandler.hashDotfiles(dotfiles);

        } catch (JsonProcessingException e) {
            return null;
        }
    }
}
