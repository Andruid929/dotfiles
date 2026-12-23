package net.druidlabs.dotfiles.sync.gdrive.files;

import static io.github.andruid929.leutils.stringutil.StringFormatter.interpolate;

/**
 * A search query for Drive's {@code files.list}, the {@code q} parameter, built from terms joined with
 * {@code and}, such as {@code name = 'dotfiles' and trashed = false}.
 * <p>
 * Values go into the query exactly as given. A value holding a {@code '} or a {@code \} has to be escaped with a
 * {@code \} first, or the query breaks or matches something else. Every value used so far is a constant or an ID
 * from Drive, which hold neither.
 */
public final class DriveSearchQuery {

    private final String fullQuery;

    private DriveSearchQuery(String fullQuery) {
        this.fullQuery = fullQuery;
    }

    /**
     * @return the query, ready for {@code setQ()}.
     */
    public String getQueryString() {
        return fullQuery;
    }

    /**
     * Builds a query one term at a time. Templates fill each {@code {}} with the next argument, in order.
     * <p>
     * There is only {@code and}, since every query needs only that. Mixing in {@code or} would need parentheses to
     * group the way the calls read, which joining strings can't express.
     */
    public static class Builder {

        private final StringBuilder sb;

        /**
         * @param firstQ the first term, such as {@code name = 'dotfiles'}.
         */
        public Builder(String firstQ) {
            sb = new StringBuilder(firstQ);
        }

        /**
         * @param firstQTemplate the first term, with a {@code {}} for each argument, such as {@code name = '{}'}.
         * @param args           the values for the placeholders, in order.
         */
        public Builder(String firstQTemplate, Object... args) {
            String firstQ = interpolate(firstQTemplate, args);

            sb = new StringBuilder(firstQ);
        }

        /**
         * @param q a term both it and the terms before it must match, such as {@code trashed = false}.
         * @return this builder.
         */
        public Builder and(String q) {
            sb.append(" and ").append(q);

            return this;
        }

        /**
         * @param qTemplate a term both it and the terms before it must match, with a {@code {}} for each argument,
         *                  such as {@code '{}' in parents}.
         * @param args      the values for the placeholders, in order.
         * @return this builder.
         */
        public Builder and(String qTemplate, Object... args) {
            String q = interpolate(qTemplate, args);

            return and(q);
        }

        /**
         * @return the query built so far.
         */
        public DriveSearchQuery build() {
            return new DriveSearchQuery(sb.toString());
        }
    }
}
