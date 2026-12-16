package nextflow.lakefs

import groovy.transform.CompileStatic
import io.lakefs.clients.sdk.ApiException
import nextflow.Session
import nextflow.trace.TraceObserverV2
import org.slf4j.Logger

import java.nio.file.Path
import org.slf4j.LoggerFactory

/**
 * Commits the branches backing the workflow's output directory (the `outputDir` config /
 * `-output-dir` CLI option) and work directory (`bucketDir` / `workDir`) once the workflow completes
 * successfully, using `params.lakefs_commit_message` as the commit message. During the run they are
 * written on a private branch of the run, merged at the end. When the workflow fails, a branch holding only the
 * work directory is still merged (its finished tasks serve a resumed run) and a branch holding the output
 * directory is discarded (no half-published output). Registered by {@link LakeFSObserverFactory} when `lakefs.autoCommit` is
 * enabled, so pipelines don't need to implement their own `workflow.onComplete` handler.
 *
 * @author rpohes@gmail.com
 */
@CompileStatic
class LakeFSObserver implements TraceObserverV2 {

    static final String COMMIT_MESSAGE_PARAM = 'lakefs_commit_message'
    /** Appended to the commit message of the work directory of a failed run. */
    static final String FAILED_RUN_SUFFIX = ' (failed run)'

    private static final Logger log = LoggerFactory.getLogger(LakeFSObserver)

    private Session session
    /** Identifies this run in the names of its run branches: several runs may share a session id. */
    String runId = NextflowLakeFSFileSystem.newRunId()
    /** `lakefs.autoCommit`: the branch of the output directory. */
    final boolean commitOutputDir
    /** `lakefs.autoCommitWorkDir`: the branch of the work directory (`bucketDir` / `workDir`). */
    final boolean commitWorkDir

    LakeFSObserver() {
        this(true, false)
    }

    LakeFSObserver(boolean commitOutputDir, boolean commitWorkDir) {
        this.commitOutputDir = commitOutputDir
        this.commitWorkDir = commitWorkDir
    }

    @Override
    void onFlowCreate(Session session) {
        this.session = session
        beginRunBranches()
    }

    /**
     * The run writes its output and work directories on branches of its own, so that runs sharing a branch (or a
     * session id) do not interfere (see {@link NextflowLakeFSFileSystem#beginRunBranch}); they are finished in
     * onFlowComplete().
     */
    private void beginRunBranches() {
        final String sessionId = session.getUniqueId()?.toString()
        if (!sessionId) {
            log.debug("No session id: lakeFS auto-commit commits the named branches directly")
            return
        }
        for (NextflowLakeFSPath dir : committedDirs()) {
            final fileSystem = (NextflowLakeFSFileSystem) dir.getFileSystem()
            try {
                fileSystem.beginRunBranch(sessionId, runId)
                if (!holdsOutput(dir))
                    fileSystem.mergeStrategy = NextflowLakeFSFileSystem.WORK_DIR_MERGE_STRATEGY
                log.info("lakeFS auto-commit: lakefs://${dir.repository()}/${dir.ref()} is written on the run branch '${fileSystem.apiRef()}' and merged when the workflow succeeds")
            }
            catch (Exception e) {
                log.warn("lakeFS auto-commit: cannot use a run branch for lakefs://${dir.repository()}/${dir.ref()}, it is written and committed directly: ${e.message}")
            }
        }
    }

    /** The lakeFS output and work directories of the session, one per repository and branch. */
    private List<NextflowLakeFSPath> committedDirs() {
        final Map<Object, NextflowLakeFSPath> result = new LinkedHashMap<>()
        final List<Path> dirs = []
        if (commitOutputDir)
            dirs << session.getOutputDir()
        if (commitWorkDir)
            dirs.addAll([session.getBucketDir(), session.getWorkDir()])
        // a branch is committed as a whole: a directory that is switched on brings its branch with it
        for (Path dir : dirs) {
            if (dir instanceof NextflowLakeFSPath)
                result.putIfAbsent(dir.getFileSystem(), (NextflowLakeFSPath) dir)
        }
        return new ArrayList<NextflowLakeFSPath>(result.values())
    }

    @Override
    void onFlowComplete() {
        if (!session.isSuccess()) {
            log.debug("lakeFS auto-commit: the workflow did not complete successfully; finishing its run branches")
            onFlowFailed()
            return
        }
        final dirs = committedDirs()
        if (!dirs) {
            log.debug("Skipping lakeFS auto-commit: neither the workflow output directory '${session.getOutputDir()}' nor its work directory is a lakefs:// path")
            return
        }
        final message = commitMessage()
        for (NextflowLakeFSPath dir : dirs)
            finish(dir, message)
    }

    /**
     * A failed run leaves no run branch behind: one holding only the work directory is committed and merged (a
     * resumed run finds its finished tasks there), one holding the output directory is deleted unmerged (a resumed
     * run publishes again). Branches written directly (no run branch) are left alone.
     */
    private void onFlowFailed() {
        String message = null
        for (NextflowLakeFSPath dir : committedDirs()) {
            final fileSystem = (NextflowLakeFSFileSystem) dir.getFileSystem()
            if (!fileSystem.hasRunBranch())
                continue
            if (holdsOutput(dir)) {
                fileSystem.discardRunBranch()
                continue
            }
            if (message == null)
                message = commitMessage() + FAILED_RUN_SUFFIX
            finish(dir, message)
        }
    }

    /** Whether the output directory of the run is on the branch of this directory. */
    private boolean holdsOutput(NextflowLakeFSPath dir) {
        final Path output = session.getOutputDir()
        return output instanceof NextflowLakeFSPath && output.getFileSystem().is(dir.getFileSystem())
    }

    /** Commit the branch of a directory (its run branch: commit, merge, delete); a failure is logged, not thrown. */
    private void finish(NextflowLakeFSPath dir, String message) {
        try {
            LakeFSCommitSupport.commit(dir, message)
        }
        catch (ApiException e) {
            if (e.code == 400 && ((e.responseBody ?: '') + (e.message ?: '')).contains('no changes'))
                log.info("lakeFS auto-commit: nothing to commit on lakefs://${dir.repository()}/${dir.ref()}")
            else
                log.error("lakeFS auto-commit of lakefs://${dir.repository()}/${dir.ref()} failed: HTTP ${e.code} ${e.responseBody ?: e.message}", e)
        }
        catch (Exception e) {
            // one branch that cannot be committed must not leave the others uncommitted
            log.error("lakeFS auto-commit of lakefs://${dir.repository()}/${dir.ref()} failed: ${e.message}", e)
        }
    }

    /** `params.lakefs_commit_message`, or a message made of what identifies the run. */
    private String commitMessage() {
        final String given = session.getParams()?.get(COMMIT_MESSAGE_PARAM) as String
        if (given)
            return given
        final metadata = session.getWorkflowMetadata()
        return generatedCommitMessage(session.getRunName(), metadata?.getProjectName() ?: metadata?.getScriptName(),
                metadata?.getRevision(), session.getUniqueId()?.toString())
    }

    static String generatedCommitMessage(String runName, String pipeline, String revision, String sessionId) {
        final StringBuilder message = new StringBuilder('Nextflow run')
        if (runName)
            message.append(" '").append(runName).append("'")
        if (pipeline)
            message.append(' of ').append(pipeline).append(revision ? '@' + revision : '')
        if (sessionId)
            message.append(' (session ').append(sessionId).append(')')
        return message.toString()
    }
}
