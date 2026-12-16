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
    // the branch the pipeline named, and at the end that branch is merged into the named one or discarded, and
    // deleted. The run branch belongs to one run only: its name carries a random run id, because several runs may
    // share a session id (`-resume <id>` for a shared cache), and it is never looked up or reused by a later run.
    // Paths keep the named branch (their URI, equality and hash do not change, which Nextflow's resume relies on);
    // only the lakeFS calls go to the run branch, through {@link #apiRef()}.

    static final int MERGE_ATTEMPTS = 5
    /** Wait before a merge is tried again, multiplied by the attempt number. */
    long mergeRetryDelayMillis = 2000

    private volatile String runBranch

    /**
     * How the run branch of a work directory is merged. Runs that share a session id give a task the same work
     * directory, so two of them that run the same task write the same paths with different content (logs,
     * timestamps). Either copy is a valid run of the task: the one already on the named branch is kept, and the
     * rest of the run is still merged.
     */
    static final String WORK_DIR_MERGE_STRATEGY = 'dest-wins'

    /** The lakeFS merge strategy for the run branch, or null for a plain merge (a conflict fails it). */
    volatile String mergeStrategy

    static String runBranchName(String sessionId, String ref, String runId) {
        return "nf-${sessionId}-${ref}-${runId}".toString()
    }

    /** A new run id: 8 random lowercase hex characters. */
    static String newRunId() {
        return UUID.randomUUID().toString().replace('-', '').substring(0, 8)
    }

    /** The branch (or ref) the lakeFS calls of this file system go to. */
    String apiRef() {
        return runBranch ?: ref
    }

    boolean hasRunBranch() {
        return runBranch != null
    }

    /**
     * Work on a run branch of this run from now on, created from the named branch. It is never an existing branch:
     * a name that is taken (lakeFS answers 409) is an error, and the lakeFS calls stay on the named branch.
     */
    synchronized void beginRunBranch(String sessionId, String runId) {
        if (runBranch != null)
            return
        final String name = runBranchName(sessionId, ref, runId)
        provider.lakeFSClient.createHiddenBranch(repository, name, ref)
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
            try {
                client.commit(repository, name, message)
            }
            catch (ApiException e) {
                // nothing written since the last commit (a run without output): there may still be commits to merge
                if (!isNoChanges(e))
                    throw e
            }
            final String reference = mergeRunBranch(name, message)
            client.deleteBranch(repository, name)
            removeVisibleCopy(name)
            runBranch = null
            return reference
        }
        catch (Exception e) {
            // the run branch is the only copy of the work of the run: make it easy to find
            final String visible = exposeRunBranch(name)
            if (visible && e instanceof IOException)
                throw new IOException(e.message + " It is also available, visible in the list of branches, as '$visible'.".toString(), e.cause ?: e)
            throw e
        }
    }

    /**
     * For a run that failed: delete its run branch without committing or merging it. Nothing resumes on it later.
     * When it cannot be deleted it is kept, with a warning.
     *
     * @return true when the run branch was deleted
     */
    synchronized boolean discardRunBranch() {
        final String name = runBranch
        if (name == null)
            return false
        try {
            provider.lakeFSClient.deleteBranch(repository, name)
            log.info("Deleted the run branch '$name' of repository '$repository': the run failed")
            runBranch = null
            return true
        }
        catch (Exception e) {
            log.warn("Could not delete the run branch '$name' of repository '$repository': ${e.message}")
            return false
        }
    }

    static String visibleBranchName(String runBranch) {
        return runBranch + '-failed'
    }

    /**
     * The run branch is hidden, and lakeFS cannot change that on an existing branch, so a visible branch is
     * created at the same commit. The hidden branch stays, for a person to inspect or merge.
     *
     * @return the name of the visible branch, or null when it could not be created
     */
    private String exposeRunBranch(String name) {
        final client = provider.lakeFSClient
        final String visible = visibleBranchName(name)
        try {
            if (client.branchExists(repository, visible)) {
                log.warn("The branch '$visible' of repository '$repository' exists already (an earlier failure of this run) and is not updated; the work of the run is on '$name'")
                return visible
            }
            client.createBranch(repository, visible, name)
            log.warn("The run branch '$name' could not be merged into '$ref'; its work is also on the branch '$visible' of repository '$repository'")
            return visible
        }
        catch (Exception e) {
            log.warn("Could not create the visible branch '$visible' of repository '$repository' for the run branch '$name': ${e.message}")
            return null
        }
    }

    /** A run that was merged after an earlier failure no longer needs the visible branch of that failure. */
    private void removeVisibleCopy(String name) {
        final client = provider.lakeFSClient
        final String visible = visibleBranchName(name)
        try {
            if (client.branchExists(repository, visible))
                client.deleteBranch(repository, visible)
        }
        catch (Exception e) {
            log.warn("Could not delete the branch '$visible' of repository '$repository': ${e.message}")
        }
    }

    private String mergeRunBranch(String name, String message) throws IOException {
        final client = provider.lakeFSClient
        ApiException last = null
        for (int attempt = 1; attempt <= MERGE_ATTEMPTS; attempt++) {
            try {
                return mergeStrategy ? client.merge(repository, name, ref, message, mergeStrategy) : client.merge(repository, name, ref, message)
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