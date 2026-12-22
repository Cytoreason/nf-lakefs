package nextflow.lakefs

import groovy.transform.CompileStatic

import java.util.regex.Pattern

/**
 * Entries of the linking whitelist: the storage a lakeFS object may be linked from, besides the repository's own
 * bucket. An entry is
 * <ul>
 *   <li>{@code scheme://bucket} - exactly that bucket (a path after the bucket is ignored)</li>
 *   <li>{@code scheme://pattern} - a bucket name glob, {@code *} for any characters and {@code ?} for one, e.g.
 *       {@code gs://*-public-*}; {@code s3://*} is any bucket of that scheme</li>
 *   <li>{@code *} - any storage</li>
 * </ul>
 * Everything else is literal. <b>Deprecated:</b> use the lakeFS permission {@code fs:ImportFromStorage} on
 * {@code arn:lakefs:fs:::namespace/<address>} to say what may be linked. This only says what may be linked; the backend of the repository still has to be the
 * same as the one of the source (a {@code gs://} object cannot be linked from a {@code s3://} repository).
 */
@CompileStatic
class LinkingWhitelist {

    /** Logged when the configured whitelist names buckets. */
    static final String DEPRECATION = "allowedSchemaBucketsForLinking is deprecated: restrict the storage a repository may link from with the " +
            "lakeFS permission fs:ImportFromStorage on arn:lakefs:fs:::namespace/<address> for the key, and set " +
            "allowedSchemaBucketsForLinking = ['*'] so that lakeFS decides"

    static boolean matches(String entry, URI source) {
        final String pattern = normalize(entry)
        if (!pattern || source?.scheme == null)
            return false
        final String target = source.scheme.toLowerCase() + '://' + (source.authority ?: '')
        return globToRegex(pattern).matcher(target).matches()
    }

    static boolean matchesAny(Collection<String> entries, URI source) {
        return entries.any { String entry -> matches(entry, source) }
    }

    static boolean allowsEverything(Collection<String> entries) {
        return entries.any { String entry -> entry?.trim() == '*' }
    }

    /** {@code scheme://bucket/path} -> {@code scheme://bucket}, the scheme lower case; {@code *} stays. */
    private static String normalize(String entry) {
        final String e = entry?.trim()
        if (!e)
            return null
        if (e == '*')
            return e
        final int sep = e.indexOf('://')
        if (sep < 0)
            return e
        final int slash = e.indexOf('/', sep + 3)
        final String head = slash < 0 ? e : e.substring(0, slash)
        return e.substring(0, sep).toLowerCase() + head.substring(sep)
    }

    private static Pattern globToRegex(String glob) {
        final StringBuilder regex = new StringBuilder()
        glob.each { String c ->
            switch (c) {
                case '*': regex.append('.*'); break
                case '?': regex.append('.'); break
                default: regex.append(Pattern.quote(c))
            }
        }
        return Pattern.compile(regex.toString())
    }
}
