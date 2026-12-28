package net.druidlabs.dotfiles.sync.state;

import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Unmodifiable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import net.druidlabs.dotfiles.Dotfile;

/**
 * Which dotfiles differ between this machine and the remote copy, by key, so a conflict prompt can show what choosing
 * one side would lose. It reads nothing and knows nothing about providers.
 * <p>
 * Two dotfiles with the same key differ when their contents, folder, filename or template flag do. These are the
 * fields that, with the key, make up the canonical form the hashes are taken from, so the differences are empty
 * exactly when both sides hash the same, and a prompt can never show no differences for a conflict. The folder is
 * compared in its short form ({@code ~/} for the home folder, always {@code /}), which is the form the hash is taken
 * from, and the flag counts even though the canonical form only holds it when it's set, since a missing flag is
 * {@code false}.
 * <p>
 * The only way to get one is {@link #of(Set, Set)}, so every instance comes from a real comparison: each list is
 * sorted by key and unmodifiable, and no key is in more than one.
 */
public final class SyncDifferences {

    private final @Unmodifiable List<String> onlyLocal;

    private final @Unmodifiable List<String> onlyRemote;

    private final @Unmodifiable List<String> changed;

    private SyncDifferences(@NotNull @Unmodifiable List<String> onlyLocal,
                            @NotNull @Unmodifiable List<String> onlyRemote,
                            @NotNull @Unmodifiable List<String> changed) {
        this.onlyLocal = onlyLocal;
        this.onlyRemote = onlyRemote;
        this.changed = changed;
    }

    /**
     * Compares this machine's dotfiles with the remote copy's, matching them by key. It takes sets because a set holds
     * one dotfile per key ({@link Dotfile#equals(Object)} is on the key alone), and both
     * {@code Worker.getLoadedDotfilesSet()} and {@code JsonHandler.deserialiseToSet()} give one.
     *
     * @param localDotfiles  the dotfiles on this machine.
     * @param remoteDotfiles the dotfiles in the remote copy.
     * @return the keys only on each side and the keys whose dotfiles differ, each sorted.
     * @throws IllegalArgumentException if either set is {@code null}.
     */
    @Contract("_, _ -> new")
    public static @NotNull SyncDifferences of(@NotNull Set<Dotfile> localDotfiles,
                                              @NotNull Set<Dotfile> remoteDotfiles) {
        //noinspection ConstantValue
        if (localDotfiles == null || remoteDotfiles == null) {
            throw new IllegalArgumentException("Both sides' dotfiles are needed to compare them");
        }

        Map<String, Dotfile> remoteByKey = remoteDotfiles.stream()
                .collect(Collectors.toMap(Dotfile::getKey, Function.identity()));

        List<String> onlyLocal = new ArrayList<>();
        List<String> changed = new ArrayList<>();

        for (Dotfile localDotfile : localDotfiles) {
            Dotfile remoteDotfile = remoteByKey.remove(localDotfile.getKey());

            if (remoteDotfile == null) {
                onlyLocal.add(localDotfile.getKey());

            } else if (!isSameFile(localDotfile, remoteDotfile)) {
                changed.add(localDotfile.getKey());
            }
        }

        return new SyncDifferences(sorted(onlyLocal), sorted(remoteByKey.keySet()), sorted(changed));
    }

    /**
     * Gets the keys of the dotfiles only on this machine.
     *
     * @return the keys, sorted and unmodifiable.
     */
    @Contract(pure = true)
    public @NotNull @Unmodifiable List<String> getOnlyLocal() {
        return onlyLocal;
    }

    /**
     * Gets the keys of the dotfiles only on the remote copy.
     *
     * @return the keys, sorted and unmodifiable.
     */
    @Contract(pure = true)
    public @NotNull @Unmodifiable List<String> getOnlyRemote() {
        return onlyRemote;
    }

    /**
     * Gets the keys on both sides whose dotfiles differ in contents, folder, filename or template flag.
     *
     * @return the keys, sorted and unmodifiable.
     */
    @Contract(pure = true)
    public @NotNull @Unmodifiable List<String> getChanged() {
        return changed;
    }

    /**
     * Tells whether the two sides hold the same dotfiles.
     *
     * @return {@code true} if no key is only on one side and none has changed.
     */
    @Contract(pure = true)
    public boolean isEmpty() {
        return onlyLocal.isEmpty() && onlyRemote.isEmpty() && changed.isEmpty();
    }

    /**
     * Tells whether two dotfiles with the same key hold the same file in the same place, as a template on both sides
     * or on neither.
     *
     * @param local  this machine's dotfile.
     * @param remote the remote copy's dotfile with the same key.
     * @return {@code true} if the contents, folder, filename and template flag are all the same.
     */
    private static boolean isSameFile(@NotNull Dotfile local, @NotNull Dotfile remote) {
        return local.getFileContents().equals(remote.getFileContents())
                && local.getShortFilePath().equals(remote.getShortFilePath())
                && local.getFilename().equals(remote.getFilename())
                && local.isTemplate() == remote.isTemplate();
    }

    /**
     * Sorts keys alphabetically.
     *
     * @param keys the keys to sort.
     * @return the keys sorted, as an unmodifiable list.
     */
    private static @NotNull @Unmodifiable List<String> sorted(@NotNull Collection<String> keys) {
        return keys.stream()
                .sorted()
                .toList();
    }
}
