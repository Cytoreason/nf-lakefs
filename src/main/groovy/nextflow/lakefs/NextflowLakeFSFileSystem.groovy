package nextflow.lakefs

import io.lakefs.clients.sdk.ApiException
import org.slf4j.Logger
import org.slf4j.LoggerFactory


import groovy.transform.CompileStatic
import nextflow.file.FileHelper

import java.nio.file.FileStore
import java.nio.file.FileSystem
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.PathMatcher
import java.nio.file.WatchService
import java.nio.file.attribute.UserPrincipalLookupService

/**
 * LakeFS file system implementation
 */
@CompileStatic
class NextflowLakeFSFileSystem extends FileSystem {
    private static final Logger log = LoggerFactory.getLogger(NextflowLakeFSFileSystem)

    private final NextflowLakeFSFileSystemProvider provider
    private final URI uri
    final String repository
    final String ref
    private final NextflowLakeFSPath rootDirectory

    NextflowLakeFSFileSystem(NextflowLakeFSFileSystemProvider provider, URI uri, String repository, String ref) {
        this.provider = provider
        this.uri = uri
        this.repository = repository
        this.rootDirectory = new NextflowLakeFSPath(this, "")
        this.ref = ref
    }

    // ---- the private branch of a run (lakefs.autoCommit) ----
    //
    // Several runs that share a branch and commit it interfere: a commit takes everything on the branch (the
    // half-written work of the other runs too), concurrent commits collide, and lakeFS refuses to merge into a
    // branch that has uncommitted changes. So a run that commits works on a hidden branch of its own, created from
    // the branch the pipeline named, and at the end that branch is committed, merged into the named one and
    // deleted. Paths keep the named branch (their URI, equality and hash do not change, which Nextflow's resume
    // relies on); only the lakeFS calls go to the run branch, through {@link #apiRef()}.

    static final int MERGE_ATTEMPTS = 5
    /** Wait before a merge is tried again, multiplied by the attempt number. */
    long mergeRetryDelayMillis = 2000

    private volatile String runBranch

    static String runBranchName(String sessionId, String ref) {
        return "nf-${sessionId}-${ref}".toString()
    }

    /** The branch (or ref) the lakeFS calls of this file system go to. */
    String apiRef() {
        return runBranch ?: ref
    }

    boolean hasRunBranch() {
        return runBranch != null
    }

    /**
     * Work on the run branch of this session from now on. It is created from the named branch, or found when the
     * run is a resumed one (a failed run keeps its branch).
     */
    synchronized void beginRunBranch(String sessionId) {
        if (runBranch != null)
            return
        final String name = runBranchName(sessionId, ref)
        final client = provider.lakeFSClient
        if (!client.branchExists(repository, name)) {
            try {
                client.createHiddenBranch(repository, name, ref)
            }
            catch (ApiException e) {
                if (e.code != 409)   // created in the meantime
                    throw e
            }
        }
        else {
            log.info("Using the existing run branch '$name' of repository '$repository' (a resumed run)")
        }
        runBranch = name
    }

    /**
     * Commit the run branch, merge it into the named branch and delete it.
     *
     * @return the reference of the merge, or null when the run changed nothing
     * @throws IOException when the merge cannot be done; the run branch is kept, with the work of the run
     */
    synchronized String commitRunBranch(String message) throws IOException {
        final String name = runBranch
        if (name == null)
            throw new IllegalStateException("No run branch on lakefs://$repository/$ref")
        final client = provider.lakeFSClient
        try {
            client.commit(repository, name, message)
        }
        catch (ApiException e) {
            // nothing written since the last commit (a resumed run that was committed before, a run without
            // output): there may still be commits to merge
            if (!isNoChanges(e))
                throw e
        }
        final String reference = mergeRunBranch(name, message)
        client.deleteBranch(repository, name)
        runBranch = null
        return reference
    }

    private String mergeRunBranch(String name, String message) throws IOException {
        final client = provider.lakeFSClient
        ApiException last = null
        for (int attempt = 1; attempt <= MERGE_ATTEMPTS; attempt++) {
            try {
                return client.merge(repository, name, ref, message)
            }
            catch (ApiException e) {
                if (isNoChanges(e))
                    return null
                last = e
                log.warn("Merging the run branch '$name' into '$ref' of repository '$repository' failed (attempt $attempt of $MERGE_ATTEMPTS): HTTP ${e.code} ${e.responseBody ?: e.message}")
                if (attempt < MERGE_ATTEMPTS)
                    sleep(mergeRetryDelayMillis * attempt)
            }
        }
        throw new IOException("Cannot merge the run branch '$name' into '$ref' of repository '$repository': " +
                "HTTP ${last.code} ${last.responseBody ?: last.message}. The run branch is kept, with the work of the run.", last)
    }

    private static boolean isNoChanges(ApiException e) {
        return e.code == 400 && ((e.responseBody ?: '') + (e.message ?: '')).contains('no changes')
    }

    @Override
    NextflowLakeFSFileSystemProvider provider() {
        return provider
    }

    @Override
    void close() {
        // Nothing to close
    }

    @Override
    boolean isOpen() {
        return true
    }

    @Override
    boolean isReadOnly() {
        return false
    }

    @Override
    String getSeparator() {
        return "/"
    }

    @Override
    Iterable<Path> getRootDirectories() {
        return [rootDirectory] as Iterable<Path>
    }

    @Override
    Iterable<FileStore> getFileStores() {
        return []
    }

    @Override
    Set<String> supportedFileAttributeViews() {
        return ["basic"] as Set
    }

    @Override
    Path getPath(String first, String... more) {
        String path = first.startsWith("/") ? first.substring(1) : first
        if (more) {
            for (String segment : more) {
                if (segment) {
                    path += "/" + segment
                }
            }
        }

        if (!path) {
            return rootDirectory
        }

        return new NextflowLakeFSPath(this, path)
    }

    /**
     * Nextflow collects glob outputs by matching {@code folder.relativize(file)} against the glob. For a
     * folder whose object path has no trailing slash (every task work directory, as they are built with
     * resolve()), {@link NextflowLakeFSPath#relativize} returns a leading-slash path ("/disease=x/y.parquet"),
     * which a relative glob never matches. Match on the path without that leading slash.
     */
    @Override
    PathMatcher getPathMatcher(String syntaxAndPattern) {
        final PathMatcher delegate = FileHelper.getDefaultPathMatcher(syntaxAndPattern)
        return new PathMatcher() {
            @Override
            boolean matches(Path path) {
                final String text = path.toString()
                return delegate.matches(text.startsWith('/') ? Paths.get(text.replaceFirst(/^\/+/, '')) : path)
            }
        }
    }

    @Override
    UserPrincipalLookupService getUserPrincipalLookupService() {
        throw new UnsupportedOperationException("User principal lookup not supported")
    }

    @Override
    WatchService newWatchService() {
        throw new UnsupportedOperationException("Watch service not supported")
    }
}